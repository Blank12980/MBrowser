use super::*;
use image::{DynamicImage, ImageFormat};
use std::io::Cursor;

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
        let filename =
            SitePartitionedCache::disk_filename_for(&SitePartitionedCache::composite_key("test", key));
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
        let composite = SitePartitionedCache::composite_key("test", key);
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
    let expected_key = SitePartitionedCache::composite_key("test", "a");
    assert!(cache.entries.contains(&expected_key));
    assert_eq!(cache.entries.peek_lru().unwrap().0, &expected_key);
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
        let filename =
            SitePartitionedCache::disk_filename_for(&SitePartitionedCache::composite_key("test", key));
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

#[test]
fn wave1_b66_b77_b78_b82_regressions() {
    // B66 & B82: length-prefixed composite key prevents '::' collisions; host is lowercased
    let mut cache = SitePartitionedCache::new(1024, 1024, None);
    cache.put("a.example", "b::c", "test", b"FROM_A".to_vec());
    assert_eq!(cache.get("a.example::b", "c", None), None);
    assert_eq!(cache.get("A.EXAMPLE", "b::c", None).as_deref(), Some(&b"FROM_A"[..]));

    // B78: backward clock skew expires cleanly without overflow
    let composite = SitePartitionedCache::composite_key("skew.example", "k1");
    cache.insert_entry(PersistedCacheEntry {
        filename: SitePartitionedCache::disk_filename_for(&composite),
        composite: composite.clone(),
        host: "skew.example".into(),
        kind: "test".into(),
        bytes: 1,
        created_at_ms: i64::MAX,
        write_seq: 99,
    });
    assert_eq!(cache.get("skew.example", "k1", Some(1000)), None);

    // B77: RGBA images never silently downgrade to JPEG in webp/auto mode
    let rgba = image::RgbaImage::from_pixel(320, 240, image::Rgba([10, 20, 30, 128]));
    let dyn_rgba = DynamicImage::ImageRgba8(rgba);
    let (_, mime_auto) = encode_dynamic_image_with_prefs(&dyn_rgba, 80, "auto");
    let (_, mime_webp) = encode_dynamic_image_with_prefs(&dyn_rgba, 80, "webp");
    assert_ne!(mime_auto, "image/jpeg");
    assert_ne!(mime_webp, "image/jpeg");

    // B82: de_bytes_b64_or_seq rejects null and objects
    assert!(serde_json::from_str::<ArchiveAsset>(r#"{"filename":"a","data":null}"#).is_err());
    assert!(serde_json::from_str::<ArchiveAsset>(r#"{"filename":"a","data":{}}"#).is_err());
}
