use super::adblock_engine::extract_generic_cosmetic_selectors_from_str;
use super::*;

#[test]
fn proxy_connectivity_rejects_malformed_uri_but_allows_direct() {
    let bad = test_proxy_connectivity("not-a-valid-proxy-uri");
    assert!(!bad.reachable);
    assert!(bad.error.is_some());

    let direct = test_proxy_connectivity("direct");
    assert!(direct.reachable);
    assert!(direct.error.is_none());

    let empty = test_proxy_connectivity("");
    assert!(empty.reachable);
}

#[test]
fn parse_proxy_uri_percent_decodes_credentials() {
    let parsed = parse_proxy_uri("socks5h://user%40corp:p%3Ass%2Fword%251@127.0.0.1:1080")
        .expect("valid proxy uri");
    assert_eq!(parsed.username.as_deref(), Some("user@corp"));
    assert_eq!(parsed.password.as_deref(), Some("p:ss/word%1"));
}

#[test]
fn domain_matches_pattern_strips_fqdn_trailing_dot() {
    assert!(domain_matches_pattern("example.com.", "example.com"));
    assert!(domain_matches_pattern("sub.example.com.", "*.example.com."));
    assert!(!domain_matches_pattern("notexample.com.", "example.com"));
    assert!(!domain_matches_pattern("example.com", "*."));
}

#[test]
fn cosmetic_resources_respect_exceptions_and_cross_engine_generichide() {
    let ag = vec![
        "##.generic-banner".to_string(),
        "##.keep-me".to_string(),
        "example.org#@#.keep-me".to_string(),
    ];
    let ub = vec![
        "##.ub-generic".to_string(),
        "@@||generichide.example^$generichide".to_string(),
    ];
    let engine = DualAdBlockEngine::new(&ag, &ub, true, true);

    let normal = engine.cosmetic_resources_for_url("https://example.org/article");
    assert!(normal.css.contains(".generic-banner"));
    assert!(normal.css.contains(".ub-generic"));
    assert!(!normal.css.contains(".keep-me"));
    assert!(!normal.generichide);

    let gh = engine.cosmetic_resources_for_url("https://generichide.example/page");
    assert!(gh.generichide);
    assert!(!gh.css.contains(".generic-banner"));
    assert!(!gh.css.contains(".ub-generic"));
}

#[test]
fn wave1_b64_b65_b67_b68_b70_b80_regressions() {
    // B64: preserve single leading '#' for generic ID selectors
    let extracted = extract_generic_cosmetic_selectors_from_str("###ad-banner\n##.cls\n*##[data-x]");
    assert_eq!(extracted, vec!["#ad-banner", ".cls", "[data-x]"]);
    let eng_id = DualAdBlockEngine::new(&["###ad-banner".into()], &[], true, false);
    assert!(eng_id.cosmetic_css_for_url("https://news.example/").contains("#ad-banner {"));

    // B65: cross-engine $generichide strips misc generic selectors from the other engine
    let ag = vec!["@@||site.example^$generichide".to_string()];
    let ub = vec![
        "##[data-ad-slot]".to_string(),
        "site.example##.real-site-rule".to_string(),
    ];
    let eng = DualAdBlockEngine::new(&ag, &ub, true, true);
    let gh = eng.cosmetic_resources_for_url("https://site.example/page");
    assert!(gh.generichide);
    assert!(!gh.css.contains("[data-ad-slot]"));
    assert!(gh.css.contains(".real-site-rule"));
    let normal = eng.cosmetic_resources_for_url("https://other.example/page");
    assert!(!normal.site_selectors.contains(&"[data-ad-slot]".to_string()));

    // B67: direct site override, specificity ordering, and malformed rule kill-switch fail-closed
    let rules = vec![
        SiteProxyRule {
            domain_pattern: "*.example.com".into(),
            proxy_uri: "socks5://wild:1080".into(),
            enabled: true,
            proxy_all_subresources: true,
        },
        SiteProxyRule {
            domain_pattern: "api.example.com".into(),
            proxy_uri: "direct".into(),
            enabled: true,
            proxy_all_subresources: false,
        },
        SiteProxyRule {
            domain_pattern: "broken.example.com".into(),
            proxy_uri: "not-a-proxy".into(),
            enabled: true,
            proxy_all_subresources: true,
        },
    ];
    let direct = resolve_site_proxy_route_with_kill_switch(
        "api.example.com",
        false,
        false,
        &rules,
        Some("socks5://global:1080"),
        "socks5://tor:9050",
        true,
    );
    assert!(!direct.blocked);
    assert!(direct.proxy_uri.is_none());
    assert_eq!(direct.reason, "site_rule_direct");

    let blocked = resolve_site_proxy_route_with_kill_switch(
        "broken.example.com",
        false,
        false,
        &rules,
        Some("socks5://global:1080"),
        "socks5://tor:9050",
        true,
    );
    assert!(blocked.blocked);
    assert!(blocked.proxy_uri.is_none());

    // B68: known default ports, proxy_dns strictly socks5h, reject port 0 / control chars / invalid UTF-8 / >255 byte creds
    assert_eq!(parse_proxy_uri("http://proxy:80").unwrap().port, 80);
    assert_eq!(parse_proxy_uri("https://proxy:443").unwrap().port, 443);
    assert!(!parse_proxy_uri("socks4://proxy:1080").unwrap().proxy_dns);
    assert!(!parse_proxy_uri("socks5://proxy:1080").unwrap().proxy_dns);
    assert!(parse_proxy_uri("socks5h://proxy:1080").unwrap().proxy_dns);
    assert!(parse_proxy_uri("http://proxy:0").is_none());
    assert!(parse_proxy_uri("http://u%0d%0a:p@proxy:8080").is_none());
    assert!(parse_proxy_uri("http://%ff:p@proxy:8080").is_none());
    let long_cred = "a".repeat(256);
    assert!(parse_proxy_uri(&format!("socks5h://{long_cred}:p@proxy:1080")).is_none());

    // B70: block link-local/metadata/unspecified while keeping loopback allowed
    assert!(!test_proxy_connectivity("http://169.254.169.254:80").reachable);
    assert!(!test_proxy_connectivity("http://0.0.0.0:80").reachable);

    // B80: keep ref=main and report bare tracking flag without trailing '='
    let cleaned = clean_tracking_url("https://github.com/org/repo?ref=main&gclid");
    assert_eq!(cleaned.clean_url, "https://github.com/org/repo?ref=main");
    assert_eq!(cleaned.removed_params, vec!["gclid"]);
}
