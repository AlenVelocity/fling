//! The WebSocket side: one task per phone connection, following PROTOCOL.md.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use futures_util::{SinkExt, StreamExt};
use serde::Serialize;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc;
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::{Bytes, Message};

use crate::protocol::*;
use crate::state::{lock, ActivePairing, ConnectedPhone, Out, OutTx, Shared, Stored};
use crate::grab::{self, PxRect, Target, What};
use crate::{clipboard, displays, overlay, pairing, storage, throws, ui};

/// While the Grab button is held, the PC looks under the marker this often.
/// The marker itself moves with every `grab_aim`.
const PROBE_EVERY: Duration = Duration::from_millis(110);
/// A link, file or picture stays outlined until the marker is this many
/// pixels outside it, so a hand that shakes a little does not lose it.
const STICKY_PX: i32 = 14;
/// On release, the outlined thing is taken if it was seen this recently.
const TARGET_FRESH: Duration = Duration::from_millis(700);
/// A drawn box smaller than this on either side is a slip of the thumb.
const SMALLEST_BOX: i32 = 12;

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
                Out::Close => break,
            };
            if sent.is_err() {
                break;
            }
        }
        let _ = sink.close().await;
    });

    let mut session = Session::new(ctx, conn, out.clone());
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
        let frame = match tokio::time::timeout(silence, source.next()).await {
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
    out: OutTx,
    nonce: String,
    /// Set once the phone has paired or authenticated.
    phone: Option<String>,
    auth_failures: u32,
    blob: Option<Blob>,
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
    /// Displays showing this phone's grab marker, outline or box.
    displays: Vec<u32>,
    /// Raised when the grab ends, so a look that finishes late is dropped.
    generation: u64,
    looking: bool,
    looked_at: Option<Instant>,
    /// What is outlined, and when it was last confirmed.
    target: Option<(Target, Instant)>,
    /// The last `grab_target` the phone was sent.
    told: Option<(&'static str, String)>,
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
}

#[derive(Clone, Serialize)]
struct CalibrateEvent {
    on: bool,
}

impl Session {
    fn new(ctx: Shared, conn: u64, out: OutTx) -> Self {
        Session {
            ctx,
            conn,
            out,
            nonce: pairing::new_nonce(),
            phone: None,
            auth_failures: 0,
            blob: None,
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
            ClientMsg::ThrowEnd { id, sha256 } => self.throw_end(&id, &sha256).await,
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
                        self.send(ServerMsg::AuthOk { displays }).await;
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
                self.start_pairing(device_id, device_name).await;
                true
            }

            ClientMsg::PairConfirm { code } => self.confirm_pairing(&code).await,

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
                ctx.refresh_ui();
                ui::hide_main(&ctx);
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
                let device = lock(&self.ctx.store).add(&device_id, &device_name);
                eprintln!("[fling] #{} paired with {device_name}", self.conn);
                *lock(&self.ctx.just_paired) = Some(device_name.clone());
                let displays = self.enter(&device_id, &device_name).await;
                self.send(ServerMsg::PairOk { token: device.token, displays }).await;
                ui::celebrate_pairing(&self.ctx);
                true
            }
            Outcome::Wrong(left) => {
                self.send(ServerMsg::PairFailed { reason: "wrong_code", attempts_left: Some(left) }).await;
                true
            }
            Outcome::TooMany => {
                self.send(ServerMsg::PairFailed { reason: "too_many_attempts", attempts_left: Some(0) }).await;
                self.ctx.refresh_ui();
                ui::hide_main(&self.ctx);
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
            ConnectedPhone { device_id: device_id.to_string(), out: self.out.clone() },
        );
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
            overlay::send(&self.ctx, l.display, "aim", AimEvent { x: l.local.x, y: l.local.y }).await;
        }
    }

    async fn calibrate(&mut self, display: Option<u32>) {
        if let Some(previous) = self.calibrating.take() {
            overlay::send(&self.ctx, previous, "calibrate", CalibrateEvent { on: false }).await;
        }
        let Some(display) = display else {
            return;
        };
        let known = sync_displays(&self.ctx, None).await.iter().any(|d| d.id == display);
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
            Item::Image { name, .. } | Item::File { name, .. } if name.trim().is_empty() => Some("name is required"),
            _ => None,
        };
        if let Some(problem) = problem {
            self.send(ServerMsg::throw_err(&id, "bad_request", problem)).await;
            return;
        }
        if item.blob_size().is_some() && self.blob.is_some() {
            self.send(ServerMsg::throw_err(&id, "busy", "finish the open transfer first")).await;
            return;
        }

        sync_displays(&self.ctx, None).await;
        // The marker has done its job once the throw is on its way.
        self.aim(None).await;

        let blob_info = match &item {
            Item::Image { name, size, .. } => Some((storage::safe_name(name), *size, true)),
            Item::File { name, size, .. } => Some((storage::safe_name(name), *size, false)),
            _ => None,
        };

        let Some(key) = throws::begin(&self.ctx, self.conn, self.out.clone(), &id, item, aim, speed).await else {
            self.send(ServerMsg::throw_err(&id, "io", "the PC has no display to land on")).await;
            return;
        };

        let Some((name, size, is_image)) = blob_info else {
            return; // text and links finish when their card lands
        };

        let part = storage::part_path(&self.ctx.fling_dir);
        let opened = async {
            tokio::fs::create_dir_all(&self.ctx.fling_dir).await?;
            tokio::fs::File::create(&part).await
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
                        if blob.last_progress.elapsed() >= Duration::from_millis(80) {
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
            tokio::task::spawn_blocking(move || {
                let target = storage::free_path(&dir, &name);
                std::fs::rename(&part, &target).map(|_| target)
            })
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

    async fn throw_cancel(&mut self, id: &str) {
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
        sync_displays(&self.ctx, None).await;
        self.aim(None).await;

        if let Some(landing) = displays::resolve(aim, &self.ctx.displays()) {
            overlay::send(&self.ctx, landing.display, "liftoff", AimEvent { x: landing.local.x, y: landing.local.y })
                .await;
        }

        // Streaming a large file must not block this connection's reader.
        let (ctx, out, pulling) = (self.ctx.clone(), self.out.clone(), self.pulling.clone());
        let conn = self.conn;
        tokio::spawn(async move {
            let (items, sources) = pull_content(&ctx).await;
            if let Err(e) = send_items(&out, &id, items, sources).await {
                // A blob could not be finished. PROTOCOL.md has no way to say
                // so mid-stream, so the connection ends and the phone retries.
                eprintln!("[fling] #{conn} pull {id} failed: {e}");
                let _ = out.send(Out::Close).await;
            }
            pulling.store(false, Ordering::Release);
        });
    }

    // ----- section 4: grab -----------------------------------------------

    /// The Grab button is held: move the marker, and now and then look at
    /// what is under it.
    async fn grab_aim(&mut self, at: Point, region: Option<Rect>) {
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
        let dropped: Vec<u32> = {
            let mut marks = lock(&self.grab);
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
                marks.target = None;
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

        let generation = {
            let mut marks = lock(&self.grab);
            let due = !marks.looking && marks.looked_at.is_none_or(|at| at.elapsed() >= PROBE_EVERY);
            if !due {
                return;
            }
            marks.looking = true;
            marks.looked_at = Some(Instant::now());
            marks.generation
        };
        let Some(screen) = all.iter().find(|d| d.id == landing.display).cloned() else {
            lock(&self.grab).looking = false;
            return;
        };
        // Asking another app can take a while. It must not hold up the
        // marker, so it runs beside this connection's reader.
        let (ctx, marks, out) = (self.ctx.clone(), self.grab.clone(), self.out.clone());
        let (x, y) = (landing.desktop.x.round() as i32, landing.desktop.y.round() as i32);
        tokio::spawn(async move {
            let found = ctx.prober.at(x, y, display_rect(&screen)).await;
            let (target, news) = {
                let mut marks = lock(&marks);
                marks.looking = false;
                if marks.generation != generation {
                    return;
                }
                let Some(found) = found else {
                    return;
                };
                // Stay on a small thing while the marker is still about on it.
                let target = match &marks.target {
                    Some((held, _))
                        if held.what.is_specific()
                            && !found.what.is_specific()
                            && held.rect.grown(STICKY_PX).contains(x, y) =>
                    {
                        held.clone()
                    }
                    _ => found,
                };
                marks.target = Some((target.clone(), Instant::now()));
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
        std::mem::take(&mut marks.displays)
    }

    /// The button was released: take what is outlined, or the drawn box.
    async fn grab(&mut self, id: String, aim: Option<Point>, region: Option<Rect>) {
        if self.pulling.swap(true, Ordering::AcqRel) {
            self.send(ServerMsg::Error { code: "busy", message: "a pull is already running".into() }).await;
            return;
        }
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
        let outlined = lock(&self.grab).target.clone().and_then(|(target, seen)| {
            (seen.elapsed() < TARGET_FRESH && target.rect.grown(STICKY_PX).contains(x, y)).then_some(target)
        });
        let marked = self.end_grab_marks();

        let (ctx, out, pulling) = (self.ctx.clone(), self.out.clone(), self.pulling.clone());
        let conn = self.conn;
        tokio::spawn(async move {
            let target = match region.and_then(px_rect) {
                Some(rect) => Target { what: What::Region, rect, label: String::new() },
                None => match outlined {
                    Some(target) => target,
                    None => {
                        let looked = tokio::time::timeout(Duration::from_secs(2), ctx.prober.at(x, y, display_rect(&screen)));
                        looked.await.ok().flatten().unwrap_or(Target {
                            what: What::Screen,
                            rect: display_rect(&screen),
                            label: String::new(),
                        })
                    }
                },
            };
            eprintln!("[fling] #{conn} grab {id}: {} at {x},{y}", target.what.kind());

            let (items, sources) = take(&ctx, &target, &marked).await;
            if !items.is_empty() {
                overlay::send(&ctx, screen.id, "grab-take", css_rect(&target.rect, &screen)).await;
            }
            if let Err(e) = send_items(&out, &id, items, sources).await {
                eprintln!("[fling] #{conn} grab {id} failed: {e}");
                let _ = out.send(Out::Close).await;
            }
            pulling.store(false, Ordering::Release);
        });
    }

    // ----- end of the connection ------------------------------------------

    async fn cleanup(&mut self) {
        if let Some(mut blob) = self.blob.take() {
            if !blob.failed {
                self.fail_blob(&mut blob, "cancelled", "the phone disconnected".into(), "The phone disconnected").await;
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

/// Re-reads the monitors. When the layout changed, the overlays are rebuilt
/// and every other connected phone is told (PROTOCOL.md `displays`).
pub async fn sync_displays(ctx: &Shared, except: Option<u64>) -> Vec<Display> {
    let fresh = displays::enumerate(&ctx.app);
    let changed = {
        let mut cached = lock(&ctx.displays);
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
        let others: Vec<OutTx> = lock(&ctx.phones)
            .iter()
            .filter(|(conn, _)| Some(**conn) != except)
            .map(|(_, phone)| phone.out.clone())
            .collect();
        for out in others {
            let _ = out.send(Out::Msg(ServerMsg::Displays { displays: fresh.clone() })).await;
        }
    }
    fresh
}

/// Where a pulled item's bytes come from.
enum Source {
    Inline,
    File(PathBuf),
    Memory(Vec<u8>),
}

/// What a pull brings back: the clipboard, or the text selected on the PC.
///
/// A fresh copy always wins. When the clipboard has not changed since the
/// last pull, the phone already has it, so text that is selected in the app
/// with the keyboard comes instead. That is what lets "select, then yank"
/// work without copying first.
async fn pull_content(ctx: &Shared) -> (Vec<Item>, Vec<Source>) {
    let sequence = grab::clipboard_sequence();
    let copied_since = ctx.pulled_clipboard.swap(sequence, Ordering::AcqRel) != sequence;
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
            items.push(Item::Image { name: "clipboard.png".into(), mime: "image/png".into(), size: png.len() as u64 });
            sources.push(Source::Memory(png));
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
        let item = Item::File { name: "clipboard.txt".into(), mime: "text/plain".into(), size: bytes.len() as u64 };
        (vec![item], vec![Source::Memory(bytes)])
    } else {
        (vec![Item::Text { text }], vec![Source::Inline])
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
    let item = if mime.starts_with("image/") { Item::Image { name, mime, size } } else { Item::File { name, mime, size } };
    Some((item, Source::File(path)))
}

/// Turns a grab's target into what goes to the phone. `marked` are the
/// displays whose overlays still show the grab's marks.
async fn take(ctx: &Shared, target: &Target, marked: &[u32]) -> (Vec<Item>, Vec<Source>) {
    let picture_of = match &target.what {
        What::Link { url } => {
            wipe_grab_marks(ctx, marked, false).await;
            return (vec![Item::Url { url: url.clone() }], vec![Source::Inline]);
        }
        What::File { name, window, window_rect } => {
            let path = tokio::time::timeout(Duration::from_secs(2), ctx.prober.file_path(*window, name.clone()));
            if let Some(found) = path.await.ok().flatten() {
                if let Some((item, source)) = file_item(found).await {
                    wipe_grab_marks(ctx, marked, false).await;
                    return (vec![item], vec![source]);
                }
            }
            // A folder, or something Explorer shows that is not a file on
            // disk. The window it is in is the next best thing.
            *window_rect
        }
        What::Image | What::Window | What::Screen | What::Region => target.rect,
    };

    // The marker and the outline must be off the screen before it is
    // photographed.
    wipe_grab_marks(ctx, marked, true).await;
    let scale = scale_at(ctx, &picture_of);
    let png = tokio::task::spawn_blocking(move || grab::capture(picture_of, scale)).await.ok().flatten();
    match png {
        Some(png) => (
            vec![Item::Image { name: "screenshot.png".into(), mime: "image/png".into(), size: png.len() as u64 }],
            vec![Source::Memory(png)],
        ),
        None => (Vec::new(), Vec::new()),
    }
}

/// Removes a grab's marks from the overlays. With `wait`, returns only once
/// every page has painted without them (or half a second has passed).
async fn wipe_grab_marks(ctx: &Shared, displays: &[u32], wait: bool) {
    let mut waiting = Vec::new();
    for display in displays {
        let request = ctx.next_clear.fetch_add(1, Ordering::Relaxed);
        let (done, cleared) = tokio::sync::oneshot::channel();
        lock(&ctx.grab_cleared).insert(request, done);
        overlay::send(ctx, *display, "grab-clear", GrabClearEvent { request }).await;
        waiting.push((request, cleared));
    }
    if !wait || waiting.is_empty() {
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

/// The scale factor of the display a rectangle is on (the one its middle
/// is on, or failing that the nearest).
fn scale_at(ctx: &Shared, r: &PxRect) -> f64 {
    let middle = Point { x: (r.left + r.right) as f64 / 2.0, y: (r.top + r.bottom) as f64 / 2.0 };
    let all = ctx.displays();
    displays::resolve(Some(middle), &all)
        .and_then(|landing| all.iter().find(|d| d.id == landing.display).map(|d| d.scale))
        .unwrap_or(1.0)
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
