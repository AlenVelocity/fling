//! What a grab looks at: the thing under a point on the desktop, the text
//! selected in the focused app, and pictures of the screen.
//!
//! How a computer is asked those things differs completely between Windows
//! and macOS, so each has its own file with the same three things in it:
//!
//! - `Prober`, which says what is under a point (`at`), what text is
//!   selected (`selection`) and where a file shown in a folder window lives
//!   on disk (`file_path`);
//! - `capture`, which photographs a rectangle of the screen;
//! - `clipboard_sequence`, a number that changes whenever something is
//!   copied.
//!
//! This file holds what they share. Positions are desktop pixels
//! (PROTOCOL.md section 2) throughout.

use std::io::Cursor;

#[cfg(windows)]
#[path = "grab_windows.rs"]
mod platform;

#[cfg(not(windows))]
#[path = "grab_macos.rs"]
mod platform;

// On Windows the macOS file is still compiled for the tests, so a slip in
// it shows up here and not only when someone builds on a Mac.
#[cfg(all(windows, test))]
#[path = "grab_macos.rs"]
#[allow(dead_code)]
mod macos_checked;

pub use platform::{capture, clipboard_sequence, Prober};

/// A rectangle in desktop pixels. `right` and `bottom` are exclusive.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PxRect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

impl PxRect {
    pub fn width(&self) -> i32 {
        self.right - self.left
    }

    pub fn height(&self) -> i32 {
        self.bottom - self.top
    }

    pub fn contains(&self, x: i32, y: i32) -> bool {
        x >= self.left && x < self.right && y >= self.top && y < self.bottom
    }

    pub fn grown(&self, by: i32) -> PxRect {
        PxRect { left: self.left - by, top: self.top - by, right: self.right + by, bottom: self.bottom + by }
    }

    pub fn intersect(&self, other: &PxRect) -> Option<PxRect> {
        let r = PxRect {
            left: self.left.max(other.left),
            top: self.top.max(other.top),
            right: self.right.min(other.right),
            bottom: self.bottom.min(other.bottom),
        };
        (r.width() > 0 && r.height() > 0).then_some(r)
    }
}

/// What kind of thing a grab would take.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum What {
    /// A link in a browser or a document. Taking it sends the address.
    Link { url: String },
    /// A file in an Explorer window or on the desktop. `window` is the
    /// top-level window it sits in; the path is looked up when it is taken.
    #[cfg_attr(not(windows), allow(dead_code))] // only Windows finds files so far
    File { name: String, window: isize, window_rect: PxRect },
    /// A picture inside an app. Taking it sends a screenshot of just that.
    Image,
    /// Nothing more specific: a screenshot of the whole window.
    Window,
    /// No window there at all: a screenshot of the monitor.
    Screen,
    /// A box the person drew: a screenshot of it.
    Region,
}

impl What {
    /// The word PROTOCOL.md uses for this in `grab_target`.
    pub fn kind(&self) -> &'static str {
        match self {
            What::Link { .. } => "link",
            What::File { .. } => "file",
            What::Image => "image",
            What::Window => "window",
            What::Screen => "screen",
            What::Region => "region",
        }
    }

    /// Links, files and pictures are small things inside a window.
    pub fn is_specific(&self) -> bool {
        matches!(self, What::Link { .. } | What::File { .. } | What::Image)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Target {
    pub what: What,
    /// What the outline is drawn around.
    pub rect: PxRect,
    /// A few words for the person: a site name, a file name, a window title.
    pub label: String,
}

/// A label for the outline: one line, at most `max` characters.
#[allow(dead_code)] // not every platform has labels to shorten
fn short(text: &str, max: usize) -> String {
    let one_line: String = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if one_line.chars().count() <= max {
        one_line
    } else {
        let cut: String = one_line.chars().take(max - 1).collect();
        format!("{cut}\u{2026}")
    }
}

/// Raw pixels (red, green, blue, alpha) as a PNG file.
#[allow(dead_code)] // not every platform captures raw pixels
fn encode_png(width: u32, height: u32, rgba: Vec<u8>) -> Option<Vec<u8>> {
    use image::codecs::png::{CompressionType, FilterType, PngEncoder};
    use image::ImageEncoder;

    let mut out = Cursor::new(Vec::new());
    // "Fast" is a few times quicker than the default on a full monitor and
    // only a little larger.
    PngEncoder::new_with_quality(&mut out, CompressionType::Fast, FilterType::Adaptive)
        .write_image(&rgba, width, height, image::ExtendedColorType::Rgba8)
        .ok()?;
    Some(out.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rectangles_intersect_and_grow() {
        let a = PxRect { left: 0, top: 0, right: 100, bottom: 50 };
        let b = PxRect { left: 60, top: -20, right: 200, bottom: 30 };
        assert_eq!(a.intersect(&b), Some(PxRect { left: 60, top: 0, right: 100, bottom: 30 }));
        assert_eq!(a.intersect(&PxRect { left: 100, top: 0, right: 120, bottom: 50 }), None);
        assert!(a.contains(99, 49) && !a.contains(100, 49));
        assert!(a.grown(10).contains(-5, 55));
    }

    #[test]
    fn labels_are_one_short_line() {
        assert_eq!(short("  a\n b ", 10), "a b");
        assert_eq!(short("abcdefghij", 5), "abcd\u{2026}");
    }
}
