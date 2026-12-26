//! Whether there is a newer Fling. While Fling is used it asks GitHub, at most about
//! once a day, which full release is the latest. It says nothing about this computer
//! and fetches nothing else: what comes of it is a card in the window, and the browser
//! gets the file when somebody presses "Download".

use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use tauri_plugin_opener::OpenerExt;

use crate::state::{lock, Ctx, Shared};

/// The latest full release. Pre-releases and drafts are not what this names.
const LATEST: &str = "https://api.github.com/repos/AlenVelocity/fling/releases/latest";
const RELEASES: &str = "https://github.com/AlenVelocity/fling/releases";

/// How the file for this computer ends, and what any file for it would end in.
#[cfg(target_os = "macos")]
const FILE: (&str, &str) = ("_universal.dmg", ".dmg");
#[cfg(not(target_os = "macos"))]
const FILE: (&str, &str) = ("_x64-setup.exe", ".exe");

/// How long GitHub is left alone after an answer of any kind, and after none.
const ANSWERED: u64 = 24 * 60 * 60 * 1000;
const UNHEARD: u64 = 60 * 60 * 1000;

/// "v0.10.0" as numbers, or 0.9.1 would be the newer one.
fn numbers(version: &str) -> Option<[u32; 3]> {
    let mut parts = version.strip_prefix('v').unwrap_or(version).split('.');
    let mut next = || {
        let part = parts.next()?;
        part.bytes().all(|b| b.is_ascii_digit()).then(|| part.parse().ok())?
    };
    let all = [next()?, next()?, next()?];
    parts.next().is_none().then_some(all)
}

fn is_newer(version: &str, than: &str) -> bool {
    matches!((numbers(version), numbers(than)), (Some(a), Some(b)) if a > b)
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Release {
    version: String,
    /// Where this computer gets it. `None` when there is no file for it.
    link: Option<String>,
}

/// What GitHub said, if it is a release. The link is put together here, so that no
/// answer can send anybody anywhere else.
fn read(answer: &str, (suffix, ending): (&str, &str)) -> Option<Release> {
    #[derive(Deserialize)]
    struct Answer {
        tag_name: String,
        #[serde(default)]
        draft: bool,
        #[serde(default)]
        prerelease: bool,
        #[serde(default)]
        assets: Vec<Asset>,
    }
    #[derive(Deserialize)]
    struct Asset {
        name: String,
    }

    let Answer { tag_name: tag, draft, prerelease, assets } = serde_json::from_str(answer).ok()?;
    let [major, minor, patch] = numbers(&tag).filter(|_| !draft && !prerelease)?;
    let version = format!("{major}.{minor}.{patch}");
    let file = format!("Fling_{version}{suffix}");
    let link = if assets.iter().any(|asset| asset.name == file) {
        Some(format!("{RELEASES}/download/{tag}/{file}"))
    } else if assets.iter().any(|asset| asset.name.ends_with(ending)) {
        // It is called something else by now. A person can tell which one it is.
        Some(format!("{RELEASES}/tag/{tag}"))
    } else {
        None
    };
    Some(Release { version, link })
}

/// What is known of it, kept in `settings.json`.
#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Heard {
    latest: Option<Release>,
    /// The version "Later" was pressed for. It is quiet about that one.
    later: Option<String>,
    /// GitHub is not asked again before this, in milliseconds since 1970.
    not_before: u64,
}

impl Heard {
    fn is_due(&self, now: u64) -> bool {
        // Further away than it is ever put, it was written with the clock wrong.
        now >= self.not_before || self.not_before - now > ANSWERED
    }

    /// `None` when nobody answered. Only a release takes the place of what was known.
    fn hear(&mut self, answer: Option<Option<Release>>, now: u64) {
        self.not_before = now + if answer.is_some() { ANSWERED } else { UNHEARD };
        if let Some(Some(release)) = answer {
            self.latest = Some(release);
        }
    }

    /// The release to tell somebody about who has `mine`, and where to get it.
    fn newer(&self, mine: &str) -> Option<(&str, &str)> {
        let Release { version, link } = self.latest.as_ref()?;
        is_newer(version, mine).then_some((version.as_str(), link.as_deref()?))
    }

    fn put_off(&mut self, mine: &str) {
        self.later = self.newer(mine).map(|(version, _)| version.to_string());
    }
}

/// What the window is told.
#[derive(Debug, Clone, Serialize)]
pub struct UiUpdate {
    version: String,
    /// It was put off, and only Options still has it.
    later: bool,
    /// This Mac has allowed Fling something, which it forgets with a new build.
    asks_again: bool,
}

pub fn ui(ctx: &Ctx) -> Option<UiUpdate> {
    let settings = lock(&ctx.settings);
    let (version, _) = settings.update.newer(&mine(ctx))?;
    let may = crate::permit::allowed();
    Some(UiUpdate {
        version: version.to_string(),
        later: settings.update.later.as_deref() == Some(version),
        asks_again: cfg!(target_os = "macos") && (may.screen || may.apps),
    })
}

pub fn mine(ctx: &Ctx) -> String {
    ctx.app.package_info().version.to_string()
}

/// Fling is being used. Asks, if it is time to.
pub fn look(ctx: &Shared) {
    static ASKING: AtomicBool = AtomicBool::new(false);
    if !lock(&ctx.settings).update.is_due(now()) || ASKING.swap(true, Ordering::SeqCst) {
        return;
    }
    let ctx = ctx.clone();
    tauri::async_runtime::spawn(async move {
        let answer = tauri::async_runtime::spawn_blocking(ask).await.ok().flatten();
        let release = answer.map(|text| read(&text, FILE));
        lock(&ctx.settings).change_update(|update| update.hear(release, now()));
        ASKING.store(false, Ordering::SeqCst);
        ctx.refresh_ui();
    });
}

/// What GitHub answers, whatever that is. `None` without a connection.
fn ask() -> Option<String> {
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(15)))
        .http_status_as_error(false)
        // It has to call itself something.
        .user_agent("Fling")
        .tls_config(
            ureq::tls::TlsConfig::builder()
                .provider(ureq::tls::TlsProvider::NativeTls)
                .root_certs(ureq::tls::RootCerts::PlatformVerifier)
                .build(),
        )
        .build()
        .into();
    let from = crate::debug_env("FLING_LATEST").unwrap_or_else(|| LATEST.to_string());
    let mut answer = agent.get(&from).header("Accept", "application/vnd.github+json").call().ok()?;
    // Whatever cannot be read is an answer too, and not a reason to ask again.
    Some(answer.body_mut().with_config().limit(1 << 20).read_to_string().unwrap_or_default())
}

/// "Download". The browser fetches the file.
#[tauri::command]
pub fn update_get(ctx: tauri::State<Shared>) {
    let link = lock(&ctx.settings).update.newer(&mine(&ctx)).map(|(_, link)| link.to_string());
    let Some(link) = link else {
        return;
    };
    if crate::debug_env("FLING_DRY_OPEN").is_some() {
        eprintln!("[fling] dry run, would open {link}");
    } else if let Err(e) = ctx.app.opener().open_url(&link, None::<&str>) {
        eprintln!("[fling] could not open {link}: {e}");
    }
}

#[tauri::command]
pub fn update_later(ctx: tauri::State<Shared>) {
    let mine = mine(&ctx);
    lock(&ctx.settings).change_update(|update| update.put_off(&mine));
    ctx.refresh_ui();
}

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis() as u64)
}

#[cfg(test)]
mod tests {
    use super::*;

    const MAC: (&str, &str) = ("_universal.dmg", ".dmg");
    const WINDOWS: (&str, &str) = ("_x64-setup.exe", ".exe");

    fn answer(tag: &str, files: &[&str]) -> String {
        let assets: Vec<_> = files.iter().map(|name| serde_json::json!({ "name": name, "size": 1 })).collect();
        serde_json::json!({ "tag_name": tag, "name": "Fling", "draft": false, "prerelease": false, "assets": assets }).to_string()
    }

    fn found(tag: &str) -> Heard {
        let file = format!("Fling_{}_universal.dmg", tag.trim_start_matches('v'));
        let mut heard = Heard::default();
        heard.hear(Some(read(&answer(tag, &[&file]), MAC)), 0);
        heard
    }

    #[test]
    fn versions_are_numbers() {
        assert!(is_newer("0.10.0", "0.9.1"));
        assert!(is_newer("v0.2.1", "0.2.0"));
        assert!(is_newer("1.0.0", "0.99.99"));
        assert!(!is_newer("0.2.1", "0.2.1"));
        assert!(!is_newer("0.1.0", "0.2.1"));
        for odd in ["", "v", "0.3", "0.3.0.1", "0.3.0-beta", "0.3.x", "+0.3.0", "0.+3.0", " 0.3.0", "0..3", "99999999999.0.0", "vv1.0.0"] {
            assert!(!is_newer(odd, "0.2.1"), "{odd}");
            assert!(!is_newer("9.9.9", odd), "{odd}");
        }
    }

    #[test]
    fn the_link_is_the_file_for_this_computer() {
        let files = ["Fling_0.3.0.apk", "Fling_0.3.0_universal.dmg", "Fling_0.3.0_x64-setup.exe"];
        let link = |files: &[&str], file| read(&answer("v0.3.0", files), file).unwrap().link;
        assert_eq!(link(&files, MAC).unwrap(), "https://github.com/AlenVelocity/fling/releases/download/v0.3.0/Fling_0.3.0_universal.dmg");
        assert_eq!(link(&files, WINDOWS).unwrap(), "https://github.com/AlenVelocity/fling/releases/download/v0.3.0/Fling_0.3.0_x64-setup.exe");
        // Called something else, and not there at all.
        assert_eq!(link(&["Fling_0.3.0_arm64.dmg"], MAC).unwrap(), "https://github.com/AlenVelocity/fling/releases/tag/v0.3.0");
        assert_eq!(link(&["Fling_0.3.0.apk"], WINDOWS), None);
        assert_eq!(link(&[], MAC), None);
    }

    #[test]
    fn an_odd_answer_says_nothing() {
        for odd in ["", "null", "[]", "{}", "<html>", r#"{"message":"API rate limit exceeded"}"#, r#"{"tag_name":7}"#, r#"{"tag_name":"nightly"}"#, r#"{"tag_name":"../../evil"}"#] {
            assert_eq!(read(odd, MAC), None, "{odd}");
        }
        assert_eq!(read(r#"{"tag_name":"v0.3.0","prerelease":true}"#, MAC), None);
        assert_eq!(read(r#"{"tag_name":"v0.3.0","draft":true}"#, MAC), None);
        // What was known before stays known.
        let mut heard = found("v0.3.0");
        heard.hear(Some(None), 5);
        heard.hear(None, 6);
        assert_eq!(heard.newer("0.2.1").unwrap().0, "0.3.0");
    }

    #[test]
    fn it_tells_only_whoever_has_an_older_one() {
        let heard = found("v0.3.0");
        assert_eq!(heard.newer("0.2.1").unwrap().0, "0.3.0");
        assert_eq!(heard.newer("0.3.0"), None);
        assert_eq!(heard.newer("0.4.0"), None);
        assert_eq!(Heard::default().newer("0.2.1"), None);
        // Nothing for this computer is nothing to tell.
        let mut heard = Heard::default();
        heard.hear(Some(read(&answer("v0.3.0", &["Fling_0.3.0.apk"]), MAC)), 0);
        assert_eq!(heard.newer("0.2.1"), None);
    }

    #[test]
    fn later_is_for_one_version() {
        let mut heard = found("v0.3.0");
        heard.put_off("0.2.1");
        assert_eq!(heard.later.as_deref(), Some("0.3.0"));
        // It can still be had from Options.
        assert!(heard.newer("0.2.1").is_some());
        let file = answer("v0.3.1", &["Fling_0.3.1_universal.dmg"]);
        heard.hear(Some(read(&file, MAC)), 0);
        assert_ne!(heard.later.as_deref(), heard.newer("0.2.1").map(|(version, _)| version));
    }

    #[test]
    fn asks_about_once_a_day() {
        let mut heard = Heard::default();
        let start = 1_800_000_000_000;
        assert!(heard.is_due(start));
        // An answer that says nothing is an answer.
        heard.hear(Some(None), start);
        assert!(!heard.is_due(start + ANSWERED - 1));
        assert!(heard.is_due(start + ANSWERED));
        // Without a connection it can be tried sooner, but not at every turn.
        heard.hear(None, start);
        assert!(!heard.is_due(start + UNHEARD - 1));
        assert!(heard.is_due(start + UNHEARD));
        // The clock was a year ahead when it was asked.
        heard.hear(Some(None), start + 365 * ANSWERED);
        assert!(heard.is_due(start));
    }
}
