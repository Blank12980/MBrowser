use image::codecs::jpeg::JpegEncoder;
use image::{ImageEncoder, ImageFormat};
use lru::LruCache;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs;
use std::io::{Cursor, Write};
use std::path::PathBuf;
use zip::write::SimpleFileOptions;
use zip::ZipWriter;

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

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ArchiveAsset {
    pub filename: String,
    pub data: Vec<u8>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PageArchiveInput {
    pub url: String,
    pub title: String,
    pub html_snapshot: String,
    pub inline_css: String,
    pub state_json: String,
    pub images: Vec<ArchiveAsset>,
    pub max_image_dim: u32,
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
struct PersistedCacheEntry {
    composite: String,
    host: String,
    kind: String,
    filename: String,
    bytes: u64,
    created_at_ms: i64,
}

/// Intermediate image compression used before sending images to AI models,
/// after receiving generated translated images, for caching, and for page archives.
/// Decodes PNG/JPEG/WebP, caps dimensions, encodes both WebP and quality-bounded JPEG,
/// and picks the more compact representation.
pub fn compress_intermediate_image(
    raw_image: &[u8],
    max_dimension: u32,
    quality: u8,
) -> CompressedImageResult {
    let original_bytes = raw_image.len() as u64;
    let Ok(decoded) = image::load_from_memory(raw_image) else {
        return CompressedImageResult {
            bytes: raw_image.to_vec(),
            mime_type: "application/octet-stream".into(),
            width: 0,
            height: 0,
            original_bytes,
            compressed_bytes: original_bytes,
        };
    };

    let clamped_dim = max_dimension.clamp(256, 2048);
    let clamped_q = quality.clamp(30, 95);
    let resized = if decoded.width() > clamped_dim || decoded.height() > clamped_dim {
        decoded.thumbnail(clamped_dim, clamped_dim)
    } else {
        decoded
    };
    let width = resized.width();
    let height = resized.height();

    let mut webp_buf = Cursor::new(Vec::new());
    let webp_ok = resized.write_to(&mut webp_buf, ImageFormat::WebP).is_ok();
    let webp_bytes = webp_buf.into_inner();

    let rgb = resized.to_rgb8();
    let mut jpeg_bytes = Vec::new();
    let jpeg_ok = {
        let encoder = JpegEncoder::new_with_quality(&mut jpeg_bytes, clamped_q);
        encoder
            .write_image(
                rgb.as_raw(),
                rgb.width(),
                rgb.height(),
                image::ExtendedColorType::Rgb8,
            )
            .is_ok()
    };

    let (best_bytes, mime) = match (webp_ok, jpeg_ok) {
        (true, true) => {
            if webp_bytes.len() <= jpeg_bytes.len() || webp_bytes.len() <= (raw_image.len() / 2) {
                (webp_bytes, "image/webp".to_string())
            } else {
                (jpeg_bytes, "image/jpeg".to_string())
            }
        }
        (true, false) => (webp_bytes, "image/webp".to_string()),
        (false, true) => (jpeg_bytes, "image/jpeg".to_string()),
        (false, false) => (raw_image.to_vec(), "application/octet-stream".to_string()),
    };

    let compressed_bytes = best_bytes.len() as u64;
    CompressedImageResult {
        bytes: best_bytes,
        mime_type: mime,
        width,
        height,
        original_bytes,
        compressed_bytes,
    }
}

/// Saves full web page (HTML + styles + live state JSON + pre-compressed images) into a ZIP archive.
pub fn archive_page_to_zip(input: PageArchiveInput) -> Vec<u8> {
    let mut buffer = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buffer);
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

        let _ = zip.start_file("index.html", options);
        let _ = zip.write_all(input.html_snapshot.as_bytes());

        let _ = zip.start_file("styles.css", options);
        let _ = zip.write_all(input.inline_css.as_bytes());

        let _ = zip.start_file("state.json", options);
        let _ = zip.write_all(input.state_json.as_bytes());

        let mut asset_entries = Vec::new();
        for asset in input.images {
            let compressed =
                compress_intermediate_image(&asset.data, input.max_image_dim, input.webp_quality);
            let ext = if compressed.mime_type == "image/jpeg" {
                "jpg"
            } else {
                "webp"
            };
            let safe_name = asset
                .filename
                .replace("..", "")
                .replace(['/', '\\', ':', '*', '?', '"', '<', '>', '|'], "_");
            let entry_path = format!("assets/{safe_name}.{ext}");
            let _ = zip.start_file(&entry_path, options);
            let _ = zip.write_all(&compressed.bytes);
            asset_entries.push(serde_json::json!({
                "path": entry_path,
                "originalBytes": compressed.original_bytes,
                "compressedBytes": compressed.compressed_bytes,
                "width": compressed.width,
                "height": compressed.height,
            }));
        }

        let manifest = serde_json::json!({
            "url": input.url,
            "title": input.title,
            "archivedAt": chrono::Utc::now().to_rfc3339(),
            "assetCount": asset_entries.len(),
            "assets": asset_entries,
            "compression": "intermediate-webp-jpeg"
        });
        let _ = zip.start_file("manifest.json", options);
        let _ = zip.write_all(manifest.to_string().as_bytes());

        let _ = zip.finish();
    }
    buffer.into_inner()
}

/// Disk-backed cache with separate accounting for the resident hot set.
pub struct SitePartitionedCache {
    max_bytes: u64,
    per_site_quota_bytes: u64,
    total_bytes: u64,
    resident_bytes: u64,
    lru: LruCache<String, Vec<u8>>,
    host_totals: HashMap<String, (u64, u32)>,
    entries: HashMap<String, PersistedCacheEntry>,
    disk_dir: Option<PathBuf>,
}

impl SitePartitionedCache {
    const RAM_BUDGET: u64 = 16 * 1024 * 1024;

    pub fn new(max_bytes: u64, per_site_quota_bytes: u64, disk_dir: Option<PathBuf>) -> Self {
        let disk_dir = disk_dir.filter(|dir| fs::create_dir_all(dir).is_ok());
        let mut cache = Self {
            max_bytes,
            per_site_quota_bytes,
            total_bytes: 0,
            resident_bytes: 0,
            lru: LruCache::unbounded(),
            host_totals: HashMap::new(),
            entries: HashMap::new(),
            disk_dir,
        };
        cache.load_entries();
        cache.update_budgets(max_bytes, per_site_quota_bytes);
        cache
    }

    fn load_entries(&mut self) {
        let Some(dir) = self.disk_dir.clone() else {
            return;
        };
        if let Ok(files) = fs::read_dir(&dir) {
            for file in files.flatten() {
                let path = file.path();
                if path.extension().and_then(|s| s.to_str()) != Some("entry") {
                    continue;
                }
                let entry = fs::read(&path)
                    .ok()
                    .and_then(|raw| serde_json::from_slice::<PersistedCacheEntry>(&raw).ok());
                if let Some(entry) = entry.filter(|e| self.valid_disk_entry(e)) {
                    self.insert_entry(entry);
                } else {
                    let _ = fs::remove_file(path);
                }
            }
        }

        // Migrate existing caches. Keep the old index until every live entry has metadata.
        let legacy_path = dir.join("index.json");
        if let Ok(raw) = fs::read(&legacy_path) {
            if let Ok(legacy) = serde_json::from_slice::<Vec<PersistedCacheEntry>>(&raw) {
                let mut migrated = true;
                for entry in legacy {
                    if !self.entries.contains_key(&entry.composite) && self.valid_disk_entry(&entry)
                    {
                        migrated &= self.write_metadata(&entry);
                        self.insert_entry(entry);
                    }
                }
                if migrated {
                    let _ = fs::remove_file(legacy_path);
                }
            }
        }

        // Interrupted writes can leave a temporary file or a payload without metadata.
        if let Ok(files) = fs::read_dir(&dir) {
            let live: std::collections::HashSet<_> =
                self.entries.values().map(|e| e.filename.as_str()).collect();
            for file in files.flatten() {
                let name = file.file_name();
                let Some(name) = name.to_str() else { continue };
                if name.ends_with(".tmp") || (name.ends_with(".bin") && !live.contains(name)) {
                    let _ = fs::remove_file(file.path());
                }
            }
        }
    }

    fn valid_disk_entry(&self, entry: &PersistedCacheEntry) -> bool {
        self.disk_dir.as_ref().is_some_and(|dir| {
            entry.filename == Self::disk_filename_for(&entry.composite)
                && fs::metadata(dir.join(&entry.filename))
                    .is_ok_and(|file| file.is_file() && file.len() == entry.bytes)
        })
    }

    fn write_metadata(&self, entry: &PersistedCacheEntry) -> bool {
        let Some(dir) = &self.disk_dir else {
            return true;
        };
        let path = dir.join(&entry.filename).with_extension("entry");
        serde_json::to_vec(entry).is_ok_and(|bytes| Self::write_atomic(path, &bytes))
    }

    fn write_atomic(path: PathBuf, bytes: &[u8]) -> bool {
        let temporary = path.with_extension(format!(
            "{}.tmp",
            path.extension().unwrap_or_default().to_string_lossy()
        ));
        let result = fs::write(&temporary, bytes).and_then(|_| fs::rename(&temporary, path));
        if result.is_err() {
            let _ = fs::remove_file(temporary);
        }
        result.is_ok()
    }

    pub fn update_budgets(&mut self, max_bytes: u64, per_site_quota_bytes: u64) {
        self.max_bytes = if self.disk_dir.is_some() {
            max_bytes
        } else {
            max_bytes.min(Self::RAM_BUDGET)
        };
        self.per_site_quota_bytes = per_site_quota_bytes;
        for host in self.host_totals.keys().cloned().collect::<Vec<_>>() {
            self.evict_until_fit(Some(&host), 0, self.per_site_quota_bytes);
        }
        self.evict_until_fit(None, 0, self.max_bytes);
        self.trim_resident(0);
    }

    fn disk_filename_for(composite: &str) -> String {
        format!("{:x}.bin", Sha256::digest(composite.as_bytes()))
    }

    fn insert_entry(&mut self, entry: PersistedCacheEntry) {
        self.total_bytes += entry.bytes;
        let totals = self.host_totals.entry(entry.host.clone()).or_default();
        totals.0 += entry.bytes;
        totals.1 += 1;
        self.entries.insert(entry.composite.clone(), entry);
    }

    fn remove_entry(&mut self, key: &str, delete_files: bool) {
        if let Some(payload) = self.lru.pop(key) {
            self.resident_bytes -= payload.len() as u64;
        }
        if let Some(entry) = self.entries.remove(key) {
            self.total_bytes -= entry.bytes;
            if let Some(totals) = self.host_totals.get_mut(&entry.host) {
                totals.0 -= entry.bytes;
                totals.1 -= 1;
                if totals.1 == 0 {
                    self.host_totals.remove(&entry.host);
                }
            }
            if let Some(dir) = self.disk_dir.as_ref().filter(|_| delete_files) {
                let path = dir.join(entry.filename);
                let _ = fs::remove_file(&path);
                let _ = fs::remove_file(path.with_extension("entry"));
            }
        }
    }

    fn evict_until_fit(&mut self, host: Option<&str>, incoming: u64, limit: u64) {
        let usage = |cache: &Self| host.map_or(cache.total_bytes, |name| cache.site_bytes(name));
        if usage(self).saturating_add(incoming) <= limit {
            return;
        }
        let mut victims: Vec<_> = self
            .entries
            .values()
            .filter(|entry| host.is_none_or(|name| entry.host == name))
            .map(|entry| (entry.created_at_ms, entry.composite.clone()))
            .collect();
        victims.sort_unstable();
        for (_, key) in victims {
            self.remove_entry(&key, true);
            if usage(self).saturating_add(incoming) <= limit {
                break;
            }
        }
    }

    fn trim_resident(&mut self, incoming: u64) {
        let limit = Self::RAM_BUDGET.min(self.max_bytes);
        while self.resident_bytes.saturating_add(incoming) > limit
            || (incoming != 0 && self.lru.len() >= 8192)
        {
            let Some((key, payload)) = self.lru.pop_lru() else {
                break;
            };
            self.resident_bytes -= payload.len() as u64;
            if self.disk_dir.is_none() {
                self.remove_entry(&key, false);
            }
        }
    }

    fn keep_resident(&mut self, key: String, payload: Vec<u8>) {
        let size = payload.len() as u64;
        self.trim_resident(size);
        self.resident_bytes += size;
        self.lru.put(key, payload);
    }

    pub fn put(&mut self, host: &str, key: &str, kind: &str, payload: Vec<u8>) {
        let host = if host.trim().is_empty() {
            "global"
        } else {
            host.trim()
        };
        let bytes = payload.len() as u64;
        if bytes == 0 || bytes > self.max_bytes || bytes > self.per_site_quota_bytes {
            return;
        }
        let composite = format!("{host}::{key}");
        let entry = PersistedCacheEntry {
            host: host.to_owned(),
            kind: kind.to_owned(),
            filename: Self::disk_filename_for(&composite),
            composite: composite.clone(),
            bytes,
            created_at_ms: chrono::Utc::now().timestamp_millis(),
        };
        if let Some(dir) = &self.disk_dir {
            let path = dir.join(&entry.filename);
            if !Self::write_atomic(path.clone(), &payload) {
                return;
            }
            if !self.write_metadata(&entry) {
                let _ = fs::remove_file(&path);
                self.remove_entry(&composite, true);
                return;
            }
        }
        self.remove_entry(&composite, false);
        self.evict_until_fit(Some(host), bytes, self.per_site_quota_bytes);
        self.evict_until_fit(None, bytes, self.max_bytes);
        self.insert_entry(entry);
        if bytes <= Self::RAM_BUDGET {
            self.keep_resident(composite, payload);
        }
    }

    pub fn get(&mut self, host: &str, key: &str, max_age_ms: Option<i64>) -> Option<Vec<u8>> {
        let host = if host.trim().is_empty() {
            "global"
        } else {
            host.trim()
        };
        let composite = format!("{host}::{key}");
        let meta = self.entries.get(&composite)?;
        if max_age_ms
            .is_some_and(|ttl| chrono::Utc::now().timestamp_millis() - meta.created_at_ms > ttl)
        {
            self.remove_entry(&composite, true);
            return None;
        }
        if let Some(payload) = self.lru.get(&composite) {
            return Some(payload.clone());
        }
        let path = self.disk_dir.as_ref()?.join(&meta.filename);
        match fs::read(path) {
            Ok(payload) if payload.len() as u64 == meta.bytes => {
                if meta.bytes <= Self::RAM_BUDGET {
                    self.keep_resident(composite, payload.clone());
                }
                Some(payload)
            }
            _ => {
                self.remove_entry(&composite, true);
                None
            }
        }
    }

    pub fn site_bytes(&self, host: &str) -> u64 {
        self.host_totals.get(host).map_or(0, |totals| totals.0)
    }

    pub fn list_site_usage(&self) -> Vec<SiteStorageUsage> {
        let mut list: Vec<_> = self
            .host_totals
            .iter()
            .map(|(host, (bytes, count))| SiteStorageUsage {
                host: host.clone(),
                cache_bytes: *bytes,
                entry_count: *count,
            })
            .collect();
        list.sort_by_key(|usage| std::cmp::Reverse(usage.cache_bytes));
        list
    }

    pub fn clear_site(&mut self, host: &str) {
        let keys: Vec<_> = self
            .entries
            .values()
            .filter(|e| e.host == host)
            .map(|e| e.composite.clone())
            .collect();
        for key in keys {
            self.remove_entry(&key, true);
        }
    }

    pub fn clear_all(&mut self) {
        let keys: Vec<_> = self.entries.keys().cloned().collect();
        for key in keys {
            self.remove_entry(&key, true);
        }
    }

    pub fn total_bytes(&self) -> u64 {
        self.total_bytes
    }

    pub fn entry_count(&self) -> usize {
        self.entries.len()
    }

    pub fn kinds_summary(&self) -> HashMap<String, u64> {
        let mut map = HashMap::new();
        for entry in self.entries.values() {
            *map.entry(entry.kind.clone()).or_insert(0) += entry.bytes;
        }
        map
    }
}


#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn oversized_entry_preserves_existing_entries_and_limits() {
        let mut cache = SitePartitionedCache::new(1024 * 1024, 512 * 1024, None);
        cache.put("a.example", "small", "test", vec![0; 256 * 1024]);
        cache.put("a.example", "large", "test", vec![1; 2 * 1024 * 1024]);
        assert_eq!(cache.total_bytes(), 256 * 1024);
        assert_eq!(cache.site_bytes("a.example"), 256 * 1024);
        assert!(cache.get("a.example", "small", None).is_some());
        assert!(cache.get("a.example", "large", None).is_none());
        cache.update_budgets(1024 * 1024, 64 * 1024);
        assert_eq!(cache.total_bytes(), 0);
    }

    #[test]
    fn resident_eviction_preserves_payload_on_disk() {
        let dir = std::env::temp_dir().join(format!(
            "mbrowser-resident-cache-{}",
            std::process::id()
        ));
        let size = 9 * 1024 * 1024;
        let mut cache = SitePartitionedCache::new(64 << 20, 64 << 20, Some(dir.clone()));
        cache.put("a.example", "first", "test", vec![1; size]);
        cache.put("a.example", "second", "test", vec![2; size]);
        assert_eq!(cache.lru.len(), 1);
        assert_eq!(cache.total_bytes(), (size * 2) as u64);
        assert_eq!(cache.get("a.example", "first", None).unwrap()[0], 1);
        assert_eq!(cache.lru.len(), 1);
        drop(cache);
        let mut cache = SitePartitionedCache::new(64 << 20, 64 << 20, Some(dir.clone()));
        assert_eq!(cache.entry_count(), 2);
        assert_eq!(cache.get("a.example", "second", None).unwrap()[0], 2);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
