use adblock::lists::{FilterSet, ParseOptions};
use adblock::resources::{PermissionMask, Resource, ResourceType};
use adblock::{request::Request, Engine};
use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine as _;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::Write;
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::path::{Path, PathBuf};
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

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct CosmeticResourcesDto {
    pub css: String,
    pub injected_script: String,
    pub generichide: bool,
    #[serde(default)]
    pub site_selectors: Vec<String>,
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
        "##[id^=\"div-gpt-ad\"]",
        "##[data-ad-status=\"unfilled\"]",
        "##ins[data-ad-client]",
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

    let mut removed = Vec::new();
    if let Some(query) = parsed.query() {
        // Preserve the original spelling of retained pairs, including bare flags and signatures.
        let mut kept = Vec::new();
        for pair in query.split('&') {
            if let Some((key, value)) = url::form_urlencoded::parse(pair.as_bytes()).next() {
                let lower = key.to_ascii_lowercase();
                if lower.starts_with("utm_") || TRACKING_PARAMS.contains(&lower.as_str()) {
                    removed.push(format!("{key}={value}"));
                    continue;
                }
            }
            kept.push(pair);
        }
        if !removed.is_empty() {
            let kept = kept.join("&");
            parsed.set_query((!kept.is_empty()).then_some(kept.as_str()));
        }
    }

    CleanUrlResult {
        clean_url: parsed.into(),
        removed_params: removed,
    }
}

const MAX_SUBSCRIPTION_FILE_BYTES: u64 = 16 * 1024 * 1024;
const ADBLOCK_CACHE_FP_FILE: &str = "adblock_v2.sha256";
const ADBLOCK_CACHE_AG_FILE: &str = "adblock_ag_v1.dat";
const ADBLOCK_CACHE_UB_FILE: &str = "adblock_ub_v1.dat";
const ADBLOCK_CACHE_COSMETIC_FILE: &str = "adblock_cosmetic_v2.json";
const COSMETIC_CSS_CHUNK_SIZE: usize = 64;
const MAX_SITE_SELECTORS: usize = 256;

const EXTENDED_SELECTOR_MARKERS: &[&str] = &[
    ":-abp-",
    ":has-text(",
    ":contains(",
    ":matches-css",
    ":matches-attr(",
    ":matches-prop(",
    ":matches-path(",
    ":matches-media(",
    ":min-text-length(",
    ":upward(",
    ":xpath(",
    ":nth-ancestor(",
    ":watch-attr(",
    ":others(",
    ":style(",
    ":remove(",
    ":remove-attr(",
    ":remove-class(",
    "[-ext-",
];

pub fn is_valid_standard_css_selector(sel: &str) -> bool {
    let trimmed = sel.trim();
    if trimmed.is_empty()
        || trimmed.contains(['{', '}', ';', '@', '\n', '\r'])
        || trimmed.contains("/*")
        || trimmed.contains("*/")
        || trimmed.contains("##")
        || trimmed.contains("#@#")
        || trimmed.contains("#?#")
        || trimmed.contains("#$#")
    {
        return false;
    }

    let lower = trimmed.to_ascii_lowercase();
    if EXTENDED_SELECTOR_MARKERS.iter().any(|m| lower.contains(m)) {
        return false;
    }

    let mut paren_depth: i32 = 0;
    let mut bracket_depth: i32 = 0;
    let mut quote: Option<char> = None;
    let mut escaped = false;

    for ch in trimmed.chars() {
        if escaped {
            escaped = false;
            continue;
        }
        if let Some(q) = quote {
            if ch == '\\' {
                escaped = true;
            } else if ch == q {
                quote = None;
            }
            continue;
        }
        match ch {
            '\'' | '"' => quote = Some(ch),
            '(' => paren_depth += 1,
            ')' => {
                paren_depth -= 1;
                if paren_depth < 0 {
                    return false;
                }
            }
            '[' => bracket_depth += 1,
            ']' => {
                bracket_depth -= 1;
                if bracket_depth < 0 {
                    return false;
                }
            }
            _ => {}
        }
    }

    quote.is_none() && !escaped && paren_depth == 0 && bracket_depth == 0
}

pub fn format_chunked_cosmetic_css(selectors: &[String]) -> String {
    if selectors.is_empty() {
        return String::new();
    }
    selectors
        .chunks(COSMETIC_CSS_CHUNK_SIZE)
        .map(|chunk| format!("{} {{ display: none !important; }}", chunk.join(", ")))
        .collect::<Vec<_>>()
        .join("\n")
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
struct CachedGenericCosmetics {
    adguard: Vec<String>,
    ublock: Vec<String>,
}

pub struct DualAdBlockEngine {
    adguard: Engine,
    ublock: Engine,
    adguard_enabled: bool,
    ublock_enabled: bool,
    adguard_generic_cosmetic: Vec<String>,
    ublock_generic_cosmetic: Vec<String>,
}

fn scriptlet_resource(name: &str, aliases: &[&str], script: &str) -> Resource {
    Resource {
        name: name.to_string(),
        aliases: aliases.iter().map(|s| (*s).to_string()).collect(),
        kind: ResourceType::Template,
        content: BASE64_STANDARD.encode(script),
        dependencies: Vec::new(),
        permission: PermissionMask::default(),
    }
}

pub fn default_scriptlet_resources() -> Vec<Resource> {
    vec![
        scriptlet_resource(
            "noopjs",
            &["noop.js", "ubo-noop.js", "noopjs.js"],
            "(function(){})();",
        ),
        scriptlet_resource(
            "abort-on-property-read",
            &["aopr.js", "abort-on-property-read.js"],
            "(function(){const p=\"{{1}}\";if(!p||p.indexOf(\"{{\")===0)return;const parts=p.split(\".\");let o=window;for(let i=0;i<parts.length-1;i++){if(!o||typeof o!==\"object\")return;o=o[parts[i]];}const k=parts[parts.length-1];if(o&&k){try{Object.defineProperty(o,k,{configurable:true,get(){throw new ReferenceError(\"MBrowser blocked property read\");}});}catch(_){}}})();",
        ),
        scriptlet_resource(
            "abort-current-inline-script",
            &["acis.js", "abort-current-inline-script.js"],
            "(function(){const p=\"{{1}}\";if(!p||p.indexOf(\"{{\")===0)return;const needle=\"{{2}}\";const re=(needle&&needle.indexOf(\"{{\")!==0)?needle:\"\";const parts=p.split(\".\");let o=window;for(let i=0;i<parts.length-1;i++){if(!o||typeof o!==\"object\")return;o=o[parts[i]];}const k=parts[parts.length-1];if(!o||!k)return;let cur=o[k];try{Object.defineProperty(o,k,{configurable:true,get(){const cs=document.currentScript;if(cs&&cs.textContent&&(!re||cs.textContent.indexOf(re)!==-1)){throw new ReferenceError(\"MBrowser blocked inline script\");}return cur;},set(v){cur=v;}});}catch(_){}})();",
        ),
        scriptlet_resource(
            "set-constant",
            &["set.js", "set-constant.js"],
            "(function(){const p=\"{{1}}\";const raw=\"{{2}}\";if(!p||p.indexOf(\"{{\")===0)return;let val=undefined;if(raw===\"true\")val=true;else if(raw===\"false\")val=false;else if(raw===\"null\")val=null;else if(raw===\"emptyStr\")val=\"\";else if(raw===\"noopFunc\")val=function(){};else if(raw===\"trueFunc\")val=function(){return true;};else if(raw===\"falseFunc\")val=function(){return false;};else if(/^-?\\d+$/.test(raw))val=Number(raw);const parts=p.split(\".\");let o=window;for(let i=0;i<parts.length-1;i++){if(!o[parts[i]]||typeof o[parts[i]]!==\"object\")o[parts[i]]={};o=o[parts[i]];}try{Object.defineProperty(o,parts[parts.length-1],{configurable:true,get(){return val;},set(){}});}catch(_){}})();",
        ),
        scriptlet_resource(
            "remove-attr",
            &["ra.js", "remove-attr.js"],
            "(function(){const attr=\"{{1}}\";const sel=\"{{2}}\";if(!attr||attr.indexOf(\"{{\")===0)return;const s=(sel&&sel.indexOf(\"{{\")!==0)?sel:\"[\"+attr+\"]\";const clean=()=>{try{document.querySelectorAll(s).forEach(el=>el.removeAttribute(attr));}catch(_){}};clean();if(document.readyState===\"loading\"){document.addEventListener(\"DOMContentLoaded\",clean,{once:true});}})();",
        ),
        scriptlet_resource(
            "nowebrtc",
            &["nowebrtc.js"],
            "(function(){const noop=function(){throw new DOMException('Disabled','NotAllowedError');};try{window.RTCPeerConnection=noop;window.webkitRTCPeerConnection=noop;}catch(_){}})();",
        ),
    ]
}

fn extract_generic_cosmetic_selectors_from_str(list_text: &str) -> Vec<String> {
    list_text
        .lines()
        .filter_map(|line| {
            let trimmed = line.trim();
            if trimmed.starts_with("##")
                && !trimmed.starts_with("##+js")
                && !trimmed.starts_with("##^")
            {
                let sel = trimmed.trim_start_matches('#').trim();
                if is_valid_standard_css_selector(sel) {
                    Some(sel.to_string())
                } else {
                    None
                }
            } else {
                None
            }
        })
        .collect()
}

fn build_engine_from_text(list_text: String) -> Engine {
    let mut filter_set = FilterSet::new(false);
    if !list_text.trim().is_empty() {
        filter_set.add_filter_list(list_text, ParseOptions::default());
    }
    let mut engine = Engine::new_with_filter_set(filter_set);
    engine.use_resources(default_scriptlet_resources());
    engine
}

fn combine_rule_sources(base_rules: &[String], files: &[String], custom_rules: &[String]) -> String {
    let mut out = String::new();
    for rule in base_rules {
        if !rule.is_empty() {
            out.push_str(rule);
            out.push('\n');
        }
    }
    for path in files {
        let Ok(meta) = fs::metadata(path) else {
            continue;
        };
        if !meta.is_file() || meta.len() > MAX_SUBSCRIPTION_FILE_BYTES {
            continue;
        }
        if let Ok(content) = fs::read_to_string(path) {
            out.push_str(&content);
            if !content.ends_with('\n') {
                out.push('\n');
            }
        }
    }
    for rule in custom_rules {
        if !rule.is_empty() {
            out.push_str(rule);
            out.push('\n');
        }
    }
    out
}

fn write_atomic_bytes(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = PathBuf::from(format!("{}.tmp", path.display()));
    {
        let mut f = fs::File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
    }
    fs::rename(&tmp, path)?;
    Ok(())
}

fn try_load_cached_engines(
    cache_dir: &Path,
    fingerprint: &str,
) -> Option<(Engine, Engine, CachedGenericCosmetics)> {
    if fingerprint.trim().is_empty() {
        return None;
    }
    let fp_path = cache_dir.join(ADBLOCK_CACHE_FP_FILE);
    let stored_fp = fs::read_to_string(fp_path).ok()?;
    if stored_fp.trim() != fingerprint.trim() {
        return None;
    }
    let ag_bytes = fs::read(cache_dir.join(ADBLOCK_CACHE_AG_FILE)).ok()?;
    let ub_bytes = fs::read(cache_dir.join(ADBLOCK_CACHE_UB_FILE)).ok()?;
    let cos_bytes = fs::read(cache_dir.join(ADBLOCK_CACHE_COSMETIC_FILE)).ok()?;
    let cosmetics: CachedGenericCosmetics = serde_json::from_slice(&cos_bytes).ok()?;

    let mut ag = Engine::default();
    ag.deserialize(&ag_bytes).ok()?;
    ag.use_resources(default_scriptlet_resources());

    let mut ub = Engine::default();
    ub.deserialize(&ub_bytes).ok()?;
    ub.use_resources(default_scriptlet_resources());

    Some((ag, ub, cosmetics))
}

fn save_cached_engines(
    cache_dir: &Path,
    fingerprint: &str,
    ag: &Engine,
    ub: &Engine,
    cosmetics: &CachedGenericCosmetics,
) {
    if fingerprint.trim().is_empty() {
        return;
    }
    let Ok(cos_json) = serde_json::to_vec(cosmetics) else {
        return;
    };
    let ag_bytes = ag.serialize();
    let ub_bytes = ub.serialize();
    if write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_AG_FILE), &ag_bytes).is_ok()
        && write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_UB_FILE), &ub_bytes).is_ok()
        && write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_COSMETIC_FILE), &cos_json).is_ok()
    {
        let _ = write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_FP_FILE), fingerprint.as_bytes());
    }
}

impl DualAdBlockEngine {
    pub fn new(
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) -> Self {
        let ag_text = adguard_rules.join("\n");
        let ub_text = ublock_rules.join("\n");
        let ag_generic = extract_generic_cosmetic_selectors_from_str(&ag_text);
        let ub_generic = extract_generic_cosmetic_selectors_from_str(&ub_text);
        Self {
            adguard: build_engine_from_text(ag_text),
            ublock: build_engine_from_text(ub_text),
            adguard_enabled,
            ublock_enabled,
            adguard_generic_cosmetic: ag_generic,
            ublock_generic_cosmetic: ub_generic,
        }
    }

    pub fn reload(
        &mut self,
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) {
        *self = Self::new(adguard_rules, ublock_rules, adguard_enabled, ublock_enabled);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn from_files(
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_files: &[String],
        ublock_files: &[String],
        custom_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
        cache_dir: Option<&Path>,
        fingerprint: Option<&str>,
    ) -> Self {
        if let (Some(dir), Some(fp)) = (cache_dir, fingerprint) {
            if let Some((ag, ub, cosmetics)) = try_load_cached_engines(dir, fp) {
                return Self {
                    adguard: ag,
                    ublock: ub,
                    adguard_enabled,
                    ublock_enabled,
                    adguard_generic_cosmetic: cosmetics.adguard,
                    ublock_generic_cosmetic: cosmetics.ublock,
                };
            }
        }

        let ag_text = combine_rule_sources(adguard_rules, adguard_files, custom_rules);
        let ub_text = combine_rule_sources(ublock_rules, ublock_files, custom_rules);
        let mut ag_generic = extract_generic_cosmetic_selectors_from_str(&ag_text);
        ag_generic.sort();
        ag_generic.dedup();
        let mut ub_generic = extract_generic_cosmetic_selectors_from_str(&ub_text);
        ub_generic.sort();
        ub_generic.dedup();

        let ag_engine = build_engine_from_text(ag_text);
        let ub_engine = build_engine_from_text(ub_text);

        if let (Some(dir), Some(fp)) = (cache_dir, fingerprint) {
            let cosmetics = CachedGenericCosmetics {
                adguard: ag_generic.clone(),
                ublock: ub_generic.clone(),
            };
            save_cached_engines(dir, fp, &ag_engine, &ub_engine, &cosmetics);
        }

        Self {
            adguard: ag_engine,
            ublock: ub_engine,
            adguard_enabled,
            ublock_enabled,
            adguard_generic_cosmetic: ag_generic,
            ublock_generic_cosmetic: ub_generic,
        }
    }

    pub fn check_request(&self, url: &str, source_url: &str, request_type: &str) -> AdBlockDecision {
        let Ok(req) = Request::new(url, source_url, request_type, "GET") else {
            return AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            };
        };

        let mut any_exception = false;
        let mut normal_hit: Option<(&str, Option<String>)> = None;

        if self.adguard_enabled {
            let res = self.adguard.check_network_request(&req);
            if res.exception.is_some() {
                any_exception = true;
            }
            if res.should_block() {
                let rule = res.filter.as_ref().map(|f| format!("{f:?}"));
                if res.important {
                    return AdBlockDecision {
                        blocked: true,
                        engine: "AdGuard".into(),
                        matched_rule: rule,
                    };
                }
                normal_hit = Some(("AdGuard", rule));
            }
        }

        if self.ublock_enabled {
            let res = self.ublock.check_network_request(&req);
            if res.exception.is_some() {
                any_exception = true;
            }
            if res.should_block() {
                let rule = res.filter.as_ref().map(|f| format!("{f:?}"));
                if res.important {
                    return AdBlockDecision {
                        blocked: true,
                        engine: "uBlock Origin".into(),
                        matched_rule: rule,
                    };
                }
                if normal_hit.is_none() {
                    normal_hit = Some(("uBlock Origin", rule));
                }
            }
        }

        if any_exception {
            return AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            };
        }

        if let Some((engine, matched_rule)) = normal_hit {
            return AdBlockDecision {
                blocked: true,
                engine: engine.into(),
                matched_rule,
            };
        }

        AdBlockDecision {
            blocked: false,
            engine: "none".into(),
            matched_rule: None,
        }
    }

    pub fn cosmetic_resources_for_url(&self, url: &str) -> CosmeticResourcesDto {
        use std::collections::HashSet;

        let mut exceptions: HashSet<String> = HashSet::new();
        let mut site_selectors: Vec<String> = Vec::new();
        let mut scripts: Vec<String> = Vec::new();
        let mut any_generichide = false;

        if self.adguard_enabled {
            let res = self.adguard.url_cosmetic_resources(url);
            any_generichide |= res.generichide;
            exceptions.extend(res.exceptions);
            for sel in res.hide_selectors {
                if is_valid_standard_css_selector(&sel) {
                    site_selectors.push(sel);
                }
            }
            if !res.injected_script.trim().is_empty() {
                scripts.push(res.injected_script);
            }
        }
        if self.ublock_enabled {
            let res = self.ublock.url_cosmetic_resources(url);
            any_generichide |= res.generichide;
            exceptions.extend(res.exceptions);
            for sel in res.hide_selectors {
                if is_valid_standard_css_selector(&sel) {
                    site_selectors.push(sel);
                }
            }
            if !res.injected_script.trim().is_empty() {
                scripts.push(res.injected_script);
            }
        }

        let mut selectors: Vec<String> = Vec::new();
        if !any_generichide {
            if self.adguard_enabled {
                selectors.extend(self.adguard_generic_cosmetic.iter().cloned());
            }
            if self.ublock_enabled {
                selectors.extend(self.ublock_generic_cosmetic.iter().cloned());
            }
        }
        site_selectors.retain(|s| !exceptions.contains(s));
        selectors.extend(site_selectors.iter().cloned());
        selectors.retain(|s| is_valid_standard_css_selector(s) && !exceptions.contains(s));
        selectors.sort();
        selectors.dedup();
        site_selectors.sort();
        site_selectors.dedup();
        site_selectors.truncate(MAX_SITE_SELECTORS);
        let css = format_chunked_cosmetic_css(&selectors);
        CosmeticResourcesDto {
            css,
            injected_script: scripts.join("\n"),
            generichide: any_generichide,
            site_selectors,
        }
    }

    pub fn cosmetic_css_for_url(&self, url: &str) -> String {
        self.cosmetic_resources_for_url(url).css
    }
}

pub fn parse_proxy_uri(uri: &str) -> Option<ParsedProxyConfig> {
    let trimmed = uri.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("direct") {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    let protocol = match scheme.as_str() {
        "socks4" | "socks4a" | "socks5" | "socks5h" => "socks".to_string(),
        "http" | "https" => "http".to_string(),
        _ => return None,
    };
    let host = parsed.host_str()?.to_string();
    let port = parsed.port().unwrap_or(if protocol == "socks" { 1080 } else { 8080 });
    let username = if parsed.username().is_empty() {
        None
    } else {
        Some(percent_decode_component(parsed.username()))
    };
    let password = parsed.password().map(percent_decode_component);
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

fn percent_decode_component(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| input.to_string())
}

pub fn domain_matches_pattern(host: &str, pattern: &str) -> bool {
    let normalized = host.trim().trim_end_matches('.').to_ascii_lowercase();
    let pat = pattern.trim().trim_end_matches('.').to_ascii_lowercase();
    if pat.is_empty() || normalized.is_empty() {
        return false;
    }
    let clean_pat = pat.strip_prefix("*.").unwrap_or(&pat);
    if clean_pat.is_empty() {
        return false;
    }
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
    let trimmed = proxy_uri.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("direct") {
        return ProxyTestResult {
            reachable: true,
            latency_ms: 1,
            error: None,
        };
    }
    let Some(parsed) = parse_proxy_uri(trimmed) else {
        return ProxyTestResult {
            reachable: false,
            latency_ms: 0,
            error: Some("Invalid proxy URI".into()),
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
        assert_eq!(http.port, 8080);
        assert!(!http.proxy_dns);
    }

    #[test]
    fn clean_tracking_url_handles_malformed_urls_and_preserves_functional_queries() {
        assert_eq!(clean_tracking_url("://invalid").clean_url, "://invalid");
        let res = clean_tracking_url("https://example.org/watch?v=123&ysclid=abc&mc_eid=zzz");
        assert_eq!(res.clean_url, "https://example.org/watch?v=123");
        assert_eq!(res.removed_params, vec!["ysclid=abc", "mc_eid=zzz"]);
    }
}

#[cfg(test)]
mod bughunt_regression_tests {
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
}
