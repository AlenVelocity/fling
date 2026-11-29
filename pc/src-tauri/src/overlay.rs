//! The see-through, click-through window that covers each monitor while a
//! throw is in the air.
//!
//! One window per display, created hidden at startup. A window is shown just
//! before something is drawn on it and hidden again when its page reports
//! that nothing is left, so no overlay exists on screen while Fling is idle.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use tauri::{Emitter, Manager, PhysicalPosition, PhysicalSize, WebviewUrl, WebviewWindowBuilder};

use crate::protocol::Display;
use crate::state::{lock, Shared};

#[derive(Default)]
pub struct Overlays {
    /// Bumped on every rebuild so a new window never reuses the label of one
    /// that is still being torn down.
    generation: AtomicU64,
    labels: Mutex<HashMap<u32, String>>,
    /// Labels whose page has loaded and is listening for events.
    ready: Mutex<HashSet<String>>,
    visible: Mutex<HashSet<u32>>,
    last_event: Mutex<HashMap<u32, Instant>>,
    /// Rectangles that should take clicks, in desktop pixels, per display.
    regions: Mutex<HashMap<u32, Vec<PxRect>>>,
    polling: AtomicBool,
}

/// A rectangle in CSS pixels inside one overlay, as its page reports it.
#[derive(Debug, Clone, Copy, Deserialize, Serialize)]
pub struct CssRect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

#[derive(Debug, Clone, Copy)]
struct PxRect {
    left: f64,
    top: f64,
    right: f64,
    bottom: f64,
}

/// Closes any existing overlays and makes one per display.
pub fn rebuild(ctx: &Shared, displays: &[Display]) {
    let overlays = &ctx.overlays;
    for (label, window) in ctx.app.webview_windows() {
        if label.starts_with("overlay-") {
            let _ = window.destroy();
        }
    }
    lock(&overlays.ready).clear();
    lock(&overlays.visible).clear();
    lock(&overlays.regions).clear();

    let generation = overlays.generation.fetch_add(1, Ordering::Relaxed);
    let mut labels = HashMap::new();
    for display in displays {
        let label = format!("overlay-{generation}-{}", display.id);
        match create(ctx, &label, display) {
            Ok(()) => {
                labels.insert(display.id, label);
            }
            Err(e) => eprintln!("[fling] could not create overlay for display {}: {e}", display.id),
        }
    }
    *lock(&overlays.labels) = labels;
}

fn create(ctx: &Shared, label: &str, d: &Display) -> tauri::Result<()> {
    // One pixel short of the full height. A borderless window that covers a
    // monitor exactly is treated by Windows as a full-screen app, which hides
    // the taskbar and silences notifications.
    let height = d.height.saturating_sub(1).max(1);

    let builder = WebviewWindowBuilder::new(&ctx.app, label, WebviewUrl::App("overlay.html".into()))
        .title("Fling overlay")
        .transparent(true)
        .decorations(false)
        .shadow(false)
        .always_on_top(true)
        .skip_taskbar(true)
        .focusable(false)
        .focused(false)
        // macOS: a click on a toast reaches it even though Fling is never
        // the app in front. Without this the first click would only wake
        // the window up.
        .accept_first_mouse(true)
        .resizable(false)
        .maximizable(false)
        .minimizable(false)
        // macOS: the overlay belongs to every Space, not just the one that
        // was in front when Fling started.
        .visible_on_all_workspaces(true)
        .visible(false)
        .inner_size(d.width as f64 / d.scale, height as f64 / d.scale);
    // Only Windows registers a window as somewhere to drop things, and only
    // there can that be turned off. A Mac window that ignores the pointer is
    // never offered a drop.
    #[cfg(windows)]
    let builder = builder.drag_and_drop(false);
    let window = builder.build()?;

    // The builder works in logical units of whichever monitor the window
    // opens on. Setting physical values afterwards is exact on any mix of
    // scale factors.
    window.set_position(PhysicalPosition::new(d.x, d.y))?;
    window.set_size(PhysicalSize::new(d.width, height))?;
    window.set_ignore_cursor_events(true)?;
    #[cfg(target_os = "macos")]
    raise_above_dock(&window);
    Ok(())
}

/// "Always on top" on a Mac still leaves a window underneath the Dock and
/// the menu bar, so a card thrown at the bottom of the screen would land
/// out of sight. This puts the overlay above both, where menu-bar icons live.
#[cfg(target_os = "macos")]
fn raise_above_dock(window: &tauri::WebviewWindow) {
    use objc2::msg_send;
    use objc2::runtime::AnyObject;

    /// `NSStatusWindowLevel`. The Dock is at 20 and the menu bar at 24.
    const ABOVE_THE_MENU_BAR: isize = 25;

    let on_main = window.clone();
    // Windows may only be touched from the main thread on macOS.
    let _ = window.run_on_main_thread(move || {
        if let Ok(ns_window) = on_main.ns_window() {
            let ns_window = ns_window as *mut AnyObject;
            unsafe {
                let _: () = msg_send![ns_window, setLevel: ABOVE_THE_MENU_BAR];
            }
        }
    });
}

/// The overlay page calls this once it is listening.
pub fn mark_ready(ctx: &Shared, label: &str) {
    lock(&ctx.overlays.ready).insert(label.to_string());
}

/// Shows the display's overlay if needed and delivers an event to its page.
pub async fn send<P: Serialize + Clone>(ctx: &Shared, display: u32, event: &str, payload: P) {
    let overlays = &ctx.overlays;
    let Some(label) = lock(&overlays.labels).get(&display).cloned() else {
        return;
    };

    // Right after startup the page may still be loading. Wait for it briefly
    // so the very first throw is not lost.
    for _ in 0..60 {
        if lock(&overlays.ready).contains(&label) {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }

    lock(&overlays.last_event).insert(display, Instant::now());
    let newly_visible = lock(&overlays.visible).insert(display);
    if newly_visible {
        if let Some(window) = ctx.app.get_webview_window(&label) {
            crate::ui::note_front_app(&ctx.app);
            let _ = window.show();
        }
    }
    let _ = ctx.app.emit_to(label.as_str(), event, payload);
}

/// The overlay page calls this when it has nothing left to draw.
pub fn idle(ctx: &Shared, display: u32) {
    let overlays = &ctx.overlays;
    // An event may have been sent while the page's "idle" was on its way.
    let busy = lock(&overlays.last_event)
        .get(&display)
        .is_some_and(|at| at.elapsed() < Duration::from_millis(400));
    if busy {
        return;
    }
    lock(&overlays.regions).remove(&display);
    if lock(&overlays.visible).remove(&display) {
        let label = lock(&overlays.labels).get(&display).cloned();
        if let Some(window) = label.and_then(|l| ctx.app.get_webview_window(&l)) {
            let _ = window.set_ignore_cursor_events(true);
            let _ = window.hide();
            // A toast may have been clicked away.
            crate::ui::hand_front_back(&ctx.app);
        }
    }
}

/// Replaces the clickable rectangles of one display's overlay. While any
/// exist, a small loop watches the pointer and lets clicks through to the
/// overlay only when the pointer is over one of them.
pub fn set_regions(ctx: &Shared, display: u32, rects: Vec<CssRect>) {
    let Some(d) = ctx.displays().into_iter().find(|d| d.id == display) else {
        return;
    };
    let px: Vec<PxRect> = rects
        .iter()
        .map(|r| PxRect {
            left: d.x as f64 + r.x * d.scale,
            top: d.y as f64 + r.y * d.scale,
            right: d.x as f64 + (r.x + r.width) * d.scale,
            bottom: d.y as f64 + (r.y + r.height) * d.scale,
        })
        .collect();

    lock(&ctx.overlays.regions).insert(display, px);
    start_pointer_watch(ctx);
}

fn start_pointer_watch(ctx: &Shared) {
    if ctx.overlays.polling.swap(true, Ordering::AcqRel) {
        return; // already running
    }
    let ctx = ctx.clone();
    tauri::async_runtime::spawn(async move {
        // Displays whose overlay currently takes clicks.
        let mut taking_clicks: HashSet<u32> = HashSet::new();
        loop {
            tokio::time::sleep(Duration::from_millis(25)).await;

            let regions = lock(&ctx.overlays.regions).clone();
            let pointer = ctx.app.cursor_position().ok();

            for (display, rects) in &regions {
                let inside = pointer.is_some_and(|p| {
                    rects
                        .iter()
                        .any(|r| p.x >= r.left && p.x < r.right && p.y >= r.top && p.y < r.bottom)
                });
                if inside != taking_clicks.contains(display) {
                    set_click_through(&ctx, *display, !inside);
                    if inside {
                        taking_clicks.insert(*display);
                    } else {
                        taking_clicks.remove(display);
                    }
                }
            }

            if regions.values().all(|r| r.is_empty()) {
                for display in taking_clicks.drain() {
                    set_click_through(&ctx, display, true);
                }
                ctx.overlays.polling.store(false, Ordering::Release);
                // A region may have been added between the check and the store.
                let added = lock(&ctx.overlays.regions).values().any(|r| !r.is_empty());
                if added && !ctx.overlays.polling.swap(true, Ordering::AcqRel) {
                    continue;
                }
                break;
            }
        }
    });
}

fn set_click_through(ctx: &Shared, display: u32, click_through: bool) {
    let label = lock(&ctx.overlays.labels).get(&display).cloned();
    if let Some(window) = label.and_then(|l| ctx.app.get_webview_window(&l)) {
        let _ = window.set_ignore_cursor_events(click_through);
    }
}
