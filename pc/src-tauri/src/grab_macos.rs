//! Grabs on macOS.
//!
//! A Mac answers a grab's questions in three different places:
//!
//! - which window is under a point: the window server's own list;
//! - what is inside that window (a link, a picture) and what text is
//!   selected: the Accessibility interface, the one VoiceOver uses. It only
//!   answers once the person has allowed Fling under System Settings,
//!   Privacy & Security, Accessibility. Until then a grab still works, it
//!   just never finds anything smaller than a window, and a pull always
//!   brings the clipboard;
//! - pictures of the screen: the window server again, which needs the Screen
//!   Recording permission from the same page of System Settings. Without it
//!   macOS hands back the wallpaper with no windows on it.
//!
//! Files in Finder are not looked up yet: pointing at one gives the Finder
//! window. `Prober` has the same shape as on Windows so that can be added
//! here without touching anything else.
//!
//! Asking another app can take a while, so as on Windows every question is
//! asked on one dedicated thread and a slow app only ever delays that.
//!
//! macOS measures the desktop in points. Desktop pixels (PROTOCOL.md
//! section 2) are points times the scale factor of the sharpest display, 2
//! with a Retina screen, which is how `displays.rs` reports the monitors.

use std::path::PathBuf;
use std::sync::mpsc;

use tokio::sync::oneshot;

use super::{encode_png_in, nearest, short, Care, Look, PxRect, Seen, Target, What};

/// A picture smaller than this on either side is an icon, not worth taking.
const SMALLEST_IMAGE: i32 = 64;

enum Job {
    At { x: i32, y: i32, screen: PxRect, care: Care, reply: oneshot::Sender<Target> },
    Selection { reply: oneshot::Sender<Option<String>> },
}

/// The thread that asks macOS and other apps questions.
pub struct Prober {
    jobs: mpsc::Sender<Job>,
}

impl Prober {
    pub fn start() -> Prober {
        let (jobs, inbox) = mpsc::channel::<Job>();
        std::thread::Builder::new()
            .name("fling-prober".into())
            .spawn(move || run(inbox))
            .expect("the prober thread starts");
        Prober { jobs }
    }

    /// What a grab at this point would take. `screen` is the monitor the
    /// point is on, used when there is no window under it.
    pub async fn at(&self, x: i32, y: i32, screen: PxRect, care: Care) -> Option<Target> {
        let (reply, answer) = oneshot::channel();
        self.jobs.send(Job::At { x, y, screen, care, reply }).ok()?;
        answer.await.ok()
    }

    /// The text selected in the app that has the keyboard, if any.
    pub async fn selection(&self) -> Option<String> {
        let (reply, answer) = oneshot::channel();
        self.jobs.send(Job::Selection { reply }).ok()?;
        answer.await.ok().flatten()
    }

    /// The full path of a file shown in a Finder window. Not looked up yet.
    pub async fn file_path(&self, _window: isize, _name: String) -> Option<PathBuf> {
        None
    }
}

fn run(inbox: mpsc::Receiver<Job>) {
    for job in inbox {
        match job {
            Job::At { x, y, screen, care, reply } => {
                let _ = reply.send(target_at(x, y, screen, care));
            }
            Job::Selection { reply } => {
                let _ = reply.send(system::selected_text());
            }
        }
    }
}

/// A number that changes whenever something is copied.
pub fn clipboard_sequence() -> u32 {
    system::clipboard_changes()
}

// ----- points and pixels -----------------------------------------------------

/// A rectangle in points, the unit macOS measures the desktop in.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PtRect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

impl PtRect {
    fn contains(&self, x: f64, y: f64) -> bool {
        x >= self.x && x < self.x + self.width && y >= self.y && y < self.y + self.height
    }

    /// The same rectangle in desktop pixels on a display with this scale.
    fn pixels(&self, scale: f64) -> PxRect {
        PxRect {
            left: (self.x * scale).round() as i32,
            top: (self.y * scale).round() as i32,
            right: ((self.x + self.width) * scale).round() as i32,
            bottom: ((self.y + self.height) * scale).round() as i32,
        }
    }
}

/// One display: where macOS puts it, and how many desktop pixels a point is.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Screen {
    frame: PtRect,
    scale: f64,
}

// ----- what is at a point ----------------------------------------------------

/// A window as the window server lists it.
struct TopWindow {
    id: i64,
    /// The process that owns it, which is who to ask what is inside.
    pid: i32,
    app: String,
    /// Empty when macOS does not say. It only gives titles to apps that are
    /// allowed to record the screen.
    title: String,
    frame: PtRect,
}

/// Something smaller than a window that the app there describes.
enum Inside {
    Link { url: String, frame: PtRect },
    Image { name: String, frame: PtRect },
}

fn target_at(x: i32, y: i32, screen: PxRect, care: Care) -> Target {
    let bare = Target { what: What::Screen, rect: screen, label: "This screen".into() };

    let screens = system::screens();
    let Some(on) = screens.iter().find(|s| s.frame.pixels(s.scale).contains(x, y)) else {
        return bare;
    };
    let (px, py) = (x as f64 / on.scale, y as f64 / on.scale);
    let Some(window) = system::top_window_at(px, py) else {
        return bare;
    };
    let rect = window.frame.pixels(on.scale);

    // A link or a picture never reaches outside the window it is shown in.
    let within = |frame: PtRect| frame.pixels(on.scale).intersect(&rect);
    let exactly = |x: i32, y: i32| {
        if !rect.contains(x, y) {
            return None;
        }
        let (at_x, at_y) = (x as f64 / on.scale, y as f64 / on.scale);
        let inside = system::inside_at(&window, at_x, at_y)?;
        // Beside the marker another window may be in front of this one.
        if (at_x, at_y) != (px, py) && !system::top_window_at(at_x, at_y).is_some_and(|top| top.id == window.id) {
            return None;
        }
        match inside {
            Inside::Link { url, frame } => {
                let label = crate::throws::host_of(&url);
                Some(Target { what: What::Link { url }, rect: within(frame)?, label })
            }
            Inside::Image { name, frame } => {
                let rect = within(frame).filter(|r| r.width() >= SMALLEST_IMAGE && r.height() >= SMALLEST_IMAGE)?;
                let label = if name.trim().is_empty() { "Picture".to_string() } else { short(&name, 60) };
                Some(Target { what: What::Image, rect, label })
            }
        }
    };
    let found = match care {
        Care::Window => None,
        Care::Point => exactly(x, y),
        Care::Around(reach) => exactly(x, y).or_else(|| nearest(x, y, reach, exactly)),
    };
    if let Some(found) = found {
        return found;
    }

    Target { what: What::Window, rect, label: window_label(&window.app, &window.title) }
}

/// What to call a window: the app, and the window's title when there is one
/// that says more than the app's name does.
fn window_label(app: &str, title: &str) -> String {
    let (app, title) = (app.trim(), title.trim());
    let label = match (app.is_empty(), title.is_empty() || title == app) {
        (false, false) => format!("{app} - {title}"),
        (false, true) => app.to_string(),
        (true, false) => title.to_string(),
        (true, true) => "Window".to_string(),
    };
    short(&label, 60)
}

// ----- pictures of the screen ------------------------------------------------

/// How to photograph a rectangle of desktop pixels when only whole points can be
/// asked for.
#[derive(Debug, PartialEq)]
struct Shot {
    /// What to ask for: x, y, width, height in points.
    region: [i64; 4],
    /// The pixels wanted, measured from the corner of the picture that
    /// comes back: x, y, width, height.
    keep: [u32; 4],
}

/// `None` when no part of the rectangle is on a screen.
fn plan_shot(rect: PxRect, scale: f64, screens: &[Screen]) -> Option<Shot> {
    if rect.width() <= 0 || rect.height() <= 0 || !(scale > 0.0) {
        return None;
    }
    // What is off the edge of the desktop is left out, so the picture starts where
    // the screens do, not where the rectangle does.
    let seen = screens
        .iter()
        .filter_map(|s| rect.intersect(&s.frame.pixels(s.scale)))
        .reduce(|a, b| PxRect {
            left: a.left.min(b.left),
            top: a.top.min(b.top),
            right: a.right.max(b.right),
            bottom: a.bottom.max(b.bottom),
        })?;

    // Every point the rectangle touches. With two pixels to a point, a box
    // that starts on an odd pixel starts halfway through one.
    let left = (seen.left as f64 / scale).floor();
    let top = (seen.top as f64 / scale).floor();
    let right = (seen.right as f64 / scale).ceil();
    let bottom = (seen.bottom as f64 / scale).ceil();
    Some(Shot {
        region: [left as i64, top as i64, (right - left) as i64, (bottom - top) as i64],
        keep: [
            (seen.left as f64 - left * scale).round() as u32,
            (seen.top as f64 - top * scale).round() as u32,
            seen.width() as u32,
            seen.height() as u32,
        ],
    })
}

/// A PNG of what is on screen inside `rect`, pixel for pixel. `scale` is
/// the scale factor of the display the rectangle is on. Blocks; call it off
/// the async threads.
///
/// What is around the thing that was grabbed is in it as well, so it stays in
/// memory.
pub fn capture(rect: PxRect, scale: f64) -> Option<Vec<u8>> {
    let shot = plan_shot(rect, scale, &system::screens())?;
    let [x, y, width, height] = shot.region.map(|n| n as f64);
    let (across, down, pixels) = system::look_under(None, PtRect { x, y, width, height }, (u32::MAX, u32::MAX), true)?;
    // A monitor that is not as sharp as the sharpest one has fewer pixels to give.
    let by = (across as f64 / (width * scale), down as f64 / (height * scale));
    let (width, height, rgba) = piece(&pixels, (across, down), shot.keep, by)?;
    encode_png_in(width, height, &rgba, system::wide_profile())
}

/// Cuts `keep` out of a picture of blue, green, red and one unused, and puts them the
/// way round a PNG has them. `by` is how many of its pixels one of `keep` is.
fn piece(pixels: &[u8], (across, down): (u32, u32), keep: [u32; 4], by: (f64, f64)) -> Option<(u32, u32, Vec<u8>)> {
    let share = |n: u32, by: f64, most: u32| ((n as f64 * by).round() as u32).min(most);
    let (left, right) = (share(keep[0], by.0, across), share(keep[0] + keep[2], by.0, across));
    let (top, bottom) = (share(keep[1], by.1, down), share(keep[1] + keep[3], by.1, down));
    if right <= left || bottom <= top {
        return None;
    }
    let row = across as usize * 4;
    let rgba = pixels
        .chunks_exact(row)
        .take(bottom as usize)
        .skip(top as usize)
        .flat_map(|line| line[left as usize * 4..right as usize * 4].chunks_exact(4))
        .flat_map(|p| [p[2], p[1], p[0], 255])
        .collect();
    Some((right - left, bottom - top, rgba))
}

// ----- a whole monitor, for a landing ----------------------------------------

/// Whether the person has allowed Fling to see other apps' windows. Never asks.
pub fn can_see() -> bool {
    system::may_look()
}

/// Has macOS ask, the first time, and puts Fling on the list in System Settings.
#[allow(dead_code)] // the tests on Windows compile this file too
pub fn ask_to_see() {
    system::ask_to_look();
}

/// Whether the person has allowed Fling to look inside other apps. Never asks.
pub fn can_reach() -> bool {
    system::allowed()
}

/// Has macOS ask for that, with a window of its own.
#[allow(dead_code)]
pub fn ask_to_reach() {
    system::ask_to_reach();
}

/// Where the largest window of an app is, and whether that app is in front.
#[allow(dead_code)]
pub fn window_of(app: &str) -> Option<(PtRect, bool)> {
    system::window_of(app)
}

/// What is on a monitor under Fling's overlay. Blocks; call it off the async
/// threads.
pub fn see(look: Look) -> Option<Seen> {
    if !can_see() {
        return None;
    }
    let scale = look.scale;
    let screen = PtRect {
        x: look.screen.left as f64 / scale,
        y: look.screen.top as f64 / scale,
        width: look.screen.width() as f64 / scale,
        height: look.screen.height() as f64 / scale,
    };
    let (windows, overlay) = system::windows_on(screen);
    let windows = windows.iter().map(|w| w.pixels(scale)).collect();
    let (width, height, pixels) = system::look_under(overlay, screen, look.most, look.wide)?;
    Some(Seen { width, height, pixels, windows, round: system::roundness() })
}

// ----- asking macOS ----------------------------------------------------------

#[cfg(target_os = "macos")]
mod system {
    use std::collections::HashSet;
    use std::ffi::{c_char, c_void};
    use std::sync::Mutex;

    use core_foundation::array::CFArray;
    use core_foundation::base::{CFType, CFTypeRef, TCFType};
    use core_foundation::boolean::CFBoolean;
    use core_foundation::data::{CFData, CFDataRef};
    use core_foundation::dictionary::{CFDictionary, CFDictionaryRef};
    use core_foundation::number::CFNumber;
    use core_foundation::string::{CFString, CFStringRef};
    use core_foundation::url::CFURL;
    use core_graphics::access::ScreenCaptureAccess;
    use core_graphics::display::CGDisplay;
    use core_graphics::geometry::{CGPoint, CGRect, CGSize};
    use core_graphics::window::{
        copy_window_info, kCGNullWindowID, kCGWindowAlpha, kCGWindowBounds, kCGWindowLayer,
        kCGWindowListExcludeDesktopElements, kCGWindowListOptionOnScreenBelowWindow, kCGWindowListOptionOnScreenOnly,
        kCGWindowName, kCGWindowNumber, kCGWindowOwnerName, kCGWindowOwnerPID,
    };

    use super::{Inside, PtRect, Screen, TopWindow};
    use crate::clipboard::single_url;

    /// How long one question to another app may take before it is abandoned.
    const APP_ANSWER_SECONDS: f32 = 0.4;
    /// How far up from the element under the point to look for a link.
    const MAX_CLIMB: usize = 7;
    /// The most selected text a pull will carry.
    const MAX_SELECTION_CHARS: usize = 1_000_000;

    // ----- displays and windows: the window server ------------------------

    pub fn screens() -> Vec<Screen> {
        let Ok(ids) = CGDisplay::active_displays() else {
            return Vec::new();
        };
        let mut screens: Vec<Screen> = ids
            .into_iter()
            .map(|id| {
                let display = CGDisplay::new(id);
                let bounds = display.bounds();
                // A Retina mode has more pixels than points across.
                let scale = display
                    .display_mode()
                    .filter(|mode| mode.width() > 0)
                    .map(|mode| mode.pixel_width() as f64 / mode.width() as f64)
                    .filter(|scale| *scale > 0.0)
                    .unwrap_or(1.0);
                Screen { frame: from_cg(bounds), scale }
            })
            .collect();
        let sharpest = screens.iter().map(|s| s.scale).fold(1.0, f64::max);
        screens.iter_mut().for_each(|s| s.scale = sharpest);
        screens
    }

    /// The frontmost ordinary window that covers a point. `None` over bare
    /// desktop.
    pub fn top_window_at(x: f64, y: f64) -> Option<TopWindow> {
        // The list comes front to back, so the first window that covers the
        // point is the one the person sees there.
        let windows: CFArray = copy_window_info(
            kCGWindowListOptionOnScreenOnly | kCGWindowListExcludeDesktopElements,
            kCGNullWindowID,
        )?;
        let own_pid = std::process::id() as i64;

        for entry in windows.iter() {
            let window: CFDictionary = unsafe { CFDictionary::wrap_under_get_rule(*entry as CFDictionaryRef) };
            // Layer 0 is where apps keep their ordinary windows. The menu
            // bar, the Dock, menus and overlays like Fling's own are above.
            if number(&window, unsafe { kCGWindowLayer }) != Some(0.0) {
                continue;
            }
            let pid = number(&window, unsafe { kCGWindowOwnerPID }).unwrap_or(-1.0) as i64;
            if pid == own_pid {
                continue;
            }
            // Some apps keep a see-through window around for their own use.
            if number(&window, unsafe { kCGWindowAlpha }).unwrap_or(1.0) < 0.05 {
                continue;
            }
            let Some(frame) = value(&window, unsafe { kCGWindowBounds })
                .and_then(|bounds| bounds.downcast::<CFDictionary>())
                .and_then(|bounds| CGRect::from_dict_representation(&bounds))
                .map(from_cg)
            else {
                continue;
            };
            if !frame.contains(x, y) {
                continue;
            }
            return Some(TopWindow {
                id: number(&window, unsafe { kCGWindowNumber }).unwrap_or(-1.0) as i64,
                pid: pid as i32,
                app: string(&window, unsafe { kCGWindowOwnerName }).unwrap_or_default(),
                title: string(&window, unsafe { kCGWindowName }).unwrap_or_default(),
                frame,
            });
        }
        None
    }

    /// Where the largest window of the app with this identifier is, and whether
    /// the front window on the desktop is one of its own. Fling's do not count.
    pub fn window_of(app: &str) -> Option<(PtRect, bool)> {
        let list = copy_window_info(kCGWindowListOptionOnScreenOnly | kCGWindowListExcludeDesktopElements, kCGNullWindowID)?;
        let own_pid = std::process::id() as i32;
        let mut known: Vec<(i32, bool)> = Vec::new();
        let mut front = None;
        let mut largest: Option<PtRect> = None;
        for entry in list.iter() {
            let window: CFDictionary = unsafe { CFDictionary::wrap_under_get_rule(*entry as CFDictionaryRef) };
            let pid = number(&window, unsafe { kCGWindowOwnerPID }).unwrap_or(-1.0) as i32;
            if number(&window, unsafe { kCGWindowLayer }) != Some(0.0) || pid == own_pid {
                continue;
            }
            let is_it = match known.iter().find(|(seen, _)| *seen == pid) {
                Some((_, is_it)) => *is_it,
                None => {
                    let is_it = identifier(pid).as_deref() == Some(app);
                    known.push((pid, is_it));
                    is_it
                }
            };
            front.get_or_insert(is_it);
            if !is_it {
                continue;
            }
            let frame = value(&window, unsafe { kCGWindowBounds })
                .and_then(|bounds| bounds.downcast::<CFDictionary>())
                .and_then(|bounds| CGRect::from_dict_representation(&bounds))
                .map(from_cg);
            if let Some(frame) = frame {
                if largest.is_none_or(|l| frame.width * frame.height > l.width * l.height) {
                    largest = Some(frame);
                }
            }
        }
        largest.map(|frame| (frame, front == Some(true)))
    }

    /// The identifier of a running app, for example "com.apple.finder".
    fn identifier(pid: i32) -> Option<String> {
        use objc2::runtime::AnyObject;
        use objc2::{class, msg_send};

        objc2::rc::autoreleasepool(|_| unsafe {
            let app: *mut AnyObject = msg_send![class!(NSRunningApplication), runningApplicationWithProcessIdentifier: pid];
            if app.is_null() {
                return None;
            }
            let name: *mut AnyObject = msg_send![app, bundleIdentifier];
            if name.is_null() {
                return None;
            }
            let text: *const c_char = msg_send![name, UTF8String];
            (!text.is_null()).then(|| std::ffi::CStr::from_ptr(text).to_string_lossy().into_owned())
        })
    }

    // ----- the picture under the overlay: the window server ----------------

    pub fn may_look() -> bool {
        ScreenCaptureAccess.preflight()
    }

    pub fn ask_to_look() {
        ScreenCaptureAccess.request();
    }

    /// The windows on a screen, the front one first, and the number of Fling's
    /// overlay there. The menu bar, the Dock and menus are left out: they are not
    /// things that lie on the desktop.
    pub fn windows_on(screen: PtRect) -> (Vec<PtRect>, Option<u32>) {
        let mut windows = Vec::new();
        let mut overlay = None;
        let all = kCGWindowListOptionOnScreenOnly | kCGWindowListExcludeDesktopElements;
        let Some(list) = copy_window_info(all, kCGNullWindowID) else {
            return (windows, overlay);
        };
        let own_pid = std::process::id() as f64;
        for entry in list.iter() {
            let window: CFDictionary = unsafe { CFDictionary::wrap_under_get_rule(*entry as CFDictionaryRef) };
            let layer = number(&window, unsafe { kCGWindowLayer }).unwrap_or(-1.0);
            let own = number(&window, unsafe { kCGWindowOwnerPID }) == Some(own_pid);
            let Some(frame) = value(&window, unsafe { kCGWindowBounds })
                .and_then(|bounds| bounds.downcast::<CFDictionary>())
                .and_then(|bounds| CGRect::from_dict_representation(&bounds))
                .map(from_cg)
            else {
                continue;
            };
            let across = (frame.x + frame.width).min(screen.x + screen.width) - frame.x.max(screen.x);
            let down = (frame.y + frame.height).min(screen.y + screen.height) - frame.y.max(screen.y);
            if across <= 0.0 || down <= 0.0 {
                continue;
            }
            if own && layer == OVERLAY_LAYER {
                overlay = number(&window, unsafe { kCGWindowNumber }).map(|n| n as u32);
            } else if (0.0..DOCK_LAYER).contains(&layer) && number(&window, unsafe { kCGWindowAlpha }).unwrap_or(1.0) > 0.4 {
                windows.push(frame);
            }
        }
        (windows, overlay)
    }

    /// Where overlay.rs puts the overlay, and where the Dock is.
    const OVERLAY_LAYER: f64 = 25.0;
    const DOCK_LAYER: f64 = 20.0;

    type Raw = *mut c_void;
    type Shoot = unsafe extern "C" fn(CGRect, u32, u32, u32) -> Raw;

    unsafe extern "C" {
        fn dlsym(library: Raw, name: *const c_char) -> Raw;
        fn sysctlbyname(name: *const c_char, old: *mut c_void, size: *mut usize, new: *mut c_void, length: usize) -> i32;

        fn CGImageGetWidth(image: Raw) -> usize;
        fn CGImageGetHeight(image: Raw) -> usize;
        fn CGImageRelease(image: Raw);
        fn CGColorSpaceCreateWithName(name: CFStringRef) -> Raw;
        fn CGColorSpaceRelease(space: Raw);
        fn CGColorSpaceCopyICCData(space: Raw) -> CFDataRef;
        fn CGBitmapContextCreate(data: Raw, width: usize, height: usize, bits: usize, row: usize, space: Raw, info: u32) -> Raw;
        fn CGContextSetInterpolationQuality(context: Raw, quality: i32);
        fn CGContextDrawImage(context: Raw, rect: CGRect, image: Raw);
        fn CGContextRelease(context: Raw);
        static kCGColorSpaceSRGB: CFStringRef;
        static kCGColorSpaceDisplayP3: CFStringRef;
    }

    /// Apple calls this the old way, and has kept it. Should it ever go, Fling
    /// still starts, and things land without a still. The new way hands over its
    /// first picture several times later.
    fn shoot() -> Option<Shoot> {
        const ANYWHERE: Raw = -2isize as Raw;
        let found = unsafe { dlsym(ANYWHERE, c"CGWindowListCreateImage".as_ptr()) };
        (!found.is_null()).then(|| unsafe { std::mem::transmute::<Raw, Shoot>(found) })
    }

    /// The pixels of `screen`, as if nothing from the overlay up were there: blue,
    /// green, red and one unused. In a known set of colours, or the page would
    /// show them a little differently from the screen itself.
    ///
    /// Without an overlay it is everything.
    pub fn look_under(overlay: Option<u32>, screen: PtRect, most: (u32, u32), wide: bool) -> Option<(u32, u32, Vec<u8>)> {
        const BEST_RESOLUTION: u32 = 1 << 3;
        const BLUE_FIRST: u32 = 6 | 2 << 12; // no alpha, 32 bits, little end first
        const EXACT: i32 = 1;
        const SMOOTH: i32 = 4;

        let bounds = CGRect::new(&CGPoint::new(screen.x, screen.y), &CGSize::new(screen.width, screen.height));
        let (which, window) = match overlay {
            Some(number) => (kCGWindowListOptionOnScreenBelowWindow, number),
            None => (kCGWindowListOptionOnScreenOnly, kCGNullWindowID),
        };
        unsafe {
            let image = shoot()?(bounds, which, window, BEST_RESOLUTION);
            if image.is_null() {
                return None;
            }
            let (across, down) = (CGImageGetWidth(image), CGImageGetHeight(image));
            let (width, height) = (across.min(most.0 as usize), down.min(most.1 as usize));
            let mut pixels = vec![0u8; width * height * 4];
            let space = CGColorSpaceCreateWithName(if wide { kCGColorSpaceDisplayP3 } else { kCGColorSpaceSRGB });
            let context = CGBitmapContextCreate(pixels.as_mut_ptr() as Raw, width, height, 8, width * 4, space, BLUE_FIRST);
            let drawn = !context.is_null();
            if drawn {
                CGContextSetInterpolationQuality(context, if (width, height) == (across, down) { EXACT } else { SMOOTH });
                let all = CGRect::new(&CGPoint::new(0.0, 0.0), &CGSize::new(width as f64, height as f64));
                CGContextDrawImage(context, all, image);
                CGContextRelease(context);
            }
            CGColorSpaceRelease(space);
            CGImageRelease(image);
            drawn.then_some((width as u32, height as u32, pixels))
        }
    }

    /// What Display P3 is, for whoever is given pixels in its colours. It has all
    /// that the screen of a Mac can show.
    pub fn wide_profile() -> Option<Vec<u8>> {
        unsafe {
            let space = CGColorSpaceCreateWithName(kCGColorSpaceDisplayP3);
            if space.is_null() {
                return None;
            }
            let data = CGColorSpaceCopyICCData(space);
            CGColorSpaceRelease(space);
            (!data.is_null()).then(|| CFData::wrap_under_create_rule(data).bytes().to_vec())
        }
    }

    /// How round the corners of a window are. macOS does not say, and since 26 it
    /// depends on the window; this is what one with a plain title bar has.
    pub fn roundness() -> f64 {
        let mut text = [0u8; 32];
        let mut size = text.len();
        let read = unsafe {
            sysctlbyname(c"kern.osproductversion".as_ptr(), text.as_mut_ptr() as Raw, &mut size, std::ptr::null_mut(), 0)
        };
        let version = std::str::from_utf8(&text).ok().and_then(|t| t.split('.').next()?.trim_end_matches('\0').parse::<u32>().ok());
        match version {
            Some(major) if read == 0 && major >= 26 => 16.0,
            _ => 10.0,
        }
    }

    fn from_cg(r: CGRect) -> PtRect {
        PtRect { x: r.origin.x, y: r.origin.y, width: r.size.width, height: r.size.height }
    }

    fn value(dictionary: &CFDictionary, key: CFStringRef) -> Option<CFType> {
        let found = dictionary.find(key as *const c_void)?;
        Some(unsafe { CFType::wrap_under_get_rule(*found as CFTypeRef) })
    }

    fn number(dictionary: &CFDictionary, key: CFStringRef) -> Option<f64> {
        value(dictionary, key)?.downcast::<CFNumber>()?.to_f64()
    }

    fn string(dictionary: &CFDictionary, key: CFStringRef) -> Option<String> {
        Some(value(dictionary, key)?.downcast::<CFString>()?.to_string())
    }

    // ----- the clipboard ----------------------------------------------------

    /// macOS counts every change to the clipboard.
    pub fn clipboard_changes() -> u32 {
        use objc2::runtime::AnyObject;
        use objc2::{class, msg_send};

        objc2::rc::autoreleasepool(|_| unsafe {
            let board: *mut AnyObject = msg_send![class!(NSPasteboard), generalPasteboard];
            if board.is_null() {
                return 0;
            }
            let count: isize = msg_send![board, changeCount];
            count as u32
        })
    }

    // ----- inside other apps: Accessibility ---------------------------------

    type AXUIElementRef = CFTypeRef;

    const AX_SUCCESS: i32 = 0;
    const AX_VALUE_POINT: u32 = 1;
    const AX_VALUE_SIZE: u32 = 2;

    #[link(name = "ApplicationServices", kind = "framework")]
    unsafe extern "C" {
        static kAXTrustedCheckOptionPrompt: CFStringRef;

        fn AXIsProcessTrusted() -> u8;
        fn AXIsProcessTrustedWithOptions(options: CFDictionaryRef) -> u8;
        fn AXUIElementCreateSystemWide() -> AXUIElementRef;
        fn AXUIElementCreateApplication(pid: i32) -> AXUIElementRef;
        fn AXUIElementSetMessagingTimeout(element: AXUIElementRef, seconds: f32) -> i32;
        fn AXUIElementGetPid(element: AXUIElementRef, pid: *mut i32) -> i32;
        fn AXUIElementCopyElementAtPosition(
            application: AXUIElementRef,
            x: f32,
            y: f32,
            element: *mut AXUIElementRef,
        ) -> i32;
        fn AXUIElementCopyAttributeValue(element: AXUIElementRef, attribute: CFStringRef, value: *mut CFTypeRef)
            -> i32;
        fn AXUIElementCopyParameterizedAttributeValue(
            element: AXUIElementRef,
            attribute: CFStringRef,
            parameter: CFTypeRef,
            value: *mut CFTypeRef,
        ) -> i32;
        fn AXUIElementSetAttributeValue(element: AXUIElementRef, attribute: CFStringRef, value: CFTypeRef) -> i32;
        fn AXValueGetValue(value: CFTypeRef, kind: u32, into: *mut c_void) -> u8;
    }

    unsafe extern "C" {
        /// The path of a running program, from the system library.
        fn proc_pidpath(pid: i32, buffer: *mut c_void, size: u32) -> i32;
    }

    /// Whether the person has let Fling use Accessibility. Never asks: that is
    /// permit.rs.
    pub fn allowed() -> bool {
        unsafe { AXIsProcessTrusted() != 0 }
    }

    /// Has macOS show its own explanation, with a button that opens the right page
    /// of System Settings, and puts Fling on the list there.
    pub fn ask_to_reach() {
        unsafe {
            let prompt = CFString::wrap_under_get_rule(kAXTrustedCheckOptionPrompt);
            let options = CFDictionary::from_CFType_pairs(&[(prompt.as_CFType(), CFBoolean::true_value().as_CFType())]);
            AXIsProcessTrustedWithOptions(options.as_concrete_TypeRef());
        }
    }

    /// Everything on the desktop at once, for "which element has the
    /// keyboard". Setting the timeout on it sets it for every question this
    /// process asks, so an app that has stopped responding cannot hang a grab.
    fn system_wide() -> Option<CFType> {
        let all = owned(unsafe { AXUIElementCreateSystemWide() })?;
        unsafe { AXUIElementSetMessagingTimeout(all.as_CFTypeRef(), APP_ANSWER_SECONDS) };
        Some(all)
    }

    fn owned(reference: CFTypeRef) -> Option<CFType> {
        (!reference.is_null()).then(|| unsafe { CFType::wrap_under_create_rule(reference) })
    }

    fn attribute(element: &CFType, name: &'static str) -> Option<CFType> {
        let name = CFString::from_static_string(name);
        let mut value: CFTypeRef = std::ptr::null();
        let result =
            unsafe { AXUIElementCopyAttributeValue(element.as_CFTypeRef(), name.as_concrete_TypeRef(), &mut value) };
        if result != AX_SUCCESS {
            return None;
        }
        owned(value)
    }

    fn text(element: &CFType, name: &'static str) -> Option<String> {
        Some(attribute(element, name)?.downcast::<CFString>()?.to_string())
    }

    /// The selected text of a web page. Pages in Safari, and in anything
    /// else built on WebKit or Chromium, do not have the plain
    /// `AXSelectedText` that text fields have. They mark where the selection
    /// starts and ends and turn a pair of marks into text when asked.
    fn selected_in_page(element: &CFType) -> Option<String> {
        let marks = attribute(element, "AXSelectedTextMarkerRange")?;
        let name = CFString::from_static_string("AXStringForTextMarkerRange");
        let mut value: CFTypeRef = std::ptr::null();
        let result = unsafe {
            AXUIElementCopyParameterizedAttributeValue(
                element.as_CFTypeRef(),
                name.as_concrete_TypeRef(),
                marks.as_CFTypeRef(),
                &mut value,
            )
        };
        if result != AX_SUCCESS {
            return None;
        }
        Some(owned(value)?.downcast::<CFString>()?.to_string())
    }

    fn frame_of(element: &CFType) -> Option<PtRect> {
        let position = attribute(element, "AXPosition")?;
        let size = attribute(element, "AXSize")?;
        let mut origin = CGPoint::new(0.0, 0.0);
        let mut extent = CGSize::new(0.0, 0.0);
        let read = unsafe {
            AXValueGetValue(position.as_CFTypeRef(), AX_VALUE_POINT, &mut origin as *mut CGPoint as *mut c_void) != 0
                && AXValueGetValue(size.as_CFTypeRef(), AX_VALUE_SIZE, &mut extent as *mut CGSize as *mut c_void) != 0
        };
        (read && extent.width > 0.0 && extent.height > 0.0).then_some(PtRect {
            x: origin.x,
            y: origin.y,
            width: extent.width,
            height: extent.height,
        })
    }

    /// Browsers describe their pages only once something asks them to. This
    /// is the asking. Once per app, the first time the marker is over it.
    fn wake(application: &CFType, pid: i32) {
        static WOKEN: Mutex<Option<HashSet<i32>>> = Mutex::new(None);
        let mut woken = WOKEN.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if !woken.get_or_insert_with(HashSet::new).insert(pid) {
            return;
        }
        // Chromium, and apps built on Electron. An app that does not know
        // this request ignores it.
        switch_on(application, "AXManualAccessibility");
        // Firefox and its relatives (Zen) only listen to the older request.
        // Other apps take that one to mean a screen reader is running and
        // behave differently for it, so it goes to those browsers alone.
        if is_gecko(pid) {
            switch_on(application, "AXEnhancedUserInterface");
        }
    }

    fn switch_on(application: &CFType, name: &'static str) {
        let name = CFString::from_static_string(name);
        unsafe {
            AXUIElementSetAttributeValue(
                application.as_CFTypeRef(),
                name.as_concrete_TypeRef(),
                CFBoolean::true_value().as_CFTypeRef(),
            );
        }
    }

    /// Whether a process is a browser built on Firefox's engine. Those keep
    /// the engine in a file called XUL next to the program itself.
    fn is_gecko(pid: i32) -> bool {
        let mut path = [0u8; 4096];
        let length = unsafe { proc_pidpath(pid, path.as_mut_ptr() as *mut c_void, path.len() as u32) };
        if length <= 0 {
            return false;
        }
        let program = std::path::PathBuf::from(String::from_utf8_lossy(&path[..length as usize]).into_owned());
        program.parent().is_some_and(|folder| folder.join("XUL").exists())
    }

    /// A link or a picture at the point, if the app there describes one.
    pub fn inside_at(window: &TopWindow, x: f64, y: f64) -> Option<Inside> {
        if !allowed() {
            return None;
        }
        system_wide()?;
        // Asking the window's own app, not the whole desktop, keeps Fling's
        // overlay (which is on top while the marker shows) out of the answer.
        let application = owned(unsafe { AXUIElementCreateApplication(window.pid) })?;
        wake(&application, window.pid);

        let mut found: AXUIElementRef = std::ptr::null();
        let result =
            unsafe { AXUIElementCopyElementAtPosition(application.as_CFTypeRef(), x as f32, y as f32, &mut found) };
        if result != AX_SUCCESS {
            return None;
        }
        let mut current = owned(found)?;

        let mut picture = None;
        for depth in 0..MAX_CLIMB {
            let role = text(&current, "AXRole").unwrap_or_default();

            if role == "AXLink" {
                let address = attribute(&current, "AXURL")
                    .and_then(|url| url.downcast::<CFURL>())
                    .map(|url| url.get_string().to_string())
                    .and_then(|url| single_url(&url));
                if let (Some(url), Some(frame)) = (address, frame_of(&current)) {
                    return Some(Inside::Link { url, frame });
                }
            }

            // Only the element directly under the point counts as a picture;
            // a link around it, found further up, still wins.
            if role == "AXImage" && depth == 0 {
                if let Some(frame) = frame_of(&current) {
                    let name = text(&current, "AXDescription").or_else(|| text(&current, "AXTitle")).unwrap_or_default();
                    picture = Some(Inside::Image { name, frame });
                }
            }

            // A page or a window is as far up as a link can be.
            if role == "AXWebArea" || role == "AXWindow" || role == "AXApplication" {
                break;
            }
            match attribute(&current, "AXParent") {
                Some(parent) => current = parent,
                None => break,
            }
        }
        picture
    }

    /// The text selected where the keyboard is. Read directly, so nothing is
    /// typed into the app (a faked Command-C would replace what is on the
    /// clipboard).
    pub fn selected_text() -> Option<String> {
        if !allowed() {
            return None;
        }
        let all = system_wide()?;
        let mut element = attribute(&all, "AXFocusedUIElement").or_else(|| {
            // Some apps only answer when asked themselves.
            let application = attribute(&all, "AXFocusedApplication")?;
            attribute(&application, "AXFocusedUIElement")
        })?;

        let mut pid = 0;
        unsafe { AXUIElementGetPid(element.as_CFTypeRef(), &mut pid) };
        if pid == std::process::id() as i32 {
            return None;
        }

        for _ in 0..MAX_CLIMB {
            if text(&element, "AXSubrole").as_deref() == Some("AXSecureTextField") {
                return None;
            }
            // The first element that knows about selected text decides.
            if let Some(selected) = text(&element, "AXSelectedText").or_else(|| selected_in_page(&element)) {
                // U+FFFC is what a page puts where a picture sits in the text.
                let selected: String =
                    selected.chars().filter(|c| *c != '\u{FFFC}').take(MAX_SELECTION_CHARS).collect();
                return (!selected.trim().is_empty()).then_some(selected);
            }
            element = attribute(&element, "AXParent")?;
        }
        None
    }
}

/// Stand-ins, so this file can be checked by the compiler on Windows too
/// (see `grab.rs`). They are never run.
#[cfg(not(target_os = "macos"))]
mod system {
    use super::{Inside, PtRect, Screen, TopWindow};

    pub fn may_look() -> bool {
        false
    }

    pub fn ask_to_look() {}

    pub fn allowed() -> bool {
        false
    }

    pub fn ask_to_reach() {}

    pub fn window_of(_app: &str) -> Option<(PtRect, bool)> {
        None
    }

    pub fn windows_on(_screen: PtRect) -> (Vec<PtRect>, Option<u32>) {
        (Vec::new(), None)
    }

    pub fn look_under(_overlay: Option<u32>, _screen: PtRect, _most: (u32, u32), _wide: bool) -> Option<(u32, u32, Vec<u8>)> {
        None
    }

    pub fn wide_profile() -> Option<Vec<u8>> {
        None
    }

    pub fn roundness() -> f64 {
        0.0
    }

    pub fn screens() -> Vec<Screen> {
        Vec::new()
    }

    pub fn top_window_at(_x: f64, _y: f64) -> Option<TopWindow> {
        None
    }

    pub fn inside_at(_window: &TopWindow, _x: f64, _y: f64) -> Option<Inside> {
        None
    }

    pub fn selected_text() -> Option<String> {
        None
    }

    pub fn clipboard_changes() -> u32 {
        0
    }
}

#[cfg(test)]
mod tests {
    use super::super::cut_png;
    use super::*;

    fn retina() -> Vec<Screen> {
        vec![Screen { frame: PtRect { x: 0.0, y: 0.0, width: 1512.0, height: 982.0 }, scale: 2.0 }]
    }

    #[test]
    fn a_box_on_whole_points_needs_no_cutting() {
        let shot = plan_shot(PxRect { left: 300, top: 1820, right: 700, bottom: 1940 }, 2.0, &retina()).unwrap();
        assert_eq!(shot, Shot { region: [150, 910, 200, 60], keep: [0, 0, 400, 120] });
    }

    #[test]
    fn a_box_on_odd_pixels_is_cut_out_of_a_larger_picture() {
        let shot = plan_shot(PxRect { left: 301, top: 1821, right: 702, bottom: 1942 }, 2.0, &retina()).unwrap();
        // Points 150..351 and 910..971 hold pixels 300..702 and 1820..1942.
        assert_eq!(shot, Shot { region: [150, 910, 201, 61], keep: [1, 1, 401, 121] });
    }

    #[test]
    fn only_the_part_on_a_screen_is_taken() {
        let shot = plan_shot(PxRect { left: -200, top: -100, right: 401, bottom: 300 }, 2.0, &retina()).unwrap();
        assert_eq!(shot, Shot { region: [0, 0, 201, 150], keep: [0, 0, 401, 300] });
        assert_eq!(plan_shot(PxRect { left: 90000, top: 90000, right: 90300, bottom: 90200 }, 2.0, &retina()), None);
        assert_eq!(plan_shot(PxRect { left: 10, top: 10, right: 10, bottom: 50 }, 2.0, &retina()), None);
    }

    #[test]
    fn points_become_pixels() {
        let window = PtRect { x: 100.5, y: 40.0, width: 300.0, height: 200.25 };
        assert_eq!(window.pixels(2.0), PxRect { left: 201, top: 80, right: 801, bottom: 481 });
        assert!(window.contains(100.5, 40.0) && !window.contains(400.5, 40.0));
    }

    #[test]
    fn windows_are_called_by_app_and_title() {
        assert_eq!(window_label("Notes", "Shopping list"), "Notes - Shopping list");
        assert_eq!(window_label("Notes", ""), "Notes");
        assert_eq!(window_label("Notes", "Notes"), "Notes");
        assert_eq!(window_label("", "Untitled"), "Untitled");
        assert_eq!(window_label(" ", ""), "Window");
    }

    #[test]
    fn a_piece_comes_out_the_right_way_round() {
        // Four by two pixels. Each says where it is: blue the column, green the row.
        let pixels: Vec<u8> = (0..2).flat_map(|y| (0..4).flat_map(move |x| [x, y, 9, 0])).collect();
        let (width, height, rgba) = piece(&pixels, (4, 2), [1, 1, 2, 1], (1.0, 1.0)).unwrap();
        assert_eq!((width, height, rgba), (2, 1, vec![9, 1, 1, 255, 9, 1, 2, 255]));
        // Asked for in the pixels of a monitor that is twice as sharp.
        let (width, height, rgba) = piece(&pixels, (4, 2), [4, 0, 4, 2], (0.5, 0.5)).unwrap();
        assert_eq!((width, height, rgba), (2, 1, vec![9, 0, 2, 255, 9, 0, 3, 255]));
        assert_eq!(piece(&pixels, (4, 2), [4, 0, 4, 2], (1.0, 1.0)), None);
    }

    #[test]
    fn a_cut_picture_keeps_the_right_pixels() {
        // Four pixels in a row: red, green, blue, white.
        let row = vec![255, 0, 0, 255, 0, 255, 0, 255, 0, 0, 255, 255, 255, 255, 255, 255];
        let png = super::super::encode_png(4, 1, row).unwrap();
        let cut = cut_png(&png, [1, 0, 2, 1]).unwrap();
        let back = image::load_from_memory(&cut).unwrap().to_rgba8();
        assert_eq!(back.dimensions(), (2, 1));
        assert_eq!(back.into_raw(), vec![0, 255, 0, 255, 0, 0, 255, 255]);
    }
}
