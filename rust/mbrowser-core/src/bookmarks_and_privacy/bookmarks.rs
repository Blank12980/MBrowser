use serde::{Deserialize, Serialize};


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

#[derive(Debug, Clone, PartialEq, Eq)]
enum HtmlToken {
    Tag {
        name: String,
        closing: bool,
        raw_attrs: String,
    },
    Text(String),
}

fn escape_html(input: &str) -> String {
    input
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

fn decode_html_entity(entity: &str) -> Option<String> {
    if let Some(hex) = entity
        .strip_prefix("#x")
        .or_else(|| entity.strip_prefix("#X"))
    {
        let code = u32::from_str_radix(hex, 16).ok()?;
        return char::from_u32(code).map(|c| c.to_string());
    }
    if let Some(dec) = entity.strip_prefix('#') {
        let code = dec.parse::<u32>().ok()?;
        return char::from_u32(code).map(|c| c.to_string());
    }
    let s = match entity {
        "amp" => "&",
        "lt" => "<",
        "gt" => ">",
        "quot" => "\"",
        "apos" => "'",
        "nbsp" => "\u{00A0}",
        "ndash" => "\u{2013}",
        "mdash" => "\u{2014}",
        "hellip" => "\u{2026}",
        "laquo" => "\u{00AB}",
        "raquo" => "\u{00BB}",
        "copy" => "\u{00A9}",
        "reg" => "\u{00AE}",
        "trade" => "\u{2122}",
        "ldquo" => "\u{201C}",
        "rdquo" => "\u{201D}",
        "lsquo" => "\u{2018}",
        "rsquo" => "\u{2019}",
        _ => return None,
    };
    Some(s.to_string())
}

fn unescape_html(input: &str) -> String {
    if !input.contains('&') {
        return input.to_string();
    }
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        let after_amp = &rest[amp + 1..];
        let mut max_scan = after_amp.len().min(12);
        while max_scan > 0 && !after_amp.is_char_boundary(max_scan) {
            max_scan -= 1;
        }
        if let Some(semi) = after_amp[..max_scan].find(';') {
            let entity = &after_amp[..semi];
            if let Some(decoded) = decode_html_entity(entity) {
                out.push_str(&decoded);
                rest = &after_amp[semi + 1..];
                continue;
            }
        }
        out.push('&');
        rest = after_amp;
    }
    out.push_str(rest);
    out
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

pub(super) fn is_safe_bookmark_url(url: &str) -> bool {
    let trimmed = url.trim();
    if trimmed.is_empty() || trimmed.len() > 4096 || trimmed.chars().any(char::is_control) {
        return false;
    }
    let Ok(parsed) = url::Url::parse(trimmed) else {
        return false;
    };
    matches!(parsed.scheme(), "http" | "https") && parsed.host_str().is_some_and(|h| !h.is_empty())
}

const MAX_BOOKMARK_HTML_BYTES: usize = 8 * 1024 * 1024;
const MAX_BOOKMARK_TOKENS: usize = 200_000;

fn find_tag_end(bytes: &[u8], start_after_lt: usize) -> usize {
    let mut i = start_after_lt;
    let mut quote: Option<u8> = None;
    let mut first_gt_in_quote: Option<usize> = None;
    while i < bytes.len() {
        let b = bytes[i];
        match quote {
            Some(q) => {
                if b == q {
                    quote = None;
                    first_gt_in_quote = None;
                } else if b == b'>' && first_gt_in_quote.is_none() {
                    first_gt_in_quote = Some(i);
                } else if b == b'\n' || b == b'\r' || b == b'<' {
                    if let Some(gt) = first_gt_in_quote {
                        return gt;
                    }
                    quote = None;
                    first_gt_in_quote = None;
                    continue;
                }
            }
            None => {
                if b == b'>' {
                    return i;
                }
                if b == b'"' || b == b'\'' {
                    quote = Some(b);
                    first_gt_in_quote = None;
                }
            }
        }
        i += 1;
    }
    first_gt_in_quote.unwrap_or(bytes.len())
}

fn tokenize_bookmark_html(html: &str) -> Vec<HtmlToken> {
    let capped = if html.len() > MAX_BOOKMARK_HTML_BYTES {
        let mut end = MAX_BOOKMARK_HTML_BYTES;
        while end > 0 && !html.is_char_boundary(end) {
            end -= 1;
        }
        &html[..end]
    } else {
        html
    };
    let mut tokens = Vec::new();
    let bytes = capped.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() && tokens.len() < MAX_BOOKMARK_TOKENS {
        if bytes[i] == b'<' {
            if capped[i..].starts_with("<!--") {
                if let Some(end_rel) = capped[i + 4..].find("-->") {
                    i += 4 + end_rel + 3;
                    continue;
                }
                break;
            }
            let end = find_tag_end(bytes, i + 1);
            if end >= bytes.len() {
                break;
            }
            let inside = capped[i + 1..end].trim();
            i = end + 1;
            if inside.is_empty() || inside.starts_with('!') || inside.starts_with('?') {
                continue;
            }
            let (closing, rest) = if let Some(stripped) = inside.strip_prefix('/') {
                (true, stripped.trim_start())
            } else {
                (false, inside)
            };
            // Only strip a trailing self-closing '/' when separated by whitespace so unquoted URLs keep trailing '/'.
            let rest = rest.trim_end();
            let rest = if let Some(before_slash) = rest.strip_suffix('/') {
                if before_slash.ends_with(|c: char| c.is_ascii_whitespace()) {
                    before_slash.trim_end()
                } else {
                    rest
                }
            } else {
                rest
            };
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
            let next_lt = capped[i..].find('<').map_or(bytes.len(), |rel| i + rel);
            if next_lt > i {
                tokens.push(HtmlToken::Text(capped[i..next_lt].to_string()));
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

static IMPORT_ID_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);

/// Netscape HTML bookmark importer restoring folders, titles, tags, dates, and multi-line DD notes.
pub fn import_netscape_bookmarks(html: &str) -> Vec<NativeBookmark> {
    let mut results: Vec<NativeBookmark> = Vec::new();
    let default_folder = crate::i18n::tr("Imported", "Импорт").to_string();
    let mut folder_stack: Vec<Option<String>> = Vec::new();
    let mut pending_folder: Option<String> = None;
    let import_batch_id = IMPORT_ID_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let import_ts = crate::utc_time::now_millis();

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
                        // An <A> without an intervening <DL> resets any stale <H3> folder header.
                        pending_folder = None;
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
                            let folder = folder_stack
                                .iter()
                                .rev()
                                .flatten()
                                .next()
                                .map(String::as_str)
                                .unwrap_or(&default_folder)
                                .to_string();
                            results.push(NativeBookmark {
                                id: format!("bm-imp-{import_ts}-{import_batch_id}-{}", results.len() + 1),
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
                    (false, "BR") if capturing_dd => {
                        dd_buf.push('\n');
                    }
                    _ => {}
                }
            }
        }
    }

    flush_dd_note(&mut results, &mut dd_buf, &mut capturing_dd);
    results
}
