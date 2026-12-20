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

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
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
        .replace("&#39;", "'")
        .replace("&apos;", "'")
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

#[derive(Debug, Clone, PartialEq, Eq)]
enum HtmlToken {
    Tag {
        name: String,
        closing: bool,
        raw_attrs: String,
    },
    Text(String),
}

fn find_tag_end(bytes: &[u8], start_after_lt: usize) -> usize {
    let mut i = start_after_lt;
    let mut quote: Option<u8> = None;
    while i < bytes.len() {
        let b = bytes[i];
        match quote {
            Some(q) => {
                if b == q {
                    quote = None;
                } else if b == b'\n' || b == b'\r' || b == b'<' {
                    // Unclosed quote before newline/next tag: rewind search without quote mode.
                    quote = None;
                    continue;
                }
            }
            None => {
                if b == b'>' {
                    return i;
                }
                if b == b'"' || b == b'\'' {
                    // Only enter quote mode if matching quote exists before `<` or newline.
                    let rest = &bytes[i + 1..];
                    let has_match = rest
                        .iter()
                        .take_while(|&&ch| ch != b'\n' && ch != b'\r' && ch != b'<')
                        .any(|&ch| ch == b);
                    if has_match {
                        quote = Some(b);
                    }
                }
            }
        }
        i += 1;
    }
    bytes.len()
}

fn tokenize_bookmark_html(html: &str) -> Vec<HtmlToken> {
    let mut tokens = Vec::new();
    let bytes = html.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'<' {
            if html[i..].starts_with("<!--") {
                if let Some(end_rel) = html[i + 4..].find("-->") {
                    i += 4 + end_rel + 3;
                    continue;
                }
                break;
            }
            let end = find_tag_end(bytes, i + 1);
            if end >= bytes.len() {
                break;
            }
            let inside = html[i + 1..end].trim();
            i = end + 1;
            if inside.is_empty() || inside.starts_with('!') || inside.starts_with('?') {
                continue;
            }
            let (closing, rest) = if let Some(stripped) = inside.strip_prefix('/') {
                (true, stripped.trim_start())
            } else {
                (false, inside)
            };
            let rest = rest.trim_end_matches('/').trim_end();
            let name_end = rest
                .find(|ch: char| ch.is_ascii_whitespace())
                .unwrap_or(rest.len());
            let name = rest[..name_end].to_ascii_uppercase();
            if name.is_empty() {
                continue;
            }
            let raw_attrs = rest[name_end..].trim().to_string();
            tokens.push(HtmlToken::Tag {
                name,
                closing,
                raw_attrs,
            });
        } else {
            let next_lt = html[i..].find('<').map_or(bytes.len(), |rel| i + rel);
            if next_lt > i {
                tokens.push(HtmlToken::Text(html[i..next_lt].to_string()));
            }
            i = next_lt;
        }
    }
    tokens
}

fn parse_tag_attr(raw_attrs: &str, target_name: &str) -> Option<String> {
    let bytes = raw_attrs.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= bytes.len() {
            break;
        }
        let name_start = i;
        while i < bytes.len() && !bytes[i].is_ascii_whitespace() && bytes[i] != b'=' {
            i += 1;
        }
        let attr_name = &raw_attrs[name_start..i];
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        let value = if i < bytes.len() && bytes[i] == b'=' {
            i += 1;
            while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            if i >= bytes.len() {
                None
            } else if bytes[i] == b'"' || bytes[i] == b'\'' {
                let q = bytes[i];
                i += 1;
                let val_start = i;
                while i < bytes.len() && bytes[i] != q {
                    i += 1;
                }
                if i < bytes.len() {
                    let v = &raw_attrs[val_start..i];
                    i += 1;
                    Some(v)
                } else {
                    None
                }
            } else {
                let val_start = i;
                while i < bytes.len() && !bytes[i].is_ascii_whitespace() {
                    i += 1;
                }
                Some(&raw_attrs[val_start..i])
            }
        } else {
            Some("")
        };
        if attr_name.eq_ignore_ascii_case(target_name) {
            return value.map(unescape_html);
        }
    }
    None
}

fn parse_add_date_ms(raw: Option<String>) -> i64 {
    let parsed = raw
        .as_deref()
        .map(str::trim)
        .and_then(|s| s.parse::<i64>().ok());
    match parsed {
        Some(val) if val > 0 && val < 100_000_000_000 => val.saturating_mul(1000),
        Some(val) if (100_000_000_000..=99_999_999_999_999).contains(&val) => val,
        _ => crate::utc_time::now_millis(),
    }
}

fn flush_dd_note(results: &mut [NativeBookmark], dd_buf: &mut String, capturing_dd: &mut bool) {
    if !*capturing_dd {
        return;
    }
    *capturing_dd = false;
    let normalized = dd_buf.replace("\r\n", "\n").replace('\r', "\n");
    let trimmed = normalized.trim();
    if let Some(last) = results.last_mut() {
        last.note = unescape_html(trimmed);
    }
    dd_buf.clear();
}

/// Netscape HTML bookmark importer restoring folders, titles, tags, dates, and multi-line DD notes.
pub fn import_netscape_bookmarks(html: &str) -> Vec<NativeBookmark> {
    let mut results: Vec<NativeBookmark> = Vec::new();
    let default_folder = crate::i18n::tr("Imported", "Импорт").to_string();
    let mut folder_stack: Vec<Option<String>> = Vec::new();
    let mut pending_folder: Option<String> = None;

    let mut capturing_h3 = false;
    let mut h3_buf = String::new();
    let mut pending_anchor: Option<(String, Vec<String>, i64)> = None;
    let mut anchor_buf = String::new();
    let mut capturing_dd = false;
    let mut dd_buf = String::new();
    let mut last_was_bookmark = false;

    for token in tokenize_bookmark_html(html) {
        match token {
            HtmlToken::Text(text) => {
                if capturing_h3 {
                    h3_buf.push_str(&text);
                } else if pending_anchor.is_some() {
                    anchor_buf.push_str(&text);
                } else if capturing_dd {
                    dd_buf.push_str(&text);
                }
            }
            HtmlToken::Tag {
                name,
                closing,
                raw_attrs,
            } => {
                let stops_dd = matches!(
                    name.as_str(),
                    "DT" | "DL" | "H3" | "H1" | "A" | "HR" | "DD"
                );
                if capturing_dd && ((closing && name == "DD") || stops_dd) {
                    flush_dd_note(&mut results, &mut dd_buf, &mut capturing_dd);
                }

                match (closing, name.as_str()) {
                    (false, "H3") => {
                        capturing_h3 = true;
                        h3_buf.clear();
                        pending_anchor = None;
                        anchor_buf.clear();
                        last_was_bookmark = false;
                    }
                    (true, "H3") => {
                        if capturing_h3 {
                            capturing_h3 = false;
                            let folder_name = unescape_html(h3_buf.trim());
                            if !folder_name.is_empty() {
                                pending_folder = Some(folder_name);
                            }
                            h3_buf.clear();
                        }
                        last_was_bookmark = false;
                    }
                    (false, "DL") => {
                        folder_stack.push(pending_folder.take());
                        last_was_bookmark = false;
                    }
                    (true, "DL") => {
                        let _ = folder_stack.pop();
                        pending_folder = None;
                        last_was_bookmark = false;
                    }
                    (false, "HR") => {
                        last_was_bookmark = false;
                    }
                    (false, "A") => {
                        pending_anchor = None;
                        anchor_buf.clear();
                        if let Some(url) = parse_tag_attr(&raw_attrs, "HREF") {
                            if is_safe_bookmark_url(&url) {
                                let tags = parse_tag_attr(&raw_attrs, "TAGS")
                                    .map(|raw| {
                                        raw.split(',')
                                            .map(|s| s.trim().to_string())
                                            .filter(|s| !s.is_empty())
                                            .collect()
                                    })
                                    .unwrap_or_default();
                                let created_at_ms =
                                    parse_add_date_ms(parse_tag_attr(&raw_attrs, "ADD_DATE"));
                                pending_anchor = Some((url, tags, created_at_ms));
                            }
                        }
                    }
                    (true, "A") => {
                        if let Some((url, tags, created_at_ms)) = pending_anchor.take() {
                            let raw_title = unescape_html(anchor_buf.trim());
                            let title = if raw_title.is_empty() {
                                url.clone()
                            } else {
                                raw_title
                            };
                            let folder = pending_folder
                                .as_deref()
                                .or_else(|| {
                                    folder_stack
                                        .iter()
                                        .rev()
                                        .flatten()
                                        .next()
                                        .map(String::as_str)
                                })
                                .unwrap_or(&default_folder)
                                .to_string();
                            results.push(NativeBookmark {
                                id: format!("bm-imp-{}", results.len() + 1),
                                title,
                                url,
                                folder,
                                tags,
                                note: String::new(),
                                created_at_ms,
                            });
                            last_was_bookmark = true;
                        }
                        anchor_buf.clear();
                    }
                    (false, "DD") => {
                        if last_was_bookmark {
                            capturing_dd = true;
                            dd_buf.clear();
                        }
                    }
                    (false, "BR") => {
                        if capturing_dd {
                            dd_buf.push('\n');
                        }
                    }
                    _ => {}
                }
            }
        }
    }

    flush_dd_note(&mut results, &mut dd_buf, &mut capturing_dd);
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
        assert_eq!(docs.created_at_ms, 1_700_000_000_000);
        assert_eq!(home.folder, "General");
    }

    #[test]
    fn netscape_bookmarks_preserve_multiline_notes_dates_nested_folders_and_html_variants() {
        let _guard = crate::i18n::lock_ui_lang_for_test();
        crate::i18n::set_ui_language("en");

        // BUG-015 & BUG-016: multi-line note with blank line & exact ADD_DATE roundtrip.
        let note_text = "first line\n\nsecond line\n  indented <DT>&\"'";
        let input = vec![NativeBookmark {
            id: "b-ml".into(),
            title: "Multi".into(),
            url: "https://example.org/multi".into(),
            folder: "Notes".into(),
            tags: vec![],
            note: note_text.into(),
            created_at_ms: 1_234_567_890_000,
        }];
        let exported = export_netscape_bookmarks(&input);
        let roundtrip = import_netscape_bookmarks(&exported);
        assert_eq!(roundtrip.len(), 1);
        assert_eq!(roundtrip[0].note, note_text);
        assert_eq!(roundtrip[0].created_at_ms, 1_234_567_890_000);

        // BUG-017: nested folders restore parent and root after </DL>.
        let nested_html = r#"<!DOCTYPE NETSCAPE-Bookmark-file-1>
        <DL><p>
          <DT><H3>Books</H3>
          <DD>Folder description should not overwrite bookmark notes
          <DL><p>
            <DT><H3>Fiction</H3>
            <DL><p>
              <DT><A HREF="https://a.example/1" ADD_DATE="1234567890">One</A>
            </DL><p>
            <DT><A HREF="https://a.example/2">Two</A>
          </DL><p>
          <DT><A HREF="https://a.example/3">Three</A>
        </DL><p>"#;
        let nested = import_netscape_bookmarks(nested_html);
        assert_eq!(nested.len(), 3);
        assert_eq!(nested[0].folder, "Fiction");
        assert_eq!(nested[0].created_at_ms, 1_234_567_890_000);
        assert_eq!(nested[1].folder, "Books");
        assert!(nested[1].created_at_ms > 0);
        assert_eq!(nested[2].folder, "Imported");

        // BUG-018: multi-line, minified single-line, and single-quoted variants yield identical entries.
        let multiline = "<DL><p>\n<DT><H3>Tech</H3>\n<DL><p>\n\
            <DT><A HREF=\"https://ex.org/1\" ADD_DATE=\"1700000001\" TAGS=\"a,b\">One</A>\n\
            <DT><A HREF=\"https://ex.org/2\" ADD_DATE=\"1700000002\">Two</A>\n\
            <DT><A HREF=\"https://ex.org/3\" ADD_DATE=\"1700000003\">Three</A>\n\
            </DL><p></DL><p>";
        let minified = multiline.replace('\n', "");
        let single_quoted = "<DL><p>\n<DT><H3>Tech</H3>\n<DL><p>\n\
            <DT><a href='https://ex.org/1' add_date='1700000001' tags='a,b'>One</a>\n\
            <DT><a href='https://ex.org/2' add_date='1700000002'>Two</a>\n\
            <DT><a href='https://ex.org/3' add_date='1700000003'>Three</a>\n\
            </DL><p></DL><p>";
        let p_multi = import_netscape_bookmarks(multiline);
        let p_min = import_netscape_bookmarks(&minified);
        let p_single = import_netscape_bookmarks(single_quoted);
        assert_eq!(p_multi.len(), 3);
        assert_eq!(p_multi, p_min);
        assert_eq!(p_multi, p_single);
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
