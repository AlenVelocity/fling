//! The life of one throw on the PC: it arrives, its card flies in, it lands,
//! and then whatever it carried is opened.
//!
//! Two things have to be true before a file or picture can be opened: the
//! card has landed (the overlay page tells us) and the bytes are stored (the
//! network side tells us). They can happen in either order, so each event
//! records itself and then checks for the other.

use std::path::Path;
use std::time::Duration;

use serde::Serialize;
use tauri_plugin_opener::OpenerExt;

use crate::displays;
use crate::overlay::{self, CssRect};
use crate::protocol::{Item, Point, ServerMsg};
use crate::state::{lock, Out, OutTx, Shared, Stored, ThrowState};
use crate::{clipboard, preview, storage};

/// If the overlay never reports a landing (page crashed, display unplugged),
/// carry on as if it had after this long.
const LANDING_FALLBACK: Duration = Duration::from_millis(2500);

/// Throw ids are only unique per connection, so the PC adds the connection.
pub fn key(conn: u64, id: &str) -> String {
    format!("{conn}:{id}")
}

#[derive(Clone, Serialize)]
struct Incoming<'a> {
    key: &'a str,
    kind: &'static str,
    title: String,
    subtitle: String,
    x: f64,
    y: f64,
    /// Where the person sits, as an x inside this display's overlay. The
    /// card comes in over the bottom edge from that side.
    origin_x: f64,
    speed: f64,
}

#[derive(Clone, Serialize)]
struct Progress<'a> {
    key: &'a str,
    received: u64,
    size: u64,
}

#[derive(Clone, Serialize)]
struct Settled<'a> {
    key: &'a str,
    ok: bool,
    /// "copied", "opened", "saved" or "previewed".
    action: &'static str,
    title: Option<String>,
    subtitle: String,
    /// The stored file, for the toast's "show in folder".
    path: Option<String>,
    /// Where the preview window will sit, so the card can grow into its
    /// place, and the label of that window so the page can ask for it to be
    /// shown once it has.
    rect: Option<CssRect>,
    preview: Option<String>,
}

/// Registers a throw and starts its card flying. Returns `None` when there is
/// no display to land on.
pub async fn begin(
    ctx: &Shared,
    conn: u64,
    out: OutTx,
    id: &str,
    item: Item,
    aim: Option<Point>,
    speed: f64,
) -> Option<String> {
    let all = ctx.displays();
    let landing = displays::resolve(aim, &all)?;
    let key = key(conn, id);
    let origin_x = seat_x(&all, landing.display);

    let (kind, title, subtitle) = describe(&item);
    lock(&ctx.throws).insert(
        key.clone(),
        ThrowState { out, id: id.to_string(), item, landing, landed: false, stored: None },
    );

    overlay::send(
        ctx,
        landing.display,
        "incoming",
        Incoming {
            key: &key,
            kind,
            title,
            subtitle,
            x: landing.local.x,
            y: landing.local.y,
            origin_x,
            speed: if speed.is_finite() { speed.clamp(0.0, 1.0) } else { 0.0 },
        },
    )
    .await;

    let (ctx, fallback_key) = (ctx.clone(), key.clone());
    tokio::spawn(async move {
        tokio::time::sleep(LANDING_FALLBACK).await;
        on_landed(&ctx, &fallback_key).await;
    });

    Some(key)
}

/// The person is assumed to sit in front of the middle of the whole desk.
/// This is that middle, as an x coordinate inside one display's overlay, so
/// a throw at the left monitor comes in from its right and the other way
/// round.
fn seat_x(displays: &[crate::protocol::Display], display: u32) -> f64 {
    let left = displays.iter().map(|d| d.x as f64).fold(f64::INFINITY, f64::min);
    let right = displays.iter().map(|d| d.x as f64 + d.width as f64).fold(f64::NEG_INFINITY, f64::max);
    match displays.iter().find(|d| d.id == display) {
        Some(d) if left.is_finite() && right.is_finite() => ((left + right) / 2.0 - d.x as f64) / d.scale,
        _ => 0.0,
    }
}

/// What the card says while it is in the air.
fn describe(item: &Item) -> (&'static str, String, String) {
    match item {
        Item::Text { text } => ("text", snippet(text, 140), "Text".to_string()),
        Item::Url { url } => {
            let (host, rest) = split_url(url);
            ("url", host, rest)
        }
        Item::Image { name, size, .. } => ("image", storage::safe_name(name), storage::human_size(*size)),
        Item::File { name, size, .. } => ("file", storage::safe_name(name), storage::human_size(*size)),
    }
}

/// Text on one line, cut at `max` characters.
fn snippet(text: &str, max: usize) -> String {
    let flat = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if flat.chars().count() <= max {
        flat
    } else {
        let cut: String = flat.chars().take(max.saturating_sub(1)).collect();
        format!("{}…", cut.trim_end())
    }
}

/// "https://www.example.com/a/b?c" -> ("example.com", "/a/b?c").
fn split_url(url: &str) -> (String, String) {
    let without_scheme = url.split_once("://").map(|(_, rest)| rest).unwrap_or(url);
    let (authority, rest) = match without_scheme.find(['/', '?', '#']) {
        Some(i) => without_scheme.split_at(i),
        None => (without_scheme, ""),
    };
    // Drop any "user@" and a leading "www.", which only add noise on a card.
    let host = authority.rsplit('@').next().unwrap_or(authority);
    let host = host.strip_prefix("www.").unwrap_or(host);
    let rest = if rest == "/" { "" } else { rest };
    (host.to_string(), snippet(rest, 60))
}

/// "https://www.example.com/a" -> "example.com", for a label.
pub fn host_of(url: &str) -> String {
    split_url(url).0
}

pub async fn progress(ctx: &Shared, key: &str, received: u64, size: u64) {
    let display = lock(&ctx.throws).get(key).map(|t| t.landing.display);
    if let Some(display) = display {
        overlay::send(ctx, display, "progress", Progress { key, received, size }).await;
    }
}

/// The card touched down. Safe to call more than once.
pub async fn on_landed(ctx: &Shared, key: &str) {
    let (out, id, item, stored_already) = {
        let mut throws = lock(&ctx.throws);
        let Some(throw) = throws.get_mut(key) else {
            return;
        };
        if throw.landed {
            return;
        }
        throw.landed = true;
        (throw.out.clone(), throw.id.clone(), throw.item.clone(), throw.stored.is_some())
    };

    let _ = out.send(Out::Msg(ServerMsg::Landed { id: id.clone() })).await;

    match item {
        Item::Text { text } => {
            let to_copy = text.clone();
            let copied = tokio::task::spawn_blocking(move || clipboard::write_text(&to_copy))
                .await
                .unwrap_or_else(|e| Err(e.to_string()));
            let reply = match &copied {
                Ok(()) => ServerMsg::throw_ok(&id, "copied", None, None),
                Err(e) => ServerMsg::throw_err(&id, "io", e.clone()),
            };
            let _ = out.send(Out::Msg(reply)).await;
            let ok = copied.is_ok();
            let subtitle = if ok { "Copied to clipboard" } else { "Could not reach the clipboard" };
            settle(ctx, key, ok, "copied", None, subtitle.to_string(), None, None).await;
        }
        Item::Url { url } => {
            let opened = open_url(ctx, &url);
            let reply = match &opened {
                Ok(()) => ServerMsg::throw_ok(&id, "opened", None, None),
                Err(e) => ServerMsg::throw_err(&id, "io", e.clone()),
            };
            let _ = out.send(Out::Msg(reply)).await;
            let subtitle = match &opened {
                Ok(()) => "Opened in your browser".to_string(),
                Err(_) => "No browser would open it".to_string(),
            };
            settle(ctx, key, opened.is_ok(), "opened", None, subtitle, None, None).await;
        }
        Item::Image { .. } | Item::File { .. } => {
            if stored_already {
                finish_blob(ctx, key).await;
            }
        }
    }
}

fn open_url(ctx: &Shared, url: &str) -> Result<(), String> {
    // Debug builds can skip the browser so a test run does not pile up tabs.
    #[cfg(debug_assertions)]
    if std::env::var_os("FLING_DRY_OPEN").is_some() {
        eprintln!("[fling] dry run, would open {url}");
        return Ok(());
    }
    ctx.app.opener().open_url(url, None::<&str>).map_err(|e| e.to_string())
}

/// The bytes of a file or picture are on disk, or failed to get there. The
/// phone has already been told; this only drives what the card does next.
pub async fn on_stored(ctx: &Shared, key: &str, stored: Stored) {
    let landed = {
        let mut throws = lock(&ctx.throws);
        let Some(throw) = throws.get_mut(key) else {
            return;
        };
        throw.stored = Some(stored);
        throw.landed
    };
    if landed {
        finish_blob(ctx, key).await;
    }
}

async fn finish_blob(ctx: &Shared, key: &str) {
    let (item, landing, stored) = {
        let throws = lock(&ctx.throws);
        let Some(throw) = throws.get(key) else {
            return;
        };
        let Some(stored) = throw.stored.clone() else {
            return;
        };
        (throw.item.clone(), throw.landing, stored)
    };

    match stored {
        Stored::Failed { message } => {
            settle(ctx, key, false, "saved", None, message, None, None).await;
        }
        Stored::Saved { path } => {
            let name = file_name(&path);
            let shown_path = Some(path.to_string_lossy().into_owned());
            if matches!(item, Item::Image { .. }) {
                if let Some((label, rect)) = preview::open(ctx, &path, landing).await {
                    let preview = Some((label.clone(), rect));
                    settle(ctx, key, true, "previewed", Some(name), String::new(), shown_path, preview).await;
                    // The overlay shows the window when its card has grown
                    // into place. If that never happens, show it anyway.
                    let ctx = ctx.clone();
                    tokio::spawn(async move {
                        tokio::time::sleep(Duration::from_millis(1500)).await;
                        preview::show(&ctx, &label);
                    });
                    return;
                }
                // Not a picture this PC can show. Treat it as any other file.
            }
            let subtitle = "Saved to Downloads/Fling".to_string();
            settle(ctx, key, true, "saved", Some(name), subtitle, shown_path, None).await;
        }
    }
}

fn file_name(path: &Path) -> String {
    path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()
}

/// Tells the card how the throw ended and forgets the throw.
#[allow(clippy::too_many_arguments)]
async fn settle(
    ctx: &Shared,
    key: &str,
    ok: bool,
    action: &'static str,
    title: Option<String>,
    subtitle: String,
    path: Option<String>,
    preview: Option<(String, CssRect)>,
) {
    let Some(throw) = lock(&ctx.throws).remove(key) else {
        return;
    };
    let (preview, rect) = match preview {
        Some((label, rect)) => (Some(label), Some(rect)),
        None => (None, None),
    };
    overlay::send(
        ctx,
        throw.landing.display,
        "settled",
        Settled { key, ok, action, title, subtitle, path, rect, preview },
    )
    .await;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_urls_for_the_card() {
        assert_eq!(split_url("https://www.example.com/a/b?c=1"), ("example.com".into(), "/a/b?c=1".into()));
        assert_eq!(split_url("https://example.com/"), ("example.com".into(), "".into()));
        assert_eq!(split_url("http://user:pw@host.dev:8080"), ("host.dev:8080".into(), "".into()));
        assert_eq!(split_url("https://example.com?q=1"), ("example.com".into(), "?q=1".into()));
    }

    #[test]
    fn the_seat_is_the_middle_of_the_desk() {
        use crate::protocol::Display;
        let desk = vec![
            Display { id: 0, x: 0, y: 0, width: 2560, height: 1440, scale: 1.0, primary: true },
            Display { id: 1, x: 2560, y: 0, width: 2560, height: 1440, scale: 1.0, primary: false },
        ];
        // Seen from the left monitor the seat is at its right edge, and from
        // the right monitor at its left edge.
        assert_eq!(seat_x(&desk, 0), 2560.0);
        assert_eq!(seat_x(&desk, 1), 0.0);
        assert_eq!(seat_x(&desk[..1], 0), 1280.0);
    }

    #[test]
    fn flattens_and_cuts_text() {
        assert_eq!(snippet("a\n  b\tc", 10), "a b c");
        assert_eq!(snippet("abcdefghij", 5), "abcd…");
        assert_eq!(snippet("héllo wörld", 20), "héllo wörld");
    }
}
