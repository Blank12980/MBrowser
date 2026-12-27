use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use serde::{Deserialize, Serialize};
use std::fs::{self, OpenOptions};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

mod archive;
mod images;
mod site_cache;

pub use archive::*;
pub use images::*;
pub use site_cache::*;

#[cfg(test)]
mod tests;

pub(super) static TMP_FILE_SEQ: AtomicU64 = AtomicU64::new(1);

pub(super) fn create_unique_temp_file(path: &Path, tag: &str) -> std::io::Result<(PathBuf, fs::File)> {
    let base_name = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "tmp".to_string());
    let parent = path.parent().filter(|p| !p.as_os_str().is_empty());
    let pid = std::process::id();
    for _ in 0..16 {
        let seq = TMP_FILE_SEQ.fetch_add(1, Ordering::Relaxed);
        let name = format!("{base_name}.{tag}.{pid}.{seq}.tmp");
        let candidate = match parent {
            Some(dir) => dir.join(name),
            None => PathBuf::from(name),
        };
        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&candidate)
        {
            Ok(file) => return Ok((candidate, file)),
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    Err(std::io::Error::new(
        std::io::ErrorKind::AlreadyExists,
        "Could not allocate unique temporary file",
    ))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompressedImageResult {
    pub bytes: Vec<u8>,
    pub mime_type: String,
    pub width: u32,
    pub height: u32,
    pub original_bytes: u64,
    pub compressed_bytes: u64,
}

fn de_bytes_b64_or_seq<'de, D>(deserializer: D) -> Result<Vec<u8>, D::Error>
where
    D: serde::Deserializer<'de>,
{
    let val = serde_json::Value::deserialize(deserializer)?;
    match val {
        serde_json::Value::String(s) => B64.decode(s.trim()).map_err(serde::de::Error::custom),
        serde_json::Value::Array(arr) => arr
            .into_iter()
            .map(|v| {
                v.as_u64()
                    .and_then(|n| u8::try_from(n).ok())
                    .ok_or_else(|| serde::de::Error::custom("invalid byte"))
            })
            .collect(),
        _ => Err(serde::de::Error::custom(
            "expected base64 string or byte array",
        )),
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ArchiveAsset {
    pub filename: String,
    #[serde(alias = "dataBase64", deserialize_with = "de_bytes_b64_or_seq")]
    pub data: Vec<u8>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PageArchiveInput {
    pub url: String,
    pub title: String,
    pub html_snapshot: String,
    #[serde(default)]
    pub inline_css: String,
    #[serde(default)]
    pub state_json: String,
    #[serde(default)]
    pub images: Vec<ArchiveAsset>,
    #[serde(default)]
    pub max_image_dim: u32,
    #[serde(default)]
    pub webp_quality: u8,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SiteStorageUsage {
    pub host: String,
    pub cache_bytes: u64,
    pub entry_count: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PersistedCacheEntry {
    composite: String,
    host: String,
    kind: String,
    filename: String,
    bytes: u64,
    created_at_ms: i64,
    #[serde(default)]
    write_seq: u64,
}

#[derive(Debug, Clone)]
pub struct ImageTile {
    pub y_start: u32,
    pub height: u32,
    pub full_width: u32,
    pub full_height: u32,
    pub bytes: Vec<u8>,
    pub mime_type: String,
}
