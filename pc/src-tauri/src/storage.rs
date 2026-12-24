//! Where thrown files go: `Downloads/Fling`.

use std::collections::HashSet;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{Duration, Instant};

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
    let (stem, ext) = split_ext(name);
    free(dir, name, |n| format!("{stem} ({n}){ext}"))
}

/// The same for a folder, whose name has no extension to keep: "v1.2" and then
/// "v1.2 (2)".
pub fn free_folder(dir: &Path, name: &str) -> PathBuf {
    free(dir, name, |n| format!("{name} ({n})"))
}

fn free(dir: &Path, name: &str, numbered: impl Fn(u32) -> String) -> PathBuf {
    let first = dir.join(name);
    if !first.exists() {
        return first;
    }
    // Asked for all at once: with thousands of the same name on a slow disk, one after
    // the other takes longer than a phone waits.
    let taken: HashSet<String> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|entry| entry.file_name().to_string_lossy().to_lowercase())
        .collect();
    (2..10_000)
        .map(&numbered)
        .filter(|name| !taken.contains(&name.to_lowercase()))
        .map(|name| dir.join(name))
        .find(|path| !path.exists())
        .unwrap_or_else(|| dir.join(numbered(rand::random())))
}

/// The hidden folder in `Downloads/Fling` for what is still arriving: on the same
/// disk, and nobody's but Fling's.
const ARRIVING: &str = ".fling-arriving";

/// A path that holds the bytes while they arrive. `make_room` first.
pub fn part_path(dir: &Path) -> PathBuf {
    dir.join(ARRIVING).join(format!("{:016x}.part", rand::random::<u64>()))
}

/// Whether `part_path` gave this name.
fn is_part(name: &str) -> bool {
    name.strip_suffix(".part").is_some_and(|hex| hex.len() == 16 && hex.bytes().all(|b| b.is_ascii_hexdigit()))
}

/// Makes the folder a `part_path` is in.
pub async fn make_room(part: &Path) -> std::io::Result<()> {
    let Some(arriving) = part.parent() else {
        return Ok(());
    };
    tokio::fs::create_dir_all(arriving).await?;
    #[cfg(windows)]
    {
        use windows::core::HSTRING;
        use windows::Win32::Storage::FileSystem::{SetFileAttributesW, FILE_ATTRIBUTE_HIDDEN};
        // A dot hides nothing on Windows.
        let _ = unsafe { SetFileAttributesW(&HSTRING::from(arriving), FILE_ATTRIBUTE_HIDDEN) };
    }
    Ok(())
}

/// Which of the two ways to find a free name.
pub enum Kept {
    File,
    Folder,
}

/// Gives what has arrived whole the first free name in `dir`, and says which.
/// Blocks.
///
/// Windows does not rename a folder while anybody has a file in it open, and a
/// virus scanner opens every new one for a moment. So a refusal is only believed
/// after a while.
pub fn publish(part: &Path, dir: &Path, name: &str, kept: Kept) -> std::io::Result<PathBuf> {
    /// Two phones may throw the same name at the same moment. That it is free is looked
    /// at once more and it is taken in one go, or a Mac would put the second file over
    /// the first.
    static NAMING: Mutex<()> = Mutex::new(());
    const PATIENCE: Duration = Duration::from_secs(8);
    // "Access is denied", and "another process is using the file".
    let in_use = |e: &std::io::Error| cfg!(windows) && matches!(e.raw_os_error(), Some(5 | 32));
    let began = Instant::now();
    loop {
        // Looking for it may take a while, and nobody has to wait for that.
        let target = match kept {
            Kept::File => free_path(dir, name),
            Kept::Folder => free_folder(dir, name),
        };
        let given = {
            let _alone = crate::state::lock(&NAMING);
            if target.exists() {
                continue;
            }
            std::fs::rename(part, &target)
        };
        match given {
            Err(e) if in_use(&e) && began.elapsed() < PATIENCE => std::thread::sleep(Duration::from_millis(40)),
            done => return done.map(|()| target),
        }
    }
}

/// Removes what was still arriving when Fling last ended: only from Fling's own
/// hidden folder, only under the names it gives, and only what nothing has been
/// written to for a day.
pub fn sweep(dir: &Path) {
    const OLD: Duration = Duration::from_secs(24 * 60 * 60);
    let arriving = dir.join(ARRIVING);
    // A link would lead to somebody else's folder.
    if !std::fs::symlink_metadata(&arriving).is_ok_and(|meta| meta.is_dir()) {
        return;
    }
    let Ok(entries) = std::fs::read_dir(arriving) else {
        return;
    };
    for entry in entries.flatten() {
        let Ok(meta) = entry.metadata() else {
            continue;
        };
        let old = meta.modified().ok().and_then(|at| at.elapsed().ok()).is_some_and(|age| age > OLD);
        if !old || !entry.file_name().to_str().is_some_and(is_part) {
            continue;
        }
        let path = entry.path();
        let gone = if meta.is_dir() { std::fs::remove_dir_all(&path) } else { std::fs::remove_file(&path) };
        if let Err(e) = gone {
            eprintln!("[fling] could not remove {}: {e}", path.display());
        }
    }
}

/// Puts `text` in a file in one go: whoever reads it finds the old text or the new
/// one, also when the computer goes off in between.
pub fn replace(path: &Path, text: &str) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let fresh = path.with_extension("new");
    let mut file = std::fs::File::create(&fresh)?;
    file.write_all(text.as_bytes())?;
    file.sync_all()?;
    drop(file);
    std::fs::rename(&fresh, path)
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

/// 1204 as "1,204".
pub fn thousands(n: u64) -> String {
    let digits = n.to_string();
    let mut out = String::new();
    for (i, digit) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(digit);
    }
    out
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
        std::fs::create_dir(dir.join("v1.2")).unwrap();
        assert_eq!(free_folder(&dir, "v1.2"), dir.join("v1.2 (2)"));
        for n in 4..3000 {
            std::fs::write(dir.join(format!("a ({n}).txt")), b"").unwrap();
        }
        assert_eq!(free_path(&dir, "a.txt"), dir.join("a (3).txt"));
        std::fs::write(dir.join("A (3).TXT"), b"").unwrap();
        assert_eq!(free_path(&dir, "a.txt"), dir.join("a (3000).txt"));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn the_same_name_at_the_same_moment_is_two_files() {
        let dir = std::env::temp_dir().join(format!("fling-test-{:08x}", rand::random::<u32>()));
        std::fs::create_dir_all(dir.join(ARRIVING)).unwrap();
        let together = std::sync::Barrier::new(16);
        let mut paths: Vec<PathBuf> = std::thread::scope(|scope| {
            let throws: Vec<_> = (0..16)
                .map(|n| {
                    let (dir, together) = (&dir, &together);
                    scope.spawn(move || {
                        let part = part_path(dir);
                        std::fs::write(&part, n.to_string()).unwrap();
                        together.wait();
                        publish(&part, dir, "a.txt", Kept::File).unwrap()
                    })
                })
                .collect();
            throws.into_iter().map(|t| t.join().unwrap()).collect()
        });
        paths.sort();
        paths.dedup();
        assert_eq!(paths.len(), 16);
        let mut read: Vec<u32> = paths.iter().map(|p| std::fs::read_to_string(p).unwrap().parse().unwrap()).collect();
        read.sort();
        assert_eq!(read, (0..16).collect::<Vec<_>>());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn only_old_leftovers_are_swept() {
        let dir = std::env::temp_dir().join(format!("fling-test-{:08x}", rand::random::<u32>()));
        let days_ago = std::time::SystemTime::now() - Duration::from_secs(3 * 24 * 60 * 60);
        let (file, folder, fresh) = (part_path(&dir), part_path(&dir), part_path(&dir));
        std::fs::create_dir_all(&folder).unwrap();
        let theirs = [dir.join("old.txt"), dir.join(ARRIVING).join("notes.part")];
        for old in [&file, &folder.join("a.txt"), &theirs[0], &theirs[1]] {
            std::fs::File::create(old).unwrap().set_modified(days_ago).unwrap();
        }
        std::fs::write(&fresh, "arriving").unwrap();
        #[cfg(unix)]
        std::fs::File::open(&folder).unwrap().set_modified(days_ago).unwrap();
        sweep(&dir);
        assert!(!file.exists() && fresh.exists());
        #[cfg(unix)]
        assert!(!folder.exists());
        assert!(theirs.iter().all(|path| path.exists()));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn a_file_is_replaced_whole() {
        let dir = std::env::temp_dir().join(format!("fling-test-{:08x}", rand::random::<u32>()));
        let path = dir.join("settings.json");
        replace(&path, "one").unwrap();
        replace(&path, "two").unwrap();
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "two");
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 1);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn formats_sizes() {
        assert_eq!(human_size(12), "12 bytes");
        assert_eq!(human_size(860_000), "840 KB");
        assert_eq!(human_size(1_300_000), "1.2 MB");
        assert_eq!([7, 214, 1204, 1_000_000].map(thousands), ["7", "214", "1,204", "1,000,000"]);
    }
}
