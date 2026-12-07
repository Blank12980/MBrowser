use adblock::{request::Request, Engine};
use serde::{Deserialize, Serialize};
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};
use url::Url;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CleanUrlResult {
    pub clean_url: String,
    pub removed_params: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SiteProxyRule {
    pub domain_pattern: String,
    pub proxy_uri: String,
    pub enabled: bool,
    pub proxy_all_subresources: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedProxyConfig {
    pub protocol: String,
    pub host: String,
    pub port: u16,
    pub username: Option<String>,
    pub password: Option<String>,
    pub proxy_dns: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolvedProxyRoute {
    pub proxy_uri: Option<String>,
    pub reason: String,
    pub isolate_all_subresources: bool,
    pub parsed: Option<ParsedProxyConfig>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdBlockDecision {
    pub blocked: bool,
    pub engine: String,
    pub matched_rule: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyTestResult {
    pub reachable: bool,
    pub latency_ms: u64,
    pub error: Option<String>,
}

const TRACKING_PARAMS: &[&str] = &[
    "utm_source",
    "utm_medium",
    "utm_campaign",
    "utm_term",
    "utm_content",
    "utm_id",
    "utm_name",
    "utm_cid",
    "utm_reader",
    "fbclid",
    "fb_action_ids",
    "fb_action_types",
    "gclid",
    "gclsrc",
    "dclid",
    "yclid",
    "ysclid",
    "mc_cid",
    "mc_eid",
    "igshid",
    "si",
    "ref",
    "ref_src",
    "spm",
    "msclkid",
    "mkt_tok",
    "_hsenc",
    "_hsmi",
    "ved",
    "ei",
    "twclid",
    "ttclid",
    "oly_anon_id",
    "oly_enc_id",
    "rb_clickid",
    "s_cid",
];

pub fn default_adguard_rules() -> Vec<String> {
    vec![
        // AdGuard Base & Russian / Annoyances network rules
        "||doubleclick.net^$third-party",
        "||googlesyndication.com^",
        "||googleadservices.com^",
        "||adservice.google.com^",
        "||adservice.google.ru^",
        "||pagead2.googlesyndication.com^",
        "||tpc.googlesyndication.com^",
        "||mc.yandex.ru^",
        "||an.yandex.ru^",
        "||adfox.yandex.ru^",
        "||bs.yandex.ru^",
        "||yabs.yandex.ru^",
        "||awaps.yandex.net^",
        "||ads.vk.com^",
        "||r.vk.com^",
        "||ad.mail.ru^",
        "||rs.mail.ru^",
        "||top-fwz1.mail.ru^",
        "||counter.yadro.ru^",
        "||ssp.rambler.ru^",
        "||ads.rambler.ru^",
        "||smi2.ru^$third-party",
        "||smi2.net^$third-party",
        "||mgid.com^$third-party",
        "||propellerads.com^",
        "||ads.yahoo.com^",
        "||criteo.com^$third-party",
        "||criteo.net^$third-party",
        "||outbrain.com^$third-party",
        "||taboola.com^$third-party",
        "||adnxs.com^$third-party",
        "||rubiconproject.com^$third-party",
        "||pubmatic.com^$third-party",
        "||openx.net^$third-party",
        "||casalemedia.com^$third-party",
        "||amazon-adsystem.com^$third-party",
        "||aax-eu.amazon-adsystem.com^",
        "||teads.tv^$third-party",
        "||sharethrough.com^$third-party",
        "||smartadserver.com^$third-party",
        "||3lift.com^$third-party",
        "||indexww.com^$third-party",
        "||bidswitch.net^$third-party",
        "||media.net^$third-party",
        "||scorecardresearch.com^",
        "||quantserve.com^",
        "||moatads.com^",
        "||doubleverify.com^$third-party",
        "||adsafeprotected.com^$third-party",
        // Cosmetic hiding rules
        "##.ad-banner",
        "##.sponsored-content",
        "##.adsbygoogle",
        "##ins.adsbygoogle",
        "##[id^=\"yandex_rtb\"]",
        "##[id^=\"adfox_\"]",
        "##.ya-direct",
        "##.ad-slot",
        "##.ad-container",
        "##.ad-wrapper",
        "##.advert-block",
        "##.advertisement",
        "##.banner-ad",
        "##.promo-banner",
        "##.sponsored-post",
        "##[data-ad-slot]",
        "##[data-google-query-id]",
        "##[aria-label=\"Реклама\"]",
        "##[aria-label=\"Advertisement\"]",
    ]
    .into_iter()
    .map(String::from)
    .collect()
}

pub fn default_ublock_rules() -> Vec<String> {
    vec![
        "||google-analytics.com^",
        "||ssl.google-analytics.com^",
        "||googletagmanager.com^",
        "||googletagservices.com^",
        "||connect.facebook.net^$third-party",
        "||pixel.facebook.com^",
        "||an.facebook.com^",
        "||hotjar.com^$third-party",
        "||static.hotjar.com^",
        "||script.hotjar.com^",
        "||cdn.segment.com^",
        "||api.segment.io^",
        "||mixpanel.com^$third-party",
        "||api-js.mixpanel.com^",
        "||amplitude.com^$third-party",
        "||api2.amplitude.com^",
        "||sentry.io^$third-party",
        "||browser.sentry-cdn.com^",
        "||browser-intake-datadoghq.com^",
        "||clarity.ms^$third-party",
        "||analytics.tiktok.com^",
        "||tiktok.com/i18n/pixel/^",
        "||snap.licdn.com^$third-party",
        "||px.ads.linkedin.com^",
        "||bat.bing.com^",
        "||ads-twitter.com^",
        "||analytics.twitter.com^",
        "||ct.pinterest.com^",
        "||sc-static.net^$third-party",
        "||omtrdc.net^",
        "||demdex.net^",
        "||fullstory.com^$third-party",
        "||mouseflow.com^$third-party",
        "||logrocket.com^$third-party",
        "||cdn.lr-ingest.io^",
        "||app.link^$third-party",
        "||appsflyer.com^$third-party",
        "||adjust.com^$third-party",
        "||js-agent.newrelic.com^",
        "||bam.nr-data.net^",
        "||notify.bugsnag.com^",
        "||heapanalytics.com^$third-party",
        "||mc.webvisor.org^",
        "##.cookie-banner-ads",
        "##.popup-advert",
        "##.mgbox",
        "##.taboola-widget",
        "##.outbrain-widget",
    ]
    .into_iter()
    .map(String::from)
    .collect()
}

pub fn clean_tracking_url(raw_url: &str) -> CleanUrlResult {
    let Ok(mut parsed) = Url::parse(raw_url) else {
        return CleanUrlResult {
            clean_url: raw_url.to_string(),
            removed_params: Vec::new(),
        };
    };

    let mut kept: Vec<(String, String)> = Vec::new();
    let mut removed: Vec<String> = Vec::new();

    for (k, v) in parsed.query_pairs() {
        let lower = k.to_ascii_lowercase();
        if TRACKING_PARAMS.contains(&lower.as_str()) || lower.starts_with("utm_") {
            removed.push(format!("{k}={v}"));
        } else {
            kept.push((k.into_owned(), v.into_owned()));
        }
    }

    if kept.is_empty() {
        parsed.set_query(None);
    } else {
        let mut serializer = url::form_urlencoded::Serializer::new(String::new());
        for (k, v) in kept {
            serializer.append_pair(&k, &v);
        }
        parsed.set_query(Some(&serializer.finish()));
    }

    CleanUrlResult {
        clean_url: parsed.to_string(),
        removed_params: removed,
    }
}

pub struct DualAdBlockEngine {
    adguard: Engine,
    ublock: Engine,
    adguard_enabled: bool,
    ublock_enabled: bool,
    adguard_generic_cosmetic: Vec<String>,
    ublock_generic_cosmetic: Vec<String>,
}

fn extract_generic_cosmetic_selectors(rules: &[String]) -> Vec<String> {
    rules
        .iter()
        .filter_map(|r| {
            let trimmed = r.trim();
            trimmed.strip_prefix("##").map(|sel| sel.trim().to_string())
        })
        .filter(|sel| !sel.is_empty())
        .collect()
}

impl DualAdBlockEngine {
    pub fn new(
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) -> Self {
        Self {
            adguard: Engine::new_with_list_text(adguard_rules.join("\n")),
            ublock: Engine::new_with_list_text(ublock_rules.join("\n")),
            adguard_enabled,
            ublock_enabled,
            adguard_generic_cosmetic: extract_generic_cosmetic_selectors(adguard_rules),
            ublock_generic_cosmetic: extract_generic_cosmetic_selectors(ublock_rules),
        }
    }

    pub fn reload(
        &mut self,
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) {
        self.adguard = Engine::new_with_list_text(adguard_rules.join("\n"));
        self.ublock = Engine::new_with_list_text(ublock_rules.join("\n"));
        self.adguard_enabled = adguard_enabled;
        self.ublock_enabled = ublock_enabled;
        self.adguard_generic_cosmetic = extract_generic_cosmetic_selectors(adguard_rules);
        self.ublock_generic_cosmetic = extract_generic_cosmetic_selectors(ublock_rules);
    }

    pub fn check_request(&self, url: &str, source_url: &str, request_type: &str) -> AdBlockDecision {
        let Ok(req) = Request::new(url, source_url, request_type, "GET") else {
            return AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            };
        };

        if self.adguard_enabled {
            let res = self.adguard.check_network_request(&req);
            if res.should_block() {
                return AdBlockDecision {
                    blocked: true,
                    engine: "AdGuard".into(),
                    matched_rule: res.filter.as_ref().map(|f| format!("{f:?}")),
                };
            }
        }

        if self.ublock_enabled {
            let res = self.ublock.check_network_request(&req);
            if res.should_block() {
                return AdBlockDecision {
                    blocked: true,
                    engine: "uBlock Origin".into(),
                    matched_rule: res.filter.as_ref().map(|f| format!("{f:?}")),
                };
            }
        }

        AdBlockDecision {
            blocked: false,
            engine: "none".into(),
            matched_rule: None,
        }
    }

    pub fn cosmetic_css_for_url(&self, url: &str) -> String {
        let mut selectors: Vec<String> = Vec::new();
        if self.adguard_enabled {
            let res = self.adguard.url_cosmetic_resources(url);
            if !res.generichide {
                selectors.extend(self.adguard_generic_cosmetic.iter().cloned());
            }
            selectors.extend(res.hide_selectors);
        }
        if self.ublock_enabled {
            let res = self.ublock.url_cosmetic_resources(url);
            if !res.generichide {
                selectors.extend(self.ublock_generic_cosmetic.iter().cloned());
            }
            selectors.extend(res.hide_selectors);
        }
        selectors.sort();
        selectors.dedup();
        if selectors.is_empty() {
            String::new()
        } else {
            format!("{} {{ display: none !important; }}", selectors.join(", "))
        }
    }
}

pub fn parse_proxy_uri(uri: &str) -> Option<ParsedProxyConfig> {
    let trimmed = uri.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("direct") {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    let protocol = if scheme.starts_with("socks") {
        "socks".to_string()
    } else if scheme == "http" || scheme == "https" {
        "http".to_string()
    } else {
        return None;
    };
    let host = parsed.host_str()?.to_string();
    let port = parsed.port().unwrap_or(if protocol == "socks" { 1080 } else { 8080 });
    let username = if parsed.username().is_empty() {
        None
    } else {
        Some(parsed.username().to_string())
    };
    let password = parsed.password().map(String::from);
    let proxy_dns = scheme == "socks5h" || protocol == "socks";

    Some(ParsedProxyConfig {
        protocol,
        host,
        port,
        username,
        password,
        proxy_dns,
    })
}

pub fn domain_matches_pattern(host: &str, pattern: &str) -> bool {
    let normalized = host.trim().to_ascii_lowercase();
    let pat = pattern.trim().to_ascii_lowercase();
    if pat.is_empty() || normalized.is_empty() {
        return false;
    }
    let clean_pat = pat.strip_prefix("*.").unwrap_or(&pat);
    normalized == clean_pat || normalized.ends_with(&format!(".{clean_pat}"))
}

pub fn resolve_site_proxy_route(
    host: &str,
    is_incognito: bool,
    incognito_proxy_enabled: bool,
    rules: &[SiteProxyRule],
    global_proxy_uri: Option<&str>,
    incognito_default_uri: &str,
) -> ResolvedProxyRoute {
    // 1. Per-site rule takes highest priority and proxies ALL connections of the site.
    for rule in rules.iter().filter(|r| r.enabled) {
        if domain_matches_pattern(host, &rule.domain_pattern) {
            let parsed = parse_proxy_uri(&rule.proxy_uri);
            if parsed.is_some() {
                return ResolvedProxyRoute {
                    proxy_uri: Some(rule.proxy_uri.clone()),
                    reason: "site_rule".into(),
                    isolate_all_subresources: rule.proxy_all_subresources,
                    parsed,
                };
            }
        }
    }

    // 2. Incognito tab forces proxying unless explicitly disabled for that tab.
    if is_incognito && incognito_proxy_enabled {
        if let Some(parsed) = parse_proxy_uri(incognito_default_uri) {
            return ResolvedProxyRoute {
                proxy_uri: Some(incognito_default_uri.to_string()),
                reason: "incognito_forced".into(),
                isolate_all_subresources: true,
                parsed: Some(parsed),
            };
        }
    }

    // 3. Global default proxy fallback.
    if let Some(global) = global_proxy_uri {
        if let Some(parsed) = parse_proxy_uri(global) {
            return ResolvedProxyRoute {
                proxy_uri: Some(global.to_string()),
                reason: "global".into(),
                isolate_all_subresources: true,
                parsed: Some(parsed),
            };
        }
    }

    ResolvedProxyRoute {
        proxy_uri: None,
        reason: "direct".into(),
        isolate_all_subresources: false,
        parsed: None,
    }
}

pub fn test_proxy_connectivity(proxy_uri: &str) -> ProxyTestResult {
    let Some(parsed) = parse_proxy_uri(proxy_uri) else {
        return ProxyTestResult {
            reachable: true,
            latency_ms: 1,
            error: None,
        };
    };

    let addr_str = format!("{}:{}", parsed.host, parsed.port);
    let started = Instant::now();
    let mut addrs: Vec<SocketAddr> = match addr_str.to_socket_addrs() {
        Ok(it) => it.collect(),
        Err(e) => {
            return ProxyTestResult {
                reachable: false,
                latency_ms: 0,
                error: Some(format!("DNS resolve failed: {e}")),
            }
        }
    };

    // Prefer IPv4 addresses first so unreachable IPv6 dual-stack records don't fail immediately
    addrs.sort_by_key(|a| if a.is_ipv4() { 0u8 } else { 1u8 });

    if addrs.is_empty() {
        return ProxyTestResult {
            reachable: false,
            latency_ms: 0,
            error: Some("No socket addresses resolved".into()),
        };
    }

    let mut last_err = None;
    for addr in addrs.iter().take(4) {
        match TcpStream::connect_timeout(addr, Duration::from_secs(3)) {
            Ok(_) => {
                return ProxyTestResult {
                    reachable: true,
                    latency_ms: started.elapsed().as_millis().max(1) as u64,
                    error: None,
                };
            }
            Err(e) => last_err = Some(e.to_string()),
        }
    }

    ProxyTestResult {
        reachable: false,
        latency_ms: started.elapsed().as_millis() as u64,
        error: last_err,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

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
}
