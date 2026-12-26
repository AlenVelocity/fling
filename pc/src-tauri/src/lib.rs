//! Fling for the computer (Windows or macOS): a tray app that phones on the
//! same network throw things at. See PROTOCOL.md for the wire format and
//! DESIGN.md for the look.

mod address;
mod carry;
mod clipboard;
mod discovery;
mod displays;
mod folder;
mod grab;
mod handoff;
mod overlay;
mod pairing;
mod permit;
mod preview;
mod protocol;
mod recent;
mod server;
mod settings;
mod state;
mod still;
mod storage;
mod throws;
mod ui;
mod update;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU32, AtomicU64, AtomicUsize, Ordering};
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

/// Removes a phone's token and ends any connection it has open. `false` when that
/// could not be saved: then it is still paired.
#[tauri::command]
fn forget_device(ctx: State<Shared>, id: String) -> bool {
    let forgotten = lock(&ctx.store).forget(&id);
    match &forgotten {
        Ok(()) => {
            for phone in lock(&ctx.phones).values().filter(|phone| phone.device_id == id) {
                phone.line.cut();
            }
        }
        Err(e) => eprintln!("[fling] could not forget a phone: {e}"),
    }
    ctx.refresh_ui();
    forgotten.is_ok()
}

#[tauri::command]
fn open_downloads(ctx: State<Shared>) {
    ui::open_downloads(&ctx);
}

/// "Quit Fling" in the window.
#[tauri::command]
fn quit(ctx: State<Shared>) {
    ui::quit(&ctx);
}

/// The person chose how throws arrive. They see it once, as it will be.
#[tauri::command]
async fn set_landing(ctx: State<'_, Shared>, landing: settings::LandingStyle) -> Result<(), ()> {
    ctx.set_landing(landing).await;
    server::sync_displays(&ctx, None).await;
    throws::rehearse(&ctx, None, throws::REHEARSED_AT).await;
    permit::offer_for_landing(&ctx);
    Ok(())
}

/// Yellow on ink, or the other way round.
#[tauri::command]
fn set_dark(ctx: State<Shared>, dark: bool) {
    lock(&ctx.settings).set_dark(dark);
    ctx.refresh_ui();
}

#[tauri::command]
fn hide_main(ctx: State<Shared>) {
    ui::hide_main(&ctx);
}

/// The last few things that landed, for the line in the window.
#[tauri::command]
async fn recent_files(ctx: State<'_, Shared>) -> Result<Vec<recent::RecentFile>, ()> {
    let dir = ctx.fling_dir.clone();
    tauri::async_runtime::spawn_blocking(move || recent::newest(&dir, recent::SHOWN)).await.map_err(|_| ())
}

// ----- commands the overlay pages call --------------------------------------

#[tauri::command]
fn overlay_ready(window: WebviewWindow, ctx: State<Shared>) {
    overlay::mark_ready(&ctx, window.label());
}

/// A card touched down.
#[tauri::command]
async fn overlay_landed(ctx: State<'_, Shared>, key: String, rect: Option<CssRect>) -> Result<(), ()> {
    throws::on_landed(&ctx, &key, rect).await;
    Ok(())
}

/// The overlay has nothing left to draw and can be hidden.
#[tauri::command]
fn overlay_idle(ctx: State<Shared>, display: u32) {
    overlay::idle(&ctx, display);
}

/// A still of the monitor under this overlay, for a landing. `None` without the
/// permission a Mac wants for it.
#[tauri::command]
async fn take_still(window: WebviewWindow, ctx: State<'_, Shared>, ask: still::Ask) -> Result<Option<still::Offer>, ()> {
    if !window.label().starts_with("overlay-") {
        return Err(());
    }
    Ok(still::take(&ctx, &window, ask).await)
}

/// What a Mac has allowed Fling. Asks nothing.
#[tauri::command]
fn allowed() -> permit::Allowed {
    permit::allowed()
}

/// The person wants to allow it.
#[tauri::command]
fn permit(ctx: State<Shared>, kind: permit::Kind) {
    permit::open(&ctx, kind);
}

/// The rectangles of the things on the screen that should take clicks.
#[tauri::command]
fn overlay_regions(ctx: State<Shared>, display: u32, rects: Vec<CssRect>) {
    overlay::set_regions(&ctx, display, rects);
}

/// A sheet was let go. One that is put down can stay for hours, and the
/// keyboard should not wait for it.
#[tauri::command]
fn overlay_let_go(ctx: State<Shared>) {
    ui::hand_front_back(&ctx.app);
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

/// A stored file is being dragged out of the window. `image` is what to show under
/// the pointer, a PNG with two pixels to a point.
#[tauri::command]
fn carry_out(window: WebviewWindow, ctx: State<Shared>, path: String, image: Vec<u8>) {
    if let Some(path) = inside_fling_dir(&ctx, &path) {
        carry::out(&window, path, image);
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
    let path = lock(&ctx.previews).get(window.label())?.path.clone();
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

/// Nothing moves over the picture on the overlay any more: its window takes over.
/// `itself` says whether it is the picture that lies at `rect`, or only its name.
#[tauri::command]
fn preview_show(ctx: State<Shared>, label: String, rect: CssRect, itself: bool) {
    preview::show(&ctx, &label, if itself { preview::Lies::Picture(rect) } else { preview::Lies::Name(rect) });
}

/// The picture has left the screen before that.
#[tauri::command]
fn preview_drop(ctx: State<Shared>, label: String) {
    preview::drop_unseen(&ctx, &label);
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
    permit::answer_and_leave();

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
        .register_asynchronous_uri_scheme_protocol(handoff::SCHEME, |scheme, request, responder| {
            let (app, label) = (scheme.app_handle().clone(), scheme.webview_label().to_string());
            tauri::async_runtime::spawn_blocking(move || responder.respond(handoff::answer(&app, &label, &request)));
        })
        .invoke_handler(tauri::generate_handler![
            get_state,
            cancel_pairing,
            forget_device,
            open_downloads,
            quit,
            set_landing,
            set_dark,
            hide_main,
            recent_files,
            overlay_ready,
            overlay_landed,
            overlay_idle,
            overlay_regions,
            take_still,
            allowed,
            permit,
            permit::permit_drag,
            permit::permit_ask,
            permit::permit_now,
            permit::permit_close,
            update::update_get,
            update::update_later,
            overlay_let_go,
            overlay_grab_cleared,
            reveal,
            open_file,
            carry_out,
            preview_info,
            preview_ready,
            preview_show,
            preview_drop,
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
    // Pages may load what is in Downloads/Fling. A development build can save
    // somewhere else, and its pages have to see that instead.
    #[cfg(debug_assertions)]
    let _ = app.asset_protocol_scope().allow_directory(&fling_dir, true);

    let ctx: Shared = Arc::new(Ctx {
        app: handle.clone(),
        server_name,
        fling_dir,
        port: AtomicU16::new(0),
        store: Mutex::new(pairing::PairStore::load(&data_dir)),
        settings: Mutex::new(settings::Settings::load(&data_dir)),
        pairing: Mutex::new(None),
        phones: Mutex::new(HashMap::new()),
        throws: Mutex::new(HashMap::new()),
        at_work: Arc::new(AtomicUsize::new(0)),
        leaving: AtomicBool::new(false),
        knocks: Mutex::new(pairing::Knocks::default()),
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
        handoff: handoff::Handoff::default(),
    });
    app.manage(ctx.clone());
    let leftovers = ctx.fling_dir.clone();
    std::thread::spawn(move || storage::sweep(&leftovers));

    let displays = displays::enumerate(&handle);
    *lock(&ctx.displays) = displays.clone();
    overlay::rebuild(&ctx, &displays);

    ui::hand_front_back(&handle);

    ui::build_tray(app, &ctx)?;
    ui::watch_main_focus(&ctx);
    ui::watch_landings(&ctx);

    if permit::just_allowed() {
        // Shows at once what it was for.
        let ctx = ctx.clone();
        tauri::async_runtime::spawn(async move {
            tokio::time::sleep(std::time::Duration::from_millis(1200)).await;
            server::sync_displays(&ctx, None).await;
            throws::rehearse(&ctx, None, throws::REHEARSED_AT).await;
        });
    }

    update::look(&ctx);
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
