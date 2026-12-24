//! Reading the PC clipboard for a pull, and writing thrown text into it.
//!
//! Everything here blocks, so callers run it with `spawn_blocking`.

use std::io::Cursor;
use std::path::PathBuf;
use std::sync::{Mutex, MutexGuard, PoisonError};

use arboard::Clipboard;

/// One at a time: macOS turns away the second of two threads that write to the
/// clipboard at once, and that throw would look like it had failed.
static TURN: Mutex<()> = Mutex::new(());

fn turn() -> MutexGuard<'static, ()> {
    TURN.lock().unwrap_or_else(PoisonError::into_inner)
}

/// What a pull found. The order of the checks is PROTOCOL.md section 5:
/// copied files, then text, then a bitmap.
#[derive(Debug)]
pub enum Content {
    Files(Vec<PathBuf>),
    Text(String),
    /// Encoded as PNG.
    Image(Vec<u8>),
    Empty,
}

pub fn read() -> Content {
    let _turn = turn();
    let mut clipboard = match Clipboard::new() {
        Ok(c) => c,
        Err(e) => {
            eprintln!("[fling] clipboard unavailable: {e}");
            return Content::Empty;
        }
    };

    if let Ok(paths) = clipboard.get().file_list() {
        // Folders are skipped in version 1.
        let files: Vec<PathBuf> = paths.into_iter().filter(|p| p.is_file()).collect();
        if !files.is_empty() {
            return Content::Files(files);
        }
    }

    if let Ok(text) = clipboard.get_text() {
        if !text.trim().is_empty() {
            return Content::Text(text);
        }
    }

    if let Ok(image) = clipboard.get_image() {
        match encode_png(image.width as u32, image.height as u32, image.bytes.into_owned()) {
            Some(png) => return Content::Image(png),
            None => eprintln!("[fling] clipboard bitmap could not be encoded"),
        }
    }

    Content::Empty
}

fn encode_png(width: u32, height: u32, rgba: Vec<u8>) -> Option<Vec<u8>> {
    let image = image::RgbaImage::from_raw(width, height, rgba)?;
    let mut out = Cursor::new(Vec::new());
    image.write_to(&mut out, image::ImageFormat::Png).ok()?;
    Some(out.into_inner())
}

pub fn write_text(text: &str) -> Result<(), String> {
    let _turn = turn();
    let mut clipboard = Clipboard::new().map_err(|e| e.to_string())?;
    clipboard.set_text(text).map_err(|e| e.to_string())
}

/// `Some(url)` when the whole text is one http or https address.
pub fn single_url(text: &str) -> Option<String> {
    let t = text.trim();
    let lower = t.to_ascii_lowercase();
    let has_scheme = lower.starts_with("http://") || lower.starts_with("https://");
    let host_start = if lower.starts_with("https://") { 8 } else { 7 };
    if has_scheme
        && t.len() <= 4096
        && t.len() > host_start
        && !t.chars().any(|c| c.is_whitespace() || c.is_control())
    {
        Some(t.to_string())
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognises_a_lone_url() {
        assert_eq!(single_url("  https://example.com/a?b=1 \n").as_deref(), Some("https://example.com/a?b=1"));
        assert_eq!(single_url("HTTP://EXAMPLE.COM").as_deref(), Some("HTTP://EXAMPLE.COM"));
        assert_eq!(single_url("see https://example.com"), None);
        assert_eq!(single_url("https://a.com https://b.com"), None);
        assert_eq!(single_url("ftp://example.com"), None);
        assert_eq!(single_url("javascript:alert(1)"), None);
        assert_eq!(single_url("https://"), None);
        assert_eq!(single_url("just text"), None);
    }

    #[test]
    fn encodes_a_bitmap_as_png() {
        let png = encode_png(2, 1, vec![255, 0, 0, 255, 0, 0, 255, 255]).unwrap();
        assert_eq!(&png[..8], b"\x89PNG\r\n\x1a\n");
        assert!(encode_png(2, 2, vec![0; 3]).is_none());
    }
}
