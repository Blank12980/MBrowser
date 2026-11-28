use image::codecs::jpeg::JpegEncoder;
use image::{ImageEncoder, ImageFormat};
use lru::LruCache;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs;
use std::io::{Cursor, Write};
use std::num::NonZeroUsize;
use std::path::{Path, PathBuf};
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

#[derive(Debug, Clone)]
struct CacheRecord {
    host: String,
    kind: String,
    payload: Vec<u8>,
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
            let compressed = compress_intermediate_image(
                &asset.data,
                input.max_image_dim,
                input.webp_quality,
            );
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

/// Byte-budgeted LRU + disk-backed page & image cache partitioned by site host.
pub struct SitePartitionedCache {
    max_bytes: u64,
    per_site_quota_bytes: u64,
    total_bytes: u64,
    lru: LruCache<String, CacheRecord>,
    host_totals: HashMap<String, (u64, u32)>,
    disk_dir: Option<PathBuf>,
}

impl SitePartitionedCache {
    pub fn new(max_bytes: u64, per_site_quota_bytes: u64, disk_dir: Option<PathBuf>) -> Self {
        if let Some(dir) = &disk_dir {
            let _ = fs::create_dir_all(dir);
        }
        Self {
            max_bytes: max_bytes.max(1024 * 1024),
            per_site_quota_bytes: per_site_quota_bytes.max(512 * 1024),
            total_bytes: 0,
            lru: LruCache::new(NonZeroUsize::new(8192).unwrap()),
            host_totals: HashMap::new(),
            disk_dir,
        }
    }

    pub fn update_budgets(&mut self, max_bytes: u64, per_site_quota_bytes: u64) {
        self.max_bytes = max_bytes.max(1024 * 1024);
        self.per_site_quota_bytes = per_site_quota_bytes.max(512 * 1024);
        self.evict_until_within_budget(0);
    }

    fn disk_path_for(&self, composite: &str) -> Option<PathBuf> {
        let dir = self.disk_dir.as_ref()?;
        let mut hasher = Sha256::new();
        hasher.update(composite.as_bytes());
        let hex: String = hasher
            .finalize()
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect();
        Some(dir.join(format!("{hex}.bin")))
    }

    fn evict_until_within_budget(&mut self, incoming_bytes: u64) {
        while self.total_bytes + incoming_bytes > self.max_bytes {
            let Some((evicted_key, evicted)) = self.lru.pop_lru() else {
                break;
            };
            self.subtract_record(&evicted_key, &evicted);
        }
    }

    fn evict_host_if_over_quota(&mut self, host: &str, incoming_bytes: u64) {
        loop {
            let host_bytes = self.host_totals.get(host).map(|x| x.0).unwrap_or(0);
            if host_bytes + incoming_bytes <= self.per_site_quota_bytes {
                break;
            }
            let oldest_for_host = self
                .lru
                .iter()
                .rev()
                .find(|(_, rec)| rec.host == host)
                .map(|(k, _)| k.clone());
            let Some(victim_key) = oldest_for_host else {
                break;
            };
            if let Some(rec) = self.lru.pop(&victim_key) {
                self.subtract_record(&victim_key, &rec);
            }
        }
    }

    fn subtract_record(&mut self, composite_key: &str, rec: &CacheRecord) {
        let len = rec.payload.len() as u64;
        self.total_bytes = self.total_bytes.saturating_sub(len);
        if let Some((bytes, count)) = self.host_totals.get_mut(&rec.host) {
            *bytes = bytes.saturating_sub(len);
            *count = count.saturating_sub(1);
            if *count == 0 {
                self.host_totals.remove(&rec.host);
            }
        }
        if let Some(path) = self.disk_path_for(composite_key) {
            let _ = fs::remove_file(path);
        }
    }

    pub fn put(&mut self, host: &str, key: &str, kind: &str, payload: Vec<u8>) {
        let normalized_host = if host.trim().is_empty() {
            "global"
        } else {
            host.trim()
        };
        let composite = format!("{normalized_host}::{key}");
        let new_len = payload.len() as u64;

        if let Some(old_rec) = self.lru.pop(&composite) {
            self.subtract_record(&composite, &old_rec);
        }

        self.evict_host_if_over_quota(normalized_host, new_len);
        self.evict_until_within_budget(new_len);

        if let Some(path) = self.disk_path_for(&composite) {
            let _ = fs::write(Path::new(&path), &payload);
        }

        self.total_bytes += new_len;
        let entry = self
            .host_totals
            .entry(normalized_host.to_string())
            .or_insert((0, 0));
        entry.0 += new_len;
        entry.1 += 1;

        self.lru.put(
            composite,
            CacheRecord {
                host: normalized_host.to_string(),
                kind: kind.to_string(),
                payload,
                created_at_ms: chrono::Utc::now().timestamp_millis(),
            },
        );
    }

    pub fn get(&mut self, host: &str, key: &str, max_age_ms: Option<i64>) -> Option<Vec<u8>> {
        let normalized_host = if host.trim().is_empty() {
            "global"
        } else {
            host.trim()
        };
        let composite = format!("{normalized_host}::{key}");
        let now = chrono::Utc::now().timestamp_millis();

        if let Some(rec) = self.lru.get(&composite) {
            if let Some(ttl) = max_age_ms {
                if now - rec.created_at_ms > ttl {
                    if let Some(expired) = self.lru.pop(&composite) {
                        self.subtract_record(&composite, &expired);
                    }
                    return None;
                }
            }
            return Some(rec.payload.clone());
        }

        if let Some(path) = self.disk_path_for(&composite) {
            if let Ok(bytes) = fs::read(path) {
                return Some(bytes);
            }
        }
        None
    }

    pub fn site_bytes(&self, host: &str) -> u64 {
        self.host_totals.get(host).map(|x| x.0).unwrap_or(0)
    }

    pub fn list_site_usage(&self) -> Vec<SiteStorageUsage> {
        let mut list: Vec<SiteStorageUsage> = self
            .host_totals
            .iter()
            .map(|(host, (bytes, count))| SiteStorageUsage {
                host: host.clone(),
                cache_bytes: *bytes,
                entry_count: *count,
            })
            .collect();
        list.sort_by(|a, b| b.cache_bytes.cmp(&a.cache_bytes));
        list
    }

    pub fn clear_site(&mut self, host: &str) {
        let prefix = format!("{host}::");
        let keys: Vec<String> = self
            .lru
            .iter()
            .filter_map(|(k, _)| {
                if k.starts_with(&prefix) {
                    Some(k.clone())
                } else {
                    None
                }
            })
            .collect();
        for k in keys {
            if let Some(rec) = self.lru.pop(&k) {
                self.subtract_record(&k, &rec);
            }
        }
        self.host_totals.remove(host);
    }

    pub fn clear_all(&mut self) {
        let keys: Vec<String> = self.lru.iter().map(|(k, _)| k.clone()).collect();
        for k in keys {
            if let Some(rec) = self.lru.pop(&k) {
                self.subtract_record(&k, &rec);
            }
        }
        self.total_bytes = 0;
        self.host_totals.clear();
    }

    pub fn total_bytes(&self) -> u64 {
        self.total_bytes
    }

    pub fn entry_count(&self) -> usize {
        self.lru.len()
    }

    pub fn kinds_summary(&self) -> HashMap<String, u64> {
        let mut map = HashMap::new();
        for (_, rec) in self.lru.iter() {
            *map.entry(rec.kind.clone()).or_insert(0) += rec.payload.len() as u64;
        }
        map
    }
}
