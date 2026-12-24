//! Carrying a file out of one of Fling's windows, into a folder or another app.

use std::path::PathBuf;

use tauri::Emitter;

/// Starts the drag. The mouse has to be down. `image` is a PNG with two pixels to a
/// point, shown under the pointer on its way. The window hears `carried` when it is
/// over, wherever it was let go.
pub fn out(window: &tauri::WebviewWindow, file: PathBuf, image: Vec<u8>) {
    let on_main = window.clone();
    let _ = window.run_on_main_thread(move || {
        let page = on_main.clone();
        let over = move || {
            let _ = page.emit_to(page.label(), "carried", ());
        };
        let ended = over.clone();
        let item = drag::DragItem::Files(vec![file]);
        let image = drag::Image::Raw(for_retina(image));
        if let Err(e) = drag::start_drag(&on_main, item, image, move |_, _| ended(), drag::Options::default()) {
            eprintln!("[fling] could not carry a file out: {e}");
            over();
        }
    });
}

/// Notes in a PNG that it has 144 pixels to the inch, which is how macOS knows to
/// show it at half its size and twice as sharp.
pub fn for_retina(png: Vec<u8>) -> Vec<u8> {
    /// The signature, and the header that comes first in every PNG.
    const HEAD: usize = 8 + 25;
    if !cfg!(target_os = "macos") || png.len() < HEAD || &png[12..16] != b"IHDR" {
        return png;
    }
    const PER_METRE: u32 = 5669;
    let mut note = b"pHYs".to_vec();
    note.extend(PER_METRE.to_be_bytes());
    note.extend(PER_METRE.to_be_bytes());
    note.push(1);
    let check = crc(&note);
    let mut noted = Vec::with_capacity(png.len() + note.len() + 8);
    noted.extend(&png[..HEAD]);
    noted.extend((note.len() as u32 - 4).to_be_bytes());
    noted.extend(note);
    noted.extend(check.to_be_bytes());
    noted.extend(&png[HEAD..]);
    noted
}

/// The checksum PNG has after every part.
fn crc(bytes: &[u8]) -> u32 {
    !bytes.iter().fold(!0u32, |mut crc, byte| {
        crc ^= *byte as u32;
        for _ in 0..8 {
            crc = if crc & 1 == 1 { crc >> 1 ^ 0xEDB8_8320 } else { crc >> 1 };
        }
        crc
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_noted_png_is_still_a_png() {
        assert_eq!(crc(b"IEND"), 0xAE42_6082); // as in every PNG
        let png = crate::grab::encode_png(2, 1, vec![9; 8]).unwrap();
        let noted = for_retina(png.clone());
        assert_eq!(noted.len(), png.len() + if cfg!(target_os = "macos") { 21 } else { 0 });
        assert_eq!(image::load_from_memory(&noted).unwrap().to_rgba8().into_raw(), vec![9; 8]);
        assert_eq!(for_retina(vec![1, 2, 3]), vec![1, 2, 3]);
    }
}
