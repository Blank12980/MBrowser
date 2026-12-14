pub mod ai_orchestrator;
pub mod bookmarks_and_privacy;
pub mod cache_and_archive;
pub mod i18n;
pub mod inpaint;
pub mod jni_bridge;
pub mod proxy_and_adblock;
pub mod russian_g2p;
pub(crate) mod utc_time;
mod translation_core;
mod translation_document;
mod comic_archive;

use cache_and_archive::SitePartitionedCache;
use proxy_and_adblock::{
    default_adguard_rules, default_ublock_rules, AdBlockDecision, CosmeticResourcesDto,
    DualAdBlockEngine,
};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, RwLock};

pub struct MBrowserKernel {
    /// Проверки запросов только читают движок и идут параллельно, запись нужна лишь при смене правил.
    pub adblock: RwLock<DualAdBlockEngine>,
    cache: Mutex<KernelCache>,
}

enum KernelCache {
    Pending { bytes: u64, per_site: u64, directory: Option<PathBuf> },
    Loaded(SitePartitionedCache),
}

impl KernelCache {
    fn get(&mut self) -> &mut SitePartitionedCache {
        if let Self::Pending { bytes, per_site, directory } = self {
            *self = Self::Loaded(SitePartitionedCache::new(*bytes, *per_site, directory.take()));
        }
        match self {
            Self::Loaded(cache) => cache,
            Self::Pending { .. } => unreachable!(),
        }
    }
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
            adblock: RwLock::new(DualAdBlockEngine::new(&ag, &ub, adguard_enabled, ublock_enabled)),
            cache: Mutex::new(KernelCache::Pending {
                bytes: max_cache_bytes,
                per_site: per_site_quota_bytes,
                directory: cache_dir,
            }),
        }
    }

    pub fn reload_adblock(
        &self,
        adguard_rules: Vec<String>,
        ublock_rules: Vec<String>,
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) {
        // Разбор правил самый дорогой шаг: движок собирается вне блокировки, под ней только подмена.
        let rebuilt = DualAdBlockEngine::new(&adguard_rules, &ublock_rules, adguard_enabled, ublock_enabled);
        let mut guard = self.adblock.write().unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = rebuilt;
    }

    #[allow(clippy::too_many_arguments)]
    pub fn reload_adblock_from_files(
        &self,
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_files: &[String],
        ublock_files: &[String],
        custom_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
        cache_dir: Option<&Path>,
        fingerprint: Option<&str>,
    ) {
        let rebuilt = DualAdBlockEngine::from_files(
            adguard_rules,
            ublock_rules,
            adguard_files,
            ublock_files,
            custom_rules,
            adguard_enabled,
            ublock_enabled,
            cache_dir,
            fingerprint,
        );
        let mut guard = self.adblock.write().unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = rebuilt;
    }

    pub fn check_adblock(&self, url: &str, source_url: &str, request_type: &str) -> AdBlockDecision {
        self.adblock
            .read()
            .map(|g| g.check_request(url, source_url, request_type))
            .unwrap_or(AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            })
    }

    pub fn cosmetic_css_for_url(&self, url: &str) -> String {
        self.adblock
            .read()
            .map(|g| g.cosmetic_css_for_url(url))
            .unwrap_or_default()
    }

    pub fn cosmetic_resources_for_url(&self, url: &str) -> CosmeticResourcesDto {
        self.adblock
            .read()
            .map(|g| g.cosmetic_resources_for_url(url))
            .unwrap_or_default()
    }

    pub fn put_site_cache(&self, host: &str, key: &str, kind: &str, payload: Vec<u8>) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.get().put(host, key, kind, payload);
        }
    }

    pub fn get_site_cache(&self, host: &str, key: &str, max_age_ms: Option<i64>) -> Option<Vec<u8>> {
        self.cache.lock().ok().and_then(|mut g| g.get().get(host, key, max_age_ms))
    }

    pub fn switch_cache_dir(&self, cache_dir: Option<PathBuf>, max_bytes: u64, per_site_bytes: u64) {
        if let Ok(mut guard) = self.cache.lock() {
            *guard = KernelCache::Pending {
                bytes: max_bytes,
                per_site: per_site_bytes,
                directory: cache_dir,
            };
        }
    }

    pub fn clear_site_cache(&self, host: &str) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.get().clear_site(host);
        }
    }

    pub fn clear_all_cache(&self) {
        if let Ok(mut guard) = self.cache.lock() {
            guard.get().clear_all();
        }
    }

    pub fn update_cache_budgets(&self, max_bytes: u64, per_site_bytes: u64) {
        if let Ok(mut guard) = self.cache.lock() {
            match &mut *guard {
                KernelCache::Pending { bytes, per_site, .. } => {
                    *bytes = max_bytes;
                    *per_site = per_site_bytes;
                }
                KernelCache::Loaded(cache) => cache.update_budgets(max_bytes, per_site_bytes),
            }
        }
    }

    pub fn cache_stats_json(&self) -> String {
        if let Ok(mut guard) = self.cache.lock() {
            let guard = guard.get();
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
    fn image_translation_sends_source_pixels_to_a_local_edit_provider() {
        use ai_orchestrator::{translate_images_redraw_parallel, AiModelEntry, ImageInputItem};
        use base64::Engine;
        use std::io::{BufRead, BufReader, Read, Write};
        use std::net::TcpListener;
        use std::time::{Duration, Instant};

        let mut png = Cursor::new(Vec::new());
        ImageBuffer::from_pixel(16, 16, Rgb([10u8, 20, 30]))
            .write_to(&mut png, ImageFormat::Png)
            .unwrap();
        let data = base64::engine::general_purpose::STANDARD.encode(png.into_inner());
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let base_url = format!("http://{}/v1", listener.local_addr().unwrap());
        let answer = serde_json::json!({ "data": [{ "b64_json": data }] }).to_string();
        let server = std::thread::spawn(move || {
            let deadline = Instant::now() + Duration::from_secs(5);
            let mut stream = loop {
                match listener.accept() {
                    Ok((stream, _)) => break stream,
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock && Instant::now() < deadline => {
                        std::thread::sleep(Duration::from_millis(10));
                    }
                    Err(error) => panic!("Local image provider did not receive a request: {error}"),
                }
            };
            stream.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
            let mut request = BufReader::new(&mut stream);
            let mut line = String::new();
            request.read_line(&mut line).unwrap();
            assert!(line.starts_with("POST /v1/images/edits "));
            let mut bytes = 0;
            loop {
                line.clear();
                assert!(request.read_line(&mut line).unwrap() > 0);
                if line == "\r\n" {
                    break;
                }
                if let Some(length) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                    bytes = length.trim().parse().unwrap();
                }
            }
            assert!(bytes > 0);
            let mut body = vec![0; bytes];
            request.read_exact(&mut body).unwrap();
            assert!(body.windows(12).any(|window| window == b"name=\"image\""));
            let header = String::from_utf8_lossy(&body).to_ascii_lowercase();
            assert!(
                (header.contains("filename=\"input.webp\"") && header.contains("content-type: image/webp"))
                    || (header.contains("filename=\"input.jpg\"") && header.contains("content-type: image/jpeg"))
            );
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                answer.len(), answer,
            ).unwrap();
        });
        let result = translate_images_redraw_parallel(
            vec![ImageInputItem {
                id: "element-id".into(),
                host: "image-translations".into(),
                mime_type: "image/png".into(),
                data_base64: data,
                alt: String::new(),
            }],
            "ru".into(),
            AiModelEntry {
                id: "test".into(),
                name: "Local provider".into(),
                role: "image_generate".into(),
                base_url,
                api_key: "test".into(),
                model_name: "test-image".into(),
                supports_vision: true,
                proxy_uri: None,
                connection_scope: None,
                priority: 1,
                preferred_sub_provider: None,
                provider_name: None,
                reasoning_effort: Some("low".into()),
            },
            None,
            1280,
            80,
            1,
            0,
        );
        server.join().unwrap();
        assert_eq!(result.results.len(), 1);
        assert!(result.results[0].data_url.starts_with("data:image/"), "{:?}", result.logs);
        assert_eq!(result.logs.len(), 1);
        assert_eq!(result.logs[0].response_images.len(), 1);
        assert!(result.logs[0].response_images[0].data_url.starts_with("data:image/"));
    }

    #[test]
    fn reloading_adblock_rules_swaps_the_engine_and_honours_enabled_flags() {
        let kernel = MBrowserKernel::new(
            vec!["||old-tracker.example^".into()],
            vec!["||old-pixel.example^".into()],
            true,
            true,
            32 * 1024 * 1024,
            8 * 1024 * 1024,
            None,
        );
        let blocked = |url: &str| kernel.check_adblock(url, "https://news.example.org/post", "script").blocked;
        assert!(blocked("https://old-tracker.example/a.js"));
        assert!(blocked("https://old-pixel.example/p.js"));

        kernel.reload_adblock(
            vec!["||new-tracker.example^".into()],
            vec!["||new-pixel.example^".into()],
            true,
            false,
        );
        assert!(!blocked("https://old-tracker.example/a.js"), "старые правила остались после перезагрузки");
        assert!(blocked("https://new-tracker.example/a.js"));
        assert!(!blocked("https://new-pixel.example/p.js"), "uBlock выключен и не должен блокировать");
    }

    #[test]
    fn adblock_checks_run_concurrently_with_a_reload() {
        let kernel = std::sync::Arc::new(MBrowserKernel::new(
            default_adguard_rules(),
            default_ublock_rules(),
            true,
            true,
            32 * 1024 * 1024,
            8 * 1024 * 1024,
            None,
        ));
        let readers: Vec<_> = (0..4)
            .map(|_| {
                let kernel = kernel.clone();
                std::thread::spawn(move || {
                    (0..200)
                        .filter(|_| {
                            kernel
                                .check_adblock("https://doubleclick.net/pixel.js", "https://news.example.org/", "script")
                                .blocked
                        })
                        .count()
                })
            })
            .collect();
        for _ in 0..3 {
            kernel.reload_adblock(default_adguard_rules(), default_ublock_rules(), true, true);
        }
        for reader in readers {
            // Правила в обеих версиях одинаковы, поэтому блокировка не должна пропадать во время подмены.
            assert_eq!(reader.join().expect("поток проверки упал"), 200);
        }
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

        let yandex_rtb = kernel.check_adblock(
            "https://an.yandex.ru/meta/123",
            "https://news.example.org/post",
            "script",
        );
        assert!(yandex_rtb.blocked);

        let normal = kernel.check_adblock(
            "https://auth.openai.com/api/accounts/authorize",
            "https://chatgpt.com/",
            "document",
        );
        assert!(!normal.blocked);

        let css = kernel.cosmetic_css_for_url("https://news.example.org/post");
        assert!(css.contains("display: none !important;"));
        assert!(css.contains(".ad-banner"));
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
                ..Default::default()
            },
            true,
        );
        assert!(js.contains("RTCPeerConnection"));
        assert!(!js.contains("document, 'cookie'"));

        let bench = lookup_model_benchmarks("gemini-2.5-flash", "llm");
        assert_eq!(bench.provider, "Google Gemini");
    }

    #[test]
    fn reasoning_effort_defaults_to_low_only_for_reasoning_models() {
        use ai_orchestrator::{apply_reasoning_effort, model_supports_reasoning, AiModelEntry};

        fn sample_model(base_url: &str, model_name: &str, role: &str, effort: Option<&str>) -> AiModelEntry {
            AiModelEntry {
                id: "m".into(),
                name: model_name.into(),
                role: role.into(),
                base_url: base_url.into(),
                api_key: "k".into(),
                model_name: model_name.into(),
                supports_vision: true,
                proxy_uri: None,
                connection_scope: None,
                priority: 1,
                preferred_sub_provider: None,
                provider_name: None,
                reasoning_effort: effort.map(String::from),
            }
        }

        let openrouter_gem = sample_model("https://openrouter.ai/api/v1", "google/gemini-2.5-flash", "llm", None);
        assert!(model_supports_reasoning(&openrouter_gem));
        let mut body = serde_json::json!({ "model": openrouter_gem.model_name, "temperature": 0.15 });
        assert!(apply_reasoning_effort(&mut body, &openrouter_gem));
        assert_eq!(body["reasoning"]["effort"].as_str(), Some("low"));
        assert!(body.get("reasoning_effort").is_none());

        let openai_o3 = sample_model("https://api.openai.com/v1", "o3-mini", "llm", Some("low"));
        assert!(model_supports_reasoning(&openai_o3));
        let mut o3_body = serde_json::json!({ "model": "o3-mini", "temperature": 0.15 });
        assert!(apply_reasoning_effort(&mut o3_body, &openai_o3));
        assert_eq!(o3_body["reasoning_effort"].as_str(), Some("low"));
        assert!(o3_body.get("temperature").is_none());

        let gemini_direct = sample_model("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-pro", "llm", None);
        assert!(model_supports_reasoning(&gemini_direct));
        let mut gem_body = serde_json::json!({ "model": "gemini-2.5-pro", "temperature": 0.15 });
        assert!(apply_reasoning_effort(&mut gem_body, &gemini_direct));
        assert_eq!(gem_body["reasoning_effort"].as_str(), Some("low"));

        let gpt4o = sample_model("https://api.openai.com/v1", "gpt-4o", "llm", Some("low"));
        assert!(!model_supports_reasoning(&gpt4o));
        let mut gpt4o_body = serde_json::json!({ "model": "gpt-4o", "temperature": 0.15 });
        assert!(!apply_reasoning_effort(&mut gpt4o_body, &gpt4o));
        assert!(gpt4o_body.get("reasoning").is_none());
        assert!(gpt4o_body.get("reasoning_effort").is_none());

        let llama = sample_model("https://openrouter.ai/api/v1", "meta-llama/llama-3.3-70b-instruct", "llm", Some("low"));
        assert!(!model_supports_reasoning(&llama));

        let agent_payload: ai_orchestrator::AgentRequestPayload = serde_json::from_str(
            r#"{
                "mode": "chat",
                "prompt": "Опиши фото",
                "pageTitle": "",
                "pageUrl": "",
                "pageText": "",
                "quoteText": null,
                "attachmentSummary": "photo.jpg (1200 B)",
                "attachmentImages": [{"label":"photo.jpg","dataUrl":"data:image/webp;base64,QUJD","compressedKb":1.2}],
                "attachmentTextContent": "note",
                "primaryModel": {"id":"m1","name":"G","role":"llm","baseUrl":"https://openrouter.ai/api/v1","apiKey":"k","modelName":"google/gemini-2.5-flash","supportsVision":true,"proxyUri":null,"priority":1},
                "fallbackModel": null,
                "decisionModel": null,
                "imageModel": null,
                "useDecisionGate": false,
                "maxRetries": 0
            }"#,
        )
        .unwrap();
        assert_eq!(agent_payload.attachment_images.len(), 1);
        assert_eq!(agent_payload.attachment_text_content.as_deref(), Some("note"));
    }

    #[test]
    fn disk_cache_persists_across_restarts_and_parses_ai_responses() {
        let dir = std::env::temp_dir().join(format!("mb_cache_test_{}", crate::utc_time::now_nanos()));
        let _ = std::fs::remove_dir_all(&dir);
        {
            let mut cache = SitePartitionedCache::new(10 * 1024 * 1024, 2 * 1024 * 1024, Some(dir.clone()));
            cache.put("doc.rust-lang.org", "page:https://doc.rust-lang.org/", "page_html", b"<html>Rust</html>".to_vec());
            assert_eq!(cache.site_bytes("doc.rust-lang.org"), 17);
            assert_eq!(cache.entry_count(), 1);
        }
        {
            let mut reopened = SitePartitionedCache::new(10 * 1024 * 1024, 2 * 1024 * 1024, Some(dir.clone()));
            assert_eq!(reopened.site_bytes("doc.rust-lang.org"), 17);
            assert_eq!(reopened.entry_count(), 1);
            let got = reopened.get("doc.rust-lang.org", "page:https://doc.rust-lang.org/", None).unwrap();
            assert_eq!(got, b"<html>Rust</html>");
        }
        let _ = std::fs::remove_dir_all(&dir);

        let dec = ai_orchestrator::extract_json_object("```json\n{\"proceed\": false, \"reason\": \"Already RU\"}\n```").unwrap();
        assert_eq!(dec["proceed"].as_bool(), Some(false));

        let chat_img = serde_json::json!({
            "choices": [{
                "message": {
                    "images": [{"image_url": {"url": "data:image/png;base64,QUJD"}}]
                }
            }]
        });
        assert_eq!(
            ai_orchestrator::extract_image_ref_from_chat_json(&chat_img).as_deref(),
            Some("data:image/png;base64,QUJD")
        );
    }

    #[test]
    fn fingerprint_script_emits_timezone_screen_dpr_fonts_webgl2_and_canvas_readback() {
        let policy = FingerprintPolicy {
            timezone_override: "Europe/Moscow".into(),
            screen_width_override: 1440,
            screen_height_override: 900,
            device_pixel_ratio_override: 2.0,
            spoof_fonts: true,
            platform_override: "Linux x86_64".into(),
            spoof_webgl2: true,
            spoof_canvas_readback: true,
            desktop_mode: true,
            ..Default::default()
        };
        let script = build_anti_fingerprint_script(&policy, false);
        assert!(script.contains("Europe/Moscow"));
        assert!(script.contains("1440"));
        assert!(script.contains("900"));
        assert!(script.contains("devicePixelRatio"));
        assert!(script.contains("WebGL2RenderingContext"));
        assert!(script.contains("getImageData"));
        assert!(script.contains("document.fonts") || script.contains("FontFaceSet"));
    }
}
