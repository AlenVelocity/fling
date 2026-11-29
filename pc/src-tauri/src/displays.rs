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
    fn nothing_to_land_on() {
        assert!(resolve(None, &[]).is_none());
    }
}
