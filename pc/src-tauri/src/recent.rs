//! What hangs in Fling's window: the newest things that are still in
//! `Downloads/Fling`. The folder is the only record. Nothing else is kept.

use std::fs::{DirEntry, Metadata};
use std::path::Path;
use std::time::UNIX_EPOCH;

use serde::Serialize;

use crate::{storage, throws};

/// How many hang on the line.
pub const SHOWN: usize = 9;
/// Nobody has this many. It only stops a folder that is not what it seems
/// from keeping the disk busy.
const LOOK_AT: usize = 20_000;
/// How many things peek out of a folder.
const PEEKS: usize = 3;
/// A picture larger than this is shown as a file, because the page would have
/// to unpack all of it to draw it the size of a stamp.
const LARGEST_PICTURE: u64 = 80 * 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct RecentFile {
    pub path: String,
    pub name: String,
    /// "3.1 MB", and for a folder "214 files, 1.7 GB".
    pub size: String,
    /// "image", "file" or "folder".
    pub kind: &'static str,
    /// Milliseconds since 1970.
    pub modified: u64,
    /// What peeks out of a folder, pictures first.
    pub peek: Vec<Peek>,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Peek {
    pub path: String,
    pub name: String,
    /// "image" or "file".
    pub kind: &'static str,
}

/// The newest `count` files and folders directly inside `dir`, newest first.
/// Reads the disk, so not for an async thread.
pub fn newest(dir: &Path, count: usize) -> Vec<RecentFile> {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return Vec::new(); // nothing has landed yet, so there is no folder
    };
    let mut found: Vec<(u64, String, Metadata, DirEntry)> = entries
        .take(LOOK_AT)
        .flatten()
        .filter_map(|entry| {
            let name = entry.file_name().to_string_lossy().into_owned();
            // A link is not followed, so it is neither a file nor a folder here.
            let meta = entry.metadata().ok()?;
            if !(meta.is_file() || meta.is_dir()) || is_unfinished(&name) || is_hidden(&name, &meta) {
                return None;
            }
            let modified = meta.modified().ok()?.duration_since(UNIX_EPOCH).ok()?.as_millis() as u64;
            Some((modified, name, meta, entry))
        })
        .collect();
    found.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
    found.truncate(count);

    found
        .into_iter()
        .map(|(modified, name, meta, entry)| {
            let path = entry.path();
            let (kind, size, peek) = if meta.is_dir() {
                let inside = Inside::of(&path);
                ("folder", throws::folder_line(inside.files, inside.bytes), inside.peek())
            } else {
                (kind_of(&name, meta.len()), storage::human_size(meta.len()), Vec::new())
            };
            RecentFile { path: path.to_string_lossy().into_owned(), name, size, kind, modified, peek }
        })
        .collect()
}

fn kind_of(name: &str, size: u64) -> &'static str {
    if is_picture(name) && size <= LARGEST_PICTURE { "image" } else { "file" }
}

/// Everything in a folder, all the way down.
#[derive(Default)]
struct Inside {
    files: u64,
    bytes: u64,
    pictures: Vec<Peek>,
    others: Vec<Peek>,
}

impl Inside {
    fn of(folder: &Path) -> Self {
        let mut inside = Self::default();
        let mut waiting = vec![folder.to_path_buf()];
        let mut looked_at = 0;
        while let Some(dir) = waiting.pop() {
            let Ok(entries) = std::fs::read_dir(&dir) else { continue };
            // By name, so that the same three peek out every time.
            let mut entries: Vec<_> = entries.take(LOOK_AT).flatten().collect();
            entries.sort_by_key(|entry| entry.file_name());
            for entry in entries {
                looked_at += 1;
                if looked_at > LOOK_AT {
                    return inside;
                }
                let name = entry.file_name().to_string_lossy().into_owned();
                let Ok(meta) = entry.metadata() else { continue };
                if is_hidden(&name, &meta) {
                    continue;
                }
                if meta.is_dir() {
                    waiting.push(entry.path());
                } else if meta.is_file() {
                    inside.add(entry.path().to_string_lossy().into_owned(), name, meta.len());
                }
            }
        }
        inside
    }

    fn add(&mut self, path: String, name: String, size: u64) {
        self.files += 1;
        self.bytes += size;
        let kind = kind_of(&name, size);
        let list = if kind == "image" { &mut self.pictures } else { &mut self.others };
        if list.len() < PEEKS {
            list.push(Peek { path, name, kind });
        }
    }

    fn peek(self) -> Vec<Peek> {
        self.pictures.into_iter().chain(self.others).take(PEEKS).collect()
    }
}

/// Fling's own half-arrived files start with a dot. These are the ones a
/// browser leaves, for somebody who saves to the same folder.
fn is_unfinished(name: &str) -> bool {
    let name = name.to_ascii_lowercase();
    [".part", ".partial", ".crdownload", ".download", ".tmp"].iter().any(|end| name.ends_with(end))
}

fn is_hidden(name: &str, meta: &Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        const HIDDEN: u32 = 0x2;
        if meta.file_attributes() & HIDDEN != 0 {
            return true;
        }
    }
    #[cfg(not(windows))]
    let _ = meta;
    name.starts_with('.')
}

fn is_picture(name: &str) -> bool {
    mime_guess::from_path(name).first_raw().is_some_and(|mime| mime.starts_with("image/"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, SystemTime};

    #[test]
    fn lists_the_newest_and_nothing_else() {
        let dir = std::env::temp_dir().join(format!("fling-recent-{:08x}", rand::random::<u32>()));
        assert_eq!(newest(&dir, 5), Vec::new());

        std::fs::create_dir_all(&dir).unwrap();
        let start = SystemTime::now() - Duration::from_secs(1000);
        let names = ["old.pdf", "photo.JPG", ".fling-1234.part", ".DS_Store", "movie.mp4.crdownload", "notes", "new.zip"];
        for (n, name) in names.iter().enumerate() {
            let file = std::fs::File::create(dir.join(name)).unwrap();
            file.set_len(2048).unwrap();
            file.set_modified(start + Duration::from_secs(n as u64)).unwrap();
        }

        let all = newest(&dir, 5);
        let seen: Vec<_> = all.iter().map(|f| (f.name.as_str(), f.kind)).collect();
        assert_eq!(seen, [("new.zip", "file"), ("notes", "file"), ("photo.JPG", "image"), ("old.pdf", "file")]);
        assert_eq!(all[0].size, "2 KB");
        assert_eq!(all[0].path, dir.join("new.zip").to_string_lossy());

        let two: Vec<_> = newest(&dir, 2).into_iter().map(|f| f.name).collect();
        assert_eq!(two, ["new.zip", "notes"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn a_folder_says_what_is_in_it() {
        let dir = std::env::temp_dir().join(format!("fling-recent-{:08x}", rand::random::<u32>()));
        std::fs::create_dir_all(dir.join("Lisbon/Day 2")).unwrap();
        std::fs::create_dir_all(dir.join("Old")).unwrap();
        std::fs::create_dir_all(dir.join(".fling-1234.part")).unwrap();
        for name in ["Lisbon/a.pdf", "Lisbon/b.jpg", "Lisbon/Day 2/c.png", "Lisbon/Day 2/d.mov", "Lisbon/.DS_Store"] {
            std::fs::write(dir.join(name), vec![0; 1024]).unwrap();
        }

        let all = newest(&dir, 5);
        assert_eq!(all.len(), 2);
        let lisbon = all.iter().find(|f| f.name == "Lisbon").unwrap();
        assert_eq!((lisbon.kind, lisbon.size.as_str()), ("folder", "4 files, 4 KB"));
        let peek: Vec<_> = lisbon.peek.iter().map(|p| (p.name.as_str(), p.kind)).collect();
        assert_eq!(peek, [("b.jpg", "image"), ("c.png", "image"), ("a.pdf", "file")]);
        let old = all.iter().find(|f| f.name == "Old").unwrap();
        assert_eq!((old.size.as_str(), old.peek.len()), ("Empty", 0));
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
