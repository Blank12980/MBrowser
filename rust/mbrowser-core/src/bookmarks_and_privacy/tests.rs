use super::bookmarks::is_safe_bookmark_url;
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
    type BookmarkFields<'a> = (&'a str, &'a str, &'a str, &'a [String], &'a str, i64);
    fn strip_ids(items: &[NativeBookmark]) -> Vec<BookmarkFields<'_>> {
        items
            .iter()
            .map(|b| (b.title.as_str(), b.url.as_str(), b.folder.as_str(), b.tags.as_slice(), b.note.as_str(), b.created_at_ms))
            .collect()
    }
    assert_eq!(strip_ids(&p_multi), strip_ids(&p_min));
    assert_eq!(strip_ids(&p_multi), strip_ids(&p_single));
    assert_ne!(p_multi[0].id, p_min[0].id);
    assert_ne!(p_min[0].id, p_single[0].id);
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

#[test]
fn wave1_b71_to_b76_b83_b85_regressions() {
    // B72, B75, B85: defaults do not force non-incognito hw/mem/lang; distinct WebGL vendor/renderer; reject non-finite DPR
    let defaults = FingerprintPolicy {
        device_pixel_ratio_override: f64::INFINITY,
        webgl_spoof: true,
        ..Default::default()
    };
    let js_norm = build_anti_fingerprint_script(&defaults, false);
    assert!(js_norm.contains("if (0 > 0)"));
    assert!(js_norm.contains("\"Generic GPU\""));
    assert!(js_norm.contains("\"Generic Renderer\""));
    assert!(!js_norm.contains("ru-RU"));

    // B73: font shorthand regex is not anchored strictly at start
    let js_inc = build_anti_fingerprint_script(&defaults, true);
    assert!(!js_inc.contains("const allowed = /^(sans-serif"));
    // B74: idempotent audio WeakSet + copyFromChannel + non-mutating canvas clone
    assert!(js_inc.contains("cloneCanvasWithNoise"));
    assert!(js_inc.contains("noisedBuffers = new WeakSet()"));
    assert!(js_inc.contains("copyFromChannel"));
    // B71: DST-aware Intl hook + Date toString/toTimeString
    assert!(js_inc.contains("explicitTimeZones"));
    assert!(js_inc.contains("Date.prototype.toTimeString"));

    // B76 & B83: HTML entities, trailing '/' on unquoted URLs, stale pending_folder reset, linear tag scan
    let html = r#"<DL><H3>Orphan</H3><DT><A HREF=https://example.org/dir/>&ldquo;&#x27;Hi&#33;&rdquo;&nbsp;&mdash;</A></DL>"#;
    let parsed = import_netscape_bookmarks(html);
    assert_eq!(parsed.len(), 1);
    assert_eq!(parsed[0].url, "https://example.org/dir/");
    assert!(parsed[0].title.contains("\u{201C}'Hi!\u{201D}"), "got: {:?}", parsed[0].title);
    assert!(parsed[0].title.contains('\u{2014}'));
    assert_ne!(parsed[0].folder, "Orphan");
    assert!(!is_safe_bookmark_url("http://"));
    assert!(!is_safe_bookmark_url("https://example.org/\r\nfoo"));
}

#[test]
fn export_and_import_edge_cases_empty_and_escaped_folders() {
    assert!(import_netscape_bookmarks("").is_empty());
    let items = vec![NativeBookmark {
        id: "1".into(),
        title: "Tom & Jerry <\"Show\">".into(),
        url: "https://example.org/watch?a=1&b=2".into(),
        folder: "Media & TV".into(),
        tags: vec!["fun".into(), "classic".into()],
        note: "Line 1 & <tag>".into(),
        created_at_ms: 1_700_000_000_000,
    }];
    let html = export_netscape_bookmarks(&items);
    let roundtrip = import_netscape_bookmarks(&html);
    assert_eq!(roundtrip.len(), 1);
    assert_eq!(roundtrip[0].title, "Tom & Jerry <\"Show\">");
    assert_eq!(roundtrip[0].url, "https://example.org/watch?a=1&b=2");
    assert_eq!(roundtrip[0].folder, "Media & TV");
    assert_eq!(roundtrip[0].tags, vec!["fun", "classic"]);
}
