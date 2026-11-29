//! Grabs on Windows.
//!
//! Windows answers "what is at this pixel" through UI Automation, the same
//! interface screen readers use. It is COM, and it talks to other apps, so
//! every question is asked on one dedicated thread ([`Prober`]) and a slow or
//! hung app can only ever delay that thread.

use std::path::PathBuf;
use std::sync::mpsc;

use tokio::sync::oneshot;
use windows::core::{Interface, BOOL};
use windows::Win32::Foundation::{HWND, LPARAM, POINT, RECT};
use windows::Win32::Graphics::Dwm::{DwmGetWindowAttribute, DWMWA_CLOAKED, DWMWA_EXTENDED_FRAME_BOUNDS};
use windows::Win32::Graphics::Gdi::{
    BitBlt, CreateCompatibleBitmap, CreateCompatibleDC, DeleteDC, DeleteObject, GetDC, GetDIBits, GetMonitorInfoW,
    MonitorFromWindow, ReleaseDC, SelectObject, BITMAPINFO, BITMAPINFOHEADER, BI_RGB, DIB_RGB_COLORS, MONITORINFO,
    MONITOR_DEFAULTTONEAREST, SRCCOPY,
};
use windows::Win32::System::Com::{
    CoCreateInstance, CoInitializeEx, CoTaskMemFree, IServiceProvider, CLSCTX_ALL, COINIT_MULTITHREADED,
};
use windows::Win32::System::DataExchange::GetClipboardSequenceNumber;
use windows::Win32::System::Threading::GetCurrentProcessId;
use windows::Win32::System::Variant::VARIANT;
use windows::Win32::UI::Accessibility::{
    CUIAutomation8, IUIAutomation2, IUIAutomationElement, IUIAutomationLegacyIAccessiblePattern,
    IUIAutomationTextPattern, IUIAutomationTreeWalker, IUIAutomationValuePattern, UIA_DocumentControlTypeId,
    UIA_HyperlinkControlTypeId, UIA_ImageControlTypeId, UIA_LegacyIAccessiblePatternId, UIA_ListItemControlTypeId,
    UIA_TextPatternId, UIA_ValuePatternId, UIA_WindowControlTypeId,
};
use windows::Win32::UI::Shell::{
    IFolderView, IPersistFolder2, IShellBrowser, IShellWindows, IWebBrowserApp, SHGetPathFromIDListW,
    SID_STopLevelBrowser, ShellWindows, CSIDL_DESKTOP, SWC_DESKTOP, SWFO_NEEDDISPATCH,
};
use windows::Win32::UI::WindowsAndMessaging::{
    EnumWindows, GetClassNameW, GetSystemMetrics, GetWindowLongW, GetWindowTextW, GetWindowThreadProcessId, IsIconic,
    IsWindowVisible, IsZoomed, GWL_EXSTYLE, SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN, SM_XVIRTUALSCREEN,
    SM_YVIRTUALSCREEN, WS_EX_LAYERED, WS_EX_TRANSPARENT,
};

use super::{encode_png, short, PxRect, Target, What};
use crate::clipboard::single_url;

/// How long one question to another app may take before it is abandoned.
const APP_ANSWER_MS: u32 = 400;
/// A picture smaller than this on either side is an icon, not worth taking.
const SMALLEST_IMAGE: i32 = 64;
/// How far up from the element under the point to look for a link or a file.
const MAX_CLIMB: usize = 7;
/// The most selected text a pull will carry.
const MAX_SELECTION_CHARS: i32 = 1_000_000;

enum Job {
    At { x: i32, y: i32, screen: PxRect, reply: oneshot::Sender<Target> },
    Selection { reply: oneshot::Sender<Option<String>> },
    FilePath { window: isize, name: String, reply: oneshot::Sender<Option<PathBuf>> },
}

/// The thread that asks other apps questions.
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
    pub async fn at(&self, x: i32, y: i32, screen: PxRect) -> Option<Target> {
        let (reply, answer) = oneshot::channel();
        self.jobs.send(Job::At { x, y, screen, reply }).ok()?;
        answer.await.ok()
    }

    /// The text selected in the app that has the keyboard, if any.
    pub async fn selection(&self) -> Option<String> {
        let (reply, answer) = oneshot::channel();
        self.jobs.send(Job::Selection { reply }).ok()?;
        answer.await.ok().flatten()
    }

    /// The full path of a file shown in an Explorer window or on the desktop.
    pub async fn file_path(&self, window: isize, name: String) -> Option<PathBuf> {
        let (reply, answer) = oneshot::channel();
        self.jobs.send(Job::FilePath { window, name, reply }).ok()?;
        answer.await.ok().flatten()
    }
}

/// UI Automation, set up once on the prober thread.
struct Uia {
    automation: IUIAutomation2,
    walker: IUIAutomationTreeWalker,
    own_pid: i32,
}

fn run(inbox: mpsc::Receiver<Job>) {
    let uia = unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let made: windows::core::Result<Uia> = (|| {
            let automation: IUIAutomation2 = CoCreateInstance(&CUIAutomation8, None, CLSCTX_ALL)?;
            // An app that has stopped responding must not hang a grab.
            let _ = automation.SetConnectionTimeout(APP_ANSWER_MS);
            let _ = automation.SetTransactionTimeout(APP_ANSWER_MS);
            let walker = automation.ControlViewWalker()?;
            Ok(Uia { automation, walker, own_pid: GetCurrentProcessId() as i32 })
        })();
        match made {
            Ok(uia) => Some(uia),
            Err(e) => {
                eprintln!("[fling] UI Automation is unavailable, grabs will be screenshots only: {e}");
                None
            }
        }
    };

    for job in inbox {
        match job {
            Job::At { x, y, screen, reply } => {
                let _ = reply.send(target_at(uia.as_ref(), x, y, screen));
            }
            Job::Selection { reply } => {
                let _ = reply.send(uia.as_ref().and_then(selected_text));
            }
            Job::FilePath { window, name, reply } => {
                let _ = reply.send(explorer_path(window, &name));
            }
        }
    }
}

// ----- what is at a point ----------------------------------------------------

fn target_at(uia: Option<&Uia>, x: i32, y: i32, screen: PxRect) -> Target {
    let Some(window) = top_window_at(x, y) else {
        // Bare desktop. An icon there is still a file.
        if let Some(found) = uia.and_then(|u| specific_at(u, x, y, None, screen)) {
            return found;
        }
        return Target { what: What::Screen, rect: screen, label: "This screen".into() };
    };

    if let Some(found) = uia.and_then(|u| specific_at(u, x, y, Some(&window), screen)) {
        return found;
    }
    let label = if window.title.trim().is_empty() { "Window".to_string() } else { short(&window.title, 60) };
    Target { what: What::Window, rect: window.rect, label }
}

/// A link, file or picture at the point, if the app there describes one.
fn specific_at(uia: &Uia, x: i32, y: i32, window: Option<&TopWindow>, screen: PxRect) -> Option<Target> {
    unsafe {
        let element = uia.automation.ElementFromPoint(POINT { x, y }).ok()?;
        // Fling's own windows (a toast, the pairing window) are not for taking.
        if element.CurrentProcessId().ok()? == uia.own_pid {
            return None;
        }

        // Files are only looked for where files are shown.
        let in_explorer = match window {
            Some(w) => w.class == "CabinetWClass",
            None => true,
        };
        let limit = window.map(|w| w.rect);

        let mut picture: Option<Target> = None;
        let mut current = element;
        for depth in 0..MAX_CLIMB {
            let kind = current.CurrentControlType().ok()?;

            if kind == UIA_HyperlinkControlTypeId {
                if let Some(url) = link_address(&current) {
                    let rect = bounds(&current, limit)?;
                    let label = crate::throws::host_of(&url);
                    return Some(Target { what: What::Link { url }, rect, label });
                }
            }

            if kind == UIA_ListItemControlTypeId && in_explorer {
                let name = current.CurrentName().ok()?.to_string();
                if !name.trim().is_empty() {
                    let rect = bounds(&current, limit)?;
                    let what = What::File {
                        name: name.clone(),
                        window: window.map(|w| w.hwnd).unwrap_or(0),
                        window_rect: window.map(|w| w.rect).unwrap_or(screen),
                    };
                    return Some(Target { what, rect, label: short(&name, 60) });
                }
            }

            // Only the element directly under the point counts as a picture;
            // a link around it, found further up, still wins.
            if kind == UIA_ImageControlTypeId && depth == 0 {
                if let Some(rect) = bounds(&current, limit) {
                    if rect.width() >= SMALLEST_IMAGE && rect.height() >= SMALLEST_IMAGE {
                        let name = current.CurrentName().map(|n| n.to_string()).unwrap_or_default();
                        let label = if name.trim().is_empty() { "Picture".to_string() } else { short(&name, 60) };
                        picture = Some(Target { what: What::Image, rect, label });
                    }
                }
            }

            // A page or a window is as far up as a link can be.
            if kind == UIA_DocumentControlTypeId || kind == UIA_WindowControlTypeId {
                break;
            }
            match uia.walker.GetParentElement(&current) {
                Ok(parent) => current = parent,
                Err(_) => break,
            }
        }
        picture
    }
}

/// A link's address. Browsers publish it as the element's value.
fn link_address(element: &IUIAutomationElement) -> Option<String> {
    unsafe {
        if let Ok(value) = element.GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId) {
            if let Some(url) = value.CurrentValue().ok().and_then(|v| single_url(&v.to_string())) {
                return Some(url);
            }
        }
        let legacy = element
            .GetCurrentPatternAs::<IUIAutomationLegacyIAccessiblePattern>(UIA_LegacyIAccessiblePatternId)
            .ok()?;
        single_url(&legacy.CurrentValue().ok()?.to_string())
    }
}

/// An element's rectangle, cut down to the window it is in.
fn bounds(element: &IUIAutomationElement, limit: Option<PxRect>) -> Option<PxRect> {
    let rect = from_win(unsafe { element.CurrentBoundingRectangle().ok()? });
    let rect = match limit {
        Some(limit) => rect.intersect(&limit)?,
        None => rect,
    };
    (rect.width() > 0 && rect.height() > 0).then_some(rect)
}

// ----- top-level windows -----------------------------------------------------

struct TopWindow {
    hwnd: isize,
    rect: PxRect,
    class: String,
    title: String,
}

/// The frontmost real window that covers a point. `None` over bare desktop.
fn top_window_at(x: i32, y: i32) -> Option<TopWindow> {
    struct Search {
        x: i32,
        y: i32,
        own_pid: u32,
        found: Option<TopWindow>,
    }

    unsafe extern "system" fn visit(hwnd: HWND, lparam: LPARAM) -> BOOL {
        // EnumWindows walks from the front to the back, so the first window
        // that covers the point is the one the person sees there.
        let search = unsafe { &mut *(lparam.0 as *mut Search) };
        unsafe {
            if !IsWindowVisible(hwnd).as_bool() || IsIconic(hwnd).as_bool() {
                return BOOL(1);
            }
            let mut pid = 0u32;
            GetWindowThreadProcessId(hwnd, Some(&mut pid));
            if pid == search.own_pid {
                return BOOL(1);
            }
            // Windows that let clicks through are overlays, like Fling's own.
            let style = GetWindowLongW(hwnd, GWL_EXSTYLE) as u32;
            if style & WS_EX_TRANSPARENT.0 != 0 && style & WS_EX_LAYERED.0 != 0 {
                return BOOL(1);
            }
            // "Cloaked" windows are on another virtual desktop or suspended.
            let mut cloaked = 0u32;
            let _ = DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, &mut cloaked as *mut u32 as *mut _, 4);
            if cloaked != 0 {
                return BOOL(1);
            }
            let Some(rect) = window_rect(hwnd) else {
                return BOOL(1);
            };
            if !rect.contains(search.x, search.y) {
                return BOOL(1);
            }

            let class = class_name(hwnd);
            // The desktop itself is a window. Reaching it means nothing else
            // covers the point.
            if class == "Progman" || class == "WorkerW" {
                return BOOL(0);
            }
            let mut title = [0u16; 256];
            let length = GetWindowTextW(hwnd, &mut title).max(0) as usize;
            search.found = Some(TopWindow {
                hwnd: hwnd.0 as isize,
                rect,
                class,
                title: String::from_utf16_lossy(&title[..length]),
            });
            BOOL(0)
        }
    }

    let mut search = Search { x, y, own_pid: unsafe { GetCurrentProcessId() }, found: None };
    // EnumWindows reports "failure" when the callback stops it early.
    let _ = unsafe { EnumWindows(Some(visit), LPARAM(&mut search as *mut Search as isize)) };
    search.found
}

fn class_name(hwnd: HWND) -> String {
    let mut buffer = [0u16; 128];
    let length = unsafe { GetClassNameW(hwnd, &mut buffer) }.max(0) as usize;
    String::from_utf16_lossy(&buffer[..length])
}

/// The window as it looks on screen, without the invisible resize border.
fn window_rect(hwnd: HWND) -> Option<PxRect> {
    unsafe {
        let mut frame = RECT::default();
        DwmGetWindowAttribute(
            hwnd,
            DWMWA_EXTENDED_FRAME_BOUNDS,
            &mut frame as *mut RECT as *mut _,
            size_of::<RECT>() as u32,
        )
        .ok()?;
        let mut rect = from_win(frame);

        // A maximised window hangs a few pixels over every edge of its
        // monitor. Cut it back to what is visible.
        if IsZoomed(hwnd).as_bool() {
            let mut info = MONITORINFO { cbSize: size_of::<MONITORINFO>() as u32, ..Default::default() };
            if GetMonitorInfoW(MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST), &mut info).as_bool() {
                rect = rect.intersect(&from_win(info.rcWork))?;
            }
        }
        (rect.width() > 0 && rect.height() > 0).then_some(rect)
    }
}

// ----- selected text ---------------------------------------------------------

/// The text selected where the keyboard is. Read directly, so nothing is
/// typed into the app (a faked Ctrl+C would stop a command in a terminal).
fn selected_text(uia: &Uia) -> Option<String> {
    unsafe {
        let mut element = uia.automation.GetFocusedElement().ok()?;
        if element.CurrentProcessId().ok()? == uia.own_pid {
            return None;
        }
        for _ in 0..MAX_CLIMB {
            if element.CurrentIsPassword().map(|p| p.as_bool()).unwrap_or(false) {
                return None;
            }
            if let Ok(text) = element.GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId) {
                let ranges = text.GetSelection().ok()?;
                let mut selected = String::new();
                for index in 0..ranges.Length().ok()? {
                    let range = ranges.GetElement(index).ok()?;
                    selected.push_str(&range.GetText(MAX_SELECTION_CHARS).ok()?.to_string());
                }
                // The first element that knows about text decides.
                return (!selected.trim().is_empty()).then_some(selected);
            }
            element = uia.walker.GetParentElement(&element).ok()?;
        }
        None
    }
}

/// A number Windows raises every time the clipboard's content changes.
pub fn clipboard_sequence() -> u32 {
    unsafe { GetClipboardSequenceNumber() }
}

// ----- files in Explorer -----------------------------------------------------

/// Finds the file an Explorer item stands for.
///
/// Explorer shows a name; the folder it is showing comes from the shell.
/// `window` is 0 for an icon on the desktop.
fn explorer_path(window: isize, shown_name: &str) -> Option<PathBuf> {
    let folders = unsafe { explorer_folders(window) };
    // The folder of the tab in front comes first.
    folders.iter().find_map(|folder| file_named(folder, shown_name))
}

/// The folders open in one Explorer window (one per tab), visible tab first.
unsafe fn explorer_folders(window: isize) -> Vec<PathBuf> {
    let mut front = Vec::new();
    let mut behind = Vec::new();
    unsafe {
        let Ok(shell) = CoCreateInstance::<_, IShellWindows>(&ShellWindows, None, CLSCTX_ALL) else {
            return front;
        };

        let mut browsers: Vec<windows::Win32::System::Com::IDispatch> = Vec::new();
        if window == 0 {
            let mut hwnd = 0i32;
            let desktop = VARIANT::from(CSIDL_DESKTOP as i32);
            if let Ok(found) = shell.FindWindowSW(&desktop, &VARIANT::default(), SWC_DESKTOP, &mut hwnd, SWFO_NEEDDISPATCH) {
                browsers.push(found);
            }
        } else {
            for index in 0..shell.Count().unwrap_or(0) {
                let Ok(item) = shell.Item(&VARIANT::from(index)) else {
                    continue;
                };
                let same_window = item
                    .cast::<IWebBrowserApp>()
                    .and_then(|app| app.HWND())
                    .is_ok_and(|hwnd| hwnd.0 == window);
                if same_window {
                    browsers.push(item);
                }
            }
        }

        for browser in browsers {
            let found: windows::core::Result<(PathBuf, bool)> = (|| {
                let services: IServiceProvider = browser.cast()?;
                let shell_browser: IShellBrowser = services.QueryService(&SID_STopLevelBrowser)?;
                let view = shell_browser.QueryActiveShellView()?;
                let visible = view.GetWindow().is_ok_and(|hwnd| IsWindowVisible(hwnd).as_bool());
                let folder: IPersistFolder2 = view.cast::<IFolderView>()?.GetFolder()?;
                let id_list = folder.GetCurFolder()?;
                let mut path = [0u16; 260];
                let ok = SHGetPathFromIDListW(id_list, &mut path).as_bool();
                CoTaskMemFree(Some(id_list as *const _));
                if !ok {
                    // "This PC", search results and the like are not folders on disk.
                    return Err(windows::core::Error::empty());
                }
                let length = path.iter().position(|c| *c == 0).unwrap_or(path.len());
                Ok((PathBuf::from(String::from_utf16_lossy(&path[..length])), visible))
            })();
            match found {
                Ok((path, true)) => front.push(path),
                Ok((path, false)) => behind.push(path),
                Err(_) => {}
            }
        }
    }
    front.extend(behind);
    front
}

/// The file in `folder` that Explorer would show as `shown_name`. Explorer
/// usually hides extensions, so "report" has to find "report.pdf".
fn file_named(folder: &std::path::Path, shown_name: &str) -> Option<PathBuf> {
    let exact = folder.join(shown_name);
    if exact.is_file() {
        return Some(exact);
    }
    let mut by_stem: Vec<PathBuf> = std::fs::read_dir(folder)
        .ok()?
        .filter_map(|entry| entry.ok().map(|e| e.path()))
        .filter(|path| path.is_file() && path.file_stem().is_some_and(|stem| stem.to_string_lossy() == shown_name))
        .collect();
    by_stem.sort();
    by_stem.into_iter().next()
}

// ----- screenshots -----------------------------------------------------------

/// The whole desktop, every monitor together.
pub fn virtual_screen() -> PxRect {
    unsafe {
        let left = GetSystemMetrics(SM_XVIRTUALSCREEN);
        let top = GetSystemMetrics(SM_YVIRTUALSCREEN);
        PxRect {
            left,
            top,
            right: left + GetSystemMetrics(SM_CXVIRTUALSCREEN),
            bottom: top + GetSystemMetrics(SM_CYVIRTUALSCREEN),
        }
    }
}

/// A PNG of what is on screen inside `rect`. Blocks; call it off the async
/// threads. Windows works in pixels throughout, so the display's scale
/// factor is not needed here; macOS needs it.
pub fn capture(rect: PxRect, _scale: f64) -> Option<Vec<u8>> {
    let rect = rect.intersect(&virtual_screen())?;
    let (width, height) = (rect.width(), rect.height());
    let mut pixels = vec![0u8; width as usize * height as usize * 4];

    let copied = unsafe {
        let screen = GetDC(None);
        let memory = CreateCompatibleDC(Some(screen));
        let bitmap = CreateCompatibleBitmap(screen, width, height);
        let before = SelectObject(memory, bitmap.into());

        let blitted = BitBlt(memory, 0, 0, width, height, Some(screen), rect.left, rect.top, SRCCOPY).is_ok();

        // A negative height asks for rows from the top down.
        let mut info = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: width,
                biHeight: -height,
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB.0,
                ..Default::default()
            },
            ..Default::default()
        };
        // The bitmap must not be selected into a DC while its bits are read.
        SelectObject(memory, before);
        let rows = GetDIBits(memory, bitmap, 0, height as u32, Some(pixels.as_mut_ptr() as *mut _), &mut info, DIB_RGB_COLORS);

        let _ = DeleteObject(bitmap.into());
        let _ = DeleteDC(memory);
        ReleaseDC(None, screen);
        blitted && rows == height
    };
    if !copied {
        return None;
    }

    // Windows hands back blue, green, red and an unused byte.
    for pixel in pixels.chunks_exact_mut(4) {
        pixel.swap(0, 2);
        pixel[3] = 255;
    }
    encode_png(width as u32, height as u32, pixels)
}

fn from_win(r: RECT) -> PxRect {
    PxRect { left: r.left, top: r.top, right: r.right, bottom: r.bottom }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_a_file_by_the_name_explorer_shows() {
        let dir = std::env::temp_dir().join(format!("fling-grab-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("report.pdf"), b"x").unwrap();
        std::fs::write(dir.join("notes"), b"x").unwrap();
        std::fs::create_dir_all(dir.join("folder")).unwrap();

        assert_eq!(file_named(&dir, "report.pdf"), Some(dir.join("report.pdf")));
        assert_eq!(file_named(&dir, "report"), Some(dir.join("report.pdf")));
        assert_eq!(file_named(&dir, "notes"), Some(dir.join("notes")));
        assert_eq!(file_named(&dir, "folder"), None);
        assert_eq!(file_named(&dir, "missing"), None);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
