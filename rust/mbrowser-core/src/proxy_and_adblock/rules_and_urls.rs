use super::CleanUrlResult;
use adblock::resources::{PermissionMask, Resource, ResourceType};
use base64::{engine::general_purpose::STANDARD as BASE64_STANDARD, Engine as _};
use url::Url;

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
                    if pair.contains('=') {
                        removed.push(format!("{key}={value}"));
                    } else {
                        removed.push(key.into_owned());
                    }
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

pub(super) const COSMETIC_CSS_CHUNK_SIZE: usize = 64;
pub(super) const MAX_SITE_SELECTORS: usize = 256;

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

pub(super) fn scriptlet_resource(name: &str, aliases: &[&str], script: &str) -> Resource {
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
