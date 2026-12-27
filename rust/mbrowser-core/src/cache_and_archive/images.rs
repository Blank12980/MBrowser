use super::{CompressedImageResult, ImageTile};
use image::codecs::jpeg::JpegEncoder;
use image::imageops::FilterType;
use image::{DynamicImage, GenericImageView, ImageEncoder, ImageFormat, RgbaImage};
use std::io::Cursor;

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
    let has_alpha = img.color().has_alpha();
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
    } else if pref == "jpeg" || pref == "jpg" {
        if let Some(bytes) = encode_jpeg() {
            return (bytes, "image/jpeg".into());
        }
    } else if !webp_allowed {
        if has_alpha {
            if let Some(bytes) = encode_png() {
                return (bytes, "image/png".into());
            }
        } else if let Some(bytes) = encode_jpeg() {
            return (bytes, "image/jpeg".into());
        }
    } else if pref == "webp" {
        if has_alpha {
            if let Some(w_bytes) = encode_webp() {
                return (w_bytes, "image/webp".into());
            }
            if let Some(p_bytes) = encode_png() {
                return (p_bytes, "image/png".into());
            }
        } else if let (Some(w_bytes), Some(j_bytes)) = (encode_webp(), encode_jpeg()) {
            // For tall strips or large bitmaps, lossless WebP can be huge; only force WebP if reasonable, else compare
            if w_bytes.len() <= j_bytes.len() * 2 {
                return (w_bytes, "image/webp".into());
            }
            return (j_bytes, "image/jpeg".into());
        }
    }

    if has_alpha {
        return match (encode_webp(), encode_png()) {
            (Some(wb), Some(pb)) => {
                if wb.len() < pb.len() {
                    (wb, "image/webp".into())
                } else {
                    (pb, "image/png".into())
                }
            }
            (Some(wb), None) => (wb, "image/webp".into()),
            (None, Some(pb)) => (pb, "image/png".into()),
            (None, None) => (Vec::new(), "application/octet-stream".into()),
        };
    }

    // Fast-path for large opaque photo/scan frames in auto mode: encode JPEG directly without a slow lossless WebP pass.
    if (pref.is_empty() || pref == "auto")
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
    slice_tall_image_for_translation_with_options(decoded, max_dimension, quality, format_pref, true)
}

pub fn slice_tall_image_for_translation_with_options(
    decoded: &DynamicImage,
    max_dimension: u32,
    quality: u8,
    format_pref: &str,
    compression_enabled: bool,
) -> Vec<ImageTile> {
    let (w, h) = decoded.dimensions();
    if w == 0 || h == 0 {
        return Vec::new();
    }
    let (scaled_w, scaled_h) =
        compute_aspect_aware_dimensions(w, h, max_dimension, compression_enabled);
    let working: std::borrow::Cow<'_, DynamicImage> = if scaled_w != w || scaled_h != h {
        std::borrow::Cow::Owned(decoded.resize_exact(scaled_w, scaled_h, FilterType::Lanczos3))
    } else {
        std::borrow::Cow::Borrowed(decoded)
    };
    let working = working.as_ref();
    let (ww, wh) = working.dimensions();
    let target_tile_h = ((ww as f32 * 1.65).clamp(960.0, 2200.0)) as u32;
    if (wh as f32 / ww.max(1) as f32) <= 2.2 || wh <= target_tile_h + 240 {
        let (bytes, mime_type) = encode_dynamic_image_with_prefs(working, quality, format_pref);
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
    const MAX_CANVAS_DIM: u32 = 65_536;
    const MAX_CANVAS_PIXELS: u64 = 64_000_000;
    let cw = target_width.clamp(1, MAX_CANVAS_DIM);
    let max_h = (MAX_CANVAS_PIXELS / u64::from(cw)).clamp(1, u64::from(MAX_CANVAS_DIM)) as u32;
    let ch = full_height.clamp(1, max_h);
    let mut canvas = RgbaImage::new(cw, ch);
    for (y_start, expected_h, tile_img) in tiles {
        let eh = (*expected_h).clamp(1, max_h);
        let resized: std::borrow::Cow<'_, DynamicImage> =
            if tile_img.width() != cw || tile_img.height() != eh {
                std::borrow::Cow::Owned(tile_img.resize_exact(cw, eh, FilterType::Lanczos3))
            } else {
                std::borrow::Cow::Borrowed(tile_img)
            };
        let rgba = resized.to_rgba8();
        for (dy, row) in rgba.rows().enumerate() {
            let Some(dst_y) = u32::try_from(dy).ok().and_then(|d| y_start.checked_add(d)) else {
                break;
            };
            if dst_y >= ch {
                break;
            }
            for (dx, px) in row.enumerate() {
                let Ok(dx_u32) = u32::try_from(dx) else {
                    break;
                };
                if dx_u32 < cw {
                    canvas.put_pixel(dx_u32, dst_y, *px);
                }
            }
        }
    }
    DynamicImage::ImageRgba8(canvas)
}
