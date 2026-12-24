//! Getting what a Mac asks for before Fling may see the screen, or look inside
//! other apps.
//!
//! macOS keeps those two as lists of apps in System Settings, and an app can be
//! dragged onto such a list. So Fling opens the list, hangs itself on a line next
//! to it, and the person throws it in. Nothing here allows anything by itself.
//!
//! Three things make it work without anybody knowing how macOS does it:
//!
//! - A list remembers the exact build it was given. After an update Fling is on it,
//!   switched on, and still not allowed. So its old entry is taken off first.
//! - An app is told once, when it starts, whether it may see the screen. So a second
//!   Fling is started to ask (`answer_and_leave`), which takes a moment and does
//!   nothing else.
//! - For the same reason Fling starts again as soon as it is allowed.

use serde::{Deserialize, Serialize};

use crate::state::Shared;

/// The two lists.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    /// Screen Recording: a still of the desktop for the landings, and pictures for
    /// grabs.
    Screen,
    /// Accessibility: links and selected text for grabs.
    Apps,
}

/// What the window shows. On Windows both are always so.
#[derive(Debug, Clone, Copy, Serialize)]
pub struct Allowed {
    pub screen: bool,
    pub apps: bool,
}

pub fn allowed() -> Allowed {
    Allowed { screen: crate::grab::can_see(), apps: crate::grab::can_reach() }
}

/// The page of the helper calls these.
#[tauri::command]
pub fn permit_drag(window: tauri::WebviewWindow) {
    #[cfg(target_os = "macos")]
    helper::drag(&window);
    #[cfg(not(target_os = "macos"))]
    let _ = window;
}

/// It was clicked and not dragged: macOS can put Fling on the list as well, with
/// its own window in between.
#[tauri::command]
pub fn permit_ask() {
    #[cfg(target_os = "macos")]
    helper::ask();
}

/// What the helper was told last. Its page asks once it listens, because the first
/// time it was told is before that.
#[tauri::command]
pub fn permit_now() -> Option<serde_json::Value> {
    #[cfg(target_os = "macos")]
    return helper::now();
    #[cfg(not(target_os = "macos"))]
    None
}

#[tauri::command]
pub fn permit_close(ctx: tauri::State<Shared>) {
    #[cfg(target_os = "macos")]
    helper::close(&ctx);
    #[cfg(not(target_os = "macos"))]
    let _ = ctx;
}

/// The person wants to allow it.
pub fn open(ctx: &Shared, kind: Kind) {
    #[cfg(target_os = "macos")]
    helper::open(ctx, kind);
    #[cfg(not(target_os = "macos"))]
    let _ = (ctx, kind);
}

/// Something was just done that would have been better with it. Said once after every
/// update, after that it is in the window.
pub fn offer(ctx: &Shared, kind: Kind) {
    #[cfg(target_os = "macos")]
    {
        let now = allowed();
        let has = match kind {
            Kind::Screen => now.screen,
            Kind::Apps => now.apps,
        };
        // One at a time. Another one can still come the next time it matters.
        if has || !helper::claim() {
            return;
        }
        if crate::state::lock(&ctx.settings).offer(kind, helper::build()) {
            helper::open(ctx, kind);
        } else {
            helper::let_go();
        }
    }
    #[cfg(not(target_os = "macos"))]
    let _ = (ctx, kind);
}

/// A landing was chosen and shown. Three of them have more to work with when they
/// may see the desktop.
pub fn offer_for_landing(ctx: &Shared) {
    use crate::settings::LandingStyle::{Glass, Slam, Surface};
    if !matches!(ctx.landing(), Glass | Slam | Surface) || allowed().screen {
        return;
    }
    let ctx = ctx.clone();
    tauri::async_runtime::spawn(async move {
        // After it has played.
        tokio::time::sleep(std::time::Duration::from_millis(3200)).await;
        offer(&ctx, Kind::Screen);
    });
}

/// Fling can be started only to say whether it is allowed, by how it ends:
/// `fling --allowed screen`. Does nothing for any other start.
pub fn answer_and_leave() {
    let mut args = std::env::args().skip(1);
    if args.next().as_deref() != Some(ASKED) {
        return;
    }
    // For trying the way there without giving a Mac anything: a file that says yes.
    if let Some(yes) = crate::debug_env_path("FLING_ALLOWED") {
        std::process::exit(if yes.exists() { 0 } else { 1 });
    }
    let now = allowed();
    let yes = match args.next().as_deref() {
        Some("screen") => now.screen,
        Some("apps") => now.apps,
        _ => false,
    };
    std::process::exit(if yes { 0 } else { 1 });
}
const ASKED: &str = "--allowed";

/// Fling started again because it is now allowed to see the screen.
pub fn just_allowed() -> bool {
    std::env::args().any(|arg| arg == JUST_ALLOWED)
}
const JUST_ALLOWED: &str = "--just-allowed";

#[cfg(target_os = "macos")]
mod helper {
    use std::path::PathBuf;
    use std::process::Command;
    use std::sync::atomic::{AtomicBool, AtomicU8, AtomicU64, Ordering};
    use std::sync::Mutex;
    use std::time::{Duration, Instant};

    use serde::Serialize;
    use tauri::{Emitter, LogicalPosition, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder};
    use tauri_plugin_opener::OpenerExt;

    use super::{Kind, ASKED, JUST_ALLOWED};
    use crate::grab::{self, PtRect};
    use crate::state::{lock, Shared};

    const LABEL: &str = "permit";
    const WIDTH: f64 = 460.0;
    const HEIGHT: f64 = 192.0;
    /// Between the helper and the window of System Settings.
    const GAP: f64 = 10.0;
    /// How long "allowed" stays before Fling starts again.
    const JOY: Duration = Duration::from_millis(1900);
    /// System Settings may take this long to open.
    const PATIENCE: Duration = Duration::from_secs(15);

    /// Counts the times it was opened. Only the latest one is followed.
    static TURN: AtomicU64 = AtomicU64::new(0);
    static KIND: AtomicU8 = AtomicU8::new(0);
    static IN_HAND: AtomicBool = AtomicBool::new(false);
    /// It is open, or about to be.
    static TAKEN: AtomicBool = AtomicBool::new(false);

    impl Kind {
        fn name(self) -> &'static str {
            match self {
                Kind::Screen => "screen",
                Kind::Apps => "apps",
            }
        }
        /// What `tccutil` calls the list.
        fn list(self) -> &'static str {
            match self {
                Kind::Screen => "ScreenCapture",
                Kind::Apps => "Accessibility",
            }
        }
        fn page(self) -> &'static str {
            match self {
                Kind::Screen => "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture",
                Kind::Apps => "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility",
            }
        }
    }

    #[derive(Debug, Clone, Serialize)]
    struct Say {
        kind: Kind,
        /// Where the list is, seen from the helper.
        towards: Side,
        state: State,
    }

    #[derive(Debug, Clone, Copy, PartialEq, Serialize)]
    #[serde(rename_all = "snake_case")]
    pub enum Side {
        Up,
        Left,
        Right,
        /// It lies on the window itself, below the list.
        Inside,
    }

    #[derive(Debug, Clone, Copy, PartialEq, Serialize)]
    #[serde(rename_all = "snake_case")]
    enum State {
        Hangs,
        Allowed,
    }

    /// Whether nobody else has the helper. Then it is the caller's.
    pub fn claim() -> bool {
        !TAKEN.swap(true, Ordering::AcqRel)
    }

    pub fn let_go() {
        TAKEN.store(false, Ordering::Release);
    }

    pub fn open(ctx: &Shared, kind: Kind) {
        TAKEN.store(true, Ordering::Release);
        let turn = TURN.fetch_add(1, Ordering::Relaxed) + 1;
        KIND.store(kind as u8, Ordering::Relaxed);
        IN_HAND.store(false, Ordering::Relaxed);
        let ctx = ctx.clone();
        tauri::async_runtime::spawn(async move {
            // It may have been allowed since Fling started.
            if fresh(kind).await {
                return allowed(&ctx, kind, turn).await;
            }
            if TURN.load(Ordering::Relaxed) != turn {
                return;
            }
            if stand_in().is_none() {
                let id = ctx.app.config().identifier.clone();
                let _ = tokio::task::spawn_blocking(move || {
                    Command::new("/usr/bin/tccutil").args(["reset", kind.list(), &id]).output()
                })
                .await;
                if TURN.load(Ordering::Relaxed) != turn {
                    return;
                }
                if let Err(e) = ctx.app.opener().open_url(kind.page(), None::<&str>) {
                    eprintln!("[fling] could not open System Settings: {e}");
                    return end(&ctx, turn);
                }
            }
            let window = match window(&ctx) {
                Ok(window) => window,
                Err(e) => {
                    eprintln!("[fling] could not open the helper: {e}");
                    return end(&ctx, turn);
                }
            };
            tokio::join!(follow(&ctx, &window, kind, turn), wait(&ctx, kind, turn));
        });
    }

    /// Another app to stand next to, for trying this without touching what the Mac
    /// really allows.
    fn stand_in() -> Option<String> {
        crate::debug_env("FLING_SETTINGS_APP")
    }

    pub fn close(ctx: &Shared) {
        end(ctx, TURN.load(Ordering::Relaxed));
    }

    /// Closes it, unless it has been opened again since `turn`.
    fn end(ctx: &Shared, turn: u64) {
        if TURN.compare_exchange(turn, turn + 1, Ordering::Relaxed, Ordering::Relaxed).is_err() {
            return;
        }
        if let Some(window) = ctx.app.get_webview_window(LABEL) {
            let _ = window.destroy();
        }
        let_go();
    }

    fn window(ctx: &Shared) -> tauri::Result<WebviewWindow> {
        if let Some(window) = ctx.app.get_webview_window(LABEL) {
            return Ok(window);
        }
        WebviewWindowBuilder::new(&ctx.app, LABEL, WebviewUrl::App("permit.html".into()))
            .title("Allow Fling")
            .inner_size(WIDTH, HEIGHT)
            .transparent(true)
            .decorations(false)
            .shadow(false)
            .always_on_top(true)
            .skip_taskbar(true)
            // System Settings stays the app in front, or its list would not be there
            // to throw at.
            .focusable(false)
            .focused(false)
            .accept_first_mouse(true)
            .resizable(false)
            .visible(false)
            .build()
    }

    static SAID: Mutex<Option<Say>> = Mutex::new(None);

    fn say(ctx: &Shared, kind: Kind, towards: Side, state: State) {
        let now = Say { kind, towards, state };
        *lock(&SAID) = Some(now.clone());
        let _ = ctx.app.emit_to(LABEL, "permit", now);
    }

    pub fn now() -> Option<serde_json::Value> {
        serde_json::to_value(lock(&SAID).as_ref()?).ok()
    }

    /// Stays next to the window of System Settings, and goes when that goes.
    async fn follow(ctx: &Shared, window: &WebviewWindow, kind: Kind, turn: u64) {
        let began = Instant::now();
        let settings = stand_in().unwrap_or_else(|| "com.apple.systempreferences".into());
        let mut at: Option<(PtRect, Side)> = None;
        let mut last_seen: Option<Instant> = None;
        let mut moved = Instant::now();
        let mut shown = false;
        while TURN.load(Ordering::Relaxed) == turn {
            if !IN_HAND.load(Ordering::Relaxed) {
                let app = settings.clone();
                let found = tokio::task::spawn_blocking(move || grab::window_of(&app)).await.ok().flatten();
                match found {
                    Some((frame, in_front)) => {
                        last_seen = Some(Instant::now());
                        if at.map(|(before, _)| before) != Some(frame) {
                            moved = Instant::now();
                            if let Some(area) = work_area(ctx, &frame) {
                                let (x, y, side) = beside(&frame, &area, (WIDTH, HEIGHT));
                                let _ = window.set_position(LogicalPosition::new(x, y));
                                if at.map(|(_, before)| before) != Some(side) {
                                    say(ctx, kind, side, State::Hangs);
                                }
                                at = Some((frame, side));
                            }
                        }
                        if in_front != shown {
                            shown = in_front;
                            if shown {
                                crate::ui::show_quietly(window);
                                if let Some((_, side)) = at {
                                    say(ctx, kind, side, State::Hangs);
                                }
                            } else {
                                let _ = window.hide();
                            }
                        }
                    }
                    None => {
                        let gone = match last_seen {
                            Some(seen) => seen.elapsed() > Duration::from_millis(900),
                            None => began.elapsed() > PATIENCE,
                        };
                        if gone {
                            return end(ctx, turn);
                        }
                    }
                }
            }
            let settled = moved.elapsed() > Duration::from_millis(600);
            tokio::time::sleep(Duration::from_millis(if settled { 160 } else { 12 })).await;
        }
    }

    /// Asks until it is allowed.
    async fn wait(ctx: &Shared, kind: Kind, turn: u64) {
        while TURN.load(Ordering::Relaxed) == turn {
            tokio::time::sleep(Duration::from_millis(700)).await;
            if !fresh(kind).await {
                continue;
            }
            let ours = turn + 1;
            if TURN.compare_exchange(turn, ours, Ordering::Relaxed, Ordering::Relaxed).is_ok() {
                say(ctx, kind, Side::Up, State::Allowed);
                tokio::time::sleep(JOY).await;
                return allowed(ctx, kind, ours).await;
            }
        }
    }

    async fn allowed(ctx: &Shared, kind: Kind, turn: u64) {
        static ONCE: AtomicBool = AtomicBool::new(false);
        end(ctx, turn);
        ctx.refresh_ui();
        if kind == Kind::Apps || super::allowed().screen || ONCE.swap(true, Ordering::AcqRel) {
            return;
        }
        // Nothing that is on its way may be lost, in either direction. Of several
        // things thrown in a row the next one may just not have begun. And the person
        // may be on the way to the other list already.
        let mut quiet = Instant::now();
        while quiet.elapsed() < Duration::from_secs(1) || !ctx.leave() {
            tokio::time::sleep(Duration::from_millis(100)).await;
            if ctx.busy() || TAKEN.load(Ordering::Acquire) {
                quiet = Instant::now();
            }
        }
        if !start_again(ctx) {
            // Then this one goes on.
            ctx.leaving.store(false, Ordering::SeqCst);
            ONCE.store(false, Ordering::Release);
        }
    }

    /// Whether Fling would be allowed if it started now.
    async fn fresh(kind: Kind) -> bool {
        let Ok(program) = std::env::current_exe() else {
            return false;
        };
        tokio::task::spawn_blocking(move || Command::new(program).args([ASKED, kind.name()]).status())
            .await
            .is_ok_and(|asked| asked.is_ok_and(|status| status.success()))
    }

    /// When this Fling was made, which tells one build from another.
    pub fn build() -> u64 {
        let made = std::env::current_exe().and_then(|program| program.metadata()).and_then(|meta| meta.modified());
        made.ok().and_then(|at| at.duration_since(std::time::UNIX_EPOCH).ok()).map_or(0, |age| age.as_secs())
    }

    /// The Fling.app this is.
    fn bundle() -> Option<PathBuf> {
        let program = std::env::current_exe().ok()?.canonicalize().ok()?;
        let app = program.ancestors().nth(3)?;
        (app.extension()? == "app").then(|| app.to_path_buf())
    }

    /// Opens it the way a person would, once this one has gone. An app started by
    /// another app is asked for that one's permissions.
    fn start_again(ctx: &Shared) -> bool {
        let Some(app) = bundle() else {
            eprintln!("[fling] allowed; start it again to use that");
            return false;
        };
        const WHEN_GONE: &str = "while kill -0 \"$1\" 2>/dev/null; do sleep 0.1; done; exec /usr/bin/open \"$2\" --args \"$3\"";
        let started = Command::new("/bin/sh")
            .args(["-c", WHEN_GONE, "fling", &std::process::id().to_string()])
            .arg(app)
            .arg(JUST_ALLOWED)
            .spawn();
        match started {
            Ok(_) => crate::ui::quit(ctx),
            Err(e) => {
                eprintln!("[fling] could not start again: {e}");
                return false;
            }
        }
        true
    }

    // ----- the throw --------------------------------------------------------

    /// The size of the icon in the hand, in points.
    const IN_THE_HAND: u32 = 92;

    pub fn drag(window: &WebviewWindow) {
        let Some(app) = bundle() else {
            eprintln!("[fling] only a Fling.app can be thrown onto the list");
            return;
        };
        let Some(image) = picture() else {
            return;
        };
        if IN_HAND.swap(true, Ordering::Relaxed) {
            return;
        }
        let on_main = window.clone();
        let started = window.run_on_main_thread(move || {
            let page = on_main.clone();
            let ended = move |result: drag::DragResult, _| {
                IN_HAND.store(false, Ordering::Relaxed);
                let _ = page.emit_to(LABEL, "permit-let-go", matches!(result, drag::DragResult::Dropped));
            };
            let item = drag::DragItem::Files(vec![app]);
            // It goes back to its line by itself, so macOS need not fly it there.
            let options = drag::Options { skip_animatation_on_cancel_or_failure: true, ..Default::default() };
            if let Err(e) = drag::start_drag(&on_main, item, drag::Image::Raw(image), ended, options) {
                IN_HAND.store(false, Ordering::Relaxed);
                let _ = on_main.emit_to(LABEL, "permit-let-go", false);
                eprintln!("[fling] could not pick Fling up: {e}");
            }
        });
        if started.is_err() {
            IN_HAND.store(false, Ordering::Relaxed);
        }
    }

    fn picture() -> Option<Vec<u8>> {
        let icon = image::load_from_memory(include_bytes!("../icons/icon.png")).ok()?;
        let side = IN_THE_HAND * 2;
        let small = icon.resize_exact(side, side, image::imageops::FilterType::Lanczos3).to_rgba8();
        let png = grab::encode_png(side, side, small.into_raw())?;
        Some(crate::carry::for_retina(png))
    }

    pub fn ask() {
        if KIND.load(Ordering::Relaxed) == Kind::Apps as u8 {
            grab::ask_to_reach();
        } else {
            grab::ask_to_see();
        }
    }

    // ----- where it goes ----------------------------------------------------

    /// The part of the monitor under `frame` that windows may use, in points.
    fn work_area(ctx: &Shared, frame: &PtRect) -> Option<PtRect> {
        let (x, y) = (frame.x + frame.width / 2.0, frame.y + frame.height / 2.0);
        let areas = ctx.app.available_monitors().ok()?.into_iter().map(|monitor| {
            let (area, scale) = (*monitor.work_area(), monitor.scale_factor());
            PtRect {
                x: area.position.x as f64 / scale,
                y: area.position.y as f64 / scale,
                width: area.size.width as f64 / scale,
                height: area.size.height as f64 / scale,
            }
        });
        let distance = |a: &PtRect| {
            let dx = (a.x - x).max(x - a.x - a.width).max(0.0);
            let dy = (a.y - y).max(y - a.y - a.height).max(0.0);
            dx * dx + dy * dy
        };
        areas.min_by(|a, b| distance(a).total_cmp(&distance(b)))
    }

    /// Under the window of System Settings if there is room, else beside it, else
    /// on its lowest part, where its list hardly ever reaches.
    pub fn beside(settings: &PtRect, area: &PtRect, (width, height): (f64, f64)) -> (f64, f64, Side) {
        /// The names of the pages, on the left of the window. The list is right of it.
        const PAGES: f64 = 215.0;
        let (right, bottom) = (area.x + area.width, area.y + area.height);
        let list = settings.x + PAGES + (settings.width - PAGES) / 2.0;
        let x = (list - width / 2.0).clamp(area.x, (right - width).max(area.x));
        if settings.y + settings.height + GAP + height <= bottom {
            return (x, settings.y + settings.height + GAP, Side::Up);
        }
        let y = (settings.y + settings.height / 2.0 - height / 2.0).clamp(area.y, (bottom - height).max(area.y));
        if settings.x + settings.width + GAP + width <= right {
            return (settings.x + settings.width + GAP, y, Side::Left);
        }
        if settings.x - GAP - width >= area.x {
            return (settings.x - GAP - width, y, Side::Right);
        }
        (x, (settings.y + settings.height - height - 14.0).min(bottom - height), Side::Inside)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const LAPTOP: PtRect = PtRect { x: 0.0, y: 33.0, width: 1512.0, height: 870.0 };

        fn settings(x: f64, y: f64, height: f64) -> PtRect {
            PtRect { x, y, width: 723.0, height }
        }

        #[test]
        fn hangs_under_the_list_where_there_is_room() {
            let (x, y, side) = beside(&settings(400.0, 100.0, 560.0), &LAPTOP, (WIDTH, HEIGHT));
            assert_eq!((y, side), (670.0, Side::Up));
            // Its middle is under the middle of the list.
            assert_eq!(x + 230.0, 400.0 + 215.0 + 254.0);
        }

        #[test]
        fn goes_to_the_side_of_a_tall_window() {
            let tall = settings(20.0, 60.0, 800.0);
            assert_eq!(beside(&tall, &LAPTOP, (WIDTH, HEIGHT)).2, Side::Left);
            let tall = settings(780.0, 60.0, 800.0);
            assert_eq!(beside(&tall, &LAPTOP, (WIDTH, HEIGHT)).2, Side::Right);
        }

        #[test]
        fn never_leaves_the_screen() {
            for x in [-300.0, 0.0, 400.0, 1200.0] {
                for (y, height) in [(33.0, 860.0), (500.0, 700.0), (33.0, 300.0)] {
                    let (x, y, _) = beside(&settings(x, y, height), &LAPTOP, (WIDTH, HEIGHT));
                    assert!(x >= 0.0 && x + 460.0 <= 1512.0 && y >= 33.0 && y + HEIGHT <= 903.0, "{x} {y}");
                }
            }
        }
    }
}
