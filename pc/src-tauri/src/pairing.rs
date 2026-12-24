//! Who is allowed to connect: the paired-device file, codes, tokens, proofs.

use std::collections::HashMap;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use hmac::{Hmac, KeyInit, Mac};
use serde::{Deserialize, Serialize};
use sha2::Sha256;

use crate::storage;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairedDevice {
    pub id: String,
    pub name: String,
    pub token: String,
    pub paired_at: u64,
}

/// `paired.json` in the app's data folder.
#[derive(Debug, Default, Serialize, Deserialize)]
pub struct PairStore {
    pub server_id: String,
    #[serde(default)]
    pub devices: Vec<PairedDevice>,
    #[serde(skip)]
    path: PathBuf,
}

impl PairStore {
    /// Reads the file, or starts a new store with a fresh `server_id`.
    pub fn load(dir: &Path) -> Self {
        let path = dir.join("paired.json");
        let read = match std::fs::read_to_string(&path) {
            Ok(text) => serde_json::from_str(&text).map_err(std::io::Error::from),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(PairStore::default()),
            Err(e) => Err(e),
        };
        let mut store = read.unwrap_or_else(|e| {
            // Every phone has to pair again. What it was stays, for whoever wants to
            // know why.
            eprintln!("[fling] could not read {}: {e}", path.display());
            let _ = std::fs::rename(&path, dir.join("paired-broken.json"));
            PairStore::default()
        });
        store.path = path;
        if store.server_id.is_empty() {
            store.server_id = random_hex(4);
            store.save_or_say();
        }
        store
    }

    fn save(&self) -> std::io::Result<()> {
        storage::replace(&self.path, &serde_json::to_string_pretty(self)?)
    }

    fn save_or_say(&self) {
        if let Err(e) = self.save() {
            eprintln!("[fling] could not save {}: {e}", self.path.display());
        }
    }

    pub fn find(&self, device_id: &str) -> Option<&PairedDevice> {
        self.devices.iter().find(|d| d.id == device_id)
    }

    /// Stores a device under a new token, replacing an older pairing of the
    /// same device. One that cannot be saved is not paired: it would be gone after the
    /// next start.
    pub fn add(&mut self, id: &str, name: &str) -> std::io::Result<PairedDevice> {
        let before = self.devices.clone();
        self.devices.retain(|d| d.id != id);
        let device = PairedDevice {
            id: id.to_string(),
            name: name.to_string(),
            token: random_hex(32),
            paired_at: SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(0),
        };
        self.devices.push(device.clone());
        self.save().inspect_err(|_| self.devices = before)?;
        Ok(device)
    }

    /// A phone whose token could not be taken out of the file is not forgotten: it
    /// would be back after the next start. So it stays on the list then.
    pub fn forget(&mut self, id: &str) -> std::io::Result<()> {
        let before = self.devices.clone();
        self.devices.retain(|d| d.id != id);
        if self.devices.len() == before.len() {
            return Ok(());
        }
        self.save().inspect_err(|_| self.devices = before)
    }
}

/// How often anybody has asked for a code. Every time the window comes up, so one
/// that asks over and over is not listened to for a while.
#[derive(Debug, Default)]
pub struct Knocks(HashMap<IpAddr, Vec<Instant>>);

impl Knocks {
    const MOST: usize = 10;
    const WITHIN: Duration = Duration::from_secs(60);

    pub fn hear(&mut self, who: IpAddr, now: Instant) -> bool {
        self.0.retain(|_, times| {
            times.retain(|at| now.duration_since(*at) < Self::WITHIN);
            !times.is_empty()
        });
        let times = self.0.entry(who).or_default();
        if times.len() >= Self::MOST {
            return false;
        }
        times.push(now);
        true
    }
}

/// `bytes` random bytes as lowercase hex, from the thread's CSPRNG.
pub fn random_hex(bytes: usize) -> String {
    let mut buf = vec![0u8; bytes];
    rand::fill(&mut buf[..]);
    hex::encode(buf)
}

pub fn new_nonce() -> String {
    random_hex(16)
}

/// Six digits, leading zeros kept.
pub fn new_code() -> String {
    // Debug builds accept a fixed code so the test client can pair unattended.
    #[cfg(debug_assertions)]
    if let Ok(code) = std::env::var("FLING_TEST_PAIR_CODE") {
        if code.len() == 6 && code.bytes().all(|b| b.is_ascii_digit()) {
            return code;
        }
    }
    format!("{:06}", rand::random_range(0..1_000_000u32))
}

/// What the phone computes. The PC only ever checks a proof, so this exists
/// for the tests.
#[cfg(test)]
pub fn proof(token: &str, nonce: &str) -> String {
    let mut mac = Hmac::<Sha256>::new_from_slice(token.as_bytes()).expect("HMAC accepts any key length");
    mac.update(nonce.as_bytes());
    hex::encode(mac.finalize().into_bytes())
}

/// PROTOCOL.md 3.1: HMAC-SHA256 keyed with the token text over the nonce
/// text. The comparison is constant-time, so a wrong proof leaks nothing
/// through timing.
pub fn proof_matches(token: &str, nonce: &str, given: &str) -> bool {
    let Ok(given) = hex::decode(given.trim()) else {
        return false;
    };
    let mut mac = Hmac::<Sha256>::new_from_slice(token.as_bytes()).expect("HMAC accepts any key length");
    mac.update(nonce.as_bytes());
    mac.verify_slice(&given).is_ok()
}

/// Compares two short strings without stopping at the first difference.
pub fn same_code(a: &str, b: &str) -> bool {
    let (a, b) = (a.as_bytes(), b.as_bytes());
    if a.len() != b.len() {
        return false;
    }
    a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn proof_is_hmac_sha256_of_the_nonce_text() {
        // RFC 4231 test case 2: key "Jefe", data "what do ya want for nothing?".
        assert_eq!(
            proof("Jefe", "what do ya want for nothing?"),
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        );
        assert!(proof_matches("Jefe", "what do ya want for nothing?", &proof("Jefe", "what do ya want for nothing?")));
        assert!(!proof_matches("Jefe", "another nonce", &proof("Jefe", "what do ya want for nothing?")));
        assert!(!proof_matches("Jefe", "x", "not hex"));
    }

    #[test]
    fn codes_and_tokens_have_the_right_shape() {
        for _ in 0..200 {
            let code = new_code();
            assert_eq!(code.len(), 6);
            assert!(code.bytes().all(|b| b.is_ascii_digit()));
        }
        assert_eq!(random_hex(32).len(), 64);
        assert_eq!(new_nonce().len(), 32);
        assert!(same_code("123456", "123456"));
        assert!(!same_code("123456", "123457"));
        assert!(!same_code("123456", "12345"));
    }

    #[test]
    fn store_round_trips() {
        let dir = std::env::temp_dir().join(format!("fling-pair-{:08x}", rand::random::<u32>()));
        let mut store = PairStore::load(&dir);
        let id = store.server_id.clone();
        assert_eq!(id.len(), 8);
        let device = store.add("phone-1", "Fold").unwrap();
        assert_eq!(device.token.len(), 64);

        let again = PairStore::load(&dir);
        assert_eq!(again.server_id, id);
        assert_eq!(again.find("phone-1").unwrap().token, device.token);

        let mut again = again;
        again.forget("phone-1").unwrap();
        assert!(PairStore::load(&dir).find("phone-1").is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn a_broken_store_is_set_aside() {
        let dir = std::env::temp_dir().join(format!("fling-pair-{:08x}", rand::random::<u32>()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("paired.json"), "{\"server_id\": \"ab").unwrap();
        let store = PairStore::load(&dir);
        assert!(store.devices.is_empty() && store.server_id.len() == 8);
        assert_eq!(std::fs::read_to_string(dir.join("paired-broken.json")).unwrap(), "{\"server_id\": \"ab");
        assert_eq!(PairStore::load(&dir).server_id, store.server_id);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn what_cannot_be_saved_does_not_count() {
        let dir = std::env::temp_dir().join(format!("fling-pair-{:08x}", rand::random::<u32>()));
        let mut store = PairStore::load(&dir);
        let token = store.add("phone-1", "Fold").unwrap().token;
        // A folder where the new file would go.
        std::fs::create_dir(dir.join("paired.new")).unwrap();
        assert!(store.forget("phone-1").is_err());
        assert!(store.add("phone-1", "Fold").is_err() && store.add("phone-2", "Pixel").is_err());
        assert_eq!(store.find("phone-1").unwrap().token, token);
        assert!(store.find("phone-2").is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn somebody_who_keeps_asking_is_not_heard_for_a_while() {
        let (one, other) = (IpAddr::from([10, 0, 0, 1]), IpAddr::from([10, 0, 0, 2]));
        let (mut knocks, now) = (Knocks::default(), Instant::now());
        assert!((0..10).all(|_| knocks.hear(one, now)));
        assert!(!knocks.hear(one, now + Duration::from_secs(59)));
        assert!(knocks.hear(other, now));
        assert!(knocks.hear(one, now + Duration::from_secs(60)));
    }
}
