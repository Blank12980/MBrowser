pub mod ai_orchestrator;
pub mod bookmarks_and_privacy;
pub mod cache_and_archive;
pub mod jni_bridge;
pub mod proxy_and_adblock;

use cache_and_archive::SitePartitionedCache;
use proxy_and_adblock::{default_adguard_rules, default_ublock_rules, AdBlockDecision, DualAdBlockEngine};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

pub struct MBrowserKernel {
    pub adblock: Mutex<DualAdBlockEngine>,
    pub cache: Arc<Mutex<SitePartitionedCache>>,
}

impl MBrowserKernel {
    pub fn new(
        adguard_rules: Vec<String>,
        ublock_rules: Vec<String>,
        adguard_enabled: bool,
        ublock_enabled: bool,
        max_cache_bytes: u64,
        per_site_quota_bytes: u64,
        cache_dir: Option<PathBuf>,
    ) -> Self {
        let ag = if adguard_rules.is_empty() {
            default_adguard_rules()
        } else {
            adguard_rules
        };
        let ub = if ublock_rules.is_empty() {
            default_ublock_rules()
        } else {
            ublock_rules
        };
        Self {
            adblock: Mutex::new(DualAdBlockEngine::new(&ag, &ub, adguard_enabled, ublock_enabled)),
            cache: Arc::new(Mutex::new(SitePartitionedCache::new(
                max_cache_bytes,
                per_site_quota_bytes,
                cache_dir,
            ))),
        }
    }

    pub fn reload_adblock(
        &self,
        adguard_rules: Vec<String>,
        ublock_rules: Vec<String>,
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) {
        if let Ok(mut guard) = self.adblock.lock() {
            guard.reload(&adguard_rules, &ublock_rules, adguard_enabled, ublock_enabled);
        }
    }

    pub fn check_adblock(&self, url: &str, source_url: &str, request_type: &str) -> AdBlockDecision {
        self.adblock
            .lock()
            .map(|g| g.check_request(url, source_url, request_type))
            .unwrap_or(AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            })
    }

    pub fn put_site_cache(&self, host: &str, key: &str, kind: &str, payload: Vec<u8>) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.put(host, key, kind, payload);
        }
    }

    pub fn get_site_cache(&self, host: &str, key: &str) -> Option<Vec<u8>> {
        self.cache.lock().ok().and_then(|mut g| g.get(host, key, None))
    }

    pub fn clear_site_cache(&self, host: &str) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.clear_site(host);
        }
    }

    pub fn clear_all_cache(&self) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.clear_all();
        }
    }

    pub fn update_cache_budgets(&self, max_bytes: u64, per_site_bytes: u64) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.update_budgets(max_bytes, per_site_bytes);
        }
    }

    pub fn cache_stats_json(&self) -> String {
        if let Ok(guard) = self.cache.lock() {
            serde_json::json!({
                "totalBytes": guard.total_bytes(),
                "entryCount": guard.entry_count(),
                "sites": guard.list_site_usage(),
                "kinds": guard.kinds_summary(),
            })
            .to_string()
        } else {
            "{}".into()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ai_orchestrator::{chunk_text_for_translation, lookup_model_benchmarks, TextBlockInput};
    use bookmarks_and_privacy::{
        build_anti_fingerprint_script, export_netscape_bookmarks, import_netscape_bookmarks,
        FingerprintPolicy, NativeBookmark,
    };
    use cache_and_archive::{archive_page_to_zip, compress_intermediate_image, ArchiveAsset, PageArchiveInput};
    use image::{ImageBuffer, ImageFormat, Rgb};
    use proxy_and_adblock::{clean_tracking_url, resolve_site_proxy_route, SiteProxyRule};
    use std::io::Cursor;

    #[test]
    fn cleans_all_tracking_parameters() {
        let res = clean_tracking_url("https://example.org/article?utm_source=x&fbclid=123&yclid=9&id=42");
        assert_eq!(res.clean_url, "https://example.org/article?id=42");
        assert_eq!(res.removed_params.len(), 3);
    }

    #[test]
    fn dual_adblock_blocks_adguard_and_ublock_rules() {
        let kernel = MBrowserKernel::new(
            default_adguard_rules(),
            default_ublock_rules(),
            true,
            true,
            32 * 1024 * 1024,
            8 * 1024 * 1024,
            None,
        );
        let ag = kernel.check_adblock(
            "https://doubleclick.net/pixel.js",
            "https://news.example.org/post",
            "script",
        );
        assert!(ag.blocked);
        assert_eq!(ag.engine, "AdGuard");

        let ub = kernel.check_adblock(
            "https://static.hotjar.com/c/hotjar-123.js",
            "https://news.example.org/post",
            "script",
        );
        assert!(ub.blocked);
        assert_eq!(ub.engine, "uBlock Origin");
    }

    #[test]
    fn resolves_per_site_and_incognito_proxies() {
        let rules = vec![SiteProxyRule {
            domain_pattern: "*.news.example".into(),
            proxy_uri: "socks5h://10.0.0.2:1080".into(),
            enabled: true,
            proxy_all_subresources: true,
        }];
        let site_route = resolve_site_proxy_route("sub.news.example", false, false, &rules, None, "");
        assert_eq!(site_route.reason, "site_rule");
        assert!(site_route.isolate_all_subresources);
        assert_eq!(site_route.parsed.unwrap().protocol, "socks");

        let incog_forced = resolve_site_proxy_route(
            "plain.org",
            true,
            true,
            &rules,
            None,
            "socks5h://nl.proxy:1080",
        );
        assert_eq!(incog_forced.reason, "incognito_forced");

        let incog_disabled = resolve_site_proxy_route(
            "plain.org",
            true,
            false,
            &rules,
            None,
            "socks5h://nl.proxy:1080",
        );
        assert_eq!(incog_disabled.reason, "direct");
    }

    #[test]
    fn compresses_images_and_creates_valid_zip_archive() {
        let img = ImageBuffer::from_fn(800, 600, |x, y| {
            Rgb([(x % 255) as u8, (y % 255) as u8, ((x + y) % 255) as u8])
        });
        let mut png_bytes = Cursor::new(Vec::new());
        image::DynamicImage::ImageRgb8(img)
            .write_to(&mut png_bytes, ImageFormat::Png)
            .unwrap();
        let raw = png_bytes.into_inner();

        let compressed = compress_intermediate_image(&raw, 400, 75);
        assert!(compressed.width <= 400 && compressed.height <= 400);
        assert!(compressed.compressed_bytes < compressed.original_bytes);

        let zip_bytes = archive_page_to_zip(PageArchiveInput {
            url: "https://example.org".into(),
            title: "Example".into(),
            html_snapshot: "<html><body>Hello</body></html>".into(),
            inline_css: "body{margin:0}".into(),
            state_json: "{\"scrollY\":120}".into(),
            images: vec![ArchiveAsset {
                filename: "hero".into(),
                data: raw,
            }],
            max_image_dim: 400,
            webp_quality: 75,
        });
        let mut reader = zip::ZipArchive::new(Cursor::new(zip_bytes)).unwrap();
        assert!(reader.by_name("index.html").is_ok());
        assert!(reader.by_name("styles.css").is_ok());
        assert!(reader.by_name("state.json").is_ok());
        assert!(reader.by_name("manifest.json").is_ok());
    }

    #[test]
    fn site_partitioned_cache_enforces_site_quotas_and_clears_independently() {
        let mut cache = SitePartitionedCache::new(10 * 1024 * 1024, 1024 * 1024, None);
        cache.put("a.example", "k1", "image", vec![1u8; 4096]);
        cache.put("b.example", "k1", "page", vec![2u8; 2048]);
        assert_eq!(cache.site_bytes("a.example"), 4096);
        assert_eq!(cache.site_bytes("b.example"), 2048);

        cache.clear_site("a.example");
        assert_eq!(cache.site_bytes("a.example"), 0);
        assert_eq!(cache.site_bytes("b.example"), 2048);
    }

    #[test]
    fn chunks_text_into_25k_to_30k_and_arbitrary_windows() {
        let blocks: Vec<TextBlockInput> = (0..10)
            .map(|i| TextBlockInput {
                id: format!("b{i}"),
                text: "A".repeat(7_000),
            })
            .collect();
        let chunks = chunk_text_for_translation(&blocks, 25_000, 30_000);
        assert_eq!(chunks.len(), 3);
        assert!(chunks[0].char_count >= 25_000 && chunks[0].char_count <= 30_000);

        // Arbitrary user-configured chunk size outside 25k-30k
        let small_blocks: Vec<TextBlockInput> = (0..4)
            .map(|i| TextBlockInput {
                id: format!("s{i}"),
                text: "B".repeat(600),
            })
            .collect();
        let small_chunks = chunk_text_for_translation(&small_blocks, 500, 1_300);
        assert_eq!(small_chunks.len(), 2);

        let parsed_model: ai_orchestrator::AiModelEntry = serde_json::from_str(
            r#"{"id":"m1","name":"Gemini","role":"llm","baseUrl":"https://openrouter.ai/api/v1","apiKey":"k","modelName":"google/gemini-2.5-flash","supportsVision":true,"proxyUri":null,"priority":1,"preferredSubProvider":"Google"}"#,
        )
        .unwrap();
        assert_eq!(parsed_model.preferred_sub_provider.as_deref(), Some("Google"));
    }

    #[test]
    fn round_trips_netscape_bookmarks_and_builds_fingerprint_js() {
        let exported = export_netscape_bookmarks(&[NativeBookmark {
            id: "1".into(),
            title: "Rust & Systems".into(),
            url: "https://doc.rust-lang.org/book/".into(),
            folder: "Dev".into(),
            tags: vec!["rust".into(), "systems".into()],
            note: "Core reference".into(),
            created_at_ms: 1700000000000,
        }]);
        let imported = import_netscape_bookmarks(&exported);
        assert_eq!(imported.len(), 1);
        assert_eq!(imported[0].title, "Rust & Systems");
        assert_eq!(imported[0].folder, "Dev");
        assert_eq!(imported[0].note, "Core reference");
        assert_eq!(imported[0].tags, vec!["rust", "systems"]);

        let js = build_anti_fingerprint_script(
            &FingerprintPolicy {
                custom_user_agent: "CustomUA/1.0".into(),
                accept_language: "ru-RU,ru;q=0.9".into(),
                send_client_hints: false,
                canvas_noise: true,
                audio_context_noise: true,
                webgl_spoof: true,
                webgl_vendor: "ARM Mali".into(),
                webrtc_policy: "disable_non_proxied".into(),
                hardware_concurrency: 8,
                device_memory_gb: 8,
                referrer_policy: "strict-origin".into(),
                send_dnt: true,
                send_gpc: true,
                block_third_party_cookies: true,
            },
            true,
        );
        assert!(js.contains("RTCPeerConnection"));
        assert!(js.contains("document, 'cookie'"));

        let bench = lookup_model_benchmarks("gemini-2.5-flash", "llm");
        assert_eq!(bench.provider, "Google Gemini");
    }
}
