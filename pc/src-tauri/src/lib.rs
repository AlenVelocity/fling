//! Fling for the computer (Windows or macOS): a tray app that phones on the
//! same network throw things at. See PROTOCOL.md for the wire format and
//! DESIGN.md for the look.

mod clipboard;
mod discovery;
mod displays;
mod grab;
mod overlay;
mod pairing;
mod preview;
mod protocol;
mod server;
mod state;
mod storage;
mod throws;
mod ui;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use serde::Serialize;
use tauri::{Manager, RunEvent, State, WebviewWindow};
use tauri_plugin_opener::OpenerExt;

use crate::overlay::CssRect;
use crate::protocol::ServerMsg;
use crate::state::{lock, Ctx, Out, Shared, UiState};

// ----- commands the window calls -------------------------------------------

#[tauri::command]
fn get_state(ctx: State<Shared>) -> UiState {
    ctx.ui_state()
}

/// The person dismissed the pairing code on the PC.
#[tauri::command]
async fn cancel_pairing(ctx: State<'_, Shared>) -> Result<(), ()> {
    let cancelled = lock(&ctx.pairing).take();
    if let Some(p) = cancelled {
        let _ = p.out.send(Out::Msg(ServerMsg::PairFailed { reason: "cancelled", attempts_left: None })).await;
        let _ = p.out.send(Out::Close).await;
    }
    ctx.refresh_ui();
    ui::hide_main(&ctx);
    Ok(())
}

/// Removes a phone's token and drops any connection it has open.
#[tauri::command]
async fn forget_device(ctx: State<'_, Shared>, id: String) -> Result<(), ()> {
    lock(&ctx.store).forget(&id);
    let open: Vec<_> = lock(&ctx.phones).values().filter(|p| p.device_id == id).map(|p| p.out.clone()).collect();
    for out in open {
        let _ = out.send(Out::Close).await;
    }
    ctx.refresh_ui();
    Ok(())
}

#[tauri::command]
fn open_downloads(ctx: State<Shared>) {
    ui::open_downloads(&ctx);
}

#[tauri::command]
fn hide_main(ctx: State<Shared>) {
    ui::hide_main(&ctx);
}

// ----- commands the overlay pages call --------------------------------------

#[tauri::command]
fn overlay_ready(window: WebviewWindow, ctx: State<Shared>) {
    overlay::mark_ready(&ctx, window.label());
}

/// A card touched down.
#[tauri::command]
async fn overlay_landed(ctx: State<'_, Shared>, key: String) -> Result<(), ()> {
    throws::on_landed(&ctx, &key).await;
    Ok(())
}

/// The overlay has nothing left to draw and can be hidden.
#[tauri::command]
fn overlay_idle(ctx: State<Shared>, display: u32) {
    overlay::idle(&ctx, display);
}

/// The rectangles of the toasts that should take clicks.
#[tauri::command]
fn overlay_regions(ctx: State<Shared>, display: u32, rects: Vec<CssRect>) {
    overlay::set_regions(&ctx, display, rects);
}

/// The overlay has wiped its grab marks and painted, so a screenshot taken
/// now will not have them in it.
#[tauri::command]
fn overlay_grab_cleared(ctx: State<Shared>, request: u64) {
    if let Some(waiting) = lock(&ctx.grab_cleared).remove(&request) {
        let _ = waiting.send(());
    }
}

/// Shows a stored file in Explorer. Only files Fling itself stored qualify.
#[tauri::command]
fn reveal(ctx: State<Shared>, path: String) {
    if let Some(path) = inside_fling_dir(&ctx, &path) {
        if let Err(e) = ctx.app.opener().reveal_item_in_dir(&path) {
            eprintln!("[fling] could not reveal {}: {e}", path.display());
        }
    }
}

/// Opens a stored file with its default app.
#[tauri::command]
fn open_file(ctx: State<Shared>, path: String) {
    if let Some(path) = inside_fling_dir(&ctx, &path) {
        if let Err(e) = ctx.app.opener().open_path(path.to_string_lossy(), None::<&str>) {
            eprintln!("[fling] could not open {}: {e}", path.display());
        }
    }
}

/// A page may only point these commands at files under `Downloads/Fling`.
fn inside_fling_dir(ctx: &Shared, path: &str) -> Option<PathBuf> {
    let path = Path::new(path).canonicalize().ok()?;
    let root = ctx.fling_dir.canonicalize().ok()?;
    path.starts_with(&root).then_some(path)
}

// ----- commands the preview window calls ------------------------------------

#[derive(Serialize)]
struct PreviewInfo {
    path: String,
    name: String,
}

#[tauri::command]
fn preview_info(window: WebviewWindow, ctx: State<Shared>) -> Option<PreviewInfo> {
    let path = lock(&ctx.previews).get(window.label()).cloned()?;
    Some(PreviewInfo {
        name: path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(),
        path: path.to_string_lossy().into_owned(),
    })
}

/// The picture decoded (`ok`) or could not be shown.
#[tauri::command]
fn preview_ready(window: WebviewWindow, ctx: State<Shared>, ok: bool) {
    if let Some(waiting) = lock(&ctx.preview_ready).remove(window.label()) {
        let _ = waiting.send(ok);
    }
}

/// The overlay's card has grown into the preview's place: show the window.
#[tauri::command]
fn preview_show(ctx: State<Shared>, label: String) {
    preview::show(&ctx, &label);
}

#[tauri::command]
fn preview_close(window: WebviewWindow, ctx: State<Shared>) {
    preview::forget(&ctx, window.label());
    let _ = window.close();
    ui::hand_front_back(&ctx.app);
}

// ----- startup --------------------------------------------------------------

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    // Starting Fling must not leave it as the app in front. See `ui::front`.
    #[cfg(target_os = "macos")]
    ui::front::remember();

    let builder = tauri::Builder::default();
    #[allow(unused_mut)] // only changed on a Mac
    let mut app = builder
        // A second launch only brings the first one's window forward.
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            if let Some(ctx) = app.try_state::<Shared>() {
                ui::show_main(&ctx, true);
            }
        }))
        .plugin(tauri_plugin_opener::init())
        .invoke_handler(tauri::generate_handler![
            get_state,
            cancel_pairing,
            forget_device,
            open_downloads,
            hide_main,
            overlay_ready,
            overlay_landed,
            overlay_idle,
            overlay_regions,
            overlay_grab_cleared,
            reveal,
            open_file,
            preview_info,
            preview_ready,
            preview_show,
            preview_close,
        ])
        .setup(|app| {
            setup(app)?;
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("Fling could not start");

    // A menu-bar app: no icon in the Dock, and it never comes to the front
    // when a card lands. Said before the app starts, so macOS never treats
    // it as an ordinary app, not even for a moment.
    #[cfg(target_os = "macos")]
    app.set_activation_policy(tauri::ActivationPolicy::Accessory);

    app.run(|app, event| {
        if let RunEvent::ExitRequested { api, code, .. } = event {
            // `code` is only set by "Quit Fling". Without one, the last
            // visible window just closed, which must not end a tray app.
            let quitting = app.try_state::<Shared>().is_some_and(|ctx| ctx.quitting.load(Ordering::Relaxed));
            if code.is_none() && !quitting {
                api.prevent_exit();
            }
        }
    });
}

fn setup(app: &mut tauri::App) -> anyhow::Result<()> {
    let handle = app.handle().clone();

    let data_dir = debug_env_path("FLING_DATA_DIR").unwrap_or(handle.path().app_data_dir()?);
    let fling_dir = debug_env_path("FLING_SAVE_DIR").unwrap_or(handle.path().download_dir()?.join("Fling"));
    let server_name = computer_name();

    let ctx: Shared = Arc::new(Ctx {
        app: handle.clone(),
        server_name,
        fling_dir,
        port: AtomicU16::new(0),
        store: Mutex::new(pairing::PairStore::load(&data_dir)),
        pairing: Mutex::new(None),
        phones: Mutex::new(HashMap::new()),
        throws: Mutex::new(HashMap::new()),
        displays: Mutex::new(Vec::new()),
        overlays: overlay::Overlays::default(),
        next_conn: AtomicU64::new(1),
        next_preview: AtomicU64::new(1),
        quitting: AtomicBool::new(false),
        just_paired: Mutex::new(None),
        previews: Mutex::new(HashMap::new()),
        preview_ready: Mutex::new(HashMap::new()),
        advert: Mutex::new(None),
        main_hidden_at: Mutex::new(None),
        prober: grab::Prober::start(),
        pulled_clipboard: AtomicU32::new(0),
        grab_cleared: Mutex::new(HashMap::new()),
        next_clear: AtomicU64::new(1),
    });
    app.manage(ctx.clone());

    let displays = displays::enumerate(&handle);
    *lock(&ctx.displays) = displays.clone();
    overlay::rebuild(&ctx, &displays);

    ui::hand_front_back(&handle);

    ui::build_tray(app, &ctx)?;
    ui::watch_main_focus(&ctx);

    tauri::async_runtime::spawn(listen(ctx));
    Ok(())
}

/// Opens the port, announces it, and serves phones until the app quits.
async fn listen(ctx: Shared) {
    let wanted = debug_env("FLING_PORT").and_then(|p| p.parse().ok()).unwrap_or(protocol::DEFAULT_PORT);

    let listener = match tokio::net::TcpListener::bind(("0.0.0.0", wanted)).await {
        Ok(listener) => listener,
        Err(e) => {
            eprintln!("[fling] port {wanted} is taken ({e}), asking for a free one");
            match tokio::net::TcpListener::bind(("0.0.0.0", 0)).await {
                Ok(listener) => listener,
                Err(e) => {
                    eprintln!("[fling] could not open any port: {e}");
                    return;
                }
            }
        }
    };
    let port = listener.local_addr().map(|a| a.port()).unwrap_or(wanted);
    ctx.port.store(port, Ordering::Relaxed);
    eprintln!("[fling] listening on port {port} as {}", ctx.server_name);

    let server_id = lock(&ctx.store).server_id.clone();
    match discovery::Advert::start(&server_id, &ctx.server_name, port) {
        Ok(advert) => *lock(&ctx.advert) = Some(advert),
        // The phone can still connect by typing the address.
        Err(e) => eprintln!("[fling] mDNS announcement failed: {e}"),
    }
    ctx.refresh_ui();

    server::serve(ctx, listener).await;
}

/// What this computer calls itself, for the phone to show.
fn computer_name() -> String {
    // Windows sets COMPUTERNAME. A Mac has a name the person chose in System
    // Settings ("Alen's MacBook Air"), which `scutil` prints.
    let from_env = std::env::var("COMPUTERNAME").ok();
    let from_mac = || {
        let out = std::process::Command::new("/usr/sbin/scutil").args(["--get", "ComputerName"]).output().ok()?;
        out.status.success().then(|| String::from_utf8_lossy(&out.stdout).into_owned())
    };
    let from_host = || {
        let out = std::process::Command::new("hostname").output().ok()?;
        out.status.success().then(|| String::from_utf8_lossy(&out.stdout).into_owned())
    };
    let tidy = |name: String| {
        let name = name.trim().trim_end_matches(".local").to_string();
        (!name.is_empty()).then_some(name)
    };
    from_env
        .and_then(tidy)
        .or_else(|| if cfg!(target_os = "macos") { from_mac().and_then(tidy) } else { None })
        .or_else(|| from_host().and_then(tidy))
        .unwrap_or_else(|| "This computer".to_string())
}

/// Environment overrides exist for the test client and only in debug builds.
fn debug_env(name: &str) -> Option<String> {
    if cfg!(debug_assertions) {
        std::env::var(name).ok().filter(|v| !v.is_empty())
    } else {
        None
    }
}

fn debug_env_path(name: &str) -> Option<PathBuf> {
    debug_env(name).map(PathBuf::from)
}
