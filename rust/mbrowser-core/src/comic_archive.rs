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
