//! The small borderless window a thrown picture opens in.

use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::time::Duration;

use imagesize::ImageSize;
use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};
use tokio::sync::oneshot;

use crate::displays::Landing;
use crate::overlay::CssRect;
use crate::protocol::{Display, Point};
use crate::state::{lock, Shared};

/// Room around the picture for its shadow, in CSS pixels. The window itself is
/// see-through. preview.ts leaves the same.
pub const AIR: f64 = 10.0;
/// Longest side of a picture whose place the overlay never told, in CSS pixels.
const MAX_SIDE: f64 = 560.0;
/// A tiny picture is enlarged to at least this, so the window can be grabbed.
const MIN_SIDE: f64 = 180.0;
/// Gap kept between such a picture and the edges of the display.
const MARGIN: f64 = 16.0;
/// Extra room at the bottom, roughly a taskbar.
const MARGIN_BOTTOM: f64 = 64.0;

/// One preview window, from when it is made, which is before it is seen.
pub struct Preview {
    pub path: PathBuf,
    display: u32,
    natural: ImageSize,
}

/// Where something lies on the overlay, in its CSS pixels.
pub enum Lies {
    /// The picture itself. Its window goes exactly there.
    Picture(CssRect),
    /// A sheet with its name on it: the phone sent no small picture to show. The
    /// window goes over the middle of that, in the shape the picture has.
    Name(CssRect),
    /// The overlay never said.
    Nowhere,
}

impl Lies {
    /// Where the window goes for it, if that is known.
    fn place(self, natural: &ImageSize, display: &Display) -> Option<CssRect> {
        match self {
            Lies::Picture(rect) => Some(rect),
            Lies::Name(name) => {
                let middle = Point { x: name.x + name.width / 2.0, y: name.y + name.height / 2.0 };
                Some(usual_place(natural, display, middle))
            }
            Lies::Nowhere => None,
        }
    }
}

/// Prepares a window with the picture, still hidden, and returns its label.
/// `show` puts the window where it lies when nothing moves over it any more.
/// Returns `None` when the file is not a picture the window can show.
pub async fn open(ctx: &Shared, path: &Path, landing: Landing, lies: Lies) -> Option<String> {
    let display = ctx.displays().into_iter().find(|d| d.id == landing.display)?;

    let for_size = path.to_path_buf();
    let natural = tokio::task::spawn_blocking(move || imagesize::size(for_size)).await.ok()?.ok()?;
    if natural.width == 0 || natural.height == 0 {
        return None;
    }
    let rect = lies.place(&natural, &display).unwrap_or_else(|| usual_place(&natural, &display, landing.local));
    let place = Place::of(&rect, &display);

    let label = format!("preview-{}", ctx.next_preview.fetch_add(1, Ordering::Relaxed));
    let title = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();

    let (ready_tx, ready_rx) = oneshot::channel();
    lock(&ctx.previews).insert(label.clone(), Preview { path: path.to_path_buf(), display: display.id, natural });
    lock(&ctx.preview_ready).insert(label.clone(), ready_tx);

    let builder = WebviewWindowBuilder::new(&ctx.app, &label, WebviewUrl::App("preview.html".into()))
        .title(title)
        .transparent(true)
        .decorations(false)
        // The page draws the shadow the picture has on the overlay, or it would
        // change when the window takes over.
        .shadow(false)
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
        .inner_size(place.width as f64 / display.scale, place.height as f64 / display.scale);
    #[cfg(windows)]
    let builder = builder.additional_browser_args(&crate::overlay::browser_args(&ctx.app));

    let window = match builder.build() {
        Ok(w) => w,
        Err(e) => {
            eprintln!("[fling] could not open a preview window: {e}");
            forget(ctx, &label);
            return None;
        }
    };

    // It takes over from a picture that is already there, whole.
    #[cfg(windows)]
    crate::overlay::appear_at_once(&window);

    place.put(&window, display.scale);

    // Wait for the page to say the picture is decoded, so the window never
    // shows up empty. `false` means the browser engine could not decode it.
    let decoded = tokio::time::timeout(Duration::from_millis(2500), ready_rx).await;
    if let Ok(Ok(false)) = decoded {
        forget(ctx, &label);
        let _ = window.destroy();
        return None;
    }

    Some(label)
}

/// Where a window goes, in desktop pixels: a picture and the air around it.
#[derive(Debug, PartialEq)]
struct Place {
    x: i32,
    y: i32,
    width: u32,
    height: u32,
}

impl Place {
    /// The picture has to come to lie on the very pixels it has on the overlay, so
    /// the air is a whole number of them too.
    fn of(picture: &CssRect, display: &Display) -> Place {
        let s = display.scale;
        let air = (AIR * s).ceil();
        Place {
            x: display.x + ((picture.x * s).round() - air) as i32,
            y: display.y + ((picture.y * s).round() - air) as i32,
            width: ((picture.width * s).round() + air * 2.0) as u32,
            height: ((picture.height * s).round() + air * 2.0) as u32,
        }
    }

    #[cfg(not(target_os = "macos"))]
    fn put(&self, window: &tauri::WebviewWindow, _scale: f64) {
        let _ = window.set_size(tauri::PhysicalSize::new(self.width, self.height));
        crate::ui::place_page(window, tauri::PhysicalPosition::new(self.x, self.y));
    }

    /// A Mac's points are the same on every monitor, and its pixels are not.
    #[cfg(target_os = "macos")]
    fn put(&self, window: &tauri::WebviewWindow, scale: f64) {
        let _ = window.set_size(tauri::LogicalSize::new(self.width as f64 / scale, self.height as f64 / scale));
        let _ = window.set_position(tauri::LogicalPosition::new(self.x as f64 / scale, self.y as f64 / scale));
    }
}

/// Where a picture goes that does not lie on the overlay: around `middle`.
fn usual_place(natural: &ImageSize, display: &Display, middle: Point) -> CssRect {
    let s = display.scale;
    // One picture pixel is one screen pixel, unless that is too big or small.
    let (width, height) = fit(natural.width as f64 / s, natural.height as f64 / s);
    let (across, down) = (display.width as f64 / s, display.height as f64 / s);
    CssRect {
        x: (middle.x - width / 2.0).clamp(MARGIN, (across - width - MARGIN).max(MARGIN)),
        y: (middle.y - height / 2.0).clamp(MARGIN, (down - height - MARGIN_BOTTOM).max(MARGIN)),
        width,
        height,
    }
}

/// Where the pictures are that lie on this display now, in CSS pixels of its
/// overlay. A person may have moved them.
pub fn places(ctx: &Shared, display: &Display) -> Vec<CssRect> {
    let labels: Vec<String> = lock(&ctx.previews).keys().cloned().collect();
    let s = display.scale;
    let air = (AIR * s).ceil();
    labels
        .iter()
        .filter_map(|label| {
            let window = ctx.app.get_webview_window(label).filter(|w| w.is_visible().unwrap_or(false))?;
            let by = crate::displays::per_pixel(&window, s);
            let (at, size) = (window.inner_position().ok()?, window.inner_size().ok()?);
            let (x, y) = (at.x as f64 * by - display.x as f64 + air, at.y as f64 * by - display.y as f64 + air);
            let (width, height) = (size.width as f64 * by, size.height as f64 * by);
            let here = x > -width && y > -height && x < display.width as f64 && y < display.height as f64;
            here.then(|| CssRect { x: x / s, y: y / s, width: (width - air * 2.0) / s, height: (height - air * 2.0) / s })
        })
        .collect()
}

/// Puts a prepared preview on screen, where the picture or its name lies by now.
/// Somebody may have moved it. Safe to call twice: the overlay calls it when nothing
/// moves there any more, and a timer calls it in case the overlay never does.
pub fn show(ctx: &Shared, label: &str, lies: Lies) {
    let Some(window) = ctx.app.get_webview_window(label) else {
        return;
    };
    if window.is_visible().unwrap_or(false) {
        return;
    }
    let known = lock(&ctx.previews).get(label).map(|p| (p.display, p.natural));
    let on = known.and_then(|(on, natural)| Some((ctx.displays().into_iter().find(|d| d.id == on)?, natural)));
    if let Some((display, natural)) = on {
        if let Some(rect) = lies.place(&natural, &display) {
            Place::of(&rect, &display).put(&window, display.scale);
        }
    }
    crate::ui::note_front_app(&ctx.app);
    // A click may focus it afterwards, which Esc needs.
    #[cfg(not(windows))]
    crate::ui::show_quietly(&window);
    // Behind the overlay, where the picture still is and others may be on their
    // way. Both in one go on the main thread: with a frame in between, the
    // window would be in front of it for a moment.
    #[cfg(windows)]
    {
        let (ctx, app) = (ctx.clone(), ctx.app.clone());
        let _ = app.run_on_main_thread(move || {
            crate::ui::show_quietly(&window);
            crate::overlay::raise(&ctx);
        });
    }
    #[cfg(target_os = "macos")]
    watch_pointer(ctx, window);
}

/// Tells the page when the pointer is over it, which is when its buttons
/// show. A Mac does not say so to a window of an app that is not in front.
#[cfg(target_os = "macos")]
fn watch_pointer(ctx: &Shared, window: tauri::WebviewWindow) {
    use tauri::Emitter;

    let ctx = ctx.clone();
    tauri::async_runtime::spawn(async move {
        let app = &ctx.app;
        let mut over = false;
        while app.get_webview_window(window.label()).is_some() {
            let desk = ctx.displays();
            let points = desk.first().map_or(1.0, |d| d.scale);
            let place = (window.outer_position(), window.outer_size(), window.scale_factor());
            let now = match (crate::displays::pointer(app, &desk), place) {
                (Some(at), (Ok(corner), Ok(size), Ok(own))) => {
                    let (x, y) = (at.x / points - corner.x as f64 / own, at.y / points - corner.y as f64 / own);
                    x >= 0.0 && y >= 0.0 && x < size.width as f64 / own && y < size.height as f64 / own
                }
                _ => false,
            };
            if now != over {
                over = now;
                let _ = app.emit_to(window.label(), "pointer", over);
            }
            tokio::time::sleep(Duration::from_millis(60)).await;
        }
    });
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

/// The picture was thrown off the screen before its window was ever seen.
pub fn drop_unseen(ctx: &Shared, label: &str) {
    let Some(window) = ctx.app.get_webview_window(label).filter(|_| label.starts_with("preview-")) else {
        return;
    };
    if !window.is_visible().unwrap_or(false) {
        forget(ctx, label);
        let _ = window.destroy();
    }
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
    fn a_window_puts_its_picture_on_the_same_pixels() {
        let display = Display { id: 0, x: -1920, y: 0, width: 1920, height: 1080, scale: 1.25, primary: false };
        // 126 and 63 pixels in, 400 by 300 of them.
        let rect = CssRect { x: 100.8, y: 50.4, width: 320.0, height: 240.0 };
        let place = Place::of(&rect, &display);
        // The air is 12.5 pixels, so 13.
        assert_eq!(place, Place { x: -1920 + 126 - 13, y: 63 - 13, width: 426, height: 326 });
    }

    #[test]
    fn a_picture_without_a_place_stays_on_its_display() {
        let display = Display { id: 0, x: 0, y: 0, width: 1920, height: 1080, scale: 1.0, primary: true };
        let at = usual_place(&imagesize::ImageSize { width: 400, height: 300 }, &display, Point { x: 1900.0, y: 1070.0 });
        assert_eq!(at, CssRect { x: 1920.0 - 400.0 - 16.0, y: 1080.0 - 300.0 - 64.0, width: 400.0, height: 300.0 });
    }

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
