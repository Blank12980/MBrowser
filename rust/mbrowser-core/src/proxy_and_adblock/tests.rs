use super::adblock_engine::ADBLOCK_CACHE_AG_FILE;
use super::*;
use std::fs;
use std::net::TcpListener;

#[test]
fn clean_tracking_preserves_query_bytes_flags_and_fragment() {
    let url = "https://shop.example/p?flag&sig=a%20b%2fc~!&it=1&it=2#view?utm_test=no";
    assert_eq!(clean_tracking_url(url).clean_url, url);
    let dirty = url.replace("flag&", "flag&%75Tm_source=hello%20world&");
    let result = clean_tracking_url(&dirty);
    assert_eq!(result.clean_url, url);
    assert_eq!(result.removed_params, ["uTm_source=hello world"]);
    assert_eq!(clean_tracking_url("https://a.example/?gclid=x#here").clean_url, "https://a.example/#here");
}

#[test]
fn clean_tracking_url_strips_utm_and_click_ids_but_keeps_functional_params() {
    let dirty = "https://shop.example.com/item?id=42&utm_source=news&fbclid=abc123&gclid=xyz#top";
    let res = clean_tracking_url(dirty);
    assert_eq!(res.clean_url, "https://shop.example.com/item?id=42#top");
    assert_eq!(res.removed_params, vec!["utm_source=news", "fbclid=abc123", "gclid=xyz"]);

    let clean = "https://shop.example.com/item?id=42&sort=asc";
    let res2 = clean_tracking_url(clean);
    assert_eq!(res2.clean_url, clean);
    assert!(res2.removed_params.is_empty());
}

#[test]
fn dual_adblock_engine_blocks_matching_rules_and_extracts_cosmetic_css() {
    let adguard = vec![
        "||ads.example.com^$third-party".to_string(),
        "##.ad-banner".to_string(),
    ];
    let ublock = vec![
        "||tracker.example.net/pixel.gif".to_string(),
        "example.org##.promo-box".to_string(),
    ];
    let mut engine = DualAdBlockEngine::new(&adguard, &ublock, true, true);

    let d1 = engine.check_request(
        "https://ads.example.com/banner.js",
        "https://news.example.org/post",
        "script",
    );
    assert!(d1.blocked);
    assert_eq!(d1.engine, "AdGuard");

    let d2 = engine.check_request(
        "https://tracker.example.net/pixel.gif",
        "https://news.example.org/post",
        "image",
    );
    assert!(d2.blocked);
    assert_eq!(d2.engine, "uBlock Origin");

    let ok = engine.check_request(
        "https://news.example.org/app.js",
        "https://news.example.org/post",
        "script",
    );
    assert!(!ok.blocked);
    assert_eq!(ok.engine, "none");

    let css = engine.cosmetic_css_for_url("https://example.org/article");
    assert!(css.contains(".ad-banner"));
    assert!(css.contains(".promo-box"));
    assert!(css.contains("display: none !important"));

    engine.reload(&adguard, &ublock, false, false);
    let bypassed = engine.check_request(
        "https://ads.example.com/banner.js",
        "https://news.example.org/post",
        "script",
    );
    assert!(!bypassed.blocked);
    assert!(engine.cosmetic_css_for_url("https://example.org/").is_empty());
}

#[test]
fn proxy_uri_parsing_domain_matching_and_route_priority_work() {
    assert!(parse_proxy_uri("direct").is_none());
    assert!(parse_proxy_uri("ftp://127.0.0.1:21").is_none());

    let socks = parse_proxy_uri("socks5h://user:pass@127.0.0.1:9050").expect("socks5h");
    assert_eq!(socks.protocol, "socks");
    assert_eq!(socks.port, 9050);
    assert_eq!(socks.username.as_deref(), Some("user"));
    assert_eq!(socks.password.as_deref(), Some("pass"));
    assert!(socks.proxy_dns);

    assert!(domain_matches_pattern("sub.Example.ORG", "*.example.org"));
    assert!(domain_matches_pattern("example.org", "*.example.org"));
    assert!(!domain_matches_pattern("notexample.org", "example.org"));

    let rules = vec![
        SiteProxyRule {
            domain_pattern: "*.blocked.example".into(),
            proxy_uri: "http://127.0.0.1:8888".into(),
            enabled: true,
            proxy_all_subresources: true,
        },
        SiteProxyRule {
            domain_pattern: "disabled.example".into(),
            proxy_uri: "http://127.0.0.1:8888".into(),
            enabled: false,
            proxy_all_subresources: false,
        },
    ];

    let r1 = resolve_site_proxy_route(
        "api.blocked.example",
        false,
        false,
        &rules,
        Some("socks5://127.0.0.1:1080"),
        "socks5://127.0.0.1:9050",
    );
    assert_eq!(r1.reason, "site_rule");
    assert!(r1.isolate_all_subresources);

    let r2 = resolve_site_proxy_route(
        "disabled.example",
        true,
        true,
        &rules,
        Some("http://127.0.0.1:8080"),
        "socks5://127.0.0.1:9050",
    );
    assert_eq!(r2.reason, "incognito_forced");

    let r3 = resolve_site_proxy_route(
        "plain.example",
        false,
        false,
        &rules,
        Some("http://127.0.0.1:8080"),
        "socks5://127.0.0.1:9050",
    );
    assert_eq!(r3.reason, "global");

    let r4 = resolve_site_proxy_route("plain.example", false, false, &rules, None, "direct");
    assert_eq!(r4.reason, "direct");
    assert!(r4.proxy_uri.is_none());
}

#[test]
fn test_proxy_connectivity_succeeds_on_local_ephemeral_listener_and_rejects_closed_port() {
    let listener = TcpListener::bind("127.0.0.1:0").expect("bind 127.0.0.1:0");
    let port = listener.local_addr().unwrap().port();
    let uri = format!("http://127.0.0.1:{port}");
    let res = test_proxy_connectivity(&uri);
    assert!(res.reachable, "expected loopback listener reachable: {:?}", res.error);
    drop(listener);

    let closed = test_proxy_connectivity(&uri);
    assert!(!closed.reachable);
    assert!(closed.error.is_some());
}

#[test]
fn adblock_cross_engine_exception_script_domain_cache_and_scriptlets_work() {
    let tmp_dir = std::env::temp_dir().join(format!(
        "mb_adblock_test_{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    fs::create_dir_all(&tmp_dir).unwrap();
    let ag_file = tmp_dir.join("ag.txt");
    let ub_file = tmp_dir.join("ub.txt");
    fs::write(
        &ag_file,
        "||banner.example.net^$script,domain=news.example.org\nexample.org##+js(noopjs)\n",
    )
    .unwrap();
    fs::write(&ub_file, "||metrics.example.net^\n").unwrap();
    let custom = vec!["@@||metrics.example.net^".to_string()];

    let engine = DualAdBlockEngine::from_files(
        &["||base-ad.example.com^".to_string()],
        &[],
        &[ag_file.display().to_string()],
        &[ub_file.display().to_string()],
        &custom,
        true,
        true,
        Some(&tmp_dir),
        Some("fp_v1"),
    );

    assert!(
        engine
            .check_request(
                "https://banner.example.net/ad.js",
                "https://news.example.org/post",
                "script"
            )
            .blocked
    );
    assert!(
        !engine
            .check_request(
                "https://banner.example.net/ad.png",
                "https://news.example.org/post",
                "image"
            )
            .blocked
    );
    assert!(
        !engine
            .check_request(
                "https://banner.example.net/ad.js",
                "https://other.example.org/post",
                "script"
            )
            .blocked
    );
    assert!(
        !engine
            .check_request(
                "https://metrics.example.net/p.js",
                "https://news.example.org/post",
                "script"
            )
            .blocked
    );

    let cosmetic = engine.cosmetic_resources_for_url("https://news.example.org/post");
    assert!(cosmetic.injected_script.contains("function(){}"));

    // Cache hit: even if original list files are removed, matching fingerprint loads serialized engine.
    fs::remove_file(&ag_file).unwrap();
    fs::remove_file(&ub_file).unwrap();
    let cached = DualAdBlockEngine::from_files(
        &[],
        &[],
        &[ag_file.display().to_string()],
        &[ub_file.display().to_string()],
        &[],
        true,
        true,
        Some(&tmp_dir),
        Some("fp_v1"),
    );
    assert!(
        cached
            .check_request(
                "https://banner.example.net/ad.js",
                "https://news.example.org/post",
                "script"
            )
            .blocked
    );

    // Corrupt cache fallback: bad .dat falls back cleanly without panicking.
    fs::write(tmp_dir.join(ADBLOCK_CACHE_AG_FILE), b"corrupt").unwrap();
    let fallback = DualAdBlockEngine::from_files(
        &["||fallback-ad.example.com^".to_string()],
        &[],
        &[],
        &[],
        &[],
        true,
        true,
        Some(&tmp_dir),
        Some("fp_v1"),
    );
    assert!(
        fallback
            .check_request(
                "https://fallback-ad.example.com/a.js",
                "https://site.test/",
                "script"
            )
            .blocked
    );

    let _ = fs::remove_dir_all(&tmp_dir);
}

#[test]
fn cosmetic_css_validator_filters_extended_and_malformed_selectors_and_chunks_rules() {
    assert!(is_valid_standard_css_selector(".ad-banner"));
    assert!(is_valid_standard_css_selector("div[data-ad-slot=\"top\"] > iframe"));
    assert!(!is_valid_standard_css_selector(""));
    assert!(!is_valid_standard_css_selector("div:has-text(Реклама)"));
    assert!(!is_valid_standard_css_selector("div:upward(2)"));
    assert!(!is_valid_standard_css_selector("div:-abp-has(> .ad)"));
    assert!(!is_valid_standard_css_selector("div:style(display:none)"));
    assert!(!is_valid_standard_css_selector("div:remove()"));
    assert!(!is_valid_standard_css_selector("div[data-broken"));
    assert!(!is_valid_standard_css_selector(".bad { color: red }"));

    let selectors: Vec<String> = (0..130).map(|i| format!(".ad-slot-{i}")).collect();
    let chunked = format_chunked_cosmetic_css(&selectors);
    let rules: Vec<&str> = chunked.lines().collect();
    assert_eq!(rules.len(), 3);
    assert!(rules.iter().all(|r| r.ends_with("{ display: none !important; }")));

    let ag = vec![
        "##.valid-generic".to_string(),
        "##div:has-text(Sponsored)".to_string(),
        "example.org##.site-ad-box".to_string(),
        "example.org##.bad-site:upward(1)".to_string(),
        "example.org##.broken[attr".to_string(),
    ];
    let engine = DualAdBlockEngine::new(&ag, &[], true, false);
    let res = engine.cosmetic_resources_for_url("https://example.org/manga/ch1");
    assert!(res.css.contains(".valid-generic"));
    assert!(res.css.contains(".site-ad-box"));
    assert!(!res.css.contains("has-text"));
    assert!(!res.css.contains("upward"));
    assert!(!res.css.contains("broken"));
    assert!(res.site_selectors.contains(&".site-ad-box".to_string()));
    assert!(!res.site_selectors.iter().any(|s| s.contains("upward")));
    assert!(default_adguard_rules().iter().any(|r| r.contains("div-gpt-ad")));
}

#[test]
fn parse_proxy_uri_rejects_invalid_schemes_and_malformed_urls() {
    assert!(parse_proxy_uri("").is_none());
    assert!(parse_proxy_uri("direct").is_none());
    assert!(parse_proxy_uri("ftp://proxy.example:21").is_none());
    assert!(parse_proxy_uri("javascript:alert(1)").is_none());
    assert!(parse_proxy_uri("http://:8080").is_none());
    assert!(parse_proxy_uri("not a url").is_none());

    let socks = parse_proxy_uri("socks5h://alice:s3cr3t@10.0.0.2:1081").expect("valid socks5h");
    assert_eq!(socks.protocol, "socks");
    assert_eq!(socks.host, "10.0.0.2");
    assert_eq!(socks.port, 1081);
    assert_eq!(socks.username.as_deref(), Some("alice"));
    assert_eq!(socks.password.as_deref(), Some("s3cr3t"));
    assert!(socks.proxy_dns);

    let http = parse_proxy_uri("http://proxy.internal").expect("default http port");
    assert_eq!(http.protocol, "http");
    assert_eq!(http.port, 80);
    assert!(!http.proxy_dns);
}

#[test]
fn clean_tracking_url_handles_malformed_urls_and_preserves_functional_queries() {
    assert_eq!(clean_tracking_url("://invalid").clean_url, "://invalid");
    let res = clean_tracking_url("https://example.org/watch?v=123&ysclid=abc&mc_eid=zzz");
    assert_eq!(res.clean_url, "https://example.org/watch?v=123");
    assert_eq!(res.removed_params, vec!["ysclid=abc", "mc_eid=zzz"]);
}
