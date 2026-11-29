//! The tray icon and the small window that opens from it.

use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use tauri::menu::{MenuBuilder, MenuItemBuilder};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{App, AppHandle, Manager, PhysicalPosition, WindowEvent};
use tauri_plugin_opener::OpenerExt;

use crate::state::{lock, Shared};

/// Gap between the window and the corner of the screen, in logical pixels.
const WINDOW_MARGIN: f64 = 12.0;

pub fn build_tray(app: &App, ctx: &Shared) -> tauri::Result<()> {
    let open = MenuItemBuilder::with_id("open", "Open Fling").build(app)?;
    let folder = MenuItemBuilder::with_id("folder", "Open Downloads/Fling").build(app)?;
    let quit = MenuItemBuilder::with_id("quit", "Quit Fling").build(app)?;
    let menu = MenuBuilder::new(app).items(&[&open, &folder]).separator().item(&quit).build()?;

    let mut tray = TrayIconBuilder::with_id("fling")
        .tooltip("Fling")
        .menu(&menu)
        // Left click opens the window; the menu is for the right button.
        .show_menu_on_left_click(false);
    if let Some(icon) = app.default_window_icon() {
        tray = tray.icon(icon.clone());
    }

    let (menu_ctx, click_ctx) = (ctx.clone(), ctx.clone());
    tray.on_menu_event(move |app, event| match event.id().as_ref() {
        "open" => show_main(&menu_ctx, true),
        "folder" => open_downloads(&menu_ctx),
        "quit" => {
            menu_ctx.quitting.store(true, Ordering::Relaxed);
            // Dropping the announcement sends the mDNS goodbye.
            lock(&menu_ctx.advert).take();
            app.exit(0);
        }
        _ => {}
    })
    .on_tray_icon_event(move |_tray, event| {
        if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
            toggle_main(&click_ctx);
        }
    })
    .build(app)?;
    Ok(())
}

/// Hides the window when it loses focus, the way a tray flyout behaves. It
/// stays put while a pairing code is showing.
pub fn watch_main_focus(ctx: &Shared) {
    let Some(window) = ctx.app.get_webview_window("main") else {
        return;
    };
    let ctx = ctx.clone();
    window.on_window_event(move |event| {
        if let WindowEvent::Focused(false) = event {
            let pairing = lock(&ctx.pairing).is_some();
            let just_paired = lock(&ctx.just_paired).is_some();
            if !pairing && !just_paired {
                *lock(&ctx.main_hidden_at) = Some(Instant::now());
                hide_main(&ctx);
            }
        }
    });
}

fn toggle_main(ctx: &Shared) {
    let Some(window) = ctx.app.get_webview_window("main") else {
        return;
    };
    // Clicking the tray icon while the window is open first takes focus away
    // from it, which hides it. Without this check the same click would then
    // open it again.
    let hidden_by_this_click =
        lock(&ctx.main_hidden_at).is_some_and(|at| at.elapsed() < Duration::from_millis(300));
    if hidden_by_this_click {
        return;
    }
    if window.is_visible().unwrap_or(false) {
        hide_main(ctx);
    } else {
        show_main(ctx, true);
    }
}

/// Shows the window in the corner by the tray. With `focus` false it appears
/// without taking the keyboard, which is how a pairing code shows up.
pub fn show_main(ctx: &Shared, focus: bool) {
    let Some(window) = ctx.app.get_webview_window("main") else {
        return;
    };
    place_by_tray(ctx, &window);
    ctx.refresh_ui();
    note_front_app(&ctx.app);
    if focus {
        let _ = window.show();
        let _ = window.set_focus();
    } else if !window.is_visible().unwrap_or(false) {
        let _ = window.set_focusable(false);
        let _ = window.show();
        let _ = window.set_focusable(true);
    }
}

pub fn hide_main(ctx: &Shared) {
    if let Some(window) = ctx.app.get_webview_window("main") {
        let _ = window.hide();
    }
    hand_front_back(&ctx.app);
}

/// Notes which app the person is using, before one of Fling's windows goes
/// up. Only macOS needs telling; see `front`.
pub fn note_front_app(app: &AppHandle) {
    #[cfg(target_os = "macos")]
    let _ = app.run_on_main_thread(front::remember);
    #[cfg(not(target_os = "macos"))]
    let _ = app;
}

/// Gives the keyboard back to the app the person was using, if Fling has
/// ended up in front with nothing to show for it. Only macOS needs this;
/// see `front`.
pub fn hand_front_back(app: &AppHandle) {
    #[cfg(target_os = "macos")]
    front::give_back(app);
    #[cfg(not(target_os = "macos"))]
    let _ = app;
}

/// Keeping Fling out of the way on a Mac.
///
/// On Windows, closing a window passes the keyboard to the window behind it.
/// On a Mac the keyboard belongs to an app, and an app that was clicked on
/// keeps it after its last window has gone: nothing on screen would take the
/// person's typing until they clicked somewhere. That happens when Fling's
/// own window is closed, and when a toast or a picture is clicked away.
///
/// It also happens once at startup. macOS makes every app it starts the
/// front one. Refusing that only postpones it to the first window the app
/// shows, which would be the overlay of the first throw, so the turn is
/// taken at once and the front handed straight back.
#[cfg(target_os = "macos")]
pub mod front {
    use std::sync::atomic::{AtomicI32, Ordering};
    use std::time::Duration;

    use objc2::runtime::AnyObject;
    use objc2::{class, msg_send};

    /// The app the person was last seen using. 0 for none yet.
    static IN_FRONT: AtomicI32 = AtomicI32::new(0);

    /// Notes the app in front, unless that is Fling. Main thread only.
    pub fn remember() {
        let pid: i32 = unsafe {
            let workspace: *mut AnyObject = msg_send![class!(NSWorkspace), sharedWorkspace];
            let app: *mut AnyObject = msg_send![workspace, frontmostApplication];
            if app.is_null() { 0 } else { msg_send![app, processIdentifier] }
        };
        if pid > 0 && pid != std::process::id() as i32 {
            IN_FRONT.store(pid, Ordering::Relaxed);
        }
    }

    pub fn give_back(app: &tauri::AppHandle) {
        let app = app.clone();
        tauri::async_runtime::spawn(async move {
            // Coming to the front, and closing a window, take macOS a moment.
            tokio::time::sleep(Duration::from_millis(400)).await;
            let _ = app.run_on_main_thread(|| unsafe {
                let ns_app: *mut AnyObject = msg_send![class!(NSApplication), sharedApplication];
                let in_front: bool = msg_send![ns_app, isActive];
                // A window of Fling's that has the keyboard is being used.
                let in_use: *mut AnyObject = msg_send![ns_app, keyWindow];
                let pid = IN_FRONT.load(Ordering::Relaxed);
                if !in_front || !in_use.is_null() || pid <= 0 {
                    return;
                }
                let before: *mut AnyObject =
                    msg_send![class!(NSRunningApplication), runningApplicationWithProcessIdentifier: pid];
                if !before.is_null() {
                    let _: bool = msg_send![before, activateWithOptions: 0usize];
                }
            });
        });
    }
}

/// After a successful pairing the window says so for a moment, then leaves.
pub fn celebrate_pairing(ctx: &Shared) {
    ctx.refresh_ui();
    let ctx = ctx.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(Duration::from_millis(2600)).await;
        lock(&ctx.just_paired).take();
        ctx.refresh_ui();
        // Leave it open if a new code appeared or the person clicked into it.
        let focused = ctx
            .app
            .get_webview_window("main")
            .and_then(|w| w.is_focused().ok())
            .unwrap_or(false);
        if lock(&ctx.pairing).is_none() && !focused {
            hide_main(&ctx);
        }
    });
}

fn place_by_tray(ctx: &Shared, window: &tauri::WebviewWindow) {
    let Ok(Some(monitor)) = ctx.app.primary_monitor() else {
        return;
    };
    let Ok(size) = window.outer_size() else {
        return;
    };
    let area = monitor.work_area();
    let margin = (WINDOW_MARGIN * monitor.scale_factor()).round() as i32;
    let x = area.position.x + area.size.width as i32 - size.width as i32 - margin;
    // Windows keeps its tray at the bottom of the screen, macOS in the menu
    // bar at the top. The work area already leaves both out.
    let y = if cfg!(target_os = "macos") {
        area.position.y + margin
    } else {
        area.position.y + area.size.height as i32 - size.height as i32 - margin
    };
    let _ = window.set_position(PhysicalPosition::new(x, y));
}

pub fn open_downloads(ctx: &Shared) {
    let _ = std::fs::create_dir_all(&ctx.fling_dir);
    if let Err(e) = ctx.app.opener().open_path(ctx.fling_dir.to_string_lossy(), None::<&str>) {
        eprintln!("[fling] could not open {}: {e}", ctx.fling_dir.display());
    }
}
