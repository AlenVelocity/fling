//! A whole folder on its way in, file by file (PROTOCOL.md, "A folder").
//!
//! Everything goes into a folder in a hidden one, which only gets its place and its
//! name when every file has arrived and been checked. So a folder in
//! `Downloads/Fling` is always whole, and one that failed leaves nothing.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::time::Instant;

use sha2::{Digest, Sha256};
use tokio::io::AsyncWriteExt;

use crate::storage;

const MOST_PARTS: usize = 32;
const LONGEST_PATH: usize = 1024;

/// Why a transfer cannot go on: the word PROTOCOL.md has for it, the details,
/// and what the card says.
#[derive(Debug, PartialEq)]
pub struct Fault {
    pub error: &'static str,
    pub message: String,
    pub shown: &'static str,
}

impl Fault {
    fn io(doing: &str, e: std::io::Error) -> Self {
        Fault { error: "io", message: format!("could not {doing}: {e}"), shown: "The PC could not save it" }
    }

    fn size(message: String) -> Self {
        Fault { error: "size_mismatch", message, shown: "It did not arrive in one piece" }
    }

    fn request(message: &str) -> Self {
        Fault { error: "bad_request", message: message.into(), shown: "The phone sent something odd" }
    }
}

struct OpenFile {
    file: tokio::fs::File,
    size: u64,
    received: u64,
    hasher: Sha256,
}

pub struct Incoming {
    pub id: String,
    pub key: String,
    pub name: String,
    /// The bytes the phone said were coming. Only progress is measured by it.
    pub size: u64,
    pub received: u64,
    pub last_progress: Instant,
    /// The result has already been sent; swallow the rest.
    pub failed: bool,
    files: u64,
    open: Option<OpenFile>,
    part: PathBuf,
    /// The folders in it so far: where one is and what the phone calls it, and what
    /// it is here.
    folders: HashMap<(PathBuf, String), PathBuf>,
}

impl Incoming {
    pub fn new(dir: &Path, id: String, key: String, name: String, size: u64) -> Self {
        Incoming {
            id,
            key,
            name,
            size,
            received: 0,
            last_progress: Instant::now(),
            failed: false,
            files: 0,
            open: None,
            part: storage::part_path(dir),
            folders: HashMap::new(),
        }
    }

    pub async fn create(&self) -> Result<(), Fault> {
        let made = async {
            storage::make_room(&self.part).await?;
            tokio::fs::create_dir(&self.part).await
        };
        made.await.map_err(|e| Fault::io("create the folder", e))
    }

    /// The next file of the folder begins.
    pub async fn start(&mut self, path: &str, size: u64) -> Result<(), Fault> {
        if self.open.is_some() {
            return Err(Fault::request("the file before this one has not ended"));
        }
        let parts = parts(path).ok_or_else(|| Fault::request("path must be relative, with plain names in it"))?;
        let Some((name, folders)) = parts.split_last() else {
            return Err(Fault::request("path has no file name"));
        };
        // Two names that differ on the phone can be the same one here, for folders as
        // much as for files. Both are kept, and each file goes into its own.
        let mut parent = self.part.clone();
        for folder in folders {
            let theirs = (parent, folder.to_string());
            parent = match self.folders.get(&theirs) {
                Some(ours) => ours.clone(),
                None => {
                    let ours = storage::free_folder(&theirs.0, &local(folder));
                    tokio::fs::create_dir(&ours).await.map_err(|e| Fault::io("create a folder", e))?;
                    self.folders.insert(theirs, ours.clone());
                    ours
                }
            };
        }
        let place = storage::free_path(&parent, &local(name));
        let file = tokio::fs::File::create_new(&place).await.map_err(|e| Fault::io("create a file", e))?;
        self.open = Some(OpenFile { file, size, received: 0, hasher: Sha256::new() });
        Ok(())
    }

    pub async fn write(&mut self, bytes: &[u8]) -> Result<(), Fault> {
        // Bytes with no open file have nowhere to go.
        let Some(open) = self.open.as_mut() else {
            return Ok(());
        };
        open.received += bytes.len() as u64;
        if open.received > open.size {
            return Err(Fault::size(format!("more than the announced {} bytes arrived", open.size)));
        }
        open.file.write_all(bytes).await.map_err(|e| Fault::io("write", e))?;
        open.hasher.update(bytes);
        self.received += bytes.len() as u64;
        Ok(())
    }

    pub async fn end_file(&mut self, sha256: &str) -> Result<(), Fault> {
        let Some(mut open) = self.open.take() else {
            return Err(Fault::request("no file of the folder is open"));
        };
        if open.received != open.size {
            return Err(Fault::size(format!("{} of {} bytes arrived", open.received, open.size)));
        }
        if !hex::encode(open.hasher.finalize()).eq_ignore_ascii_case(sha256.trim()) {
            return Err(Fault {
                error: "hash_mismatch",
                message: "sha256 does not match the bytes received".into(),
                shown: "It arrived damaged",
            });
        }
        open.file.flush().await.map_err(|e| Fault::io("write", e))?;
        self.files += 1;
        Ok(())
    }

    /// Everything was sent. Gives the folder its name and returns its path.
    pub async fn finish(&mut self, files: Option<u64>, dir: &Path) -> Result<PathBuf, Fault> {
        if self.open.is_some() {
            return Err(Fault::size("the last file did not end".into()));
        }
        let Some(files) = files else {
            return Err(Fault::request("files is required, or nobody knows whether it is whole"));
        };
        if files != self.files {
            return Err(Fault::size(format!("{} of {files} files arrived", self.files)));
        }
        let (part, dir, name) = (self.part.clone(), dir.to_path_buf(), self.name.clone());
        tokio::task::spawn_blocking(move || storage::publish(&part, &dir, &name, storage::Kept::Folder))
            .await
            .map_err(std::io::Error::other)
            .and_then(|named| named)
            .map_err(|e| Fault::io("store the folder", e))
    }

    /// Removes what arrived. Only ever the hidden folder made in `create`.
    pub async fn discard(&mut self) {
        self.failed = true;
        self.open = None; // close the handle so the file can be removed
        let _ = tokio::fs::remove_dir_all(&self.part).await;
    }
}

/// The names in a path from the phone. `None` when it is not a plain relative one,
/// that stays inside the folder.
fn parts(path: &str) -> Option<Vec<&str>> {
    if path.chars().count() > LONGEST_PATH {
        return None;
    }
    let parts: Vec<&str> = path.split('/').collect();
    let plain = parts.len() <= MOST_PARTS && parts.iter().all(|p| !p.trim().is_empty() && !matches!(p.trim(), "." | ".."));
    plain.then_some(parts)
}

/// What a name on the phone is called here.
fn local(name: &str) -> String {
    storage::safe_name(&name.replace('\\', "_"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sha(bytes: &[u8]) -> String {
        hex::encode(Sha256::digest(bytes))
    }

    fn place() -> PathBuf {
        let dir = std::env::temp_dir().join(format!("fling-folder-{:08x}", rand::random::<u32>()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn incoming(dir: &Path) -> Incoming {
        Incoming::new(dir, "t1".into(), "1:t1".into(), "Lisbon".into(), 8)
    }

    /// What is in the folder for a person to see.
    fn names(dir: &Path) -> Vec<String> {
        let all = std::fs::read_dir(dir).unwrap().map(|e| e.unwrap().file_name().to_string_lossy().into_owned());
        let mut names: Vec<_> = all.filter(|name| !name.starts_with('.')).collect();
        names.sort();
        names
    }

    fn arriving(folder: &Incoming) -> usize {
        std::fs::read_dir(folder.part.parent().unwrap()).unwrap().count()
    }

    #[test]
    fn a_path_cannot_leave_the_folder() {
        let here = |path| parts(path).map(|names| names.into_iter().map(local).collect::<Vec<_>>());
        assert_eq!(here("Day 2/IMG_1.jpg").unwrap(), ["Day 2", "IMG_1.jpg"]);
        for bad in ["", "/etc/passwd", "../a", "a/../../b", "a//b", "a/", "./a", "a/ .. /b"] {
            assert_eq!(here(bad), None, "{bad:?}");
        }
        assert_eq!(here("a\\..\\b").unwrap(), ["a_.._b"]);
        assert_eq!(here("C:/x").unwrap(), ["C_", "x"]);
        assert!(parts(&"a/".repeat(40)).is_none() && parts(&"a".repeat(2000)).is_none());
    }

    #[tokio::test]
    async fn arrives_whole_under_a_free_name() {
        let dir = place();
        std::fs::create_dir(dir.join("Lisbon")).unwrap();
        let mut folder = incoming(&dir);
        folder.create().await.unwrap();
        folder.start("a.txt", 3).await.unwrap();
        folder.write(b"on").await.unwrap();
        folder.write(b"e").await.unwrap();
        folder.end_file(&sha(b"one")).await.unwrap();
        folder.start("Day 2/b.txt", 0).await.unwrap();
        folder.end_file(&sha(b"")).await.unwrap();
        // Nothing carries the name until it is whole.
        assert!(!dir.join("Lisbon (2)").exists());

        let path = folder.finish(Some(2), &dir).await.unwrap();
        assert_eq!(path, dir.join("Lisbon (2)"));
        assert_eq!(std::fs::read(path.join("a.txt")).unwrap(), b"one");
        assert_eq!(std::fs::read(path.join("Day 2").join("b.txt")).unwrap(), b"");
        assert_eq!(folder.received, 3);
        assert_eq!(names(&dir), ["Lisbon", "Lisbon (2)"]);
        assert_eq!(arriving(&folder), 0);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[tokio::test]
    async fn a_fault_names_itself_and_leaves_nothing() {
        let dir = place();
        let faults = ["size_mismatch", "size_mismatch", "hash_mismatch", "size_mismatch", "bad_request", "bad_request"];
        for (wrong, expected) in faults.into_iter().enumerate() {
            let mut folder = incoming(&dir);
            folder.create().await.unwrap();
            folder.start("a.txt", 3).await.unwrap();
            let fault = match wrong {
                0 => folder.write(b"four").await.unwrap_err(),
                1 => folder.end_file(&sha(b"")).await.unwrap_err(),
                2 => {
                    folder.write(b"one").await.unwrap();
                    folder.end_file(&sha(b"two")).await.unwrap_err()
                }
                3 | 4 => {
                    folder.write(b"one").await.unwrap();
                    folder.end_file(&sha(b"one")).await.unwrap();
                    folder.finish((wrong == 3).then_some(2), &dir).await.unwrap_err()
                }
                _ => folder.start("b.txt", 1).await.unwrap_err(),
            };
            assert_eq!(fault.error, expected, "case {wrong}");
            folder.discard().await;
            assert!(folder.failed);
            assert_eq!(names(&dir), Vec::<String>::new());
            assert_eq!(arriving(&folder), 0);
        }
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[tokio::test]
    async fn waits_for_somebody_who_reads_a_file_of_it() {
        let dir = place();
        let mut folder = incoming(&dir);
        folder.create().await.unwrap();
        folder.start("a.txt", 3).await.unwrap();
        folder.write(b"one").await.unwrap();
        folder.end_file(&sha(b"one")).await.unwrap();
        // What a virus scanner does with every new file.
        let reading = std::fs::File::open(folder.part.join("a.txt")).unwrap();
        std::thread::spawn(move || {
            std::thread::sleep(std::time::Duration::from_millis(300));
            drop(reading);
        });
        let path = folder.finish(Some(1), &dir).await.unwrap();
        assert_eq!(std::fs::read(path.join("a.txt")).unwrap(), b"one");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[tokio::test]
    async fn two_names_that_are_one_here_are_both_kept() {
        let dir = place();
        let mut folder = incoming(&dir);
        folder.create().await.unwrap();
        for bytes in [b"1", b"2"] {
            folder.start("what?.txt", 1).await.unwrap();
            folder.write(bytes).await.unwrap();
            folder.end_file(&sha(bytes)).await.unwrap();
        }
        let path = folder.finish(Some(2), &dir).await.unwrap();
        assert_eq!(names(&path), ["what_ (2).txt", "what_.txt"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[tokio::test]
    async fn two_folders_that_are_one_here_are_both_kept() {
        let dir = place();
        let mut folder = incoming(&dir);
        folder.create().await.unwrap();
        for path in ["Day?/a.jpg", "Day*/a.jpg", "Day?/b.jpg", "Day*/in/c.jpg", "Day?/in/d.jpg"] {
            folder.start(path, 0).await.unwrap();
            folder.end_file(&sha(b"")).await.unwrap();
        }
        let path = folder.finish(Some(5), &dir).await.unwrap();
        assert_eq!(names(&path), ["Day_", "Day_ (2)"]);
        assert_eq!(names(&path.join("Day_")), ["a.jpg", "b.jpg", "in"]);
        assert_eq!(names(&path.join("Day_ (2)")), ["a.jpg", "in"]);
        assert_eq!(names(&path.join("Day_").join("in")), ["d.jpg"]);
        assert_eq!(names(&path.join("Day_ (2)").join("in")), ["c.jpg"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
