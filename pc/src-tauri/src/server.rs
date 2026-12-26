//! The WebSocket side: one task per phone connection, following PROTOCOL.md.

use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use futures_util::{SinkExt, StreamExt};
use serde::Serialize;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc::error::TrySendError;
use tokio::sync::{mpsc, Notify};
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::{Bytes, Message};

use crate::protocol::*;
use crate::state::{lock, ActivePairing, ConnectedPhone, Line, Out, OutTx, Shared, Stored, Work};
use crate::grab::{self, Care, PxRect, Target, What};
use crate::folder::{self, Fault};
use crate::handoff::{self, Picture};
use crate::settings::LandingStyle;
use crate::{clipboard, displays, overlay, pairing, permit, storage, throws, ui};

/// While the Grab button is held, the PC looks under the marker this often.
/// The marker itself moves with every `grab_aim`.
const PROBE_EVERY: Duration = Duration::from_millis(60);
/// How near the marker has to come to a link or a file, in points. A line of
/// text is lower than a hand in the air is steady.
const REACH: f64 = 22.0;
/// What is outlined is held on to until the marker is this much further away
/// than it had to come, so that a hand that shakes a little does not lose it.
const HOLDS_ON: f64 = 1.35;
/// But not for longer than this without being found there again.
const HELD_FOR: Duration = Duration::from_millis(500);
/// In points a second. Swept faster than this the marker is on its way
/// somewhere, and only the window it passes is outlined.
const SWEPT: f64 = 1100.0;
/// Slower than this it is looking for something, and a near miss will do.
const SLOW: f64 = 380.0;
/// On release, the outlined thing is taken if it was seen this recently.
const TARGET_FRESH: Duration = Duration::from_millis(700);
/// A drawn box smaller than this on either side is a slip of the thumb.
const SMALLEST_BOX: i32 = 12;
/// How far around a grabbed picture the screen gives way as it is pulled
/// off, in points.
const GIVES_WITHIN: f64 = 170.0;
/// How often a card hears how much has arrived.
const PROGRESS_EVERY: Duration = Duration::from_millis(80);
/// A pull of more things than this only shows the first few leaving.
const LIFTED_AT_ONCE: usize = 5;
/// What is still to be said when a connection ends has this long to go out.
const LAST_WORDS: Duration = Duration::from_secs(3);

pub async fn serve(ctx: Shared, listener: TcpListener) {
    loop {
        match listener.accept().await {
            Ok((stream, addr)) => {
                let ctx = ctx.clone();
                tokio::spawn(async move {
                    if let Err(e) = connection(ctx, stream, addr).await {
                        eprintln!("[fling] {addr}: {e}");
                    }
                });
            }
            Err(e) => {
                eprintln!("[fling] accept failed: {e}");
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
        }
    }
}

async fn connection(ctx: Shared, stream: TcpStream, addr: SocketAddr) -> anyhow::Result<()> {
    stream.set_nodelay(true)?;
    let config = WebSocketConfig::default()
        .max_message_size(Some(MAX_BINARY_FRAME))
        .max_frame_size(Some(MAX_BINARY_FRAME));
    let ws = tokio_tungstenite::accept_async_with_config(stream, Some(config)).await?;
    let (mut sink, mut source) = ws.split();

    let conn = ctx.next_conn.fetch_add(1, Ordering::Relaxed);
    eprintln!("[fling] #{conn} connected from {addr}");

    // Everything that wants to write to this phone goes through one queue,
    // so messages from the session, a pull and a landing never interleave
    // inside a frame. The queue is bounded, which is what slows a pull down
    // to the speed of the network.
    let (out, mut queue) = mpsc::channel::<Out>(32);
    let writer = tokio::spawn(async move {
        while let Some(next) = queue.recv().await {
            let sent = match next {
                Out::Msg(msg) => sink.send(Message::text(msg.to_json())).await,
                Out::Bytes(bytes) => sink.send(Message::Binary(bytes)).await,
                Out::Sent(_) => Ok(()),
                Out::Close => break,
            };
            if sent.is_err() {
                break;
            }
        }
        let _ = sink.close().await;
    });

    let line = Line { cut: Arc::new(Notify::new()), writer: writer.abort_handle() };
    let mut session = Session::new(ctx, conn, addr.ip(), out.clone(), line.clone());
    let server_id = lock(&session.ctx.store).server_id.clone();
    session
        .send(ServerMsg::Hello {
            protocol: PROTOCOL_VERSION,
            server_id,
            server_name: session.ctx.server_name.clone(),
            nonce: session.nonce.clone(),
        })
        .await;

    let silence = Duration::from_secs(SILENCE_SECONDS);
    loop {
        let next = tokio::select! {
            biased;
            _ = line.cut.notified() => break,
            next = tokio::time::timeout(silence, source.next()) => next,
        };
        let frame = match next {
            Err(_) => {
                eprintln!("[fling] #{conn} silent for {SILENCE_SECONDS}s, closing");
                break;
            }
            Ok(None) => break,
            Ok(Some(Err(e))) => {
                eprintln!("[fling] #{conn} read error: {e}");
                break;
            }
            Ok(Some(Ok(frame))) => frame,
        };
        let keep_going = match frame {
            Message::Text(text) => session.on_text(text.as_str()).await,
            Message::Binary(bytes) => session.on_bytes(bytes).await,
            Message::Close(_) => false,
            // Pings are answered by the WebSocket library itself.
            _ => true,
        };
        if !keep_going {
            break;
        }
    }

    // A phone that takes nothing any more does not hold up what follows.
    tokio::spawn(async move {
        tokio::time::sleep(LAST_WORDS).await;
        line.writer.abort();
    });
    session.cleanup().await;
    let _ = out.send(Out::Close).await;
    let _ = writer.await;
    eprintln!("[fling] #{conn} closed");
    Ok(())
}

/// A file or picture whose bytes are arriving.
struct Blob {
    id: String,
    key: String,
    name: String,
    is_image: bool,
    size: u64,
    received: u64,
    hasher: Sha256,
    file: Option<tokio::fs::File>,
    part: PathBuf,
    last_progress: Instant,
    /// The result has already been sent; swallow the rest of the bytes.
    failed: bool,
}

struct Session {
    ctx: Shared,
    conn: u64,
    from: IpAddr,
    out: OutTx,
    line: Line,
    nonce: String,
    /// Set once the phone has paired or authenticated.
    phone: Option<String>,
    auth_failures: u32,
    blob: Option<Blob>,
    /// A folder whose files are arriving. Never at the same time as `blob`.
    folder: Option<folder::Incoming>,
    pulling: Arc<AtomicBool>,
    /// Displays this phone currently has a marker or a target on.
    aiming: Option<u32>,
    calibrating: Option<u32>,
    /// The marks of a grab in progress. Shared with the task that looks
    /// under the marker, which runs beside this connection's reader.
    grab: Arc<Mutex<GrabMarks>>,
}

/// One phone's grab while its button is held.
#[derive(Default)]
struct GrabMarks {
    /// Displays showing this phone's grab marker, outline or box. The one with
    /// the marker comes first.
    displays: Vec<u32>,
    /// The marker, where the person last saw it.
    marker: Option<(i32, i32)>,
    /// Raised when the grab ends, moves to another display or becomes a box, so
    /// a look that finishes late is dropped.
    generation: u64,
    looking: bool,
    /// When, and where the marker was.
    looked_at: Option<(Instant, Point)>,
    /// What is outlined.
    target: Option<Outlined>,
    /// The last `grab_target` the phone was sent.
    told: Option<(&'static str, String)>,
}

struct Outlined {
    target: Target,
    /// When it was last really found, and not only held on to.
    found: Instant,
    /// When it was last outlined.
    shown: Instant,
}

/// What stays outlined when `found` is what is there now. `reach` is REACH in
/// pixels.
fn hold_or_take(held: Option<&Outlined>, found: Target, x: i32, y: i32, reach: f64) -> (Target, bool) {
    let Some(held) = held.filter(|h| h.target.what.is_specific() && h.found.elapsed() < HELD_FOR) else {
        return (found, true);
    };
    if held.target == found {
        return (found, true);
    }
    let far = held.target.rect.distance(x, y);
    // A picture is large enough to be pointed at. It lets go sooner.
    let lets_go = reach * if matches!(held.target.what, What::Image) { 0.5 } else { HOLDS_ON };
    let near = found.rect.distance(x, y);
    let nearer = found.what.is_specific() && (near == 0.0 || near + reach * 0.25 < far);
    if nearer || far > lets_go {
        return (found, true);
    }
    (held.target.clone(), false)
}

/// What letting go takes of what is outlined. `aim` is where the phone says it
/// pointed, a moment before the thumb came up, and `marker` is where it was last
/// seen. The outline is what the person chose, so either will do.
fn chosen(held: Outlined, aim: (i32, i32), marker: Option<(i32, i32)>, reach: f64) -> Option<Target> {
    let Outlined { target, shown, .. } = held;
    let slack = if target.what.is_specific() { reach * HOLDS_ON } else { 0.0 };
    let on_it = |(x, y): (i32, i32)| target.rect.distance(x, y) <= slack;
    (shown.elapsed() < TARGET_FRESH && (on_it(aim) || marker.is_some_and(on_it))).then_some(target)
}

/// What one overlay draws for a grab, in its own CSS pixels.
#[derive(Clone, Serialize)]
struct GrabAimEvent {
    /// The marker. Only the display under it has one.
    marker: Option<Point>,
    /// A box being drawn.
    #[serde(rename = "box")]
    region: Option<overlay::CssRect>,
}

/// A sheet that comes off the screen on its way to the phone.
#[derive(Clone, Serialize)]
struct LiftedItem {
    kind: &'static str,
    title: String,
    subtitle: String,
    /// The words of a text, or the whole of a link.
    text: String,
    /// Its picture, as a number for `handoff`.
    picture: Option<u64>,
}

#[derive(Clone, Serialize)]
struct LiftoffEvent {
    x: f64,
    y: f64,
    items: Vec<LiftedItem>,
    /// Where the person sits, as an x on this display's overlay.
    origin_x: f64,
}

/// What a grab took. Either pixels of the screen, with some of the screen
/// around them, or a link or a file.
#[derive(Clone, Serialize)]
struct GrabTakeEvent {
    rect: overlay::CssRect,
    /// What `picture` shows: `rect` and the screen around it.
    around: Option<overlay::CssRect>,
    picture: Option<u64>,
    item: Option<LiftedItem>,
    /// Where the person sits, as an x on this display's overlay.
    origin_x: f64,
}

#[derive(Clone, Serialize)]
struct GrabTargetEvent {
    kind: &'static str,
    label: String,
    rect: overlay::CssRect,
}

#[derive(Clone, Serialize)]
struct GrabClearEvent {
    request: u64,
}

#[derive(Clone, Serialize)]
struct AimEvent {
    x: f64,
    y: f64,
    /// How the throw will arrive, so its page can get ready.
    landing: LandingStyle,
}

#[derive(Clone, Serialize)]
struct CalibrateEvent {
    on: bool,
}

impl Session {
    fn new(ctx: Shared, conn: u64, from: IpAddr, out: OutTx, line: Line) -> Self {
        Session {
            ctx,
            conn,
            from,
            out,
            line,
            nonce: pairing::new_nonce(),
            phone: None,
            auth_failures: 0,
            blob: None,
            folder: None,
            pulling: Arc::new(AtomicBool::new(false)),
            aiming: None,
            calibrating: None,
            grab: Arc::new(Mutex::new(GrabMarks::default())),
        }
    }

    async fn send(&self, msg: ServerMsg) {
        let _ = self.out.send(Out::Msg(msg)).await;
    }

    /// Handles one JSON message. Returns `false` to end the connection.
    async fn on_text(&mut self, text: &str) -> bool {
        if text.len() > MAX_TEXT_FRAME {
            self.send(ServerMsg::Error { code: "too_large", message: "text frame over 2 MiB".into() }).await;
            return true;
        }
        let msg: ClientMsg = match serde_json::from_str(text) {
            Ok(msg) => msg,
            Err(e) => {
                self.send(ServerMsg::Error { code: "bad_json", message: e.to_string() }).await;
                return true;
            }
        };

        if self.phone.is_none() {
            return self.before_auth(msg).await;
        }

        match msg {
            // A phone that is already in has no reason to send these again.
            ClientMsg::Auth { .. } | ClientMsg::PairRequest { .. } | ClientMsg::PairConfirm { .. } => {}
            ClientMsg::Unknown => {}

            ClientMsg::Aim { x, y } => self.aim(Some(Point { x, y })).await,
            ClientMsg::AimOff => self.aim(None).await,
            ClientMsg::Calibrate { display } => self.calibrate(display).await,

            ClientMsg::Throw { id, aim, speed, item } => self.throw(id, aim, speed, item).await,
            ClientMsg::ThrowEnd { id, files, .. } if self.folder.as_ref().is_some_and(|f| f.id == id) => {
                self.folder_end(files).await
            }
            ClientMsg::ThrowEnd { id, sha256, .. } => self.throw_end(&id, &sha256).await,
            ClientMsg::FolderFile { id, path, size } => self.folder_file(&id, &path, size).await,
            ClientMsg::FolderFileEnd { id, sha256 } => self.folder_file_end(&id, &sha256).await,
            ClientMsg::SetLanding { landing, rehearse, aim, speed } => {
                if let Some(landing) = LandingStyle::from_name(&landing) {
                    self.ctx.set_landing(landing).await;
                    if rehearse {
                        lit_displays(&self.ctx).await;
                        throws::rehearse(&self.ctx, aim, speed.unwrap_or(throws::REHEARSED_AT)).await;
                        permit::offer_for_landing(&self.ctx);
                    }
                }
            }
            ClientMsg::ThrowCancel { id } => self.throw_cancel(&id).await,
            ClientMsg::Pull { id, aim } => self.pull(id, aim).await,

            ClientMsg::GrabAim { x, y, region } => self.grab_aim(Point { x, y }, region).await,
            ClientMsg::GrabOff => self.grab_off().await,
            ClientMsg::Grab { id, aim, region } => self.grab(id, aim, region).await,
        }
        true
    }

    // ----- section 3: handshake ------------------------------------------

    async fn before_auth(&mut self, msg: ClientMsg) -> bool {
        match msg {
            ClientMsg::Auth { protocol, device_id, proof } => {
                if protocol != PROTOCOL_VERSION {
                    return self.wrong_protocol().await;
                }
                let device = lock(&self.ctx.store).find(&device_id).cloned();
                match device {
                    Some(d) if pairing::proof_matches(&d.token, &self.nonce, &proof) => {
                        let displays = self.enter(&d.id, &d.name).await;
                        self.send(ServerMsg::AuthOk { displays, features: FEATURES, landing: self.ctx.landing() }).await;
                        crate::update::look(&self.ctx);
                        true
                    }
                    other => {
                        let reason = if other.is_some() { "bad_proof" } else { "unknown_device" };
                        self.auth_failures += 1;
                        self.send(ServerMsg::AuthFailed { reason }).await;
                        self.auth_failures < 3
                    }
                }
            }

            ClientMsg::PairRequest { protocol, device_id, device_name } => {
                if protocol != PROTOCOL_VERSION {
                    return self.wrong_protocol().await;
                }
                if device_id.trim().is_empty() || device_id.len() > 128 {
                    self.send(ServerMsg::Error { code: "bad_json", message: "device_id is required".into() }).await;
                    return true;
                }
                if !lock(&self.ctx.knocks).hear(self.from, Instant::now()) {
                    self.send(ServerMsg::PairFailed { reason: "too_many_attempts", attempts_left: Some(0) }).await;
                    return false;
                }
                let _work = Work::begin(&self.ctx).await;
                self.start_pairing(device_id, device_name).await;
                true
            }

            ClientMsg::PairConfirm { code } => {
                let _work = Work::begin(&self.ctx).await;
                self.confirm_pairing(&code).await
            }

            ClientMsg::Unknown => true,

            _ => {
                self.send(ServerMsg::Error {
                    code: "unauthenticated",
                    message: "pair or authenticate first".into(),
                })
                .await;
                false
            }
        }
    }

    async fn wrong_protocol(&self) -> bool {
        self.send(ServerMsg::Error {
            code: "protocol",
            message: format!("this PC speaks protocol {PROTOCOL_VERSION}"),
        })
        .await;
        false
    }

    async fn start_pairing(&mut self, device_id: String, device_name: String) {
        // Shown on screen, so keep it short and on one line.
        let device_name: String = device_name.split_whitespace().collect::<Vec<_>>().join(" ");
        let device_name: String = device_name.chars().take(40).collect();
        let device_name = if device_name.is_empty() { "A phone".to_string() } else { device_name };

        let code = pairing::new_code();
        let request = ActivePairing {
            conn: self.conn,
            code: code.clone(),
            device_id,
            device_name,
            attempts_left: PAIRING_ATTEMPTS,
            expires_at: Instant::now() + Duration::from_secs(PAIRING_SECONDS),
            out: self.out.clone(),
        };

        // Only one code is on screen at a time; a new request replaces it.
        let replaced = lock(&self.ctx.pairing).replace(request);
        if let Some(old) = replaced {
            if old.conn != self.conn {
                let _ = old.out.send(Out::Msg(ServerMsg::PairFailed { reason: "cancelled", attempts_left: None })).await;
                let _ = old.out.send(Out::Close).await;
            }
        }

        self.send(ServerMsg::PairPending { expires_in: PAIRING_SECONDS }).await;
        ui::show_main(&self.ctx, false);
        self.ctx.refresh_ui();

        // The code dies on its own after two minutes.
        let (ctx, conn) = (self.ctx.clone(), self.conn);
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_secs(PAIRING_SECONDS)).await;
            let expired = {
                let mut active = lock(&ctx.pairing);
                match active.as_ref() {
                    Some(p) if p.conn == conn && p.code == code => active.take(),
                    _ => None,
                }
            };
            if let Some(p) = expired {
                let _ = p.out.send(Out::Msg(ServerMsg::PairFailed { reason: "expired", attempts_left: None })).await;
                let _ = p.out.send(Out::Close).await;
                put_code_away(&ctx);
            }
        });
    }

    async fn confirm_pairing(&mut self, code: &str) -> bool {
        enum Outcome {
            Paired { device_id: String, device_name: String },
            Wrong(u32),
            TooMany,
            Expired,
        }

        let outcome = {
            let mut active = lock(&self.ctx.pairing);
            match active.as_mut() {
                Some(p) if p.conn == self.conn => {
                    if Instant::now() >= p.expires_at {
                        active.take();
                        Outcome::Expired
                    } else if pairing::same_code(&p.code, code.trim()) {
                        let p = active.take().expect("checked above");
                        Outcome::Paired { device_id: p.device_id, device_name: p.device_name }
                    } else {
                        p.attempts_left = p.attempts_left.saturating_sub(1);
                        if p.attempts_left == 0 {
                            active.take();
                            Outcome::TooMany
                        } else {
                            Outcome::Wrong(p.attempts_left)
                        }
                    }
                }
                // No code is showing for this connection.
                _ => Outcome::Expired,
            }
        };

        match outcome {
            Outcome::Paired { device_id, device_name } => {
                let added = lock(&self.ctx.store).add(&device_id, &device_name);
                let device = match added {
                    Ok(device) => device,
                    Err(e) => {
                        eprintln!("[fling] #{} could not save the pairing: {e}", self.conn);
                        self.send(ServerMsg::PairFailed { reason: "io", attempts_left: None }).await;
                        put_code_away(&self.ctx);
                        return false;
                    }
                };
                eprintln!("[fling] #{} paired with {device_name}", self.conn);
                *lock(&self.ctx.just_paired) = Some(device_name.clone());
                let displays = self.enter(&device_id, &device_name).await;
                self.send(ServerMsg::PairOk {
                    token: device.token,
                    displays,
                    features: FEATURES,
                    landing: self.ctx.landing(),
                })
                .await;
                ui::celebrate_pairing(&self.ctx);
                true
            }
            Outcome::Wrong(left) => {
                self.send(ServerMsg::PairFailed { reason: "wrong_code", attempts_left: Some(left) }).await;
                true
            }
            Outcome::TooMany => {
                self.send(ServerMsg::PairFailed { reason: "too_many_attempts", attempts_left: Some(0) }).await;
                put_code_away(&self.ctx);
                false
            }
            Outcome::Expired => {
                self.send(ServerMsg::PairFailed { reason: "expired", attempts_left: None }).await;
                self.ctx.refresh_ui();
                false
            }
        }
    }

    /// Marks the connection as authenticated and returns the display list
    /// that goes back in `auth_ok` or `pair_ok`.
    async fn enter(&mut self, device_id: &str, name: &str) -> Vec<Display> {
        self.phone = Some(device_id.to_string());
        lock(&self.ctx.phones).insert(
            self.conn,
            ConnectedPhone { device_id: device_id.to_string(), out: self.out.clone(), line: self.line.clone() },
        );
        // It may have been forgotten since its token was looked up.
        if lock(&self.ctx.store).find(device_id).is_none() {
            self.line.cut();
        }
        eprintln!("[fling] #{} is {name}", self.conn);
        let displays = sync_displays(&self.ctx, Some(self.conn)).await;
        self.ctx.refresh_ui();
        displays
    }

    // ----- section 4: aim, calibrate -------------------------------------

    async fn aim(&mut self, at: Option<Point>) {
        let landing = at.and_then(|p| displays::resolve(Some(p), &self.ctx.displays()));
        let target = landing.map(|l| l.display);
        if self.aiming != target {
            if let Some(previous) = self.aiming {
                overlay::send(&self.ctx, previous, "aim-off", ()).await;
            }
            self.aiming = target;
        }
        if let Some(l) = landing {
            overlay::send(&self.ctx, l.display, "aim", AimEvent { x: l.local.x, y: l.local.y, landing: self.ctx.landing() }).await;
        }
    }

    async fn calibrate(&mut self, display: Option<u32>) {
        if let Some(previous) = self.calibrating.take() {
            overlay::send(&self.ctx, previous, "calibrate", CalibrateEvent { on: false }).await;
        }
        let Some(display) = display else {
            return;
        };
        let known = lit_displays(&self.ctx).await.iter().any(|d| d.id == display);
        if known {
            overlay::send(&self.ctx, display, "calibrate", CalibrateEvent { on: true }).await;
            self.calibrating = Some(display);
        }
    }

    // ----- section 4: throw ----------------------------------------------

    async fn throw(&mut self, id: String, aim: Option<Point>, speed: f64, item: Item) {
        if id.is_empty() || id.len() > 64 {
            self.send(ServerMsg::throw_err(&id, "bad_request", "id must be 1 to 64 characters")).await;
            return;
        }
        let problem = match &item {
            Item::Text { text } if text.is_empty() => Some("text is empty"),
            Item::Url { url } if clipboard::single_url(url).is_none() => Some("url must be one http or https address"),
            Item::Image { name, .. } | Item::File { name, .. } | Item::Folder { name, .. } if name.trim().is_empty() => {
                Some("name is required")
            }
            _ => None,
        };
        if let Some(problem) = problem {
            self.send(ServerMsg::throw_err(&id, "bad_request", problem)).await;
            return;
        }
        if item.is_transfer() && (self.blob.is_some() || self.folder.is_some()) {
            self.send(ServerMsg::throw_err(&id, "busy", "finish the open transfer first")).await;
            return;
        }

        // Until it is among the throws.
        let _work = Work::begin(&self.ctx).await;
        lit_displays(&self.ctx).await;
        // The marker has done its job once the throw is on its way.
        self.aim(None).await;

        let blob_info = match &item {
            Item::Image { name, size, .. } => Some((storage::safe_name(name), *size, true)),
            Item::File { name, size, .. } => Some((storage::safe_name(name), *size, false)),
            _ => None,
        };

        let folder_info = match &item {
            Item::Folder { name, size, .. } => Some((storage::safe_name(name), *size)),
            _ => None,
        };

        let Some(key) = throws::begin(&self.ctx, self.conn, self.out.clone(), &id, item, aim, speed).await else {
            self.send(ServerMsg::throw_err(&id, "no_display", "the PC has no display to land on")).await;
            return;
        };

        if let Some((name, size)) = folder_info {
            let mut folder = folder::Incoming::new(&self.ctx.fling_dir, id, key, name, size);
            if let Err(fault) = folder.create().await {
                self.fail_folder(&mut folder, fault).await;
            }
            self.folder = Some(folder);
            return;
        }

        let Some((name, size, is_image)) = blob_info else {
            return; // text and links finish when their card lands
        };

        let part = storage::part_path(&self.ctx.fling_dir);
        let opened = async {
            storage::make_room(&part).await?;
            tokio::fs::File::create_new(&part).await
        }
        .await;

        let mut blob = Blob {
            id: id.clone(),
            key,
            name,
            is_image,
            size,
            received: 0,
            hasher: Sha256::new(),
            file: None,
            part,
            last_progress: Instant::now(),
            failed: false,
        };
        match opened {
            Ok(file) => blob.file = Some(file),
            Err(e) => {
                self.fail_blob(&mut blob, "io", format!("could not create the file: {e}"), "The PC could not save it")
                    .await
            }
        }
        self.blob = Some(blob);
    }

    /// Handles one binary frame.
    async fn on_bytes(&mut self, bytes: Bytes) -> bool {
        if self.phone.is_none() {
            self.send(ServerMsg::Error { code: "unauthenticated", message: "pair or authenticate first".into() }).await;
            return false;
        }
        if let Some(mut folder) = self.folder.take() {
            if !folder.failed {
                match folder.write(&bytes).await {
                    Ok(()) if folder.last_progress.elapsed() >= PROGRESS_EVERY => {
                        folder.last_progress = Instant::now();
                        throws::progress(&self.ctx, &folder.key, folder.received, folder.size).await;
                    }
                    Ok(()) => {}
                    Err(fault) => self.fail_folder(&mut folder, fault).await,
                }
            }
            self.folder = Some(folder);
            return true;
        }
        // Bytes with no open blob have nowhere to go.
        let Some(mut blob) = self.blob.take() else {
            return true;
        };
        if !blob.failed {
            blob.received += bytes.len() as u64;
            if blob.received > blob.size {
                let message = format!("more than the announced {} bytes arrived", blob.size);
                self.fail_blob(&mut blob, "size_mismatch", message, "It did not arrive in one piece").await;
            } else {
                let written = match blob.file.as_mut() {
                    Some(file) => file.write_all(&bytes).await,
                    None => Ok(()),
                };
                match written {
                    Ok(()) => {
                        blob.hasher.update(&bytes);
                        if blob.last_progress.elapsed() >= PROGRESS_EVERY {
                            blob.last_progress = Instant::now();
                            throws::progress(&self.ctx, &blob.key, blob.received, blob.size).await;
                        }
                    }
                    Err(e) => {
                        self.fail_blob(&mut blob, "io", format!("write failed: {e}"), "The PC could not save it").await
                    }
                }
            }
        }
        self.blob = Some(blob);
        true
    }

    async fn throw_end(&mut self, id: &str, sha256: &str) {
        let Some(mut blob) = self.blob.take() else {
            return;
        };
        if blob.id != id {
            // Not the blob that is open. Keep it and reject the stray end.
            self.blob = Some(blob);
            self.send(ServerMsg::throw_err(id, "bad_request", "no transfer with that id is open")).await;
            return;
        }
        if blob.failed {
            return; // the phone already has its answer
        }
        if blob.received != blob.size {
            let message = format!("{} of {} bytes arrived", blob.received, blob.size);
            self.fail_blob(&mut blob, "size_mismatch", message, "It did not arrive in one piece").await;
            return;
        }

        let digest = hex::encode(blob.hasher.clone().finalize());
        if !digest.eq_ignore_ascii_case(sha256.trim()) {
            self.fail_blob(&mut blob, "hash_mismatch", "sha256 does not match the bytes received".into(), "It arrived damaged")
                .await;
            return;
        }

        // Flush and close before renaming, or Windows refuses the rename.
        let saved = async {
            if let Some(mut file) = blob.file.take() {
                file.flush().await?;
                file.sync_all().await?;
            }
            let dir = self.ctx.fling_dir.clone();
            let (part, name) = (blob.part.clone(), blob.name.clone());
            tokio::task::spawn_blocking(move || storage::publish(&part, &dir, &name, storage::Kept::File))
                .await
                .map_err(std::io::Error::other)?
        }
        .await;

        match saved {
            Ok(path) => {
                let action = if blob.is_image { "previewed" } else { "saved" };
                self.send(ServerMsg::throw_ok(id, action, Some(path.to_string_lossy().into_owned()), Some(digest))).await;
                throws::on_stored(&self.ctx, &blob.key, Stored::Saved { path }).await;
            }
            Err(e) => {
                self.fail_blob(&mut blob, "io", format!("could not store the file: {e}"), "The PC could not save it").await
            }
        }
    }

    // A folder's own messages. Each does nothing once the folder has failed:
    // the phone has its answer, and what it sent before hearing it still comes.

    async fn folder_file(&mut self, id: &str, path: &str, size: u64) {
        let Some(mut folder) = self.folder.take() else {
            return;
        };
        if folder.id == id && !folder.failed {
            if let Err(fault) = folder.start(path, size).await {
                self.fail_folder(&mut folder, fault).await;
            }
        }
        self.folder = Some(folder);
    }

    async fn folder_file_end(&mut self, id: &str, sha256: &str) {
        let Some(mut folder) = self.folder.take() else {
            return;
        };
        if folder.id == id && !folder.failed {
            if let Err(fault) = folder.end_file(sha256).await {
                self.fail_folder(&mut folder, fault).await;
            }
        }
        self.folder = Some(folder);
    }

    async fn folder_end(&mut self, files: Option<u64>) {
        let Some(mut folder) = self.folder.take() else {
            return;
        };
        if folder.failed {
            return;
        }
        match folder.finish(files, &self.ctx.fling_dir).await {
            Ok(path) => {
                self.send(ServerMsg::throw_ok(&folder.id, "saved", Some(path.to_string_lossy().into_owned()), None)).await;
                throws::on_stored(&self.ctx, &folder.key, Stored::Saved { path }).await;
            }
            Err(fault) => self.fail_folder(&mut folder, fault).await,
        }
    }

    async fn fail_folder(&self, folder: &mut folder::Incoming, fault: Fault) {
        folder.discard().await;
        eprintln!("[fling] #{} throw {} failed: {}: {}", self.conn, folder.id, fault.error, fault.message);
        self.send(ServerMsg::throw_err(&folder.id, fault.error, fault.message)).await;
        throws::on_stored(&self.ctx, &folder.key, Stored::Failed { message: fault.shown.to_string() }).await;
    }

    async fn throw_cancel(&mut self, id: &str) {
        if let Some(mut folder) = self.folder.take_if(|f| f.id == id) {
            if !folder.failed {
                let fault = Fault { error: "cancelled", message: "cancelled by the phone".into(), shown: "Cancelled on the phone" };
                self.fail_folder(&mut folder, fault).await;
            }
            return;
        }
        let Some(mut blob) = self.blob.take() else {
            return;
        };
        if blob.id != id {
            self.blob = Some(blob);
            return;
        }
        if !blob.failed {
            self.fail_blob(&mut blob, "cancelled", "cancelled by the phone".into(), "Cancelled on the phone").await;
        }
    }

    /// Ends a transfer early: removes the partial file, tells the phone once,
    /// and lets the card show `card_text` when it lands.
    async fn fail_blob(&self, blob: &mut Blob, error: &'static str, message: String, card_text: &str) {
        blob.failed = true;
        blob.file = None; // close the handle so the file can be removed
        let _ = tokio::fs::remove_file(&blob.part).await;
        eprintln!("[fling] #{} throw {} failed: {error}: {message}", self.conn, blob.id);
        self.send(ServerMsg::throw_err(&blob.id, error, message)).await;
        throws::on_stored(&self.ctx, &blob.key, Stored::Failed { message: card_text.to_string() }).await;
    }

    // ----- section 4: pull -----------------------------------------------

    async fn pull(&mut self, id: String, aim: Option<Point>) {
        if self.pulling.swap(true, Ordering::AcqRel) {
            self.send(ServerMsg::Error { code: "busy", message: "a pull is already running".into() }).await;
            return;
        }
        let work = Work::begin(&self.ctx).await;
        sync_displays(&self.ctx, None).await;
        self.aim(None).await;

        let landing = displays::resolve(aim, &self.ctx.displays());

        // Streaming a large file must not block this connection's reader.
        let (ctx, out, pulling) = (self.ctx.clone(), self.out.clone(), self.pulling.clone());
        let conn = self.conn;
        tokio::spawn(async move {
            let sequence = grab::clipboard_sequence();
            let copied_since = ctx.pulled_clipboard.swap(sequence, Ordering::AcqRel) != sequence;
            let (items, sources) = pull_content(&ctx, copied_since).await;
            // Seen to leave as it leaves. With nothing to send, nothing does.
            if let Some(landing) = landing.filter(|_| !items.is_empty()) {
                let leaving = LiftoffEvent {
                    x: landing.local.x,
                    y: landing.local.y,
                    items: lifted(&ctx, &items, &sources),
                    origin_x: throws::seat_x(&ctx.displays(), landing.display),
                };
                overlay::send(&ctx, landing.display, "liftoff", leaving).await;
            }
            if let Err(e) = send_items(&out, &id, items, sources).await {
                // A blob could not be finished. PROTOCOL.md has no way to say
                // so mid-stream, so the connection ends and the phone retries.
                eprintln!("[fling] #{conn} pull {id} failed: {e}");
                let _ = out.send(Out::Close).await;
            }
            let _ = out.send(Out::Sent(work)).await;
            pulling.store(false, Ordering::Release);
            if !copied_since {
                // What is selected may have been meant.
                permit::offer(&ctx, permit::Kind::Apps);
            }
        });
    }

    // ----- section 4: grab -----------------------------------------------

    /// The Grab button is held: move the marker, and now and then look at
    /// what is under it.
    async fn grab_aim(&mut self, at: Point, region: Option<Rect>) {
        // The button was only just pressed.
        if lock(&self.grab).displays.is_empty() {
            lit_displays(&self.ctx).await;
        }
        let all = self.ctx.displays();
        let Some(landing) = displays::resolve(Some(at), &all) else {
            return;
        };
        // The throw marker and the grab marker are never up together.
        if self.aiming.is_some() {
            self.aim(None).await;
        }
        let region = region.and_then(px_rect);

        // The display under the marker, plus any a drawn box reaches into.
        let mut wanted = vec![landing.display];
        if let Some(region) = &region {
            for d in &all {
                if region.intersect(&display_rect(d)).is_some() && !wanted.contains(&d.id) {
                    wanted.push(d.id);
                }
            }
        }
        let (x, y) = (landing.desktop.x.round() as i32, landing.desktop.y.round() as i32);
        let dropped: Vec<u32> = {
            let mut marks = lock(&self.grab);
            // What was outlined was on another display, or before the box.
            if region.is_some() || marks.displays.first().is_some_and(|d| *d != landing.display) {
                marks.generation += 1;
                marks.target = None;
            }
            marks.marker = Some((x, y));
            let dropped = marks.displays.iter().filter(|d| !wanted.contains(d)).copied().collect();
            marks.displays = wanted.clone();
            dropped
        };
        for display in dropped {
            overlay::send(&self.ctx, display, "grab-off", ()).await;
        }
        for d in all.iter().filter(|d| wanted.contains(&d.id)) {
            let event = GrabAimEvent {
                marker: (d.id == landing.display).then_some(landing.local),
                region: region.map(|r| css_rect(&r, d)),
            };
            overlay::send(&self.ctx, d.id, "grab-aim", event).await;
        }

        if region.is_some() {
            // A box is its own target; nothing under the marker matters.
            let news = {
                let mut marks = lock(&self.grab);
                let news = marks.told.as_ref().is_none_or(|(kind, _)| *kind != "region");
                if news {
                    marks.told = Some(("region", String::new()));
                }
                news
            };
            if news {
                self.send(ServerMsg::GrabTarget { kind: "region", label: String::new() }).await;
            }
            return;
        }

        let Some(screen) = all.iter().find(|d| d.id == landing.display).cloned() else {
            return;
        };
        let reach = REACH * screen.scale;
        let (generation, care) = {
            let mut marks = lock(&self.grab);
            let due = !marks.looking && marks.looked_at.as_ref().is_none_or(|(at, _)| at.elapsed() >= PROBE_EVERY);
            if !due {
                return;
            }
            let pace = marks.looked_at.as_ref().map_or(0.0, |(at, from)| {
                (landing.desktop.x - from.x).hypot(landing.desktop.y - from.y) / screen.scale / at.elapsed().as_secs_f64()
            });
            let care = if pace > SWEPT {
                Care::Window
            } else if pace > SLOW {
                Care::Point
            } else {
                let holding = marks.target.as_ref().is_some_and(|held| held.target.what.is_specific());
                Care::Around((reach * if holding { HOLDS_ON } else { 1.0 }) as i32)
            };
            marks.looking = true;
            marks.looked_at = Some((Instant::now(), Point { x: landing.desktop.x, y: landing.desktop.y }));
            (marks.generation, care)
        };
        // Asking another app can take a while. It must not hold up the
        // marker, so it runs beside this connection's reader.
        let (ctx, marks, out) = (self.ctx.clone(), self.grab.clone(), self.out.clone());
        tokio::spawn(async move {
            let found = ctx.prober.at(x, y, display_rect(&screen), care).await;
            let (target, news) = {
                let mut marks = lock(&marks);
                marks.looking = false;
                if marks.generation != generation {
                    return;
                }
                let Some(found) = found else {
                    return;
                };
                let (target, really) = hold_or_take(marks.target.as_ref(), found, x, y, reach);
                let shown = Instant::now();
                let found = marks.target.as_ref().filter(|_| !really).map_or(shown, |held| held.found);
                marks.target = Some(Outlined { target: target.clone(), found, shown });
                let telling = (target.what.kind(), target.label.clone());
                let news = marks.told.as_ref() != Some(&telling);
                if news {
                    marks.told = Some(telling);
                }
                (target, news)
            };
            let event = GrabTargetEvent {
                kind: target.what.kind(),
                label: target.label.clone(),
                rect: css_rect(&target.rect, &screen),
            };
            overlay::send(&ctx, screen.id, "grab-target", event).await;
            if news {
                let _ = out.send(Out::Msg(ServerMsg::GrabTarget { kind: target.what.kind(), label: target.label })).await;
            }
        });
    }

    /// The button was let go without taking anything, or the phone left.
    async fn grab_off(&mut self) {
        for display in self.end_grab_marks() {
            overlay::send(&self.ctx, display, "grab-off", ()).await;
        }
    }

    /// Forgets the grab in progress and returns the displays whose overlays
    /// still show its marks.
    fn end_grab_marks(&mut self) -> Vec<u32> {
        let mut marks = lock(&self.grab);
        marks.generation += 1;
        marks.target = None;
        marks.told = None;
        marks.looked_at = None;
        marks.marker = None;
        std::mem::take(&mut marks.displays)
    }

    /// The button was released: take what is outlined, or the drawn box.
    async fn grab(&mut self, id: String, aim: Option<Point>, region: Option<Rect>) {
        if self.pulling.swap(true, Ordering::AcqRel) {
            self.send(ServerMsg::Error { code: "busy", message: "a pull is already running".into() }).await;
            return;
        }
        let work = Work::begin(&self.ctx).await;
        let all = sync_displays(&self.ctx, None).await;
        self.aim(None).await;
        let landing = displays::resolve(aim, &all);
        let screen = landing.and_then(|l| all.iter().find(|d| d.id == l.display).cloned());
        let (Some(landing), Some(screen)) = (landing, screen) else {
            // No monitor at all: there is nothing to take.
            self.grab_off().await;
            self.send(ServerMsg::Clip { id: id.clone(), items: Vec::new() }).await;
            self.send(ServerMsg::ClipEnd { id }).await;
            self.pulling.store(false, Ordering::Release);
            return;
        };
        let (x, y) = (landing.desktop.x.round() as i32, landing.desktop.y.round() as i32);

        // What was outlined a moment ago is what the person chose, even if
        // letting go of the button nudged the phone.
        let reach = REACH * screen.scale;
        let outlined = {
            let mut marks = lock(&self.grab);
            let marker = marks.marker;
            marks.target.take().and_then(|held| chosen(held, (x, y), marker, reach))
        };
        let marked = self.end_grab_marks();

        let (ctx, out, pulling) = (self.ctx.clone(), self.out.clone(), self.pulling.clone());
        let conn = self.conn;
        tokio::spawn(async move {
            let target = match (region.and_then(px_rect), outlined) {
                (Some(rect), _) => Some(Target { what: What::Region, rect, label: String::new() }),
                (None, Some(target)) => Some(target),
                (None, None) => {
                    let looking = ctx.prober.at(x, y, display_rect(&screen), Care::Around(reach as i32));
                    tokio::time::timeout(Duration::from_secs(2), looking).await.ok().flatten()
                }
            };
            eprintln!("[fling] #{conn} grab {id}: {} at {x},{y}", target.as_ref().map_or("no answer", |t| t.what.kind()));

            let (items, sources) = match &target {
                Some(target) => take(&ctx, target, &marked).await,
                // Nobody can say what is there, and the person was shown nothing. A
                // picture of the whole monitor is not what they asked for.
                None => {
                    wipe_grab_marks(&ctx, &marked, false).await;
                    (Vec::new(), Vec::new())
                }
            };
            if let Err(e) = send_items(&out, &id, items, sources).await {
                eprintln!("[fling] #{conn} grab {id} failed: {e}");
                let _ = out.send(Out::Close).await;
            }
            let _ = out.send(Out::Sent(work)).await;
            pulling.store(false, Ordering::Release);
            // Without the first a grab is a picture of the wallpaper, without the
            // second it never is a link.
            let next = if permit::allowed().screen { permit::Kind::Apps } else { permit::Kind::Screen };
            permit::offer(&ctx, next);
        });
    }

    // ----- end of the connection ------------------------------------------

    async fn cleanup(&mut self) {
        if let Some(mut blob) = self.blob.take() {
            if !blob.failed {
                self.fail_blob(&mut blob, "cancelled", "the phone disconnected".into(), "The phone disconnected").await;
            }
        }
        if let Some(mut folder) = self.folder.take() {
            if !folder.failed {
                let fault =
                    Fault { error: "cancelled", message: "the phone disconnected".into(), shown: "The phone disconnected" };
                self.fail_folder(&mut folder, fault).await;
            }
        }
        self.aim(None).await;
        self.calibrate(None).await;
        self.grab_off().await;

        let was_pairing = {
            let mut active = lock(&self.ctx.pairing);
            match active.as_ref() {
                Some(p) if p.conn == self.conn => active.take().is_some(),
                _ => false,
            }
        };
        lock(&self.ctx.phones).remove(&self.conn);
        self.ctx.refresh_ui();
        if was_pairing {
            ui::hide_main(&self.ctx);
        }
    }
}

/// [`sync_displays`] for what is there to be seen: a Mac's display that sleeps wakes up.
async fn lit_displays(ctx: &Shared) -> Vec<Display> {
    #[cfg(target_os = "macos")]
    displays::wake(&ctx.app, &ctx.displays()).await;
    sync_displays(ctx, None).await
}

/// Re-reads the monitors. When the layout changed, the overlays are rebuilt
/// and every other connected phone is told (PROTOCOL.md `displays`).
pub async fn sync_displays(ctx: &Shared, except: Option<u64>) -> Vec<Display> {
    /// Two phones may ask at the same moment, and each would close the other's overlays.
    static ARRANGING: Mutex<()> = Mutex::new(());
    let arranging = lock(&ARRANGING);
    let fresh = displays::enumerate(&ctx.app);
    let changed = {
        let mut cached = lock(&ctx.displays);
        // While its display sleeps a Mac says it has none. They are still on the desk,
        // and what lies on them is still to be seen when they wake.
        if cfg!(target_os = "macos") && fresh.is_empty() {
            return cached.clone();
        }
        if *cached != fresh {
            *cached = fresh.clone();
            true
        } else {
            false
        }
    };
    if changed {
        eprintln!("[fling] display layout changed: {} display(s)", fresh.len());
        overlay::rebuild(ctx, &fresh);
    }
    drop(arranging);
    if changed {
        let others: Vec<OutTx> = lock(&ctx.phones)
            .iter()
            .filter(|(conn, _)| Some(**conn) != except)
            .map(|(_, phone)| phone.out.clone())
            .collect();
        for out in others {
            if let Err(TrySendError::Full(_)) = out.try_send(Out::Msg(ServerMsg::Displays { displays: fresh.clone() })) {
                // One that is slow to take a large pull holds nobody else up. When its
                // turn comes it is told what is there by then.
                let ctx = ctx.clone();
                tokio::spawn(async move {
                    if let Ok(place) = out.reserve().await {
                        place.send(Out::Msg(ServerMsg::Displays { displays: ctx.displays() }));
                    }
                });
            }
        }
    }
    fresh
}

/// Where a pulled item's bytes come from.
enum Source {
    Inline,
    File(PathBuf),
    Memory(Arc<Vec<u8>>),
}

/// What a pull brings back: the clipboard, or the text selected on the PC.
///
/// A fresh copy always wins. When the clipboard has not changed since the
/// last pull, the phone already has it, so text that is selected in the app
/// with the keyboard comes instead. That is what lets "select, then yank"
/// work without copying first.
async fn pull_content(ctx: &Shared, copied_since: bool) -> (Vec<Item>, Vec<Source>) {
    if !copied_since {
        let selected = tokio::time::timeout(Duration::from_millis(900), ctx.prober.selection()).await;
        if let Some(text) = selected.ok().flatten() {
            return text_item(text);
        }
    }

    let Ok(content) = tokio::task::spawn_blocking(clipboard::read).await else {
        return (Vec::new(), Vec::new());
    };

    let mut items: Vec<Item> = Vec::new();
    let mut sources: Vec<Source> = Vec::new();
    match content {
        clipboard::Content::Empty => {}
        clipboard::Content::Files(paths) => {
            for path in paths {
                if let Some((item, source)) = file_item(path).await {
                    items.push(item);
                    sources.push(source);
                }
            }
        }
        clipboard::Content::Text(text) => return text_item(text),
        clipboard::Content::Image(png) => {
            items.push(png_item("clipboard.png", &png));
            sources.push(Source::Memory(Arc::new(png)));
        }
    }
    (items, sources)
}

/// Text as one item: a link when it is one, a text file when it is huge.
fn text_item(text: String) -> (Vec<Item>, Vec<Source>) {
    if let Some(url) = clipboard::single_url(&text) {
        (vec![Item::Url { url }], vec![Source::Inline])
    } else if text.len() > MAX_TEXT_FRAME / 2 {
        // Too long for one JSON frame: send it as a text file.
        let bytes = text.into_bytes();
        let size = bytes.len() as u64;
        let item = Item::File { name: "clipboard.txt".into(), mime: "text/plain".into(), size, thumb: None };
        (vec![item], vec![Source::Memory(Arc::new(bytes))])
    } else {
        (vec![Item::Text { text }], vec![Source::Inline])
    }
}

/// The code on the screen is no good any more. By now another phone's may be there.
fn put_code_away(ctx: &Shared) {
    ctx.refresh_ui();
    if lock(&ctx.pairing).is_none() {
        ui::hide_main(ctx);
    }
}

/// A file on disk as an item. `None` when it cannot be read right now.
async fn file_item(path: PathBuf) -> Option<(Item, Source)> {
    let meta = tokio::fs::metadata(&path).await.ok()?;
    if !meta.is_file() {
        return None;
    }
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| "file".into());
    let mime = mime_guess::from_path(&path).first_or_octet_stream().to_string();
    let size = meta.len();
    let thumb = None;
    let item = if mime.starts_with("image/") {
        Item::Image { name, mime, size, thumb }
    } else {
        Item::File { name, mime, size, thumb }
    };
    Some((item, Source::File(path)))
}

fn png_item(name: &str, png: &[u8]) -> Item {
    Item::Image { name: name.into(), mime: "image/png".into(), size: png.len() as u64, thumb: None }
}

/// The items as the sheets that leave this screen.
fn lifted(ctx: &Shared, items: &[Item], sources: &[Source]) -> Vec<LiftedItem> {
    let shown = items.iter().zip(sources).take(LIFTED_AT_ONCE);
    shown
        .map(|(item, source)| {
            let (kind, title, subtitle) = throws::describe(item);
            let picture = match (item, source) {
                (Item::Image { .. }, Source::Memory(png)) => Some(Picture::Png(png.clone())),
                (Item::Image { .. }, Source::File(path)) => Some(Picture::File(path.clone())),
                _ => None,
            };
            let (text, _) = throws::contents(item);
            LiftedItem { kind, title, subtitle, text, picture: picture.map(|p| handoff::offer(ctx, p)) }
        })
        .collect()
}

/// Turns a grab's target into what goes to the phone, and shows it coming
/// off the screen. `marked` are the displays whose overlays still show the
/// grab's marks.
async fn take(ctx: &Shared, target: &Target, marked: &[u32]) -> (Vec<Item>, Vec<Source>) {
    let picture_of = match &target.what {
        What::Link { url } => {
            wipe_grab_marks(ctx, marked, false).await;
            return lift(ctx, &target.rect, Item::Url { url: url.clone() }, Source::Inline).await;
        }
        What::File { name, window, window_rect } => {
            let looking = async {
                let path = ctx.prober.file_path(*window, name.clone()).await?;
                Some(file_item(path).await)
            };
            match tokio::time::timeout(Duration::from_secs(2), looking).await {
                Ok(Some(Some((item, source)))) => {
                    wipe_grab_marks(ctx, marked, false).await;
                    return lift(ctx, &target.rect, item, source).await;
                }
                // A folder, or something Explorer shows that is not a file on
                // disk. The window it is in is the next best thing.
                Ok(None) => *window_rect,
                // A slow disk, or it has just gone. A file was outlined, so a picture
                // of the window is not what was asked for.
                Ok(Some(None)) | Err(_) => {
                    wipe_grab_marks(ctx, marked, false).await;
                    return (Vec::new(), Vec::new());
                }
            }
        }
        What::Image | What::Window | What::Screen | What::Region => target.rect,
    };

    // The marker and the outline must be off the screen before it is
    // photographed.
    wipe_grab_marks(ctx, marked, true).await;

    // The screen gives way around what is taken, so what is around it is in
    // the picture too. One that hangs over the edge of its monitor is taken
    // by itself.
    let screen = screen_under(ctx, &picture_of);
    let scale = screen.as_ref().map_or(1.0, |d| d.scale);
    let whole = screen
        .as_ref()
        .and_then(|d| picture_of.grown((GIVES_WITHIN * scale).round() as i32).intersect(&display_rect(d)))
        .filter(|whole| whole.intersect(&picture_of) == Some(picture_of))
        .unwrap_or(picture_of);

    let shot = tokio::task::spawn_blocking(move || grab::capture(whole, scale)).await.ok().flatten();
    let Some(shot) = shot.map(Arc::new) else {
        return (Vec::new(), Vec::new());
    };
    if let Some(screen) = &screen {
        let event = GrabTakeEvent {
            rect: css_rect(&picture_of, screen),
            around: Some(css_rect(&whole, screen)),
            picture: Some(handoff::offer(ctx, Picture::Png(shot.clone()))),
            item: None,
            origin_x: throws::seat_x(&ctx.displays(), screen.id),
        };
        overlay::send(ctx, screen.id, "grab-take", event).await;
    }
    let png = if whole == picture_of {
        Some(shot)
    } else {
        let cut = tokio::task::spawn_blocking(move || grab::cut_out(&shot, whole, picture_of));
        cut.await.ok().flatten().map(Arc::new)
    };
    match png {
        Some(png) => (vec![png_item("screenshot.png", &png)], vec![Source::Memory(png)]),
        None => (Vec::new(), Vec::new()),
    }
}

/// A link or a file that was grabbed: a sheet of it comes off the screen
/// where it was.
async fn lift(ctx: &Shared, rect: &PxRect, item: Item, source: Source) -> (Vec<Item>, Vec<Source>) {
    let (items, sources) = (vec![item], vec![source]);
    if let Some(screen) = screen_under(ctx, rect) {
        let item = lifted(ctx, &items, &sources).pop();
        let origin_x = throws::seat_x(&ctx.displays(), screen.id);
        let event = GrabTakeEvent { rect: css_rect(rect, &screen), around: None, picture: None, item, origin_x };
        overlay::send(ctx, screen.id, "grab-take", event).await;
    }
    (items, sources)
}

/// Removes a grab's marks from the overlays. With `wait`, returns only once
/// every page has painted without them (or half a second has passed).
async fn wipe_grab_marks(ctx: &Shared, displays: &[u32], wait: bool) {
    let mut waiting = Vec::new();
    for display in displays {
        let request = ctx.next_clear.fetch_add(1, Ordering::Relaxed);
        if wait {
            let (done, cleared) = tokio::sync::oneshot::channel();
            lock(&ctx.grab_cleared).insert(request, done);
            waiting.push((request, cleared));
        }
        overlay::send(ctx, *display, "grab-clear", GrabClearEvent { request }).await;
    }
    if waiting.is_empty() {
        return;
    }
    let requests: Vec<u64> = waiting.iter().map(|(request, _)| *request).collect();
    let all_cleared = async {
        for (_, cleared) in waiting {
            let _ = cleared.await;
        }
    };
    if tokio::time::timeout(Duration::from_millis(500), all_cleared).await.is_err() {
        let mut pending = lock(&ctx.grab_cleared);
        for request in &requests {
            pending.remove(request);
        }
    }
    // The page has painted; give the compositor one more frame to show it.
    tokio::time::sleep(Duration::from_millis(40)).await;
}

/// The display a rectangle is on: the one its middle is on, or failing that
/// the nearest.
fn screen_under(ctx: &Shared, r: &PxRect) -> Option<Display> {
    let middle = Point { x: (r.left + r.right) as f64 / 2.0, y: (r.top + r.bottom) as f64 / 2.0 };
    let all = ctx.displays();
    let landing = displays::resolve(Some(middle), &all)?;
    all.into_iter().find(|d| d.id == landing.display)
}

fn display_rect(d: &Display) -> PxRect {
    PxRect { left: d.x, top: d.y, right: d.x + d.width as i32, bottom: d.y + d.height as i32 }
}

/// A box from the phone as whole pixels, whichever corner it was drawn
/// from. `None` when it is too small to have been meant.
fn px_rect(r: Rect) -> Option<PxRect> {
    if ![r.x, r.y, r.width, r.height].iter().all(|v| v.is_finite()) {
        return None;
    }
    let (left, right) = (r.x.min(r.x + r.width), r.x.max(r.x + r.width));
    let (top, bottom) = (r.y.min(r.y + r.height), r.y.max(r.y + r.height));
    let rect = PxRect {
        left: left.round() as i32,
        top: top.round() as i32,
        right: right.round() as i32,
        bottom: bottom.round() as i32,
    };
    (rect.width() >= SMALLEST_BOX && rect.height() >= SMALLEST_BOX).then_some(rect)
}

/// Desktop pixels to the CSS pixels of one display's overlay.
fn css_rect(r: &PxRect, d: &Display) -> overlay::CssRect {
    overlay::CssRect {
        x: (r.left - d.x) as f64 / d.scale,
        y: (r.top - d.y) as f64 / d.scale,
        width: r.width() as f64 / d.scale,
        height: r.height() as f64 / d.scale,
    }
}

/// Sends items to the phone: `clip`, then each blob, then `clip_end`.
async fn send_items(out: &OutTx, id: &str, items: Vec<Item>, sources: Vec<Source>) -> anyhow::Result<()> {
    let sizes: Vec<Option<u64>> = items.iter().map(Item::blob_size).collect();
    send(out, Out::Msg(ServerMsg::Clip { id: id.to_string(), items })).await?;

    for (index, (source, size)) in sources.into_iter().zip(sizes).enumerate() {
        let Some(size) = size else {
            continue;
        };
        let mut hasher = Sha256::new();
        match source {
            Source::Inline => continue,
            Source::Memory(bytes) => {
                for chunk in bytes.chunks(CHUNK_SIZE) {
                    hasher.update(chunk);
                    send(out, Out::Bytes(Bytes::copy_from_slice(chunk))).await?;
                }
            }
            Source::File(path) => {
                // Exactly `size` bytes were promised, so exactly that many
                // are sent even if the file grew in the meantime.
                let mut file = tokio::fs::File::open(&path).await?;
                let mut left = size;
                let mut buffer = vec![0u8; CHUNK_SIZE];
                while left > 0 {
                    let want = (left as usize).min(CHUNK_SIZE);
                    let read = file.read(&mut buffer[..want]).await?;
                    if read == 0 {
                        anyhow::bail!("{} shrank while it was being sent", path.display());
                    }
                    hasher.update(&buffer[..read]);
                    send(out, Out::Bytes(Bytes::copy_from_slice(&buffer[..read]))).await?;
                    left -= read as u64;
                }
            }
        }
        let sha256 = hex::encode(hasher.finalize());
        send(out, Out::Msg(ServerMsg::ClipItemEnd { id: id.to_string(), index, sha256 })).await?;
    }

    send(out, Out::Msg(ServerMsg::ClipEnd { id: id.to_string() })).await
}

async fn send(out: &OutTx, item: Out) -> anyhow::Result<()> {
    out.send(item).await.map_err(|_| anyhow::anyhow!("the phone disconnected"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_small_thing_stays_outlined_until_the_marker_is_clearly_elsewhere() {
        let link = |url: &str, top: i32| Target {
            what: What::Link { url: url.into() },
            rect: PxRect { left: 100, top, right: 300, bottom: top + 20 },
            label: url.into(),
        };
        let page = Target { what: What::Window, rect: PxRect { left: 0, top: 0, right: 900, bottom: 900 }, label: "page".into() };
        let now = Instant::now();
        let held = Outlined { target: link("one", 100), found: now, shown: now };
        let next = |found: &Target, x: i32, y: i32| hold_or_take(Some(&held), found.clone(), x, y, 40.0).0.label;

        // Off it, but not by much. Then by too much.
        assert_eq!(next(&page, 200, 165), "one");
        assert_eq!(next(&page, 200, 180), "page");
        // Between two links it stays on the first until the second is clearly nearer.
        let second = link("two", 160);
        assert_eq!(next(&second, 200, 142), "one");
        assert_eq!(next(&second, 200, 150), "two");
        // What is exactly under the marker always counts.
        assert_eq!(next(&link("inside", 110), 200, 115), "inside");
        // It has not been there for a while: the page was scrolled.
        let old = Outlined { target: link("one", 100), found: now - HELD_FOR, shown: now };
        assert_eq!(hold_or_take(Some(&old), page.clone(), 200, 110, 40.0), (page, true));
    }

    #[test]
    fn letting_go_takes_what_was_outlined() {
        let link = Target {
            what: What::Link { url: "one".into() },
            rect: PxRect { left: 100, top: 100, right: 300, bottom: 120 },
            label: "one".into(),
        };
        let held = |shown| Outlined { target: link.clone(), found: shown, shown };
        let now = Instant::now();
        // The phone reports where it was a moment ago, still on its way there.
        assert_eq!(chosen(held(now), (200, 300), Some((200, 130)), 40.0), Some(link.clone()));
        // Or the thumb coming up kicked the marker off it.
        assert_eq!(chosen(held(now), (200, 110), Some((200, 300)), 40.0), Some(link.clone()));
        assert_eq!(chosen(held(now), (200, 300), Some((200, 300)), 40.0), None);
        assert_eq!(chosen(held(now - TARGET_FRESH), (200, 110), Some((200, 110)), 40.0), None);
    }

    #[test]
    fn a_box_can_be_drawn_from_any_corner() {
        let drawn = px_rect(Rect { x: 700.0, y: 300.0, width: -200.0, height: 100.4 }).unwrap();
        assert_eq!(drawn, PxRect { left: 500, top: 300, right: 700, bottom: 400 });
        assert_eq!(px_rect(Rect { x: 0.0, y: 0.0, width: 5.0, height: 400.0 }), None);
        assert_eq!(px_rect(Rect { x: f64::NAN, y: 0.0, width: 50.0, height: 50.0 }), None);
    }

    #[test]
    fn overlay_coordinates_follow_the_display() {
        let d = Display { id: 0, x: -1920, y: 0, width: 1920, height: 1080, scale: 1.5, primary: false };
        let css = css_rect(&PxRect { left: -960, top: 540, right: -660, bottom: 690 }, &d);
        assert_eq!((css.x, css.y, css.width, css.height), (640.0, 360.0, 200.0, 100.0));
    }

    #[test]
    fn text_becomes_the_right_kind_of_item() {
        assert_eq!(text_item("https://example.com/a".into()).0, vec![Item::Url { url: "https://example.com/a".into() }]);
        assert_eq!(text_item("two words".into()).0, vec![Item::Text { text: "two words".into() }]);
        let (items, _) = text_item("x".repeat(MAX_TEXT_FRAME));
        assert!(matches!(items[0], Item::File { .. }));
    }
}
