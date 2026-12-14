use lru::LruCache;
use once_cell::sync::Lazy;
use rar_reader::{Archive, Limits};
use serde::Serialize;
use std::fs::File;
use std::io::{BufReader, Read};
use std::num::NonZeroUsize;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::UNIX_EPOCH;
use zip::ZipArchive;

const MAX_PAGES: usize = 4096;
const MAX_PAGE: u64 = 32 * 1024 * 1024;
const MAX_PAGE_CACHE_BYTES: usize = 24 * 1024 * 1024;

#[derive(Clone, Eq, PartialEq, Hash)]
struct ArchiveFingerprint {
    path: PathBuf,
    len: u64,
    modified_ns: u128,
}

fn fingerprint_for(path: &Path) -> Option<ArchiveFingerprint> {
    let meta = std::fs::metadata(path).ok()?;
    let modified_ns = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    Some(ArchiveFingerprint {
        path: path.to_path_buf(),
        len: meta.len(),
        modified_ns,
    })
}

struct CachedZipHandle {
    fp: ArchiveFingerprint,
    zip: ZipArchive<File>,
}

static ZIP_HANDLE_CACHE: Lazy<Mutex<Vec<CachedZipHandle>>> = Lazy::new(|| Mutex::new(Vec::new()));

struct PageCache {
    total_bytes: usize,
    entries: LruCache<(ArchiveFingerprint, usize), Vec<u8>>,
}

static PAGE_CACHE: Lazy<Mutex<PageCache>> = Lazy::new(|| {
    Mutex::new(PageCache {
        total_bytes: 0,
        entries: LruCache::new(NonZeroUsize::new(64).expect("nonzero page cache cap")),
    })
});

fn cache_get_page(fp: &ArchiveFingerprint, index: usize) -> Option<Vec<u8>> {
    let mut guard = PAGE_CACHE.lock().ok()?;
    guard.entries.get(&(fp.clone(), index)).cloned()
}

fn cache_put_page(fp: ArchiveFingerprint, index: usize, bytes: &[u8]) {
    if bytes.is_empty() || bytes.len() > MAX_PAGE_CACHE_BYTES / 2 {
        return;
    }
    let Ok(mut guard) = PAGE_CACHE.lock() else {
        return;
    };
    while guard.total_bytes.saturating_add(bytes.len()) > MAX_PAGE_CACHE_BYTES {
        let Some((_, evicted)) = guard.entries.pop_lru() else {
            break;
        };
        guard.total_bytes = guard.total_bytes.saturating_sub(evicted.len());
    }
    if let Some((_, old)) = guard.entries.push((fp, index), bytes.to_vec()) {
        guard.total_bytes = guard.total_bytes.saturating_sub(old.len());
    }
    guard.total_bytes = guard.total_bytes.saturating_add(bytes.len());
}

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
        return Err(crate::i18n::tr("Too many files in comic archive", "Слишком много файлов в комиксе").into());
    }
    let mut pages = Vec::new();
    for index in 0..zip.len() {
        let entry = zip.by_index(index)?;
        if !entry.is_file() || entry.size() > MAX_PAGE || entry.enclosed_name().is_none() {
            continue;
        }
        let Ok(raw_name) = entry.name() else {
            continue;
        };
        let name = raw_name.into_owned();
        if image_name(&name) {
            pages.push(ComicPage { index, name });
        }
    }
    Ok(pages)
}

fn read_zip_cached(path: &Path, fp: Option<&ArchiveFingerprint>, index: usize) -> Result<Vec<u8>, ArchiveError> {
    let mut cache = ZIP_HANDLE_CACHE
        .lock()
        .map_err(|_| -> ArchiveError { "Comic zip cache poisoned".into() })?;
    let mut handle = if let Some(target_fp) = fp {
        if let Some(pos) = cache.iter().position(|c| &c.fp == target_fp) {
            cache.swap_remove(pos)
        } else {
            CachedZipHandle {
                fp: target_fp.clone(),
                zip: ZipArchive::new(File::open(path)?)?,
            }
        }
    } else {
        CachedZipHandle {
            fp: ArchiveFingerprint {
                path: path.to_path_buf(),
                len: 0,
                modified_ns: 0,
            },
            zip: ZipArchive::new(File::open(path)?)?,
        }
    };
    let res = {
        let entry = handle.zip.by_index(index)?;
        if entry.size() > MAX_PAGE || !entry.is_file() {
            Err::<Vec<u8>, ArchiveError>(crate::i18n::tr("Invalid page size", "Некорректный размер страницы").into())
        } else {
            let cap = (entry.size() as usize).min(64 * 1024);
            let mut bytes = Vec::with_capacity(cap);
            entry.take(MAX_PAGE + 1).read_to_end(&mut bytes)?;
            if bytes.len() as u64 > MAX_PAGE {
                Err(crate::i18n::tr("Page exceeds maximum allowed size", "Страница превышает допустимый объём").into())
            } else {
                Ok(bytes)
            }
        }
    };
    if fp.is_some() {
        if cache.len() >= 2 {
            cache.remove(0);
        }
        cache.push(handle);
    }
    res
}

pub(crate) fn read(path: &Path, cbr: bool, index: usize) -> Result<Vec<u8>, ArchiveError> {
    let fp = fingerprint_for(path);
    if let Some(ref cur_fp) = fp {
        if let Some(cached) = cache_get_page(cur_fp, index) {
            return Ok(cached);
        }
    }
    let bytes = if cbr {
        rar(path)?.extract_to_vec(index)?
    } else {
        read_zip_cached(path, fp.as_ref(), index)?
    };
    if let Some(cur_fp) = fp {
        cache_put_page(cur_fp, index, &bytes);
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

    #[test]
    fn sequential_cbz_reads_hit_cache_and_invalidate_on_file_rewrite() {
        let tmp = TempArchive::new("cache_invalidation");
        let cbz_path = tmp.dir.join("chapter.cbz");
        let write_cbz = |payload: &[u8]| {
            let file = File::create(&cbz_path).expect("create cbz");
            let mut writer = ZipWriter::new(file);
            let opts = SimpleFileOptions::default();
            writer.start_file("001.png", opts).unwrap();
            writer.write_all(payload).unwrap();
            writer.finish().unwrap();
        };

        write_cbz(b"\x89PNG-v1");
        assert_eq!(read(&cbz_path, false, 0).unwrap(), b"\x89PNG-v1");
        // Second read uses handle + page cache
        assert_eq!(read(&cbz_path, false, 0).unwrap(), b"\x89PNG-v1");

        // Rewriting with different byte length changes fingerprint even on coarse filesystem timestamps
        write_cbz(b"\x89PNG-v2-modified");
        assert_eq!(read(&cbz_path, false, 0).unwrap(), b"\x89PNG-v2-modified");
    }
}
