//! What a grab looks at: the thing under a point on the desktop, the text
//! selected in the focused app, and pictures of the screen.
//!
//! How a computer is asked those things differs completely between Windows
//! and macOS, so each has its own file with the same things in it:
//!
//! - `Prober`, which says what is under a point (`at`), what text is
//!   selected (`selection`) and where a file shown in a folder window lives
//!   on disk (`file_path`);
//! - `capture`, which photographs a rectangle of the screen, and `see`, which
//!   takes in a whole monitor for a landing;
//! - `clipboard_sequence`, a number that changes whenever something is
//!   copied.
//!
//! This file holds what they share. Positions are desktop pixels
//! (PROTOCOL.md section 2) throughout.

use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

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

#[cfg(target_os = "macos")]
pub use platform::{ask_to_reach, ask_to_see, window_of, PtRect};
pub use platform::{can_reach, can_see, capture, clipboard_sequence, see, Prober};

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

    /// How far a point is from it. 0 for one inside.
    pub fn distance(&self, x: i32, y: i32) -> f64 {
        let across = (self.left - x).max(x - (self.right - 1)).max(0) as f64;
        let down = (self.top - y).max(y - (self.bottom - 1)).max(0) as f64;
        across.hypot(down)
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

/// What a landing asks for (still.rs): everything on one monitor, except
/// Fling's own overlay.
#[derive(Debug, Clone, Copy)]
pub struct Look {
    pub screen: PxRect,
    #[cfg_attr(windows, allow(dead_code))] // Windows counts in pixels
    pub scale: f64,
    /// The most columns and rows that are any use.
    pub most: (u32, u32),
    /// In the colours of Display P3 and not of sRGB. Only a Mac tells them apart.
    #[cfg_attr(windows, allow(dead_code))]
    pub wide: bool,
    /// The overlay shows something now.
    #[cfg_attr(not(windows), allow(dead_code))]
    pub busy: bool,
    #[cfg(windows)]
    pub overlay: isize,
}

pub struct Seen {
    pub width: u32,
    pub height: u32,
    /// Blue, green, red and one unused, row by row from the top.
    pub pixels: Vec<u8>,
    /// The windows on it, the front one first, in desktop pixels.
    pub windows: Vec<PxRect>,
    /// How round their corners are, in CSS pixels.
    pub round: f64,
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

/// How closely to look under a grab's marker.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Care {
    /// It is being swept across the screen: only which window it is over.
    Window,
    /// What is exactly under it.
    Point,
    /// It has slowed down. A link or a file this many pixels away will do,
    /// because a hand in the air cannot rest on a line of text.
    Around(i32),
}

/// After this long no further question is asked. An app that is slow to answer
/// the last one can still take longer, and the next look waits for it.
const LOOK_AROUND: Duration = Duration::from_millis(45);

/// The link or the file nearest to a point that has neither on it. `probe`
/// says what is exactly at a point.
fn nearest(x: i32, y: i32, reach: i32, mut probe: impl FnMut(i32, i32) -> Option<Target>) -> Option<Target> {
    let started = Instant::now();
    for r in [reach / 2, reach] {
        let d = r * 7 / 10;
        let mut best: Option<(f64, Target)> = None;
        // Text is low and wide, so the next line is found before the next word.
        for (dx, dy) in [(0, -r), (0, r), (-r, 0), (r, 0), (-d, -d), (d, -d), (-d, d), (d, d)] {
            if started.elapsed() > LOOK_AROUND {
                break;
            }
            let (px, py) = (x + dx, y + dy);
            if best.as_ref().is_some_and(|(_, found)| found.rect.contains(px, py)) {
                continue;
            }
            let Some(found) = probe(px, py).filter(|t| matches!(t.what, What::Link { .. } | What::File { .. })) else {
                continue;
            };
            let far = found.rect.distance(x, y);
            if far <= reach as f64 && best.as_ref().is_none_or(|(least, _)| far < *least) {
                best = Some((far, found));
            }
        }
        if let Some((_, found)) = best {
            return Some(found);
        }
    }
    None
}

/// The file in `folder` that Explorer shows as `shown`. It usually hides what comes
/// after the dot, so "report" has to find "report.pdf". With a "report.docx" next to
/// it, or a folder called that, nobody can tell which one was pointed at, and a wrong
/// file is worse than none.
#[cfg_attr(not(windows), allow(dead_code))]
fn file_shown_as(folder: &Path, shown: &str) -> Option<PathBuf> {
    let mut found = None;
    for path in std::fs::read_dir(folder).ok()?.flatten().map(|entry| entry.path()) {
        let called = |name: Option<&std::ffi::OsStr>| name.is_some_and(|name| name.to_string_lossy() == shown);
        let whole = called(path.file_name());
        // A folder is shown with all of its name.
        if !whole && (!called(path.file_stem()) || path.is_dir()) {
            continue;
        }
        if found.replace(path).is_some() {
            return None;
        }
    }
    found.filter(|path| path.is_file())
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
pub fn encode_png(width: u32, height: u32, rgba: Vec<u8>) -> Option<Vec<u8>> {
    encode_png_in(width, height, &rgba, None)
}

/// The same for pixels in other colours than sRGB, which `profile` describes.
fn encode_png_in(width: u32, height: u32, rgba: &[u8], profile: Option<Vec<u8>>) -> Option<Vec<u8>> {
    use image::codecs::png::{CompressionType, FilterType, PngEncoder};
    use image::ImageEncoder;

    let mut out = Cursor::new(Vec::new());
    // "Fast" is a few times quicker than the default on a full monitor and
    // only a little larger.
    let mut encoder = PngEncoder::new_with_quality(&mut out, CompressionType::Fast, FilterType::Adaptive);
    if let Some(profile) = profile {
        let _ = encoder.set_icc_profile(profile);
    }
    encoder.write_image(rgba, width, height, image::ExtendedColorType::Rgba8).ok()?;
    Some(out.into_inner())
}

/// Cuts a PNG down to `keep` (x, y, width, height). The colour profile is
/// carried over, or the colours of a wide-gamut screen would come out dull.
pub fn cut_png(png: &[u8], keep: [u32; 4]) -> Option<Vec<u8>> {
    use image::codecs::png::PngDecoder;
    use image::{DynamicImage, ImageDecoder};

    let mut decoder = PngDecoder::new(Cursor::new(png)).ok()?;
    let profile = decoder.icc_profile().ok().flatten();
    let whole = DynamicImage::from_decoder(decoder).ok()?;
    let [x, y, width, height] = keep;
    if width == 0 || height == 0 || x + width > whole.width() || y + height > whole.height() {
        return None;
    }
    let cut = whole.crop_imm(x, y, width, height).to_rgba8();
    encode_png_in(width, height, &cut, profile)
}

/// Cuts `piece` out of a picture of `whole`. A display mode that scales in
/// an unusual way can hand back a picture of another size than the pixels it
/// covers, so the piece is found by its share of the picture.
pub fn cut_out(png: &[u8], whole: PxRect, piece: PxRect) -> Option<Vec<u8>> {
    let size = imagesize::blob_size(png).ok()?;
    let across = size.width as f64 / whole.width() as f64;
    let down = size.height as f64 / whole.height() as f64;
    let share = |from: i32, start: i32, by: f64| ((from - start) as f64 * by).round().max(0.0) as u32;
    let (x, y) = (share(piece.left, whole.left, across), share(piece.top, whole.top, down));
    let width = share(piece.right, whole.left, across).min(size.width as u32).saturating_sub(x);
    let height = share(piece.bottom, whole.top, down).min(size.height as u32).saturating_sub(y);
    cut_png(png, [x, y, width, height])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_piece_is_cut_out_of_the_picture_around_it() {
        let around = PxRect { left: 100, top: 100, right: 104, bottom: 102 };
        let piece = PxRect { left: 101, top: 100, right: 103, bottom: 102 };
        let shade = |x: u32| [x as u8 * 50, 0, 0, 255];
        let picture = |width: u32, height: u32| {
            let rgba = (0..height).flat_map(|_| (0..width).flat_map(shade)).collect();
            encode_png(width, height, rgba).unwrap()
        };
        let open = |png: Vec<u8>| image::load_from_memory(&png).unwrap().to_rgba8();

        let same = open(cut_out(&picture(4, 2), around, piece).unwrap());
        assert_eq!(same.dimensions(), (2, 2));
        assert_eq!(same.get_pixel(0, 0).0, shade(1));
        // The same desktop pixels, but the picture came back half as large.
        let halved = open(cut_out(&picture(2, 1), around, PxRect { left: 102, ..around }).unwrap());
        assert_eq!(halved.dimensions(), (1, 1));
        assert_eq!(halved.get_pixel(0, 0).0, shade(1));
        assert!(cut_png(&picture(4, 2), [3, 0, 2, 1]).is_none());
    }

    #[test]
    fn the_nearest_link_is_found_around_a_point() {
        let link = |url: &str, rect| Target { what: What::Link { url: url.into() }, rect, label: url.into() };
        // Two lines of text with a link on each, and a picture on the right.
        let above = link("above", PxRect { left: 40, top: 70, right: 300, bottom: 90 });
        let below = link("below", PxRect { left: 40, top: 106, right: 300, bottom: 126 });
        let picture = Target { what: What::Image, rect: PxRect { left: 310, top: 0, right: 600, bottom: 400 }, label: String::new() };
        let page = [above.clone(), below.clone(), picture];
        let probe = |x: i32, y: i32| page.iter().find(|t| t.rect.contains(x, y)).cloned();

        assert_eq!(nearest(100, 95, 40, probe), Some(above.clone()));
        assert_eq!(nearest(100, 102, 40, probe), Some(below));
        // Off the end of the first line, and too far from anything.
        assert_eq!(nearest(20, 80, 40, probe), Some(above));
        assert_eq!(nearest(100, 180, 40, probe), None);
        // A picture is large enough to be pointed at.
        assert_eq!(nearest(305, 200, 40, probe), None);
    }

    #[test]
    fn an_app_that_answers_slowly_is_not_asked_eight_times() {
        let mut asked = 0;
        let found = nearest(0, 0, 40, |_, _| {
            asked += 1;
            std::thread::sleep(LOOK_AROUND + Duration::from_millis(5));
            None
        });
        assert_eq!((found, asked), (None, 1));
    }

    #[test]
    fn rectangles_intersect_and_grow_and_know_how_far_things_are() {
        let a = PxRect { left: 0, top: 0, right: 100, bottom: 50 };
        let b = PxRect { left: 60, top: -20, right: 200, bottom: 30 };
        assert_eq!(a.intersect(&b), Some(PxRect { left: 60, top: 0, right: 100, bottom: 30 }));
        assert_eq!(a.intersect(&PxRect { left: 100, top: 0, right: 120, bottom: 50 }), None);
        assert!(a.contains(99, 49) && !a.contains(100, 49));
        assert!(a.grown(10).contains(-5, 55));
        assert_eq!((a.distance(99, 49), a.distance(100, 20), a.distance(-3, 53)), (0.0, 1.0, 5.0));
    }

    #[test]
    fn a_file_is_only_taken_when_there_is_no_doubt_which() {
        let dir = std::env::temp_dir().join(format!("fling-grab-{:08x}", rand::random::<u32>()));
        for name in ["folder", "alone", "notes.old"] {
            std::fs::create_dir_all(dir.join(name)).unwrap();
        }
        for name in ["report.pdf", "IMG_1.jpg", "IMG_1.mov", "notes.txt", "folder.zip"] {
            std::fs::write(dir.join(name), "x").unwrap();
        }
        let found = |shown| file_shown_as(&dir, shown).map(|path| path.file_name().unwrap().to_string_lossy().into_owned());
        assert_eq!(found("report").unwrap(), "report.pdf");
        assert_eq!(found("report.pdf").unwrap(), "report.pdf");
        assert_eq!(found("IMG_1.mov").unwrap(), "IMG_1.mov");
        assert_eq!(found("IMG_1"), None);
        assert_eq!(found("nothing"), None);
        assert_eq!(found("folder"), None);
        assert_eq!(found("folder.zip").unwrap(), "folder.zip");
        assert_eq!(found("alone"), None);
        assert_eq!(found("notes").unwrap(), "notes.txt");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn labels_are_one_short_line() {
        assert_eq!(short("  a\n b ", 10), "a b");
        assert_eq!(short("abcdefghij", 5), "abcd\u{2026}");
    }
}
