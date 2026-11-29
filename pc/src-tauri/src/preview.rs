//! The small borderless window a thrown picture opens in.

use std::path::Path;
use std::sync::atomic::Ordering;
use std::time::Duration;

use tauri::{Emitter, Manager, PhysicalPosition, PhysicalSize, WebviewUrl, WebviewWindowBuilder};
use tokio::sync::oneshot;

use crate::displays::Landing;
use crate::overlay::CssRect;
use crate::state::{lock, Shared};

/// Longest side of a preview, in CSS pixels.
const MAX_SIDE: f64 = 560.0;
/// A tiny picture is enlarged to at least this, so the window can be grabbed.
const MIN_SIDE: f64 = 180.0;
/// Gap kept between the window and the edges of the display.
const MARGIN: f64 = 16.0;
/// Extra room at the bottom, roughly a taskbar.
const MARGIN_BOTTOM: f64 = 64.0;

/// Prepares a preview centred on the landing point, still hidden, and returns
/// its window label and where it sits in CSS pixels of that display's
/// overlay. `show` puts it on screen once the card has grown into its place.
/// Returns `None` when the file is not a picture the window can show.
pub async fn open(ctx: &Shared, path: &Path, landing: Landing) -> Option<(String, CssRect)> {
    let display = ctx.displays().into_iter().find(|d| d.id == landing.display)?;

    let for_size = path.to_path_buf();
    let natural = tokio::task::spawn_blocking(move || imagesize::size(for_size)).await.ok()?.ok()?;
    if natural.width == 0 || natural.height == 0 {
        return None;
    }

    // One picture pixel is one screen pixel, unless that is too big or small.
    let (width, height) = fit(natural.width as f64 / display.scale, natural.height as f64 / display.scale);

    let display_w = display.width as f64 / display.scale;
    let display_h = display.height as f64 / display.scale;
    let x = (landing.local.x - width / 2.0).clamp(MARGIN, (display_w - width - MARGIN).max(MARGIN));
    let y = (landing.local.y - height / 2.0).clamp(MARGIN, (display_h - height - MARGIN_BOTTOM).max(MARGIN));

    let label = format!("preview-{}", ctx.next_preview.fetch_add(1, Ordering::Relaxed));
    let title = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();

    let (ready_tx, ready_rx) = oneshot::channel();
    lock(&ctx.previews).insert(label.clone(), path.to_path_buf());
    lock(&ctx.preview_ready).insert(label.clone(), ready_tx);

    let built = WebviewWindowBuilder::new(&ctx.app, &label, WebviewUrl::App("preview.html".into()))
        .title(title)
        .decorations(false)
        .shadow(true)
        .always_on_top(true)
        .skip_taskbar(true)
        .resizable(false)
        .maximizable(false)
        .minimizable(false)
        // Not focusable while it appears, so it cannot take the keyboard
        // away from whatever is being typed in. It becomes focusable below.
        .focusable(false)
        .focused(false)
        // macOS: the first click on the close button closes it, instead of
        // only giving the window the keyboard.
        .accept_first_mouse(true)
        .visible(false)
        .inner_size(width, height)
        .build();

    let window = match built {
        Ok(w) => w,
        Err(e) => {
            eprintln!("[fling] could not open a preview window: {e}");
            forget(ctx, &label);
            return None;
        }
    };

    let s = display.scale;
    let _ = window.set_size(PhysicalSize::new((width * s).round() as u32, (height * s).round() as u32));
    let _ = window.set_position(PhysicalPosition::new(
        display.x + (x * s).round() as i32,
        display.y + (y * s).round() as i32,
    ));

    // Wait for the page to say the picture is decoded, so the window never
    // shows up empty. `false` means the browser engine could not decode it.
    let decoded = tokio::time::timeout(Duration::from_millis(2500), ready_rx).await;
    if let Ok(Ok(false)) = decoded {
        forget(ctx, &label);
        let _ = window.destroy();
        return None;
    }

    Some((label, CssRect { x, y, width, height }))
}

/// Puts a prepared preview on screen. Safe to call twice: the overlay calls
/// it when the card has finished growing, and a timer calls it in case the
/// overlay never does.
pub fn show(ctx: &Shared, label: &str) {
    let Some(window) = ctx.app.get_webview_window(label) else {
        return;
    };
    if window.is_visible().unwrap_or(false) {
        return;
    }
    crate::ui::note_front_app(&ctx.app);
    let _ = window.show();
    // It was created unable to take focus so that appearing would not steal
    // the keyboard. From now on a click may focus it, which Esc needs.
    let _ = window.set_focusable(true);
    let _ = ctx.app.emit_to(label, "shown", ());
}

/// Scales a size to sit between `MIN_SIDE` and `MAX_SIDE` on its longer side.
fn fit(width: f64, height: f64) -> (f64, f64) {
    let longest = width.max(height);
    let factor = if longest > MAX_SIDE {
        MAX_SIDE / longest
    } else if longest < MIN_SIDE {
        MIN_SIDE / longest
    } else {
        1.0
    };
    // A very wide or very tall picture would otherwise become a sliver.
    ((width * factor).round().max(96.0), (height * factor).round().max(96.0))
}

/// Drops what the app remembers about a preview window.
pub fn forget(ctx: &Shared, label: &str) {
    lock(&ctx.previews).remove(label);
    lock(&ctx.preview_ready).remove(label);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fits_pictures_into_the_window_limits() {
        assert_eq!(fit(400.0, 300.0), (400.0, 300.0));
        assert_eq!(fit(4000.0, 3000.0), (560.0, 420.0));
        assert_eq!(fit(3000.0, 4000.0), (420.0, 560.0));
        assert_eq!(fit(32.0, 32.0), (180.0, 180.0));
        // A panorama keeps a usable height.
        assert_eq!(fit(5600.0, 400.0), (560.0, 96.0));
    }
}
