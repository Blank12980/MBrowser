use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FingerprintPolicy {
    pub custom_user_agent: String,
    pub accept_language: String,
    pub send_client_hints: bool,
    pub canvas_noise: bool,
    pub audio_context_noise: bool,
    pub webgl_spoof: bool,
    pub webgl_vendor: String,
    pub webrtc_policy: String,
    pub hardware_concurrency: u32,
    pub device_memory_gb: u32,
    pub referrer_policy: String,
    pub send_dnt: bool,
    pub send_gpc: bool,
    pub block_third_party_cookies: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NativeBookmark {
    pub id: String,
    pub title: String,
    pub url: String,
    pub folder: String,
    pub tags: Vec<String>,
    pub note: String,
    pub created_at_ms: i64,
}

fn escape_html(input: &str) -> String {
    input
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

fn unescape_html(input: &str) -> String {
    input
        .replace("&quot;", "\"")
        .replace("&gt;", ">")
        .replace("&lt;", "<")
        .replace("&amp;", "&")
}

/// Netscape Bookmark File Format exporter (compatible with Chrome, Firefox, Safari)
/// preserving folders, custom titles, tags, and searchable notes.
pub fn export_netscape_bookmarks(bookmarks: &[NativeBookmark]) -> String {
    let mut folders: std::collections::BTreeMap<String, Vec<&NativeBookmark>> =
        std::collections::BTreeMap::new();
    for bm in bookmarks {
        let folder = if bm.folder.trim().is_empty() {
            "Общее".to_string()
        } else {
            bm.folder.clone()
        };
        folders.entry(folder).or_default().push(bm);
    }

    let mut out = String::from(
        "<!DOCTYPE NETSCAPE-Bookmark-file-1>\n\
         <META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n\
         <TITLE>MBrowser Bookmarks</TITLE>\n\
         <H1>MBrowser Bookmarks</H1>\n<DL><p>\n",
    );

    for (folder, items) in folders {
        out.push_str(&format!(
            "  <DT><H3>{}</H3>\n  <DL><p>\n",
            escape_html(&folder)
        ));
        for item in items {
            let add_date = item.created_at_ms / 1000;
            let tags_attr = if item.tags.is_empty() {
                String::new()
            } else {
                format!(" TAGS=\"{}\"", escape_html(&item.tags.join(",")))
            };
            out.push_str(&format!(
                "    <DT><A HREF=\"{}\" ADD_DATE=\"{}\"{}>{}</A>\n",
                escape_html(&item.url),
                add_date,
                tags_attr,
                escape_html(&item.title)
            ));
            if !item.note.trim().is_empty() {
                out.push_str(&format!("    <DD>{}\n", escape_html(&item.note)));
            }
        }
        out.push_str("  </DL><p>\n");
    }

    out.push_str("</DL><p>\n");
    out
}

/// Netscape HTML bookmark importer restoring folders, titles, tags, and DD notes.
pub fn import_netscape_bookmarks(html: &str) -> Vec<NativeBookmark> {
    let mut results: Vec<NativeBookmark> = Vec::new();
    let mut current_folder = "Импорт".to_string();

    for line in html.lines() {
        let trimmed = line.trim();
        let upper = trimmed.to_ascii_uppercase();

        if let (Some(h3_start), Some(h3_end)) = (upper.find("<H3"), upper.find("</H3>")) {
            if let Some(gt) = trimmed[h3_start..].find('>') {
                let name = &trimmed[h3_start + gt + 1..h3_end];
                if !name.trim().is_empty() {
                    current_folder = unescape_html(name.trim());
                }
            }
            continue;
        }

        if let Some(a_idx) = upper.find("<A ") {
            if let Some(href_idx) = upper[a_idx..].find("HREF=\"") {
                let url_start = a_idx + href_idx + 6;
                if let Some(url_end_rel) = trimmed[url_start..].find('"') {
                    let url = unescape_html(&trimmed[url_start..url_start + url_end_rel]);
                    let mut tags = Vec::new();
                    if let Some(tags_idx) = upper[a_idx..].find("TAGS=\"") {
                        let t_start = a_idx + tags_idx + 6;
                        if let Some(t_end_rel) = trimmed[t_start..].find('"') {
                            tags = unescape_html(&trimmed[t_start..t_start + t_end_rel])
                                .split(',')
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                                .collect();
                        }
                    }
                    let title = if let (Some(gt), Some(close_a)) =
                        (trimmed[a_idx..].find('>'), upper.find("</A>"))
                    {
                        unescape_html(trimmed[a_idx + gt + 1..close_a].trim())
                    } else {
                        url.clone()
                    };

                    results.push(NativeBookmark {
                        id: format!("bm-imp-{}", results.len() + 1),
                        title,
                        url,
                        folder: current_folder.clone(),
                        tags,
                        note: String::new(),
                        created_at_ms: chrono::Utc::now().timestamp_millis(),
                    });
                }
            }
            continue;
        }

        if upper.starts_with("<DD>") {
            if let Some(last) = results.last_mut() {
                last.note = unescape_html(trimmed[4..].trim());
            }
        }
    }

    results
}

/// Generates hardened anti-fingerprinting JS injected into GeckoView before document scripts execute.
pub fn build_anti_fingerprint_script(policy: &FingerprintPolicy, is_incognito: bool) -> String {
    let hw = if is_incognito {
        4
    } else {
        policy.hardware_concurrency.clamp(2, 16)
    };
    let mem = if is_incognito {
        4
    } else {
        policy.device_memory_gb.clamp(2, 32)
    };
    let vendor = policy.webgl_vendor.replace('\'', "\\'");
    let lang = policy
        .accept_language
        .split(',')
        .next()
        .unwrap_or("ru-RU")
        .split(';')
        .next()
        .unwrap_or("ru-RU")
        .replace('\'', "");
    let ua = policy.custom_user_agent.replace('\'', "\\'");
    let canvas = policy.canvas_noise || is_incognito;
    let audio = policy.audio_context_noise || is_incognito;
    let webgl = policy.webgl_spoof || is_incognito;
    let disable_webrtc = policy.webrtc_policy == "disable_non_proxied" || is_incognito;
    let dnt = if policy.send_dnt || is_incognito {
        "'1'"
    } else {
        "null"
    };
    let gpc = policy.send_gpc || is_incognito;

    format!(
        r#"(function() {{
  'use strict';
  try {{
    Object.defineProperty(navigator, 'webdriver', {{ get: () => false }});
    Object.defineProperty(navigator, 'hardwareConcurrency', {{ get: () => {hw} }});
    Object.defineProperty(navigator, 'deviceMemory', {{ get: () => {mem} }});
    Object.defineProperty(navigator, 'language', {{ get: () => '{lang}' }});
    Object.defineProperty(navigator, 'languages', {{ get: () => ['{lang}'] }});
    Object.defineProperty(navigator, 'doNotTrack', {{ get: () => {dnt} }});
    Object.defineProperty(navigator, 'globalPrivacyControl', {{ get: () => {gpc} }});
    if ('{ua}') {{
      Object.defineProperty(navigator, 'userAgent', {{ get: () => '{ua}' }});
    }}
  }} catch (e) {{}}
  if ({canvas}) {{
    try {{
      const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
      HTMLCanvasElement.prototype.toDataURL = function() {{
        const ctx = this.getContext('2d');
        if (ctx) {{ ctx.fillStyle = 'rgba(1,2,3,0.003)'; ctx.fillRect(0, 0, 1, 1); }}
        return origToDataURL.apply(this, arguments);
      }};
    }} catch (e) {{}}
  }}
  if ({audio}) {{
    try {{
      const origGetChannelData = AudioBuffer.prototype.getChannelData;
      AudioBuffer.prototype.getChannelData = function() {{
        const data = origGetChannelData.apply(this, arguments);
        if (data && data.length > 0) {{ data[0] = data[0] + 1e-7; }}
        return data;
      }};
    }} catch (e) {{}}
  }}
  if ({webgl}) {{
    try {{
      const origGetParam = WebGLRenderingContext.prototype.getParameter;
      WebGLRenderingContext.prototype.getParameter = function(p) {{
        if (p === 37445 || p === 37446) return '{vendor}';
        return origGetParam.apply(this, arguments);
      }};
    }} catch (e) {{}}
  }}
  if ({disable_webrtc}) {{
    try {{
      window.RTCPeerConnection = function() {{
        throw new DOMException('WebRTC blocked by MBrowser Privacy Shield', 'SecurityError');
      }};
      window.webkitRTCPeerConnection = window.RTCPeerConnection;
    }} catch (e) {{}}
  }}
  if ({is_incognito}) {{
    try {{
      Object.defineProperty(document, 'cookie', {{ get: () => '', set: () => true }});
    }} catch (e) {{}}
  }}
}})();"#,
        hw = hw,
        mem = mem,
        lang = lang,
        dnt = dnt,
        gpc = gpc,
        ua = ua,
        canvas = canvas,
        audio = audio,
        webgl = webgl,
        vendor = vendor,
        disable_webrtc = disable_webrtc,
        is_incognito = is_incognito,
    )
}
