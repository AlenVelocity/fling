//! Everything the running app shares between the network side, the windows
//! and the tray.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use serde::Serialize;
use tauri::{AppHandle, Emitter};
use tokio::sync::{mpsc, oneshot, Notify};
use tokio::task::AbortHandle;
use tokio_tungstenite::tungstenite::Bytes;

use crate::displays::Landing;
use crate::overlay::Overlays;
use crate::pairing::{Knocks, PairStore};
use crate::protocol::{Display, Item, ServerMsg};
use crate::settings::{LandingStyle, Settings};
use crate::update::UiUpdate;

/// Something for a connection's writer task to put on the wire.
#[derive(Debug)]
pub enum Out {
    Msg(ServerMsg),
    Bytes(Bytes),
    /// Everything a pull or a grab brings is before this.
    Sent(#[allow(dead_code)] Work),
    /// Flush what is queued, then close the socket.
    Close,
}

pub type OutTx = mpsc::Sender<Out>;

/// Something a phone asked for is under way for as long as this is around.
#[derive(Debug)]
pub struct Work(Arc<AtomicUsize>);

impl Work {
    pub async fn begin(ctx: &Ctx) -> Self {
        ctx.at_work.fetch_add(1, Ordering::SeqCst);
        let work = Work(ctx.at_work.clone());
        // Fling is about to start again. Either it sees this and stays (`Ctx::leave`),
        // or this never begins, the line goes, and the phone still has everything.
        while ctx.leaving.load(Ordering::SeqCst) {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        work
    }
}

impl Drop for Work {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// A phone that has paired or authenticated on a live connection.
#[derive(Debug, Clone)]
pub struct ConnectedPhone {
    pub device_id: String,
    pub out: OutTx,
    pub line: Line,
}

/// The two halves of a live connection.
#[derive(Debug, Clone)]
pub struct Line {
    pub cut: Arc<Notify>,
    pub writer: AbortHandle,
}

impl Line {
    /// Ends it now. Nothing more is read, and what is queued for the phone does not
    /// go out.
    pub fn cut(&self) {
        self.cut.notify_one();
        self.writer.abort();
    }
}

/// The one pairing request that may be showing its code.
#[derive(Debug, Clone)]
pub struct ActivePairing {
    pub conn: u64,
    pub code: String,
    pub device_id: String,
    pub device_name: String,
    pub attempts_left: u32,
    pub expires_at: Instant,
    pub out: OutTx,
}

/// How a blob ended up, kept until its card has landed.
#[derive(Debug, Clone)]
pub enum Stored {
    Saved { path: PathBuf },
    Failed { message: String },
}

/// A throw between its arrival and the end of its landing.
#[derive(Debug)]
pub struct ThrowState {
    pub out: OutTx,
    /// The phone's own id for this throw.
    pub id: String,
    pub item: Item,
    pub landing: Landing,
    /// Where it lies on that display's overlay, in CSS pixels, once it does.
    pub rect: Option<crate::overlay::CssRect>,
    pub landed: bool,
    pub stored: Option<Stored>,
}

pub struct Ctx {
    pub app: AppHandle,
    pub server_name: String,
    pub fling_dir: PathBuf,
    pub port: AtomicU16,
    pub store: Mutex<PairStore>,
    pub settings: Mutex<Settings>,
    pub pairing: Mutex<Option<ActivePairing>>,
    pub phones: Mutex<HashMap<u64, ConnectedPhone>>,
    pub throws: Mutex<HashMap<String, ThrowState>>,
    /// How many pulls and grabs are on their way to a phone, and throws that are not in
    /// `throws` yet.
    pub at_work: Arc<AtomicUsize>,
    /// Fling is about to start again, so nothing may begin.
    pub leaving: AtomicBool,
    pub knocks: Mutex<Knocks>,
    pub displays: Mutex<Vec<Display>>,
    pub overlays: Overlays,
    pub next_conn: AtomicU64,
    pub next_preview: AtomicU64,
    pub quitting: AtomicBool,
    /// Set while the window shows "Linked" right after a pairing.
    pub just_paired: Mutex<Option<String>>,
    /// The picture each open preview window shows, by window label.
    pub previews: Mutex<HashMap<String, crate::preview::Preview>>,
    /// Fired when a preview window's picture has been decoded (`true`) or
    /// turned out to be something the window cannot show (`false`).
    pub preview_ready: Mutex<HashMap<String, oneshot::Sender<bool>>>,
    /// The mDNS announcement. Dropped on quit so phones see the PC leave.
    pub advert: Mutex<Option<crate::discovery::Advert>>,
    /// When the window last hid itself because it lost focus.
    pub main_hidden_at: Mutex<Option<Instant>>,
    /// Asks other apps what is on screen, for grabs and for selected text.
    pub prober: crate::grab::Prober,
    /// The clipboard's change counter at the last pull. While it has not
    /// moved, the clipboard holds nothing the phone has not already had.
    pub pulled_clipboard: AtomicU32,
    /// Overlay pages that were asked to wipe their grab marks before a
    /// screenshot, by request number, waiting for each to say it has.
    pub grab_cleared: Mutex<HashMap<u64, oneshot::Sender<()>>>,
    pub next_clear: AtomicU64,
    /// Pictures the overlay pages may ask for.
    pub handoff: crate::handoff::Handoff,
}

pub type Shared = Arc<Ctx>;

/// A poisoned lock only means another task panicked mid-update. The data is
/// plain values, so carrying on is better than taking the whole app down.
pub fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

impl Ctx {
    pub fn displays(&self) -> Vec<Display> {
        lock(&self.displays).clone()
    }

    /// Somebody is in the middle of something that ends with Fling.
    #[cfg_attr(not(target_os = "macos"), allow(dead_code))]
    pub fn busy(&self) -> bool {
        self.at_work.load(Ordering::SeqCst) > 0 || !lock(&self.throws).is_empty() || lock(&self.pairing).is_some()
    }

    /// Whether Fling can go now. If so, nothing begins any more.
    #[cfg_attr(not(target_os = "macos"), allow(dead_code))]
    pub fn leave(&self) -> bool {
        self.leaving.store(true, Ordering::SeqCst);
        let free = !self.busy();
        if !free {
            self.leaving.store(false, Ordering::SeqCst);
        }
        free
    }

    pub fn port(&self) -> u16 {
        self.port.load(Ordering::Relaxed)
    }

    /// What the window shows. Built fresh each time something changes.
    pub fn ui_state(&self) -> UiState {
        let connected: Vec<String> = lock(&self.phones).values().map(|p| p.device_id.clone()).collect();
        let phones = lock(&self.store)
            .devices
            .iter()
            .map(|d| UiPhone {
                id: d.id.clone(),
                name: d.name.clone(),
                connected: connected.contains(&d.id),
            })
            .collect();
        let pairing = lock(&self.pairing).as_ref().map(|p| UiPairing {
            code: p.code.clone(),
            device_name: p.device_name.clone(),
            seconds_left: p.expires_at.saturating_duration_since(Instant::now()).as_secs(),
        });
        let address = local_ip_address::local_ip()
            .map(|ip| format!("{ip}:{}", self.port()))
            .unwrap_or_else(|_| format!("port {}", self.port()));
        // Read before the struct is written: a lock taken in there is held to its end.
        let dark = lock(&self.settings).dark;
        let update = crate::update::ui(self);

        UiState {
            server_name: self.server_name.clone(),
            address,
            phones,
            pairing,
            just_paired: lock(&self.just_paired).clone(),
            landing: self.landing(),
            dark,
            version: crate::update::mine(self),
            update,
        }
    }

    pub fn landing(&self) -> LandingStyle {
        lock(&self.settings).landing
    }

    /// Changes how throws arrive and tells everyone who shows it: this
    /// computer's window and every phone.
    pub async fn set_landing(&self, landing: LandingStyle) {
        if !lock(&self.settings).set_landing(landing) {
            return;
        }
        self.refresh_ui();
        let phones: Vec<OutTx> = lock(&self.phones).values().map(|p| p.out.clone()).collect();
        for out in phones {
            let _ = out.send(Out::Msg(ServerMsg::Landing { landing })).await;
        }
    }

    /// Pushes the current state to the window.
    pub fn refresh_ui(&self) {
        let _ = self.app.emit_to("main", "state", self.ui_state());
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct UiState {
    pub server_name: String,
    pub address: String,
    pub phones: Vec<UiPhone>,
    pub pairing: Option<UiPairing>,
    pub just_paired: Option<String>,
    pub landing: LandingStyle,
    pub dark: bool,
    pub version: String,
    pub update: Option<UiUpdate>,
}

#[derive(Debug, Clone, Serialize)]
pub struct UiPhone {
    pub id: String,
    pub name: String,
    pub connected: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct UiPairing {
    pub code: String,
    pub device_name: String,
    pub seconds_left: u64,
}
