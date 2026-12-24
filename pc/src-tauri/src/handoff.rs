//! Pictures the app hands to its overlay pages: what a grab took off the
//! screen, what a pull is about to send, and the still a landing moves about.
//!
//! They go over an address of the app's own, `fling://localhost/<number>`
//! (`http://fling.localhost/<number>` on Windows), and not inside an event: a
//! picture of a whole monitor is megabytes, and a page reads bytes many times
//! faster than it reads them out of a message. Only Fling's own overlays are
//! answered, and a picture is forgotten a few seconds after it was handed
//! over.

use std::borrow::Cow;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use tauri::http::{header, Request, Response, StatusCode};
use tauri::Manager;

use crate::state::{lock, Shared};

/// The scheme's name. The pages turn a number into an address with it.
pub const SCHEME: &str = "fling";

/// How long a page has to ask for a picture.
const KEPT: Duration = Duration::from_secs(8);
/// A still is asked for at once, and nobody should have it for longer than that.
const STILL_KEPT: Duration = Duration::from_secs(2);
/// A picture file larger than this is not worth reading for one second of
/// movement; its sheet shows its name.
const LARGEST_FILE: u64 = 32 * 1024 * 1024;

pub enum Picture {
    Png(Arc<Vec<u8>>),
    File(PathBuf),
    /// Bare pixels, four bytes to each. Forgotten as soon as they are fetched.
    Raw(Vec<u8>),
}

#[derive(Default)]
pub struct Handoff {
    next: AtomicU64,
    held: Mutex<HashMap<u64, Picture>>,
}

/// Holds a picture for the overlays and returns its number. Runs inside tokio.
pub fn offer(ctx: &Shared, picture: Picture) -> u64 {
    let number = ctx.handoff.next.fetch_add(1, Ordering::Relaxed) + 1;
    let kept = if matches!(picture, Picture::Raw(_)) { STILL_KEPT } else { KEPT };
    lock(&ctx.handoff.held).insert(number, picture);
    let ctx = ctx.clone();
    tokio::spawn(async move {
        tokio::time::sleep(kept).await;
        lock(&ctx.handoff.held).remove(&number);
    });
    number
}

/// Answers a page. Reading a file blocks, so this runs off the main thread.
pub fn answer(app: &tauri::AppHandle, label: &str, request: &Request<Vec<u8>>) -> Response<Cow<'static, [u8]>> {
    let found = (|| {
        if !label.starts_with("overlay-") {
            return None;
        }
        let number: u64 = request.uri().path().trim_matches('/').parse().ok()?;
        let ctx = app.try_state::<Shared>()?;
        let mut held = lock(&ctx.handoff.held);
        let path = match held.get(&number)? {
            Picture::Png(bytes) => return Some(("image/png".to_string(), bytes.as_ref().clone())),
            Picture::File(path) => path.clone(),
            Picture::Raw(_) => {
                let Some(Picture::Raw(pixels)) = held.remove(&number) else {
                    return None;
                };
                return Some(("application/octet-stream".to_string(), pixels));
            }
        };
        drop(held);
        if std::fs::metadata(&path).ok()?.len() > LARGEST_FILE {
            return None;
        }
        let mime = mime_guess::from_path(&path).first_or_octet_stream().to_string();
        Some((mime, std::fs::read(&path).ok()?))
    })();

    let (status, mime, body) = match found {
        Some((mime, bytes)) => (StatusCode::OK, mime, Cow::Owned(bytes)),
        None => (StatusCode::NOT_FOUND, "text/plain".to_string(), Cow::Borrowed(&[][..])),
    };
    Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, mime)
        .header(header::CACHE_CONTROL, "no-store")
        // The page draws the picture with WebGL, which only takes pictures
        // it is allowed to read.
        .header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*")
        .body(body)
        .unwrap_or_default()
}
