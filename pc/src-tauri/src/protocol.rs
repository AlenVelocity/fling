//! Wire messages, exactly as PROTOCOL.md describes them.
//!
//! Every text frame is one of these enums serialised as JSON with a `type`
//! tag. Binary frames carry blob bytes and never pass through this module.

use serde::{Deserialize, Serialize};

pub const PROTOCOL_VERSION: u32 = 1;
pub const SERVICE_TYPE: &str = "_fling._tcp.local.";
pub const DEFAULT_PORT: u16 = 47800;

/// Largest text frame either side may send.
pub const MAX_TEXT_FRAME: usize = 2 * 1024 * 1024;
/// Chunk size the PC uses when it sends a blob.
pub const CHUNK_SIZE: usize = 256 * 1024;
/// Largest binary frame the PC accepts. The spec caps senders at 1 MiB; the
/// extra room keeps a slightly generous client from being cut off.
pub const MAX_BINARY_FRAME: usize = 4 * 1024 * 1024;

pub const PAIRING_SECONDS: u64 = 120;
pub const PAIRING_ATTEMPTS: u32 = 5;
pub const SILENCE_SECONDS: u64 = 45;

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Point {
    pub x: f64,
    pub y: f64,
}

/// A rectangle in desktop pixels.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Rect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Display {
    pub id: u32,
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
    pub scale: f64,
    pub primary: bool,
}

/// One thing being thrown or pulled.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Item {
    Text { text: String },
    Url { url: String },
    Image { name: String, mime: String, size: u64 },
    File { name: String, mime: String, size: u64 },
}

impl Item {
    /// Image and file items are followed by their bytes.
    pub fn blob_size(&self) -> Option<u64> {
        match self {
            Item::Image { size, .. } | Item::File { size, .. } => Some(*size),
            _ => None,
        }
    }
}

/// Phone to PC.
#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientMsg {
    Auth {
        protocol: u32,
        device_id: String,
        proof: String,
    },
    PairRequest {
        protocol: u32,
        device_id: String,
        device_name: String,
    },
    PairConfirm {
        code: String,
    },
    Aim {
        x: f64,
        y: f64,
    },
    AimOff,
    Calibrate {
        display: Option<u32>,
    },
    Throw {
        id: String,
        #[serde(default)]
        aim: Option<Point>,
        #[serde(default)]
        speed: f64,
        item: Item,
    },
    ThrowEnd {
        id: String,
        sha256: String,
    },
    ThrowCancel {
        id: String,
    },
    Pull {
        id: String,
        #[serde(default)]
        aim: Option<Point>,
    },
    GrabAim {
        x: f64,
        y: f64,
        /// A box the person is drawing, instead of pointing at one thing.
        #[serde(default, rename = "box")]
        region: Option<Rect>,
    },
    GrabOff,
    Grab {
        id: String,
        #[serde(default)]
        aim: Option<Point>,
        #[serde(default, rename = "box")]
        region: Option<Rect>,
    },
    /// Anything this version does not know. PROTOCOL.md says to ignore it.
    #[serde(other)]
    Unknown,
}

/// PC to phone.
#[derive(Debug, Clone, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerMsg {
    Hello {
        protocol: u32,
        server_id: String,
        server_name: String,
        nonce: String,
    },
    AuthOk {
        displays: Vec<Display>,
    },
    AuthFailed {
        reason: &'static str,
    },
    PairPending {
        expires_in: u64,
    },
    PairOk {
        token: String,
        displays: Vec<Display>,
    },
    PairFailed {
        reason: &'static str,
        #[serde(skip_serializing_if = "Option::is_none")]
        attempts_left: Option<u32>,
    },
    Landed {
        id: String,
    },
    ThrowResult {
        id: String,
        ok: bool,
        #[serde(skip_serializing_if = "Option::is_none")]
        action: Option<&'static str>,
        #[serde(skip_serializing_if = "Option::is_none")]
        path: Option<String>,
        #[serde(skip_serializing_if = "Option::is_none")]
        sha256: Option<String>,
        #[serde(skip_serializing_if = "Option::is_none")]
        error: Option<&'static str>,
        #[serde(skip_serializing_if = "Option::is_none")]
        message: Option<String>,
    },
    Clip {
        id: String,
        items: Vec<Item>,
    },
    ClipItemEnd {
        id: String,
        index: usize,
        sha256: String,
    },
    ClipEnd {
        id: String,
    },
    Displays {
        displays: Vec<Display>,
    },
    GrabTarget {
        kind: &'static str,
        label: String,
    },
    Error {
        code: &'static str,
        message: String,
    },
}

impl ServerMsg {
    pub fn to_json(&self) -> String {
        // These enums hold only strings and numbers, so this cannot fail.
        serde_json::to_string(self).expect("server message serialises")
    }

    pub fn throw_ok(id: &str, action: &'static str, path: Option<String>, sha256: Option<String>) -> Self {
        ServerMsg::ThrowResult {
            id: id.to_string(),
            ok: true,
            action: Some(action),
            path,
            sha256,
            error: None,
            message: None,
        }
    }

    pub fn throw_err(id: &str, error: &'static str, message: impl Into<String>) -> Self {
        ServerMsg::ThrowResult {
            id: id.to_string(),
            ok: false,
            action: None,
            path: None,
            sha256: None,
            error: Some(error),
            message: Some(message.into()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_examples_in_protocol_md() {
        let m: ClientMsg = serde_json::from_str(
            r#"{ "type": "throw", "id": "t7", "aim": { "x": 3410.5, "y": 688.0 }, "speed": 0.62,
                 "item": { "kind": "url", "url": "https://example.com/" } }"#,
        )
        .unwrap();
        match m {
            ClientMsg::Throw { id, aim, item, .. } => {
                assert_eq!(id, "t7");
                assert_eq!(aim, Some(Point { x: 3410.5, y: 688.0 }));
                assert_eq!(item, Item::Url { url: "https://example.com/".into() });
            }
            other => panic!("unexpected {other:?}"),
        }

        let m: ClientMsg = serde_json::from_str(r#"{"type":"calibrate","display":null}"#).unwrap();
        assert!(matches!(m, ClientMsg::Calibrate { display: None }));

        let m: ClientMsg = serde_json::from_str(r#"{"type":"aim_off"}"#).unwrap();
        assert!(matches!(m, ClientMsg::AimOff));

        let m: ClientMsg = serde_json::from_str(r#"{ "type": "grab_aim", "x": 812.0, "y": 440.5 }"#).unwrap();
        assert!(matches!(m, ClientMsg::GrabAim { region: None, .. }));
        let m: ClientMsg = serde_json::from_str(
            r#"{ "type": "grab", "id": "g4", "aim": { "x": 812.0, "y": 440.5 },
                 "box": { "x": 700.0, "y": 300.0, "width": 640.0, "height": 360.0 } }"#,
        )
        .unwrap();
        match m {
            ClientMsg::Grab { id, region, .. } => {
                assert_eq!(id, "g4");
                assert_eq!(region, Some(Rect { x: 700.0, y: 300.0, width: 640.0, height: 360.0 }));
            }
            other => panic!("unexpected {other:?}"),
        }
        let m: ClientMsg = serde_json::from_str(r#"{"type":"grab_off"}"#).unwrap();
        assert!(matches!(m, ClientMsg::GrabOff));

        // aim may be null or missing when the phone is not calibrated.
        let m: ClientMsg = serde_json::from_str(
            r#"{"type":"throw","id":"a","aim":null,"speed":0,"item":{"kind":"text","text":"hi"}}"#,
        )
        .unwrap();
        assert!(matches!(m, ClientMsg::Throw { aim: None, .. }));
    }

    #[test]
    fn ignores_unknown_types_and_fields() {
        let m: ClientMsg = serde_json::from_str(r#"{"type":"from_the_future","x":1}"#).unwrap();
        assert!(matches!(m, ClientMsg::Unknown));
        let m: ClientMsg = serde_json::from_str(r#"{"type":"pair_confirm","code":"123456","extra":true}"#).unwrap();
        assert!(matches!(m, ClientMsg::PairConfirm { .. }));
    }

    #[test]
    fn writes_snake_case_types() {
        let json = ServerMsg::throw_ok("t1", "saved", Some("C:\\x".into()), Some("ab".into())).to_json();
        assert!(json.contains(r#""type":"throw_result""#));
        assert!(json.contains(r#""action":"saved""#));
        assert!(!json.contains("error"));
        let json = ServerMsg::Clip { id: "p".into(), items: vec![Item::Text { text: "x".into() }] }.to_json();
        assert_eq!(json, r#"{"type":"clip","id":"p","items":[{"kind":"text","text":"x"}]}"#);
        let json = ServerMsg::GrabTarget { kind: "link", label: "example.com".into() }.to_json();
        assert_eq!(json, r#"{"type":"grab_target","kind":"link","label":"example.com"}"#);
    }
}
