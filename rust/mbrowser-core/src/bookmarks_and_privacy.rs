use serde::{Deserialize, Serialize};

fn default_true_bool() -> bool {
    true
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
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
    pub timezone_override: String,
    pub screen_width_override: u32,
    pub screen_height_override: u32,
    pub device_pixel_ratio_override: f64,
    pub spoof_fonts: bool,
    pub platform_override: String,
    #[serde(default = "default_true_bool")]
    pub spoof_webgl2: bool,
    #[serde(default = "default_true_bool")]
    pub spoof_canvas_readback: bool,
    pub desktop_mode: bool,
    pub block_clipboard_read: bool,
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
            crate::i18n::tr("General", "Общее").to_string()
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

fn is_safe_bookmark_url(url: &str) -> bool {
    let trimmed = url.trim();
    trimmed.len() <= 4096
        && (trimmed.starts_with("https://")
            || trimmed.starts_with("http://")
            || trimmed.to_ascii_lowercase().starts_with("https://")
            || trimmed.to_ascii_lowercase().starts_with("http://"))
}

fn js_string_literal(value: &str) -> String {
    serde_json::to_string(value)
        .unwrap_or_else(|_| "\"\"".to_string())
        .replace('\u{2028}', "\\u2028")
        .replace('\u{2029}', "\\u2029")
}

/// Netscape HTML bookmark importer restoring folders, titles, tags, and DD notes.
pub fn import_netscape_bookmarks(html: &str) -> Vec<NativeBookmark> {
    let mut results: Vec<NativeBookmark> = Vec::new();
    let mut current_folder = crate::i18n::tr("Imported", "Импорт").to_string();

    for line in html.lines() {
        let trimmed = line.trim();
        let upper = trimmed.to_ascii_uppercase();

        if let (Some(h3_start), Some(h3_end)) = (upper.find("<H3"), upper.find("</H3>")) {
            if let Some(gt) = trimmed[h3_start..].find('>') {
                let body_start = h3_start + gt + 1;
                if body_start <= h3_end {
                    let name = &trimmed[body_start..h3_end];
                    if !name.trim().is_empty() {
                        current_folder = unescape_html(name.trim());
                    }
                }
            }
            continue;
        }

        if let Some(a_idx) = upper.find("<A ") {
            if let Some(href_idx) = upper[a_idx..].find("HREF=\"") {
                let url_start = a_idx + href_idx + 6;
                if let Some(url_end_rel) = trimmed[url_start..].find('"') {
                    let url = unescape_html(&trimmed[url_start..url_start + url_end_rel]);
                    if !is_safe_bookmark_url(&url) {
                        continue;
                    }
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
                        let body_start = a_idx + gt + 1;
                        if body_start <= close_a {
                            unescape_html(trimmed[body_start..close_a].trim())
                        } else {
                            url.clone()
                        }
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

fn timezone_offset_minutes(tz: &str) -> i32 {
    match tz.trim() {
        "UTC" | "Etc/UTC" | "GMT" | "Europe/London" => 0,
        "Europe/Berlin" | "Europe/Paris" => -60,
        "Europe/Kyiv" | "Europe/Helsinki" => -120,
        "Europe/Moscow" | "Europe/Istanbul" => -180,
        "Asia/Dubai" => -240,
        "Asia/Tokyo" | "Asia/Seoul" => -540,
        "Asia/Shanghai" | "Asia/Singapore" => -480,
        "America/New_York" => 300,
        "America/Chicago" => 360,
        "America/Los_Angeles" => 480,
        _ => 0,
    }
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
    let vendor = js_string_literal(&policy.webgl_vendor);
    let lang_raw = policy
        .accept_language
        .split(',')
        .next()
        .unwrap_or("ru-RU")
        .split(';')
        .next()
        .unwrap_or("ru-RU")
        .trim();
    let lang = js_string_literal(if lang_raw.is_empty() { "ru-RU" } else { lang_raw });
    let ua_raw = if policy.desktop_mode {
        String::new()
    } else {
        policy.custom_user_agent.clone()
    };
    let ua = js_string_literal(&ua_raw);
    let platform_raw = if !policy.platform_override.trim().is_empty() {
        policy.platform_override.trim().to_string()
    } else if policy.desktop_mode {
        "Win32".into()
    } else {
        String::new()
    };
    let platform = js_string_literal(&platform_raw);
    let tz_raw = if !policy.timezone_override.trim().is_empty() {
        policy.timezone_override.trim().to_string()
    } else if is_incognito {
        "UTC".into()
    } else {
        String::new()
    };
    let tz = js_string_literal(&tz_raw);
    let tz_offset = timezone_offset_minutes(&tz_raw);
    let sw = policy.screen_width_override;
    let sh = policy.screen_height_override;
    let dpr = if policy.device_pixel_ratio_override > 0.0 {
        policy.device_pixel_ratio_override
    } else {
        0.0
    };
    let canvas = policy.canvas_noise || is_incognito;
    let canvas_readback = canvas && policy.spoof_canvas_readback;
    let audio = policy.audio_context_noise || is_incognito;
    let webgl = policy.webgl_spoof || is_incognito;
    let webgl2 = webgl && policy.spoof_webgl2;
    let spoof_fonts = policy.spoof_fonts || is_incognito;
    let disable_webrtc = policy.webrtc_policy == "disable_non_proxied" || is_incognito;
    let block_clipboard = policy.block_clipboard_read;
    let harden_surfaces = is_incognito || canvas || webgl;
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
    Object.defineProperty(navigator, 'language', {{ get: () => {lang} }});
    Object.defineProperty(navigator, 'languages', {{ get: () => [{lang}] }});
    Object.defineProperty(navigator, 'doNotTrack', {{ get: () => {dnt} }});
    Object.defineProperty(navigator, 'globalPrivacyControl', {{ get: () => {gpc} }});
    if ({ua}) {{
      Object.defineProperty(navigator, 'userAgent', {{ get: () => {ua} }});
    }}
    if ({platform}) {{
      Object.defineProperty(navigator, 'platform', {{ get: () => {platform} }});
    }}
    if ({harden_surfaces}) {{
      Object.defineProperty(navigator, 'plugins', {{ get: () => [] }});
      if ('getBattery' in navigator) {{
        navigator.getBattery = () => Promise.reject(new DOMException('Disabled', 'NotAllowedError'));
      }}
    }}
  }} catch (e) {{}}
  if ({canvas}) {{
    try {{
      const nudgeCanvas = (canvasEl) => {{
        const ctx = canvasEl.getContext && canvasEl.getContext('2d');
        if (ctx) {{
          ctx.save();
          ctx.fillStyle = 'rgba(1,2,3,0.003)';
          ctx.fillRect(0, 0, 1, 1);
          ctx.restore();
        }}
      }};
      const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
      HTMLCanvasElement.prototype.toDataURL = function() {{
        nudgeCanvas(this);
        return origToDataURL.apply(this, arguments);
      }};
      if ({canvas_readback}) {{
        const origToBlob = HTMLCanvasElement.prototype.toBlob;
        if (origToBlob) {{
          HTMLCanvasElement.prototype.toBlob = function() {{
            nudgeCanvas(this);
            return origToBlob.apply(this, arguments);
          }};
        }}
        const origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
        if (origGetImageData) {{
          CanvasRenderingContext2D.prototype.getImageData = function() {{
            const img = origGetImageData.apply(this, arguments);
            if (img && img.data && img.data.length >= 4) {{
              img.data[0] = img.data[0] ^ 1;
            }}
            return img;
          }};
        }}
      }}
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
        if (p === 37445 || p === 37446) return {vendor};
        return origGetParam.apply(this, arguments);
      }};
      if ({webgl2} && typeof WebGL2RenderingContext !== 'undefined') {{
        const origGetParam2 = WebGL2RenderingContext.prototype.getParameter;
        WebGL2RenderingContext.prototype.getParameter = function(p) {{
          if (p === 37445 || p === 37446) return {vendor};
          return origGetParam2.apply(this, arguments);
        }};
      }}
    }} catch (e) {{}}
  }}
  if ({tz}) {{
    try {{
      const origResolved = Intl.DateTimeFormat.prototype.resolvedOptions;
      Intl.DateTimeFormat.prototype.resolvedOptions = function() {{
        const opts = origResolved.apply(this, arguments);
        opts.timeZone = {tz};
        return opts;
      }};
      Date.prototype.getTimezoneOffset = function() {{ return {tz_offset}; }};
    }} catch (e) {{}}
  }}
  if ({sw} > 0 && {sh} > 0) {{
    try {{
      Object.defineProperty(screen, 'width', {{ get: () => {sw} }});
      Object.defineProperty(screen, 'height', {{ get: () => {sh} }});
      Object.defineProperty(screen, 'availWidth', {{ get: () => {sw} }});
      Object.defineProperty(screen, 'availHeight', {{ get: () => {sh} }});
    }} catch (e) {{}}
  }}
  if ({dpr} > 0) {{
    try {{
      Object.defineProperty(window, 'devicePixelRatio', {{ get: () => {dpr} }});
    }} catch (e) {{}}
  }}
  if ({spoof_fonts}) {{
    try {{
      if (document.fonts && document.fonts.check) {{
        const allowed = /^(sans-serif|serif|monospace|system-ui|roboto|arial|times|courier)/i;
        const origCheck = document.fonts.check.bind(document.fonts);
        document.fonts.check = function(font) {{
          return allowed.test(String(font || '')) ? origCheck.apply(document.fonts, arguments) : false;
        }};
      }}
    }} catch (e) {{}}
  }}
  if ({block_clipboard}) {{
    try {{
      if (navigator.clipboard) {{
        navigator.clipboard.readText = () => Promise.reject(new DOMException('Clipboard read blocked', 'NotAllowedError'));
        if (navigator.clipboard.read) {{
          navigator.clipboard.read = () => Promise.reject(new DOMException('Clipboard read blocked', 'NotAllowedError'));
        }}
      }}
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
}})();"#,
        hw = hw,
        mem = mem,
        lang = lang,
        dnt = dnt,
        gpc = gpc,
        ua = ua,
        platform = platform,
        harden_surfaces = harden_surfaces,
        canvas = canvas,
        canvas_readback = canvas_readback,
        audio = audio,
        webgl = webgl,
        webgl2 = webgl2,
        vendor = vendor,
        tz = tz,
        tz_offset = tz_offset,
        sw = sw,
        sh = sh,
        dpr = dpr,
        spoof_fonts = spoof_fonts,
        block_clipboard = block_clipboard,
        disable_webrtc = disable_webrtc,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn netscape_bookmarks_roundtrip_preserves_folders_tags_notes_and_escapes() {
        let input = vec![
            NativeBookmark {
                id: "b1".into(),
                title: "Docs & Specs <v1>".into(),
                url: "https://example.org/docs?a=1&b=2".into(),
                folder: "Work & R&D".into(),
                tags: vec!["rust".into(), "android".into()],
                note: "Line1 \"quoted\" & safe".into(),
                created_at_ms: 1_700_000_000_000,
            },
            NativeBookmark {
                id: "b2".into(),
                title: "Top Bookmark".into(),
                url: "https://example.net/home".into(),
                folder: String::new(),
                tags: vec![],
                note: String::new(),
                created_at_ms: 1_700_000_500_000,
            },
        ];

        let _guard = crate::i18n::lock_ui_lang_for_test();
        crate::i18n::set_ui_language("en");
        let html = export_netscape_bookmarks(&input);
        assert!(html.contains("NETSCAPE-Bookmark-file-1"));
        assert!(html.contains("Docs &amp; Specs &lt;v1&gt;"));
        assert!(html.contains("ADD_DATE=\"1700000000\""));

        let parsed = import_netscape_bookmarks(&html);
        assert_eq!(parsed.len(), 2);
        let docs = parsed.iter().find(|b| b.url == "https://example.org/docs?a=1&b=2").unwrap();
        let home = parsed.iter().find(|b| b.url == "https://example.net/home").unwrap();
        assert_eq!(docs.title, "Docs & Specs <v1>");
        assert_eq!(docs.folder, "Work & R&D");
        assert_eq!(docs.tags, vec!["rust", "android"]);
        assert_eq!(docs.note, "Line1 \"quoted\" & safe");
        assert!(docs.created_at_ms > 0);
        assert_eq!(home.folder, "General");
    }

    #[test]
    fn import_skips_malformed_anchors_and_assigns_default_folder() {
        let _guard = crate::i18n::lock_ui_lang_for_test();
        crate::i18n::set_ui_language("en");
        let html = r#"<!DOCTYPE NETSCAPE-Bookmark-file-1>
        <DL>
          <DT><A HREF="unclosed>Broken</A>
          <DT><A DATA-LINK="missing">Skipped</A>
          <DT><A HREF="https://valid.example.org/page">Valid Page</A>
        </DL>"#;
        let parsed = import_netscape_bookmarks(html);
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].url, "https://valid.example.org/page");
        assert_eq!(parsed[0].title, "Valid Page");
        assert_eq!(parsed[0].folder, "Imported");
        crate::i18n::set_ui_language("ru");
        assert_eq!(import_netscape_bookmarks(html)[0].folder, "Импорт");
        crate::i18n::set_ui_language("en");
    }

    #[test]
    fn anti_fingerprint_script_embeds_custom_policy_and_incognito_flags() {
        let policy = FingerprintPolicy {
            custom_user_agent: "MBrowser/Test".into(),
            accept_language: "ru-RU,ru".into(),
            canvas_noise: true,
            audio_context_noise: true,
            webgl_spoof: true,
            webgl_vendor: "MockVendor".into(),
            webrtc_policy: "disable".into(),
            hardware_concurrency: 6,
            device_memory_gb: 8,
            send_dnt: true,
            send_gpc: true,
            timezone_override: "Europe/Moscow".into(),
            screen_width_override: 1440,
            screen_height_override: 3200,
            device_pixel_ratio_override: 3.0,
            spoof_fonts: true,
            platform_override: "Linux armv8l".into(),
            spoof_webgl2: true,
            spoof_canvas_readback: true,
            block_clipboard_read: true,
            ..Default::default()
        };

        let script = build_anti_fingerprint_script(&policy, true);
        assert!(script.contains("MBrowser/Test"));
        assert!(script.contains("MockVendor"));
        assert!(script.contains("Europe/Moscow"));
        assert!(script.contains("RTCPeerConnection"));
        assert!(script.contains("navigator.clipboard"));
    }
}
