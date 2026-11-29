//! Who is allowed to connect: the paired-device file, codes, tokens, proofs.

use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use hmac::{Hmac, KeyInit, Mac};
use serde::{Deserialize, Serialize};
use sha2::Sha256;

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
        let mut store: PairStore = std::fs::read_to_string(&path)
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default();
        store.path = path;
        if store.server_id.is_empty() {
            store.server_id = random_hex(4);
            store.save();
        }
        store
    }

    fn save(&self) {
        if let Some(parent) = self.path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        match serde_json::to_string_pretty(self) {
            Ok(text) => {
                if let Err(e) = std::fs::write(&self.path, text) {
                    eprintln!("[fling] could not save {}: {e}", self.path.display());
                }
            }
            Err(e) => eprintln!("[fling] could not serialise paired devices: {e}"),
        }
    }

    pub fn find(&self, device_id: &str) -> Option<&PairedDevice> {
        self.devices.iter().find(|d| d.id == device_id)
    }

    /// Stores a device under a new token, replacing an older pairing of the
    /// same device.
    pub fn add(&mut self, id: &str, name: &str) -> PairedDevice {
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
        self.save();
        device
    }

    pub fn forget(&mut self, id: &str) -> bool {
        let before = self.devices.len();
        self.devices.retain(|d| d.id != id);
        let changed = self.devices.len() != before;
        if changed {
            self.save();
        }
        changed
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
        let device = store.add("phone-1", "Fold");
        assert_eq!(device.token.len(), 64);

        let again = PairStore::load(&dir);
        assert_eq!(again.server_id, id);
        assert_eq!(again.find("phone-1").unwrap().token, device.token);

        let mut again = again;
        assert!(again.forget("phone-1"));
        assert!(PairStore::load(&dir).find("phone-1").is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
