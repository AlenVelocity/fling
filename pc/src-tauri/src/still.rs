//! A still of one monitor, for the landings that bend, break or turn over what
//! is on it.
//!
//! The overlay page asks for one when a throw comes in. It is taken without
//! Fling's own overlay, goes to the page over the app's own address (handoff.rs)
//! and can be fetched once. It is only ever in memory: never on disk, never in
//! the log, and gone when the landing is over.
//!
//! On Windows any app may do this. A Mac asks the person first, under Screen
//! Recording, which Fling already needs for grabs. A still never asks: without
//! the permission there is none, and the landings are drawn over the live desktop
//! with light and shade alone.

use std::time::Instant;

use serde::{Deserialize, Serialize};
use tauri::WebviewWindow;

use crate::grab::{self, Look, PxRect, Seen};
use crate::handoff::{self, Picture};
use crate::overlay::CssRect;
use crate::state::Shared;

/// What the page wants.
#[derive(Debug, Clone, Copy, Deserialize)]
pub struct Ask {
    pub display: u32,
    /// The size of the page in its own pixels. It may be a row less than the monitor
    /// has.
    pub width: u32,
    pub height: u32,
    /// The size of its canvas. More than that is not worth handing over.
    pub most: (u32, u32),
    /// Its canvas has the colours of Display P3 and not of sRGB.
    pub wide: bool,
    /// Something can be seen on the overlay now, which must not be on the still.
    pub busy: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct Offer {
    /// Its number, for the app's own address.
    picture: u64,
    width: u32,
    height: u32,
    /// The bytes of a pixel are blue, green, red and one unused.
    bgra: bool,
    /// The windows on it, the front one first, in the page's CSS pixels.
    windows: Vec<Window>,
}

#[derive(Debug, Clone, Serialize)]
struct Window {
    #[serde(flatten)]
    rect: CssRect,
    /// How round its corners are.
    round: f64,
}

pub async fn take(ctx: &Shared, overlay: &WebviewWindow, ask: Ask) -> Option<Offer> {
    let d = ctx.displays().into_iter().find(|d| d.id == ask.display)?;
    let by = crate::displays::per_pixel(overlay, d.scale);
    let size = |own: u32, most: u32| ((own as f64 * by).round() as u32).clamp(1, most) as i32;
    let screen =
        PxRect { left: d.x, top: d.y, right: d.x + size(ask.width, d.width), bottom: d.y + size(ask.height, d.height) };
    let look = Look {
        screen,
        scale: d.scale,
        most: (ask.most.0.max(1), ask.most.1.max(1)),
        wide: ask.wide,
        busy: ask.busy,
        #[cfg(windows)]
        overlay: overlay.hwnd().ok()?.0 as isize,
    };

    let began = Instant::now();
    let seen = tokio::task::spawn_blocking(move || grab::see(look)).await.ok().flatten();
    if cfg!(debug_assertions) {
        let what = if seen.is_some() { "taken" } else { "not to be had" };
        eprintln!("[fling] still {what} after {:.0} ms", began.elapsed().as_secs_f64() * 1000.0);
    }
    let Seen { width, height, pixels, windows, round } = seen?;

    let pictures = crate::preview::places(ctx, &d);
    let css = |r: &PxRect| CssRect {
        x: (r.left - d.x) as f64 / d.scale,
        y: (r.top - d.y) as f64 / d.scale,
        width: r.width() as f64 / d.scale,
        height: r.height() as f64 / d.scale,
    };
    let windows = windows
        .iter()
        .map(css)
        // The window of a picture is a little larger than the picture, which has
        // sharp corners.
        .map(|w| match pictures.iter().find(|p| lies_in(p, &w)) {
            Some(picture) => Window { rect: *picture, round: 0.0 },
            None => Window { rect: w, round },
        })
        .collect();
    let picture = handoff::offer(ctx, Picture::Raw(pixels));
    Some(Offer { picture, width, height, bgra: true, windows })
}

/// Whether `window` is `picture` with nothing but its margin around it.
fn lies_in(picture: &CssRect, window: &CssRect) -> bool {
    let around = [
        picture.x - window.x,
        picture.y - window.y,
        window.x + window.width - picture.x - picture.width,
        window.y + window.height - picture.y - picture.height,
    ];
    around.iter().all(|a| *a >= 0.0 && *a <= crate::preview::AIR + 1.0)
}

/// Makes a picture of four bytes to a pixel smaller, blending between the four
/// nearest pixels. Only the largest screens need it.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn shrink(from: &[u8], (w, h): (usize, usize), (to_w, to_h): (usize, usize)) -> Vec<u8> {
    // Which two pixels, and how much of the second in 256ths.
    let steps = |from: usize, to: usize| -> Vec<(usize, usize, u32)> {
        (0..to)
            .map(|i| {
                let at = ((i as f64 + 0.5) * from as f64 / to as f64 - 0.5).clamp(0.0, from as f64 - 1.0);
                let first = at.floor() as usize;
                (first, (first + 1).min(from - 1), ((at - first as f64) * 256.0) as u32)
            })
            .collect()
    };
    let (columns, rows) = (steps(w, to_w), steps(h, to_h));
    let mut to = vec![0u8; to_w * to_h * 4];
    let hands = std::thread::available_parallelism().map_or(2, |n| n.get()).min(8);
    let share = to_h.div_ceil(hands);
    std::thread::scope(|scope| {
        for (part, rows) in to.chunks_mut(share * to_w * 4).zip(rows.chunks(share)) {
            let columns = &columns;
            scope.spawn(move || {
                for (line, &(top, bottom, down)) in part.chunks_exact_mut(to_w * 4).zip(rows) {
                    let (top, bottom) = (&from[top * w * 4..][..w * 4], &from[bottom * w * 4..][..w * 4]);
                    for (pixel, &(left, right, along)) in line.chunks_exact_mut(4).zip(columns) {
                        for c in 0..4 {
                            let row = |line: &[u8]| line[left * 4 + c] as u32 * (256 - along) + line[right * 4 + c] as u32 * along;
                            pixel[c] = ((row(top) * (256 - down) + row(bottom) * down + 32768) >> 16) as u8;
                        }
                    }
                }
            });
        }
    });
    to
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_smaller_picture_has_the_same_colours() {
        let flat = [10u8, 200, 30, 255].repeat(50 * 40);
        let small = shrink(&flat, (50, 40), (33, 27));
        assert_eq!(small.len(), 33 * 27 * 4);
        assert!(small.chunks_exact(4).all(|p| p == [10, 200, 30, 255]));

        // Dark on the left and light on the right stays that way round.
        let halves: Vec<u8> = (0..20).flat_map(|_| (0..20).flat_map(|x| [if x < 10 { 0 } else { 255 }; 4])).collect();
        let small = shrink(&halves, (20, 20), (10, 10));
        assert_eq!((small[0], small[4 * 9]), (0, 255));
    }

    #[test]
    fn the_window_of_a_picture_is_known_by_its_margin() {
        let picture = CssRect { x: 100.0, y: 80.0, width: 300.0, height: 200.0 };
        let grown = |by: f64| CssRect { x: 100.0 - by, y: 80.0 - by, width: 300.0 + 2.0 * by, height: 200.0 + 2.0 * by };
        assert!(lies_in(&picture, &grown(crate::preview::AIR)));
        assert!(!lies_in(&picture, &grown(60.0)));
        assert!(!lies_in(&picture, &grown(-5.0)));
    }
}
