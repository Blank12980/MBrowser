use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use image::codecs::jpeg::JpegEncoder;
use image::imageops::FilterType;
use image::{DynamicImage, GenericImageView, ImageEncoder, ImageFormat, RgbaImage};
use lru::LruCache;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs;
use std::io::{BufWriter, Cursor, Write};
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
        _ => Ok(Vec::new()),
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
struct PersistedCacheEntry {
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

fn sniff_image_mime(raw: &[u8]) -> &'static str {
    if raw.len() >= 8 && raw.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if raw.len() >= 3 && raw[0] == 0xFF && raw[1] == 0xD8 && raw[2] == 0xFF {
        "image/jpeg"
    } else if raw.len() >= 12 && &raw[0..4] == b"RIFF" && &raw[8..12] == b"WEBP" {
        "image/webp"
    } else if raw.len() >= 6 && (raw.starts_with(b"GIF87a") || raw.starts_with(b"GIF89a")) {
        "image/gif"
    } else {
        "image/png"
    }
}

pub fn encode_dynamic_image_with_prefs(
    img: &DynamicImage,
    quality: u8,
    format_pref: &str,
) -> (Vec<u8>, String) {
    let clamped_q = quality.clamp(30, 95);
    let w = img.width();
    let h = img.height();
    let webp_allowed = w <= 16_380 && h <= 16_380;
    let pref = format_pref.trim().to_ascii_lowercase();

    let encode_jpeg = || -> Option<Vec<u8>> {
        let rgb = img.to_rgb8();
        let mut buf = Vec::new();
        let encoder = JpegEncoder::new_with_quality(&mut buf, clamped_q);
        encoder
            .write_image(
                rgb.as_raw(),
                rgb.width(),
                rgb.height(),
                image::ExtendedColorType::Rgb8,
            )
            .ok()
            .map(|_| buf)
    };
    let encode_webp = || -> Option<Vec<u8>> {
        if !webp_allowed {
            return None;
        }
        let mut buf = Cursor::new(Vec::new());
        img.write_to(&mut buf, ImageFormat::WebP)
            .ok()
            .map(|_| buf.into_inner())
    };
    let encode_png = || -> Option<Vec<u8>> {
        let mut buf = Cursor::new(Vec::new());
        img.write_to(&mut buf, ImageFormat::Png)
            .ok()
            .map(|_| buf.into_inner())
    };

    if pref == "png" {
        if let Some(bytes) = encode_png() {
            return (bytes, "image/png".into());
        }
    } else if pref == "jpeg" || pref == "jpg" || !webp_allowed {
        if let Some(bytes) = encode_jpeg() {
            return (bytes, "image/jpeg".into());
        }
    } else if pref == "webp" {
        // For tall strips or large bitmaps, lossless WebP can be huge; only force WebP if reasonable, else compare
        if let (Some(w_bytes), Some(j_bytes)) = (encode_webp(), encode_jpeg()) {
            if w_bytes.len() <= j_bytes.len() * 2 {
                return (w_bytes, "image/webp".into());
            }
            return (j_bytes, "image/jpeg".into());
        }
    }

    // Fast-path for large opaque photo/scan frames in auto mode: encode JPEG directly without a slow lossless WebP pass.
    if (pref.is_empty() || pref == "auto")
        && !img.color().has_alpha()
        && clamped_q < 95
        && u64::from(w) * u64::from(h) >= 64_000
    {
        if let Some(jb) = encode_jpeg() {
            return (jb, "image/jpeg".into());
        }
    }

    match (encode_webp(), encode_jpeg()) {
        (Some(wb), Some(jb)) => {
            if wb.len() < jb.len() {
                (wb, "image/webp".into())
            } else {
                (jb, "image/jpeg".into())
            }
        }
        (Some(wb), None) => (wb, "image/webp".into()),
        (None, Some(jb)) => (jb, "image/jpeg".into()),
        (None, None) => {
            if let Some(pb) = encode_png() {
                (pb, "image/png".into())
            } else {
                (Vec::new(), "application/octet-stream".into())
            }
        }
    }
}

pub fn compute_aspect_aware_dimensions(
    width: u32,
    height: u32,
    max_dimension: u32,
    compression_enabled: bool,
) -> (u32, u32) {
    if width == 0 || height == 0 {
        return (width, height);
    }
    let long_side = width.max(height) as f64;
    let short_side = width.min(height).max(1) as f64;
    let aspect = long_side / short_side;
    let target_max = max_dimension.clamp(256, 4096) as f64;

    let mut scale = if !compression_enabled {
        1.0
    } else if aspect <= 2.2 {
        (target_max / long_side).min(1.0)
    } else {
        // Tall manga/webtoon strips (1:4, 1:6, 1:12) or wide panoramas:
        // preserve short side (width on webtoons) so text never collapses into illegible pixels.
        let short_cap = (max_dimension.clamp(768, 1600)) as f64;
        (short_cap / short_side).min(1.0)
    };

    let mut tw = (width as f64 * scale).round().max(1.0);
    let mut th = (height as f64 * scale).round().max(1.0);

    let max_axis = if compression_enabled { 32_768.0 } else { 65_000.0 };
    if tw.max(th) > max_axis {
        let axis_scale = max_axis / tw.max(th);
        scale *= axis_scale;
        tw = (width as f64 * scale).round().max(1.0);
        th = (height as f64 * scale).round().max(1.0);
    }

    let pixel_budget = if compression_enabled {
        16_000_000.0
    } else {
        20_000_000.0
    };
    if tw * th > pixel_budget {
        let area_scale = (pixel_budget / (tw * th)).sqrt();
        tw = (tw * area_scale).round().max(1.0);
        th = (th * area_scale).round().max(1.0);
    }

    (tw as u32, th as u32)
}

/// Intermediate image compression used before sending images to AI models,
/// after receiving generated translated images, for caching, and for page archives.
pub(crate) fn decode_image_bounded(raw_image: &[u8]) -> Option<DynamicImage> {
    let mut reader = image::ImageReader::new(Cursor::new(raw_image))
        .with_guessed_format()
        .ok()?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(20_000);
    limits.max_image_height = Some(65_536);
    limits.max_alloc = Some(256 * 1024 * 1024);
    reader.limits(limits);
    reader.decode().ok()
}

pub fn compress_intermediate_image_with_options(
    raw_image: &[u8],
    max_dimension: u32,
    quality: u8,
    compression_enabled: bool,
    format_pref: &str,
) -> CompressedImageResult {
    let original_bytes = raw_image.len() as u64;
    let Some(decoded) = decode_image_bounded(raw_image) else {
        return CompressedImageResult {
            bytes: raw_image.to_vec(),
            mime_type: sniff_image_mime(raw_image).into(),
            width: 0,
            height: 0,
            original_bytes,
            compressed_bytes: original_bytes,
        };
    };

    let (target_w, target_h) =
        compute_aspect_aware_dimensions(decoded.width(), decoded.height(), max_dimension, compression_enabled);
    let resized = if target_w != decoded.width() || target_h != decoded.height() {
        decoded.resize_exact(target_w, target_h, FilterType::Lanczos3)
    } else {
        decoded
    };
    let width = resized.width();
    let height = resized.height();

    let (best_bytes, mime) = encode_dynamic_image_with_prefs(&resized, quality, format_pref);
    let (final_bytes, final_mime) = if best_bytes.is_empty() {
        (raw_image.to_vec(), sniff_image_mime(raw_image).into())
    } else {
        (best_bytes, mime)
    };

    let compressed_bytes = final_bytes.len() as u64;
    CompressedImageResult {
        bytes: final_bytes,
        mime_type: final_mime,
        width,
        height,
        original_bytes,
        compressed_bytes,
    }
}

pub fn compress_intermediate_image(
    raw_image: &[u8],
    max_dimension: u32,
    quality: u8,
) -> CompressedImageResult {
    compress_intermediate_image_with_options(raw_image, max_dimension, quality, true, "auto")
}

/// Lossless image compression for offline page archives: encodes lossless WebP and PNG
/// without resizing or lossy quantization, keeping the original bytes if already smaller.
pub fn compress_image_lossless(raw_image: &[u8]) -> CompressedImageResult {
    let original_bytes = raw_image.len() as u64;
    let orig_mime = sniff_image_mime(raw_image);
    // Keep animated GIFs or undecodable bytes untouched so animation/content is never lost.
    if orig_mime == "image/gif" {
        return CompressedImageResult {
            bytes: raw_image.to_vec(),
            mime_type: orig_mime.into(),
            width: 0,
            height: 0,
            original_bytes,
            compressed_bytes: original_bytes,
        };
    }
    let Some(decoded) = decode_image_bounded(raw_image) else {
        return CompressedImageResult {
            bytes: raw_image.to_vec(),
            mime_type: orig_mime.into(),
            width: 0,
            height: 0,
            original_bytes,
            compressed_bytes: original_bytes,
        };
    };
    let width = decoded.width();
    let height = decoded.height();
    let webp_allowed = width <= 16_380 && height <= 16_380;

    let mut best_bytes = raw_image.to_vec();
    let mut best_mime = orig_mime.to_string();

    if webp_allowed {
        let mut buf = Cursor::new(Vec::new());
        if decoded.write_to(&mut buf, ImageFormat::WebP).is_ok() {
            let webp = buf.into_inner();
            if !webp.is_empty() && webp.len() < best_bytes.len() {
                best_bytes = webp;
                best_mime = "image/webp".into();
            }
        }
    }

    let pixel_count = u64::from(width) * u64::from(height);
    if orig_mime == "image/png" || pixel_count <= 4_000_000 {
        let mut buf = Cursor::new(Vec::new());
        if decoded.write_to(&mut buf, ImageFormat::Png).is_ok() {
            let png = buf.into_inner();
            if !png.is_empty() && png.len() < best_bytes.len() {
                best_bytes = png;
                best_mime = "image/png".into();
            }
        }
    }

    let compressed_bytes = best_bytes.len() as u64;
    CompressedImageResult {
        bytes: best_bytes,
        mime_type: best_mime,
        width,
        height,
        original_bytes,
        compressed_bytes,
    }
}

/// Splits tall manga/webtoon strips (aspect > 2.2, height > 1600) along blank/low-variance gutter rows
/// so speech bubbles and panels are not sliced mid-sentence.
pub fn slice_tall_image_for_translation(
    decoded: &DynamicImage,
    max_dimension: u32,
    quality: u8,
    format_pref: &str,
) -> Vec<ImageTile> {
    let (w, h) = decoded.dimensions();
    if w == 0 || h == 0 {
        return Vec::new();
    }
    let (scaled_w, scaled_h) = compute_aspect_aware_dimensions(w, h, max_dimension, true);
    let working = if scaled_w != w || scaled_h != h {
        decoded.resize_exact(scaled_w, scaled_h, FilterType::Lanczos3)
    } else {
        decoded.clone()
    };
    let (ww, wh) = working.dimensions();
    let target_tile_h = ((ww as f32 * 1.65).clamp(960.0, 2200.0)) as u32;
    if (wh as f32 / ww.max(1) as f32) <= 2.2 || wh <= target_tile_h + 240 {
        let (bytes, mime_type) = encode_dynamic_image_with_prefs(&working, quality, format_pref);
        return vec![ImageTile {
            y_start: 0,
            height: wh,
            full_width: ww,
            full_height: wh,
            bytes,
            mime_type,
        }];
    }

    let luma = working.to_luma8();
    let row_energy = |y: u32| -> f64 {
        let sample_step = (ww / 64).max(1);
        let mut sum = 0.0f64;
        let mut sum_sq = 0.0f64;
        let mut count = 0.0f64;
        let mut diff_sum = 0.0f64;
        let prev_y = y.saturating_sub(1);
        let mut x = 0u32;
        while x < ww {
            let v = luma.get_pixel(x, y)[0] as f64;
            let pv = luma.get_pixel(x, prev_y)[0] as f64;
            sum += v;
            sum_sq += v * v;
            diff_sum += (v - pv).abs();
            count += 1.0;
            x += sample_step;
        }
        if count == 0.0 {
            return 0.0;
        }
        let mean = sum / count;
        let variance = (sum_sq / count - mean * mean).max(0.0);
        variance + (diff_sum / count) * 4.0
    };

    let mut tiles = Vec::new();
    let mut y_cursor = 0u32;
    let search_half = (target_tile_h as f32 * 0.18) as u32;
    while y_cursor < wh {
        let remaining = wh - y_cursor;
        if remaining <= (target_tile_h as f32 * 1.25) as u32 {
            let sub = working.crop_imm(0, y_cursor, ww, remaining);
            let (bytes, mime_type) = encode_dynamic_image_with_prefs(&sub, quality, format_pref);
            tiles.push(ImageTile {
                y_start: y_cursor,
                height: remaining,
                full_width: ww,
                full_height: wh,
                bytes,
                mime_type,
            });
            break;
        }

        let target_cut = y_cursor + target_tile_h;
        let min_cut = target_cut.saturating_sub(search_half).max(y_cursor + 320);
        let max_cut = (target_cut + search_half).min(wh.saturating_sub(320));
        let mut best_cut = target_cut.clamp(min_cut, max_cut.max(min_cut));
        let mut best_score = f64::MAX;
        for cand in (min_cut..=max_cut).step_by(2) {
            let score = row_energy(cand);
            if score < best_score {
                best_score = score;
                best_cut = cand;
                if score < 0.5 {
                    break;
                }
            }
        }
        let tile_h = best_cut.saturating_sub(y_cursor).max(1);
        let sub = working.crop_imm(0, y_cursor, ww, tile_h);
        let (bytes, mime_type) = encode_dynamic_image_with_prefs(&sub, quality, format_pref);
        tiles.push(ImageTile {
            y_start: y_cursor,
            height: tile_h,
            full_width: ww,
            full_height: wh,
            bytes,
            mime_type,
        });
        y_cursor += tile_h;
    }

    tiles
}

pub fn stitch_vertical_tiles(
    tiles: &[(u32, u32, DynamicImage)],
    target_width: u32,
    full_height: u32,
) -> DynamicImage {
    let mut canvas = RgbaImage::new(target_width.max(1), full_height.max(1));
    for (y_start, expected_h, tile_img) in tiles {
        let resized = if tile_img.width() != target_width || tile_img.height() != *expected_h {
            tile_img.resize_exact(target_width.max(1), (*expected_h).max(1), FilterType::Lanczos3)
        } else {
            tile_img.clone()
        };
        let rgba = resized.to_rgba8();
        for (dy, row) in rgba.rows().enumerate() {
            let dst_y = y_start + dy as u32;
            if dst_y >= full_height {
                break;
            }
            for (dx, px) in row.enumerate() {
                if (dx as u32) < target_width {
                    canvas.put_pixel(dx as u32, dst_y, *px);
                }
            }
        }
    }
    DynamicImage::ImageRgba8(canvas)
}

fn write_page_archive_into<W: Write + std::io::Seek>(
    writer: W,
    input: PageArchiveInput,
) -> zip::result::ZipResult<()> {
    let mut html_out = input.html_snapshot;
    let mut zip = ZipWriter::new(writer);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    let mut asset_entries = Vec::new();
    let mut used_paths = std::collections::HashSet::new();
    for asset in input.images {
        let compressed = compress_image_lossless(&asset.data);
        let ext = match compressed.mime_type.as_str() {
            "image/webp" => "webp",
            "image/png" => "png",
            "image/jpeg" => "jpg",
            "image/gif" => "gif",
            _ => "bin",
        };
        let safe_name = asset
            .filename
            .replace("..", "")
            .replace(['/', '\\', ':', '*', '?', '"', '<', '>', '|'], "_");
        let mut entry_path = format!("assets/{safe_name}.{ext}");
        let mut suffix = 2u32;
        while !used_paths.insert(entry_path.clone()) {
            entry_path = format!("assets/{safe_name}_{suffix}.{ext}");
            suffix += 1;
        }
        let token_placeholder = format!("assets/{safe_name}.asset");
        if html_out.contains(&token_placeholder) {
            html_out = html_out.replacen(&token_placeholder, &entry_path, 1);
        }
        let quoted_placeholder = format!("assets/{safe_name}\"");
        if html_out.contains(&quoted_placeholder) {
            html_out = html_out.replacen(&quoted_placeholder, &format!("{entry_path}\""), 1);
        }
        zip.start_file(&entry_path, options)?;
        zip.write_all(&compressed.bytes)?;
        asset_entries.push(serde_json::json!({
            "path": entry_path,
            "mimeType": compressed.mime_type,
            "originalBytes": compressed.original_bytes,
            "compressedBytes": compressed.compressed_bytes,
            "width": compressed.width,
            "height": compressed.height,
        }));
    }

    zip.start_file("index.html", options)?;
    zip.write_all(html_out.as_bytes())?;

    zip.start_file("styles.css", options)?;
    zip.write_all(input.inline_css.as_bytes())?;

    zip.start_file("state.json", options)?;
    zip.write_all(input.state_json.as_bytes())?;

    let manifest = serde_json::json!({
        "url": input.url,
        "title": input.title,
        "archivedAt": crate::utc_time::now_rfc3339(),
        "assetCount": asset_entries.len(),
        "assets": asset_entries,
        "compression": "lossless-webp-png"
    });
    zip.start_file("manifest.json", options)?;
    zip.write_all(manifest.to_string().as_bytes())?;

    zip.finish()?;
    Ok(())
}

/// Saves full web page (HTML + styles + live state JSON + losslessly pre-compressed images) into a ZIP archive.
pub fn archive_page_to_zip(input: PageArchiveInput) -> Vec<u8> {
    let mut buffer = Cursor::new(Vec::new());
    if write_page_archive_into(&mut buffer, input).is_err() {
        return Vec::new();
    }
    buffer.into_inner()
}

/// Streams a full web page ZIP archive directly to a disk file without holding an extra JVM byte[] copy.
pub fn archive_page_to_zip_file(input: PageArchiveInput, out_path: &Path) -> Result<u64, String> {
    if let Some(parent) = out_path.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent).map_err(|e| format!("create_dir_all failed: {e}"))?;
    }
    let mut tmp_os = out_path.as_os_str().to_os_string();
    tmp_os.push(".tmp");
    let tmp_path = PathBuf::from(tmp_os);

    let write_result: Result<u64, String> = (|| {
        let file = fs::File::create(&tmp_path).map_err(|e| format!("create tmp archive failed: {e}"))?;
        let mut writer = BufWriter::new(file);
        write_page_archive_into(&mut writer, input)
            .map_err(|e| format!("zip write failed: {e}"))?;
        writer.flush().map_err(|e| format!("flush tmp archive failed: {e}"))?;
        let written_len = writer
            .into_inner()
            .map_err(|e| format!("into_inner failed: {e}"))?
            .metadata()
            .map_err(|e| format!("metadata failed: {e}"))?
            .len();
        fs::rename(&tmp_path, out_path).map_err(|e| format!("rename archive failed: {e}"))?;
        Ok(written_len)
    })();

    if write_result.is_err() {
        let _ = fs::remove_file(&tmp_path);
    }
    write_result
}

/// Disk-backed cache with separate accounting for the resident hot set.
pub struct SitePartitionedCache {
    max_bytes: u64,
    per_site_quota_bytes: u64,
    total_bytes: u64,
    resident_bytes: u64,
    lru: LruCache<String, Vec<u8>>,
    host_totals: HashMap<String, (u64, u32)>,
    // Reading metadata uses peek: only writes change the FIFO order of live keys.
    entries: LruCache<String, PersistedCacheEntry>,
    next_write_seq: u64,
    stats_json: Option<String>,
    disk_dir: Option<PathBuf>,
}

impl SitePartitionedCache {
    const RAM_BUDGET: u64 = 16 * 1024 * 1024;

    fn normalize_host(host: &str) -> &str {
        let trimmed = host.trim();
        if trimmed.is_empty() {
            "global"
        } else {
            trimmed
        }
    }

    pub fn new(max_bytes: u64, per_site_quota_bytes: u64, disk_dir: Option<PathBuf>) -> Self {
        let disk_dir = disk_dir.filter(|dir| fs::create_dir_all(dir).is_ok());
        let mut cache = Self {
            max_bytes,
            per_site_quota_bytes,
            total_bytes: 0,
            resident_bytes: 0,
            lru: LruCache::unbounded(),
            host_totals: HashMap::new(),
            entries: LruCache::unbounded(),
            next_write_seq: 1,
            stats_json: None,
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
                if let Some(entry) = entry.filter(|e| {
                    path == dir.join(&e.filename).with_extension("entry") && self.valid_disk_entry(e)
                }) {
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
                    if !self.entries.contains(&entry.composite) && self.valid_disk_entry(&entry)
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
                self.entries.iter().map(|(_, e)| e.filename.as_str()).collect();
            for file in files.flatten() {
                let name = file.file_name();
                let Some(name) = name.to_str() else { continue };
                if name.ends_with(".tmp") || (name.ends_with(".bin") && !live.contains(name)) {
                    let _ = fs::remove_file(file.path());
                }
            }
        }
        self.next_write_seq = self
            .entries
            .iter()
            .map(|(_, e)| e.write_seq)
            .max()
            .unwrap_or(0)
            .saturating_add(1)
            .max(1);
        // Directory iteration order is unspecified. Restore FIFO once at startup.
        let mut sorted: Vec<_> = self
            .entries
            .iter()
            .map(|(key, e)| (e.created_at_ms, e.write_seq, key.clone()))
            .collect();
        sorted.sort_unstable();
        for (_, _, key) in sorted {
            self.entries.promote(&key);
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
        self.stats_json = None;
        self.total_bytes += entry.bytes;
        let totals = self.host_totals.entry(entry.host.clone()).or_default();
        totals.0 += entry.bytes;
        totals.1 += 1;
        self.entries.put(entry.composite.clone(), entry);
    }

    fn remove_entry(&mut self, key: &str, delete_files: bool) {
        if let Some(payload) = self.lru.pop(key) {
            self.resident_bytes -= payload.len() as u64;
        }
        if let Some(entry) = self.entries.pop(key) {
            self.stats_json = None;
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
        if let Some(target_host) = host {
            let mut needed = usage(self).saturating_add(incoming).saturating_sub(limit);
            let mut victims = Vec::new();
            for (key, entry) in self.entries.iter().rev() {
                if entry.host == target_host {
                    victims.push(key.clone());
                    needed = needed.saturating_sub(entry.bytes);
                    if needed == 0 {
                        break;
                    }
                }
            }
            for key in victims {
                self.remove_entry(&key, true);
            }
            return;
        }

        while self.total_bytes.saturating_add(incoming) > limit {
            let Some((key, _)) = self.entries.peek_lru() else { break };
            self.remove_entry(&key.clone(), true);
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
        let host = Self::normalize_host(host);
        let bytes = payload.len() as u64;
        if bytes == 0 || bytes > self.max_bytes || bytes > self.per_site_quota_bytes {
            return;
        }
        let composite = format!("{host}::{key}");
        let write_seq = self.next_write_seq;
        self.next_write_seq = self.next_write_seq.saturating_add(1);
        let entry = PersistedCacheEntry {
            host: host.to_owned(),
            kind: kind.to_owned(),
            filename: Self::disk_filename_for(&composite),
            composite: composite.clone(),
            bytes,
            created_at_ms: crate::utc_time::now_millis(),
            write_seq,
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
        let host = Self::normalize_host(host);
        let composite = format!("{host}::{key}");
        let meta = self.entries.peek(&composite)?;
        if max_age_ms
            .is_some_and(|ttl| crate::utc_time::now_millis() - meta.created_at_ms > ttl)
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
        let host = Self::normalize_host(host);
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
        let host = Self::normalize_host(host);
        let keys: Vec<_> = self
            .entries
            .iter()
            .filter(|(_, e)| e.host == host)
            .map(|(key, _)| key.clone())
            .collect();
        for key in keys {
            self.remove_entry(&key, true);
        }
    }

    pub fn clear_all(&mut self) {
        while let Some((key, _)) = self.entries.peek_lru() {
            self.remove_entry(&key.clone(), true);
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
        for (_, entry) in self.entries.iter() {
            *map.entry(entry.kind.clone()).or_insert(0) += entry.bytes;
        }
        map
    }

    pub(crate) fn stats_json(&mut self) -> String {
        if let Some(snapshot) = &self.stats_json {
            return snapshot.clone();
        }
        let snapshot = serde_json::json!({
            "totalBytes": self.total_bytes(),
            "entryCount": self.entry_count(),
            "sites": self.list_site_usage(),
            "kinds": self.kinds_summary(),
        })
        .to_string();
        // Keep only small reports between reads. Each mutation invalidates the snapshot.
        if snapshot.len() <= 256 * 1024 {
            self.stats_json = Some(snapshot.clone());
        }
        snapshot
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

    #[test]
    fn manga_tall_image_compression_preserves_width_for_extreme_aspect_ratios() {
        for (w, h) in [(800u32, 9600u32), (800, 4800), (800, 3200)] {
            let img = DynamicImage::ImageRgb8(image::RgbImage::from_pixel(w, h, image::Rgb([240, 240, 240])));
            let mut png = Cursor::new(Vec::new());
            img.write_to(&mut png, ImageFormat::Png).unwrap();
            let res = compress_intermediate_image(&png.into_inner(), 1280, 78);
            assert_eq!(res.width, 800, "width must not collapse for {w}x{h}");
            assert_eq!(res.height, h, "height should stay full for {w}x{h} within pixel budget");
        }
    }

    #[test]
    fn gutter_aware_slicer_cuts_on_blank_row_and_stitches_exact_dimensions() {
        let mut rgb = image::RgbImage::from_pixel(800, 3600, image::Rgb([255, 255, 255]));
        // Draw dark noisy content everywhere EXCEPT a clean blank white gutter band at y = 1320..1360
        for y in 0..3600u32 {
            if !(1320..1360).contains(&y) {
                for x in (0..800u32).step_by(8) {
                    let shade = ((x + y) % 180) as u8;
                    rgb.put_pixel(x, y, image::Rgb([shade, shade, shade]));
                }
            }
        }
        let src = DynamicImage::ImageRgb8(rgb);
        let tiles = slice_tall_image_for_translation(&src, 1280, 80, "jpeg");
        assert!(tiles.len() >= 2);
        let first_cut = tiles[0].height;
        assert!(
            (1320..=1360).contains(&first_cut),
            "expected cut inside blank gutter 1320..1360, got {first_cut}"
        );

        let decoded_tiles: Vec<(u32, u32, DynamicImage)> = tiles
            .iter()
            .map(|t| (t.y_start, t.height, image::load_from_memory(&t.bytes).unwrap()))
            .collect();
        let stitched = stitch_vertical_tiles(&decoded_tiles, 800, 3600);
        assert_eq!(stitched.width(), 800);
        assert_eq!(stitched.height(), 3600);
    }

    #[test]
    fn lossless_image_compression_preserves_pixels_and_never_bloats() {
        let mut rgb = image::RgbImage::new(64, 64);
        for (x, y, px) in rgb.enumerate_pixels_mut() {
            *px = image::Rgb([((x * 3) % 255) as u8, ((y * 5) % 255) as u8, ((x + y) % 255) as u8]);
        }
        let mut png_buf = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(rgb.clone())
            .write_to(&mut png_buf, ImageFormat::Png)
            .unwrap();
        let raw = png_buf.into_inner();
        let compressed = compress_image_lossless(&raw);
        assert!(compressed.bytes.len() <= raw.len());
        let decoded = image::load_from_memory(&compressed.bytes).unwrap().to_rgb8();
        assert_eq!(decoded.dimensions(), rgb.dimensions());
        assert_eq!(decoded.as_raw(), rgb.as_raw());
    }

    #[test]
    fn archive_page_to_zip_rewrites_assets_and_packs_valid_zip() {
        let mut png_buf = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(image::RgbImage::from_pixel(16, 16, image::Rgb([12, 34, 56])))
            .write_to(&mut png_buf, ImageFormat::Png)
            .unwrap();
        let zip_bytes = archive_page_to_zip(PageArchiveInput {
            url: "https://example.org/post".into(),
            title: "Sample Post".into(),
            html_snapshot: "<html><body><img src=\"assets/hero.asset\"></body></html>".into(),
            images: vec![ArchiveAsset {
                filename: "hero".into(),
                data: png_buf.into_inner(),
            }],
            inline_css: "body { color: #111; }".into(),
            state_json: "{\"scrollY\": 120}".into(),
            max_image_dim: 1280,
            webp_quality: 80,
        });
        let mut archive = zip::ZipArchive::new(Cursor::new(zip_bytes)).unwrap();
        assert!(archive.by_name("manifest.json").is_ok());
        let mut html = String::new();
        std::io::Read::read_to_string(&mut archive.by_name("index.html").unwrap(), &mut html).unwrap();
        assert!(!html.contains("assets/hero.asset"));
        assert!(html.contains("assets/hero."));
    }

    #[test]
    fn site_cache_ttl_expiry_and_switch_cache_dir_isolate_entries() {
        let mut cache = SitePartitionedCache::new(1024 * 1024, 512 * 1024, None);
        cache.put("a.example", "k1", "img", b"payload".to_vec());
        assert_eq!(cache.get("a.example", "k1", Some(60_000)).unwrap(), b"payload");
        std::thread::sleep(std::time::Duration::from_millis(5));
        assert!(cache.get("a.example", "k1", Some(0)).is_none());

        let d1 = std::env::temp_dir().join(format!("mb_p1_{}", std::process::id()));
        let d2 = std::env::temp_dir().join(format!("mb_p2_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d1);
        let _ = std::fs::remove_dir_all(&d2);
        let kernel = crate::MBrowserKernel::new(
            Vec::new(),
            Vec::new(),
            false,
            false,
            1024 * 1024,
            512 * 1024,
            Some(d1.clone()),
        );
        kernel.put_site_cache("site.test", "k", "img", b"profile1".to_vec());
        kernel.switch_cache_dir(Some(d2.clone()), 1024 * 1024, 512 * 1024);
        assert!(kernel.get_site_cache("site.test", "k", None).is_none());
        let _ = std::fs::remove_dir_all(&d1);
        let _ = std::fs::remove_dir_all(&d2);
    }

    #[test]
    fn auto_encode_uses_jpeg_fast_path_for_large_opaque_frames() {
        let img = DynamicImage::ImageRgb8(image::RgbImage::from_pixel(320, 240, image::Rgb([30, 120, 210])));
        let (bytes, mime) = encode_dynamic_image_with_prefs(&img, 80, "auto");
        assert_eq!(mime, "image/jpeg");
        assert!(!bytes.is_empty());
    }

    #[test]
    fn archive_page_to_zip_file_streams_valid_zip_without_leftover_tmp() {
        let dir = std::env::temp_dir().join(format!("mbrowser-zip-file-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let out_zip = dir.join("archived.zip");
        let len = archive_page_to_zip_file(
            PageArchiveInput {
                url: "https://example.org".into(),
                title: "Title".into(),
                html_snapshot: "<html><body>ok</body></html>".into(),
                inline_css: String::new(),
                state_json: "{}".into(),
                images: Vec::new(),
                max_image_dim: 1280,
                webp_quality: 80,
            },
            &out_zip,
        )
        .expect("archive zip file");
        assert!(len > 0);
        assert!(out_zip.is_file());
        let mut tmp_name = out_zip.as_os_str().to_os_string();
        tmp_name.push(".tmp");
        assert!(!std::path::Path::new(&tmp_name).exists());
        let file = fs::File::open(&out_zip).unwrap();
        let mut archive = zip::ZipArchive::new(file).unwrap();
        assert!(archive.by_name("manifest.json").is_ok());
        assert!(archive.by_name("index.html").is_ok());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn reopening_ignores_duplicate_metadata_and_restores_fifo_by_write_time() {
        let dir = std::env::temp_dir().join(format!("mbrowser-reopen-{}", std::process::id()));
        let mut cache = SitePartitionedCache::new(2, 2, Some(dir.clone()));
        for (key, timestamp) in [("a", 200), ("z", 100)] {
            cache.put("test", key, "page", vec![1]);
            let filename = SitePartitionedCache::disk_filename_for(&format!("test::{key}"));
            let path = dir.join(filename).with_extension("entry");
            let mut meta: PersistedCacheEntry = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
            meta.created_at_ms = timestamp;
            assert!(cache.write_metadata(&meta));
            if key == "a" {
                fs::copy(path, dir.join("duplicate.entry")).unwrap();
            }
        }
        drop(cache);

        let mut reopened = SitePartitionedCache::new(2, 2, Some(dir.clone()));
        assert_eq!(reopened.entry_count(), 2);
        assert_eq!(reopened.site_bytes("test"), 2);
        assert!(!dir.join("duplicate.entry").exists());
        assert_eq!(reopened.get("test", "z", None), Some(vec![1]));
        reopened.put("test", "new", "page", vec![2]);
        assert_eq!(reopened.get("test", "z", None), None);
        assert_eq!(reopened.get("test", "a", None), Some(vec![1]));
        assert_eq!(reopened.get("test", "new", None), Some(vec![2]));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn overwriting_at_the_same_timestamp_keeps_the_newest_value_and_fifo_position() {
        let mut cache = SitePartitionedCache::new(2, 2, None);
        for key in ["a", "b", "a"] {
            let composite = format!("test::{key}");
            cache.remove_entry(&composite, false);
            cache.insert_entry(PersistedCacheEntry {
                filename: SitePartitionedCache::disk_filename_for(&composite),
                composite,
                host: "test".into(),
                kind: "page".into(),
                bytes: 1,
                created_at_ms: 123,
                write_seq: 0,
            });
        }
        cache.update_budgets(2, 1);
        assert_eq!(cache.entry_count(), 1);
        assert!(cache.entries.contains("test::a"));
        assert_eq!(cache.entries.peek_lru().unwrap().0, "test::a");
    }

    #[test]
    fn repeated_writes_do_not_accumulate_eviction_records() {
        let mut cache = SitePartitionedCache::new(16, 16, None);
        for i in 0..200 {
            cache.put("test", "same", "page", vec![i]);
        }
        assert_eq!(cache.entries.len(), 1);
        assert_eq!(cache.site_bytes("test"), 1);
        assert_eq!(cache.get("test", "same", None), Some(vec![199]));
        cache.clear_site("test");
        assert!(cache.entries.is_empty());
    }

    #[test]
    fn stats_follow_replacements_eviction_expiry_and_clear() {
        let kernel = crate::MBrowserKernel::new(vec![], vec![], false, false, 10, 10, None);
        let stats = || serde_json::from_str::<serde_json::Value>(&kernel.cache_stats_json()).unwrap();
        let empty = stats();
        assert_eq!(empty["entryCount"], 0);
        kernel.put_site_cache("one", "a", "page", vec![1; 8]);
        assert_eq!(stats()["kinds"]["page"], 8);
        kernel.put_site_cache("one", "a", "img", vec![2; 6]);
        assert_eq!(stats()["kinds"], serde_json::json!({"img": 6}));
        kernel.put_site_cache("two", "b", "page", vec![3; 5]);
        let populated = stats();
        assert_eq!(populated["totalBytes"], 5);
        assert_eq!(populated["sites"][0]["host"], "two");
        assert_eq!(stats(), populated);
        assert_eq!(kernel.get_site_cache("two", "b", Some(-1)), None);
        assert_eq!(stats(), empty);
        kernel.put_site_cache("one", "a", "page", vec![1; 8]);
        assert_eq!(stats()["entryCount"], 1);
        kernel.clear_all_cache();
        assert_eq!(stats(), empty);
    }

    #[test]
    fn site_partitioned_cache_evicts_fifo_and_clears_order() {
        let mut cache = SitePartitionedCache::new(30, 30, None);
        cache.put("a.example", "k1", "img", vec![1; 10]);
        std::thread::sleep(std::time::Duration::from_millis(2));
        cache.put("b.example", "k2", "img", vec![2; 10]);
        std::thread::sleep(std::time::Duration::from_millis(2));
        cache.put("c.example", "k3", "img", vec![3; 10]);
        std::thread::sleep(std::time::Duration::from_millis(2));
        cache.put("d.example", "k4", "img", vec![4; 10]);

        assert!(cache.get("a.example", "k1", None).is_none());
        assert!(cache.get("d.example", "k4", None).is_some());
        cache.clear_all();
        assert_eq!(cache.entry_count(), 0);
        assert!(cache.entries.is_empty());
        assert!(cache.lru.is_empty());
        assert!(cache.host_totals.is_empty());
    }

    #[test]
    fn reopening_preserves_write_order_when_timestamps_match_and_reads_legacy_metadata() {
        let dir = std::env::temp_dir().join(format!("mbrowser-seq-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        let mut cache = SitePartitionedCache::new(2, 2, Some(dir.clone()));
        for (key, byte) in [("z", 1u8), ("a", 2u8)] {
            cache.put("test", key, "page", vec![byte]);
            let filename = SitePartitionedCache::disk_filename_for(&format!("test::{key}"));
            let path = dir.join(filename).with_extension("entry");
            let mut meta: PersistedCacheEntry = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
            meta.created_at_ms = 500;
            assert!(cache.write_metadata(&meta));
        }
        drop(cache);

        let mut reopened = SitePartitionedCache::new(2, 2, Some(dir.clone()));
        reopened.put("test", "new", "page", vec![3]);
        assert_eq!(reopened.get("test", "z", None), None);
        assert_eq!(reopened.get("test", "a", None), Some(vec![2]));
        assert_eq!(reopened.get("test", "new", None), Some(vec![3]));

        // Legacy metadata without writeSeq still deserializes cleanly.
        let legacy_json = r#"{"composite":"test::legacy","host":"test","kind":"page","filename":"f.bin","bytes":1,"createdAtMs":100}"#;
        let legacy: PersistedCacheEntry = serde_json::from_str(legacy_json).unwrap();
        assert_eq!(legacy.write_seq, 0);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn site_bytes_and_clear_site_normalize_host_consistently_with_put_and_get() {
        let mut cache = SitePartitionedCache::new(64, 64, None);
        for host in ["", "   ", " site.example "] {
            cache.put(host, "k1", "page", vec![42]);
            assert_eq!(cache.site_bytes(host), 1);
            assert_eq!(cache.get(host, "k1", None), Some(vec![42]));
            cache.clear_site(host);
            assert_eq!(cache.site_bytes(host), 0);
            assert_eq!(cache.get(host, "k1", None), None);
        }
    }

    #[test]
    fn archive_page_to_zip_deduplicates_colliding_sanitized_asset_filenames() {
        let mut png_buf = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(image::RgbImage::from_pixel(4, 4, image::Rgb([1, 2, 3])))
            .write_to(&mut png_buf, ImageFormat::Png)
            .unwrap();
        let data = png_buf.into_inner();
        let zip_bytes = archive_page_to_zip(PageArchiveInput {
            url: "https://example.org/dup".into(),
            title: "Dup Assets".into(),
            html_snapshot: "<html><body><img src=\"assets/a_b.asset\"><img src=\"assets/a_b.asset\"></body></html>".into(),
            images: vec![
                ArchiveAsset { filename: "a/b".into(), data: data.clone() },
                ArchiveAsset { filename: "a:b".into(), data },
            ],
            inline_css: String::new(),
            state_json: "{}".into(),
            max_image_dim: 1280,
            webp_quality: 80,
        });
        assert!(!zip_bytes.is_empty());
        let mut archive = zip::ZipArchive::new(Cursor::new(zip_bytes)).unwrap();
        let names: Vec<String> = (0..archive.len())
            .map(|i| archive.by_index(i).unwrap().name().unwrap().into_owned())
            .collect();
        assert!(names.iter().any(|n| n == "assets/a_b.png" || n == "assets/a_b.webp"));
        assert!(names.iter().any(|n| n == "assets/a_b_2.png" || n == "assets/a_b_2.webp"));
    }
}
