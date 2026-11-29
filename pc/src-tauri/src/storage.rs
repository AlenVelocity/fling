//! Where thrown files go: `Downloads/Fling`.

use std::path::{Path, PathBuf};

/// A name is used as-is unless it could escape the folder or upset Windows.
pub fn safe_name(raw: &str) -> String {
    // Keep only the last path component, whatever separators the phone used.
    let base = raw.rsplit(['/', '\\']).next().unwrap_or("");

    let mut cleaned: String = base
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if c.is_control() => '_',
            c => c,
        })
        .collect();

    // Windows drops trailing dots and spaces, which would change the name.
    cleaned = cleaned.trim().trim_end_matches(['.', ' ']).to_string();

    if cleaned.is_empty() {
        return "file".to_string();
    }

    // CON, NUL, COM1 and friends are devices, with or without an extension.
    let stem = cleaned.split('.').next().unwrap_or("").to_ascii_uppercase();
    let reserved = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || (stem.len() == 4
            && (stem.starts_with("COM") || stem.starts_with("LPT"))
            && stem.as_bytes()[3].is_ascii_digit());
    if reserved {
        cleaned.insert(0, '_');
    }

    // Leave room for " (12)" and the temporary suffix inside the 255 limit.
    const MAX: usize = 180;
    if cleaned.chars().count() > MAX {
        let (stem, ext) = split_ext(&cleaned);
        let keep = MAX.saturating_sub(ext.chars().count());
        let stem: String = stem.chars().take(keep).collect();
        cleaned = format!("{stem}{ext}");
    }
    cleaned
}

/// "report.final.pdf" -> ("report.final", ".pdf"). No extension -> (name, "").
fn split_ext(name: &str) -> (&str, &str) {
    match name.rfind('.') {
        Some(i) if i > 0 => name.split_at(i),
        _ => (name, ""),
    }
}

/// The first of `name`, `name (2)`, `name (3)`... that is not taken in `dir`.
pub fn free_path(dir: &Path, name: &str) -> PathBuf {
    let first = dir.join(name);
    if !first.exists() {
        return first;
    }
    let (stem, ext) = split_ext(name);
    for n in 2..10_000 {
        let candidate = dir.join(format!("{stem} ({n}){ext}"));
        if !candidate.exists() {
            return candidate;
        }
    }
    dir.join(format!("{stem} ({}){ext}", rand::random::<u32>()))
}

/// A path next to the final one that holds the bytes while they arrive.
pub fn part_path(dir: &Path) -> PathBuf {
    dir.join(format!(".fling-{:08x}.part", rand::random::<u32>()))
}

/// "1.2 MB", "840 KB", "12 bytes".
pub fn human_size(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    let b = bytes as f64;
    if b < KB {
        format!("{bytes} bytes")
    } else if b < KB * KB {
        format!("{:.0} KB", b / KB)
    } else if b < KB * KB * KB {
        format!("{:.1} MB", b / (KB * KB))
    } else {
        format!("{:.2} GB", b / (KB * KB * KB))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strips_paths_and_reserved_characters() {
        assert_eq!(safe_name("../../etc/passwd"), "passwd");
        assert_eq!(safe_name("C:\\Windows\\system32\\evil.dll"), "evil.dll");
        assert_eq!(safe_name("what?.txt"), "what_.txt");
        assert_eq!(safe_name("a<b>c:d.png"), "a_b_c_d.png");
        assert_eq!(safe_name("trailing. . "), "trailing");
        assert_eq!(safe_name(""), "file");
        assert_eq!(safe_name("   "), "file");
        assert_eq!(safe_name(".."), "file");
    }

    #[test]
    fn renames_device_names() {
        assert_eq!(safe_name("CON"), "_CON");
        assert_eq!(safe_name("nul.txt"), "_nul.txt");
        assert_eq!(safe_name("COM1.log"), "_COM1.log");
        assert_eq!(safe_name("COMET.log"), "COMET.log");
        assert_eq!(safe_name("console.log"), "console.log");
    }

    #[test]
    fn keeps_the_extension_when_shortening() {
        let long = format!("{}.jpeg", "x".repeat(400));
        let out = safe_name(&long);
        assert!(out.ends_with(".jpeg"));
        assert_eq!(out.chars().count(), 180);
    }

    #[test]
    fn finds_a_free_name() {
        let dir = std::env::temp_dir().join(format!("fling-test-{:08x}", rand::random::<u32>()));
        std::fs::create_dir_all(&dir).unwrap();
        assert_eq!(free_path(&dir, "a.txt"), dir.join("a.txt"));
        std::fs::write(dir.join("a.txt"), b"1").unwrap();
        assert_eq!(free_path(&dir, "a.txt"), dir.join("a (2).txt"));
        std::fs::write(dir.join("a (2).txt"), b"2").unwrap();
        assert_eq!(free_path(&dir, "a.txt"), dir.join("a (3).txt"));
        std::fs::write(dir.join("noext"), b"3").unwrap();
        assert_eq!(free_path(&dir, "noext"), dir.join("noext (2)"));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn formats_sizes() {
        assert_eq!(human_size(12), "12 bytes");
        assert_eq!(human_size(860_000), "840 KB");
        assert_eq!(human_size(1_300_000), "1.2 MB");
    }
}
