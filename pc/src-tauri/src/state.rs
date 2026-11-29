//! Everything the running app shares between the network side, the windows
//! and the tray.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Instant;

use serde::Serialize;
use tauri::{AppHandle, Emitter};
use tokio::sync::{mpsc, oneshot};
use tokio_tungstenite::tungstenite::Bytes;

use crate::displays::Landing;
use crate::overlay::Overlays;
use crate::pairing::PairStore;
use crate::protocol::{Display, Item, ServerMsg};

/// Something for a connection's writer task to put on the wire.
#[derive(Debug)]
pub enum Out {
    Msg(ServerMsg),
    Bytes(Bytes),
    /// Flush what is queued, then close the socket.
    Close,
}

pub type OutTx = mpsc::Sender<Out>;

/// A phone that has paired or authenticated on a live connection.
#[derive(Debug, Clone)]
pub struct ConnectedPhone {
    pub device_id: String,
    pub out: OutTx,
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
    pub landed: bool,
    pub stored: Option<Stored>,
}

pub struct Ctx {
    pub app: AppHandle,
    pub server_name: String,
    pub fling_dir: PathBuf,
    pub port: AtomicU16,
    pub store: Mutex<PairStore>,
    pub pairing: Mutex<Option<ActivePairing>>,
    pub phones: Mutex<HashMap<u64, ConnectedPhone>>,
    pub throws: Mutex<HashMap<String, ThrowState>>,
    pub displays: Mutex<Vec<Display>>,
    pub overlays: Overlays,
    pub next_conn: AtomicU64,
    pub next_preview: AtomicU64,
    pub quitting: AtomicBool,
    /// Set while the window shows "Linked" right after a pairing.
    pub just_paired: Mutex<Option<String>>,
    /// The picture each open preview window shows, by window label.
    pub previews: Mutex<HashMap<String, PathBuf>>,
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

        UiState {
            server_name: self.server_name.clone(),
            address,
            phones,
            pairing,
            just_paired: lock(&self.just_paired).clone(),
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
