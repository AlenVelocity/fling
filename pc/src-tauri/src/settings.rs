//! What the person has chosen on this computer: how a throw arrives, and whether
//! Fling is dark.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::permit::Kind;
use crate::storage;
use crate::update::Heard;

/// The ways a throw can arrive on the screen, by the names PROTOCOL.md has for
/// them.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LandingStyle {
    #[default]
    Silk,
    Flock,
    Glass,
    Slam,
    Surface,
}

impl LandingStyle {
    pub fn from_name(name: &str) -> Option<Self> {
        serde_json::from_value(serde_json::Value::String(name.to_string())).ok()
    }
}

/// `settings.json` in the app's data folder.
#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub landing: LandingStyle,
    /// Yellow on ink. Fling is yellow whatever the rest of the computer is, until
    /// somebody asks for this.
    pub dark: bool,
    /// What a Mac has to allow and this build of Fling has already offered to help
    /// with. A Mac forgets what it allowed when Fling is updated.
    offered: Vec<Kind>,
    offered_by: u64,
    pub update: Heard,
    #[serde(skip)]
    path: PathBuf,
}

impl Settings {
    pub fn load(dir: &Path) -> Self {
        let path = dir.join("settings.json");
        let mut settings: Settings = std::fs::read_to_string(&path)
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default();
        settings.path = path;
        settings
    }

    /// Returns whether this is a change.
    pub fn set_landing(&mut self, landing: LandingStyle) -> bool {
        if self.landing == landing {
            return false;
        }
        self.landing = landing;
        self.save();
        true
    }

    pub fn set_dark(&mut self, dark: bool) {
        if self.dark != dark {
            self.dark = dark;
            self.save();
        }
    }

    /// Returns whether this is the first time for this `build`.
    #[cfg_attr(not(target_os = "macos"), allow(dead_code))]
    pub fn offer(&mut self, kind: Kind, build: u64) -> bool {
        if self.offered_by != build {
            self.offered_by = build;
            self.offered.clear();
        }
        if self.offered.contains(&kind) {
            return false;
        }
        self.offered.push(kind);
        self.save();
        true
    }

    pub fn change_update(&mut self, change: impl FnOnce(&mut Heard)) {
        change(&mut self.update);
        self.save();
    }

    fn save(&self) {
        let text = serde_json::to_string_pretty(self).unwrap_or_default();
        if let Err(e) = storage::replace(&self.path, &text) {
            eprintln!("[fling] could not save {}: {e}", self.path.display());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remembers_the_landing() {
        let dir = std::env::temp_dir().join(format!("fling-settings-{:08x}", rand::random::<u32>()));
        let mut settings = Settings::load(&dir);
        assert_eq!(settings.landing, LandingStyle::Silk);
        assert!(!settings.set_landing(LandingStyle::Silk));
        assert!(settings.set_landing(LandingStyle::Flock));
        assert_eq!(Settings::load(&dir).landing, LandingStyle::Flock);

        assert!(!settings.dark);
        settings.set_dark(true);
        assert!(Settings::load(&dir).dark);

        assert!(settings.offer(Kind::Screen, 1));
        assert!(!Settings::load(&dir).offer(Kind::Screen, 1));
        assert!(Settings::load(&dir).offer(Kind::Apps, 1));
        assert!(Settings::load(&dir).offer(Kind::Screen, 2));
        assert_eq!(Settings::load(&dir).landing, LandingStyle::Flock);

        // A value from a newer version is not a reason to lose the file.
        std::fs::write(dir.join("settings.json"), r#"{"landing":"confetti"}"#).unwrap();
        assert_eq!(Settings::load(&dir).landing, LandingStyle::Silk);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn names_are_the_ones_on_the_wire() {
        for name in ["silk", "flock", "glass", "slam", "surface"] {
            let style = LandingStyle::from_name(name).unwrap();
            assert_eq!(serde_json::to_value(style).unwrap(), name);
        }
        assert_eq!(LandingStyle::from_name("Silk"), None);
        assert_eq!(LandingStyle::from_name(""), None);
    }
}
