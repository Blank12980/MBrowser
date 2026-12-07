use rar_reader::{Archive, Limits};
use serde::Serialize;
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::Path;
use zip::ZipArchive;

const MAX_PAGES: usize = 4096;
const MAX_PAGE: u64 = 32 * 1024 * 1024;

#[derive(Serialize)]
pub(crate) struct ComicPage {
    index: usize,
    name: String,
}

type ArchiveError = Box<dyn std::error::Error>;

fn rar(path: &Path) -> Result<Archive<BufReader<File>>, ArchiveError> {
    let mut limits = Limits::default();
    limits.max_entries = MAX_PAGES as u32;
    limits.max_entry_size = MAX_PAGE;
    limits.max_volumes = 1;
    Ok(Archive::open_path(path, limits)?)
}

fn image_name(name: &str) -> bool {
    Path::new(name)
        .extension()
        .and_then(|suffix| suffix.to_str())
        .is_some_and(|suffix| matches!(suffix.to_ascii_lowercase().as_str(),
            "jpg" | "jpeg" | "png" | "webp" | "avif"))
}

pub(crate) fn list(path: &Path, cbr: bool) -> Result<Vec<ComicPage>, ArchiveError> {
    if cbr {
        return Ok(rar(path)?.entries().iter().enumerate().filter_map(|(index, entry)| {
            let name = entry.sanitized_path().ok()?;
            (entry.is_file() && entry.size <= MAX_PAGE && image_name(&name))
                .then_some(ComicPage { index, name })
        }).collect());
    }
    let mut zip = ZipArchive::new(File::open(path)?)?;
    if zip.len() > MAX_PAGES {
        return Err("Слишком много файлов в комиксе".into());
    }
    let mut pages = Vec::new();
    for index in 0..zip.len() {
        let entry = zip.by_index(index)?;
        if !entry.is_file() || entry.size() > MAX_PAGE || entry.enclosed_name().is_none() {
            continue;
        }
        let name = entry.name().to_owned();
        if image_name(&name) {
            pages.push(ComicPage { index, name });
        }
    }
    Ok(pages)
}

pub(crate) fn read(path: &Path, cbr: bool, index: usize) -> Result<Vec<u8>, ArchiveError> {
    if cbr {
        return Ok(rar(path)?.extract_to_vec(index)?);
    }
    let mut zip = ZipArchive::new(File::open(path)?)?;
    let entry = zip.by_index(index)?;
    if entry.size() > MAX_PAGE || !entry.is_file() {
        return Err("Некорректный размер страницы".into());
    }
    let mut bytes = Vec::with_capacity(entry.size() as usize);
    entry.take(MAX_PAGE + 1).read_to_end(&mut bytes)?;
    if bytes.len() as u64 > MAX_PAGE {
        return Err("Страница превышает допустимый объём".into());
    }
    Ok(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    static SEQ: AtomicUsize = AtomicUsize::new(0);

    struct TempArchive {
        dir: std::path::PathBuf,
    }

    impl TempArchive {
        fn new(tag: &str) -> Self {
            let n = SEQ.fetch_add(1, Ordering::Relaxed);
            let dir = std::env::temp_dir().join(format!(
                "mbrowser_comic_test_{}_{}_{}",
                tag,
                std::process::id(),
                n
            ));
            let _ = std::fs::create_dir_all(&dir);
            Self { dir }
        }
    }

    impl Drop for TempArchive {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.dir);
        }
    }

    #[test]
    fn cbz_lists_only_valid_images_and_reads_exact_bytes() {
        let tmp = TempArchive::new("cbz");
        let cbz_path = tmp.dir.join("chapter.cbz");
        let file = File::create(&cbz_path).expect("create cbz");
        let mut writer = ZipWriter::new(file);
        let opts = SimpleFileOptions::default();

        writer.start_file("readme.txt", opts).unwrap();
        writer.write_all(b"notes").unwrap();
        writer.start_file("pages/001.jpg", opts).unwrap();
        writer.write_all(&[0xff, 0xd8, 0xff, 0xe0, 0x01]).unwrap();
        writer.start_file("pages/002.WEBP", opts).unwrap();
        writer.write_all(b"RIFFWEBP").unwrap();
        writer.finish().unwrap();

        let pages = list(&cbz_path, false).expect("list cbz");
        assert_eq!(pages.len(), 2);
        assert_eq!(pages[0].index, 1);
        assert_eq!(pages[0].name, "pages/001.jpg");
        assert_eq!(pages[1].index, 2);
        assert_eq!(pages[1].name, "pages/002.WEBP");

        let p1 = read(&cbz_path, false, 1).expect("read page 1");
        assert_eq!(p1, vec![0xff, 0xd8, 0xff, 0xe0, 0x01]);
        let p2 = read(&cbz_path, false, 2).expect("read page 2");
        assert_eq!(p2, b"RIFFWEBP");
        assert!(read(&cbz_path, false, 99).is_err());
    }

    #[test]
    fn corrupt_or_missing_archives_return_error() {
        let tmp = TempArchive::new("bad");
        let bad_cbz = tmp.dir.join("broken.cbz");
        std::fs::write(&bad_cbz, b"not a zip").unwrap();
        assert!(list(&bad_cbz, false).is_err());

        let missing_cbr = tmp.dir.join("missing.cbr");
        assert!(list(&missing_cbr, true).is_err());
        assert!(read(&missing_cbr, true, 0).is_err());
    }
}
