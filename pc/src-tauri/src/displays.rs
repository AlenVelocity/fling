//! Monitors, and turning an aim into a place on one of them.

use tauri::AppHandle;

use crate::protocol::{Display, Point};

/// The monitors as PROTOCOL.md section 2 lists them: left to right, then top
/// to bottom, with `id` being the position in that order.
pub fn enumerate(app: &AppHandle) -> Vec<Display> {
    let monitors = app.available_monitors().unwrap_or_default();
    let primary = app.primary_monitor().ok().flatten().map(|m| *m.position());

    let mut list: Vec<Display> = monitors
        .iter()
        .map(|m| Display {
            id: 0,
            x: m.position().x,
            y: m.position().y,
            width: m.size().width,
            height: m.size().height,
            scale: m.scale_factor(),
            primary: Some(*m.position()) == primary,
        })
        .collect();
    #[cfg(target_os = "macos")]
    on_one_scale(&mut list);

    list.sort_by_key(|d| (d.x, d.y));
    for (index, display) in list.iter_mut().enumerate() {
        display.id = index as u32;
    }
    // Windows puts the primary monitor at the origin. Fall back to that if
    // the runtime did not say which one it is.
    if !list.iter().any(|d| d.primary) {
        let origin = list.iter().position(|d| d.x == 0 && d.y == 0).unwrap_or(0);
        if let Some(d) = list.get_mut(origin) {
            d.primary = true;
        }
    }
    list
}

/// Wakes a Mac's display for something that is about to be shown on it, and waits for
/// it. macOS names no monitor while its display sleeps, and `before` is what there was.
/// It does what a key would do: it does not unlock anything.
#[cfg(target_os = "macos")]
pub async fn wake(app: &AppHandle, before: &[Display]) {
    use std::sync::Mutex;
    use std::time::{Duration, Instant};
    /// When it did not wake. It may be shut, or have no display at all, and then not
    /// every throw waits for it.
    static IN_VAIN: Mutex<Option<Instant>> = Mutex::new(None);

    if !app.available_monitors().is_ok_and(|all| all.is_empty()) {
        return;
    }
    eprintln!("[fling] waking the display");
    somebody_is_here();
    if crate::state::lock(&IN_VAIN).is_some_and(|at| at.elapsed() < Duration::from_secs(60)) {
        return;
    }

    // Two monitors do not come back at the same moment.
    let began = Instant::now();
    while began.elapsed() < Duration::from_secs(3) {
        tokio::time::sleep(Duration::from_millis(50)).await;
        let now = enumerate(app);
        if !now.is_empty() && (now == before || before.is_empty() || began.elapsed() > Duration::from_millis(1500)) {
            *crate::state::lock(&IN_VAIN) = None;
            return;
        }
    }
    *crate::state::lock(&IN_VAIN) = Some(Instant::now());
}

/// What macOS is told when a key is pressed. That turns the display on, and it goes off
/// again when it would have after a key.
#[cfg(target_os = "macos")]
fn somebody_is_here() {
    use core_foundation::base::TCFType;
    use core_foundation::string::{CFString, CFStringRef};
    use std::sync::Mutex;

    #[link(name = "IOKit", kind = "framework")]
    unsafe extern "C" {
        fn IOPMAssertionDeclareUserActivity(name: CFStringRef, kind: u32, id: *mut u32) -> i32;
    }
    const AT_THE_MAC: u32 = 0;
    // Given back every time, so that it stays one.
    static ASKED: Mutex<u32> = Mutex::new(0);

    let name = CFString::new("Something was thrown at this Mac");
    unsafe { IOPMAssertionDeclareUserActivity(name.as_concrete_TypeRef(), AT_THE_MAC, &mut *crate::state::lock(&ASKED)) };
}

/// macOS lays its monitors out in points, and each arrives here in pixels of
/// its own. A Retina screen beside one that is not would then lie half over
/// it, or far away from it. Counted in the pixels of the sharpest one they
/// lie side by side as they do on the desk.
#[cfg(any(target_os = "macos", test))]
fn on_one_scale(list: &mut [Display]) {
    let sharpest = list.iter().map(|d| d.scale).fold(0.0, f64::max);
    for d in list.iter_mut().filter(|d| d.scale > 0.0) {
        let by = sharpest / d.scale;
        d.x = (d.x as f64 * by).round() as i32;
        d.y = (d.y as f64 * by).round() as i32;
        d.width = (d.width as f64 * by).round() as u32;
        d.height = (d.height as f64 * by).round() as u32;
        d.scale = sharpest;
    }
}

/// How many desktop pixels one of a window's own pixels is. On a Mac a window counts
/// in those of the monitor it is on, which may be coarser than the desk is.
pub fn per_pixel(window: &tauri::WebviewWindow, desk_scale: f64) -> f64 {
    if cfg!(target_os = "macos") {
        window.scale_factor().ok().filter(|own| *own > 0.0).map_or(1.0, |own| desk_scale / own)
    } else {
        1.0
    }
}

/// Where the mouse pointer is, in desktop pixels.
pub fn pointer(app: &AppHandle, desk: &[Display]) -> Option<Point> {
    let at = app.cursor_position().ok()?;
    // A Mac counts it in the pixels of the primary monitor.
    let by = if cfg!(target_os = "macos") {
        let primary = app.primary_monitor().ok().flatten().map_or(1.0, |m| m.scale_factor());
        desk.first().map_or(1.0, |d| d.scale) / primary
    } else {
        1.0
    };
    Some(Point { x: at.x * by, y: at.y * by })
}

/// Where a throw comes down.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Landing {
    pub display: u32,
    /// Desktop pixels (PROTOCOL.md section 2).
    pub desktop: Point,
    /// CSS pixels inside that display's overlay window.
    pub local: Point,
}

/// Picks the display an aim belongs to and clamps the point into it.
/// No aim means the middle of the primary display.
pub fn resolve(aim: Option<Point>, displays: &[Display]) -> Option<Landing> {
    let primary = displays.iter().find(|d| d.primary).or(displays.first())?;

    let aim = match aim {
        Some(p) if p.x.is_finite() && p.y.is_finite() => p,
        _ => Point {
            x: primary.x as f64 + primary.width as f64 / 2.0,
            y: primary.y as f64 + primary.height as f64 / 2.0,
        },
    };

    // The display that contains the point, or failing that the closest one.
    let target = displays
        .iter()
        .min_by(|a, b| distance_to(a, aim).total_cmp(&distance_to(b, aim)))?;

    let clamped = clamp_into(target, aim);
    Some(Landing {
        display: target.id,
        desktop: clamped,
        local: Point {
            x: (clamped.x - target.x as f64) / target.scale,
            y: (clamped.y - target.y as f64) / target.scale,
        },
    })
}

fn clamp_into(d: &Display, p: Point) -> Point {
    let (left, top) = (d.x as f64, d.y as f64);
    Point {
        x: p.x.clamp(left, left + d.width as f64 - 1.0),
        y: p.y.clamp(top, top + d.height as f64 - 1.0),
    }
}

/// 0 when the point is inside the display.
fn distance_to(d: &Display, p: Point) -> f64 {
    let c = clamp_into(d, p);
    ((c.x - p.x).powi(2) + (c.y - p.y).powi(2)).sqrt()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn two_side_by_side() -> Vec<Display> {
        vec![
            Display { id: 0, x: 0, y: 0, width: 2560, height: 1440, scale: 1.0, primary: true },
            Display { id: 1, x: 2560, y: 0, width: 2560, height: 1440, scale: 1.0, primary: false },
        ]
    }

    #[test]
    fn lands_on_the_display_that_contains_the_aim() {
        let d = two_side_by_side();
        let l = resolve(Some(Point { x: 3000.0, y: 700.0 }), &d).unwrap();
        assert_eq!(l.display, 1);
        assert_eq!(l.local, Point { x: 440.0, y: 700.0 });
        let l = resolve(Some(Point { x: 100.0, y: 100.0 }), &d).unwrap();
        assert_eq!(l.display, 0);
    }

    #[test]
    fn no_aim_means_the_middle_of_the_primary_display() {
        let l = resolve(None, &two_side_by_side()).unwrap();
        assert_eq!(l.display, 0);
        assert_eq!(l.desktop, Point { x: 1280.0, y: 720.0 });
        let l = resolve(Some(Point { x: f64::NAN, y: 0.0 }), &two_side_by_side()).unwrap();
        assert_eq!(l.display, 0);
    }

    #[test]
    fn an_aim_off_the_desk_is_pulled_onto_the_nearest_display() {
        let d = two_side_by_side();
        let l = resolve(Some(Point { x: 9000.0, y: -500.0 }), &d).unwrap();
        assert_eq!(l.display, 1);
        assert_eq!(l.desktop, Point { x: 5119.0, y: 0.0 });
        let l = resolve(Some(Point { x: -40.0, y: 2000.0 }), &d).unwrap();
        assert_eq!(l.display, 0);
        assert_eq!(l.desktop, Point { x: 0.0, y: 1439.0 });
    }

    #[test]
    fn local_coordinates_respect_scale_and_negative_origins() {
        let d = vec![
            Display { id: 0, x: -1920, y: 0, width: 1920, height: 1080, scale: 1.5, primary: false },
            Display { id: 1, x: 0, y: 0, width: 2560, height: 1440, scale: 1.0, primary: true },
        ];
        let l = resolve(Some(Point { x: -960.0, y: 540.0 }), &d).unwrap();
        assert_eq!(l.display, 0);
        assert_eq!(l.local, Point { x: 640.0, y: 360.0 });
    }

    #[test]
    fn a_sharp_screen_beside_a_plain_one_does_not_lie_over_it() {
        // A MacBook, and to its right a monitor with one pixel to a point.
        let mut d = vec![
            Display { id: 0, x: 0, y: 0, width: 3024, height: 1964, scale: 2.0, primary: true },
            Display { id: 1, x: 1512, y: -200, width: 2560, height: 1440, scale: 1.0, primary: false },
        ];
        on_one_scale(&mut d);
        assert_eq!((d[0].x, d[0].width, d[0].scale), (0, 3024, 2.0));
        assert_eq!((d[1].x, d[1].y, d[1].width, d[1].height, d[1].scale), (3024, -400, 5120, 2880, 2.0));
        let l = resolve(Some(Point { x: 3124.0, y: 0.0 }), &d).unwrap();
        assert_eq!((l.display, l.local), (1, Point { x: 50.0, y: 200.0 }));
    }

    #[test]
    fn nothing_to_land_on() {
        assert!(resolve(None, &[]).is_none());
    }
}
