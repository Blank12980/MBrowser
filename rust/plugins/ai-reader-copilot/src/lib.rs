use mbrowser_plugin_sdk::{
    export_plugin, AiPromptHookDecision, AiPromptHookEvent, AiResponseHookDecision,
    AiResponseHookEvent, AiToolCallEvent, AiToolCallResult, DocumentHookDecision,
    DocumentHookEvent, MBrowserPlugin, PluginAiToolDecl, PluginCapability, PluginContext,
    PluginHookKind, PluginManifest, PluginMenuItemDto, PluginSettingField, PluginSettingKind,
    SettingsChangedEvent, TranslationBlockItem, TranslationHookDecision, TranslationHookEvent,
    UiActionEvent, UiActionResult, UiContributionSnapshot, UiRenderRequest, PLUGIN_API_VERSION,
};
use serde_json::json;

pub const PLUGIN_ID: &str = "app.mbrowser.plugin.ai-reader-copilot";

#[derive(Default)]
pub struct AiReaderCopilotPlugin;

impl AiReaderCopilotPlugin {
    fn parse_glossary(raw: &str) -> Vec<(String, String)> {
        raw.lines()
            .filter_map(|line| {
                let (k, v) = line.split_once('=')?;
                let key = k.trim();
                let val = v.trim();
                (!key.is_empty() && !val.is_empty() && key != val)
                    .then(|| (key.to_string(), val.to_string()))
            })
            .collect()
    }

    fn apply_glossary(text: &str, rules: &[(String, String)]) -> (String, usize) {
        if rules.is_empty() || text.is_empty() {
            return (text.to_string(), 0);
        }
        // Single-pass left-to-right scan so replacements never cascade into subsequent rules.
        let mut out = String::with_capacity(text.len());
        let mut hits = 0usize;
        let mut pos = 0usize;
        while pos < text.len() {
            let tail = &text[pos..];
            if let Some((src, dst)) = rules
                .iter()
                .filter(|(src, _)| tail.starts_with(src.as_str()))
                .max_by_key(|(src, _)| src.len())
            {
                out.push_str(dst);
                pos += src.len();
                hits += 1;
            } else if let Some(ch) = tail.chars().next() {
                out.push(ch);
                pos += ch.len_utf8();
            } else {
                break;
            }
        }
        (out, hits)
    }

    fn analyze_text(text: &str) -> serde_json::Value {
        let words = text.split_whitespace().count();
        let chars = text.chars().count();
        let sentences = text
            .chars()
            .filter(|c| matches!(*c, '.' | '!' | '?'))
            .count()
            .max(usize::from(words > 0));
        let reading_minutes = ((words as f64) / 200.0).ceil().max(f64::from(u8::from(words > 0)));
        json!({
            "words": words,
            "chars": chars,
            "sentences": sentences,
            "estimatedReadingMinutes": reading_minutes as u64,
        })
    }
}

impl MBrowserPlugin for AiReaderCopilotPlugin {
    fn manifest(&self) -> PluginManifest {
        PluginManifest {
            id: PLUGIN_ID.into(),
            name: "AI & Reader Copilot".into(),
            version: "1.0.0".into(),
            api_version: PLUGIN_API_VERSION,
            author: "MBrowser Team".into(),
            description: "Adds custom AI system instructions, exposes a text analyzer AI tool, and applies a custom glossary to webpage translations and Reader/Book text.".into(),
            description_ru: "Добавляет системные инструкции для ИИ, инструмент анализа текста для агента и пользовательский глоссарий для перевода страниц, режима чтения и книг.".into(),
            homepage: "https://github.com/Blank12980/MBrowser".into(),
            min_mbrowser_version: "1.4.4".into(),
            default_priority: 100,
            capabilities: vec![
                PluginCapability::AiHooks,
                PluginCapability::AiTools,
                PluginCapability::TranslationHooks,
                PluginCapability::DocumentsHooks,
                PluginCapability::UiMenu,
                PluginCapability::UiSettings,
                PluginCapability::StorageKv,
            ],
            hooks: vec![
                PluginHookKind::AiPrompt,
                PluginHookKind::AiResponse,
                PluginHookKind::AiToolCall,
                PluginHookKind::TranslateBlocks,
                PluginHookKind::DocumentText,
                PluginHookKind::UiRender,
                PluginHookKind::UiAction,
                PluginHookKind::SettingsChanged,
            ],
            settings_schema: vec![
                PluginSettingField {
                    key: "system_instruction".into(),
                    label: "Extra AI instruction".into(),
                    label_ru: "Доп. инструкция для ИИ".into(),
                    description: "Appended to assistant system prompt.".into(),
                    description_ru: "Добавляется к системному промпту ассистента.".into(),
                    kind: PluginSettingKind::MultilineText,
                    default_value: json!("Be concise and highlight key takeaways in bullet points."),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "response_footer".into(),
                    label: "Optional AI response note".into(),
                    label_ru: "Подпись к ответу ИИ".into(),
                    description: "Optional footer appended to assistant replies.".into(),
                    description_ru: "Необязательная заметка в конце ответа ассистента.".into(),
                    kind: PluginSettingKind::Text,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
                PluginSettingField {
                    key: "glossary".into(),
                    label: "Translation & Reader glossary".into(),
                    label_ru: "Глоссарий перевода и читалки".into(),
                    description: "One rule per line: source=replacement".into(),
                    description_ru: "Одно правило на строку: исходное=замена".into(),
                    kind: PluginSettingKind::MultilineText,
                    default_value: json!(""),
                    options: Vec::new(),
                    min: None,
                    max: None,
                },
            ],
            ai_tools: vec![PluginAiToolDecl {
                name: "text_analyzer".into(),
                description: "Computes word count, character count, sentence count, and reading time for a text snippet.".into(),
                parameters_schema: json!({
                    "type": "object",
                    "properties": {
                        "text": { "type": "string", "description": "Text to analyze" }
                    },
                    "required": ["text"],
                    "additionalProperties": false
                }),
            }],
            memory_limit_mb: Some(8),
            fuel_limit: Some(3_000_000),
        }
    }

    fn on_ai_prompt(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiPromptHookEvent,
    ) -> AiPromptHookDecision {
        let instruction = ctx.setting_str("system_instruction", "").trim().to_string();
        if instruction.is_empty() {
            return AiPromptHookDecision::default();
        }
        ctx.kv_inc_u64("prompts_tuned");
        ctx.log_info(&format!("Tuned AI prompt (mode={})", event.mode));
        AiPromptHookDecision {
            system_addendum: Some(instruction),
            ..Default::default()
        }
    }

    fn on_ai_response(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiResponseHookEvent,
    ) -> AiResponseHookDecision {
        let raw_footer = ctx.setting_str("response_footer", "");
        let footer: String = raw_footer
            .chars()
            .filter(|c| !matches!(*c, '\r' | '\n' | '\0'))
            .map(|c| if matches!(c, '*' | '_' | '[' | ']' | '`' | '<' | '>') { ' ' } else { c })
            .collect();
        let trimmed = footer.trim();
        if trimmed.is_empty() {
            return AiResponseHookDecision::default();
        }
        AiResponseHookDecision {
            answer_override: Some(format!("{}\n\n{trimmed}", event.answer_text)),
            ..Default::default()
        }
    }

    fn on_ai_tool_call(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &AiToolCallEvent,
    ) -> AiToolCallResult {
        if event.tool_name != "text_analyzer" {
            return AiToolCallResult {
                ok: false,
                output: String::new(),
                error: Some(format!("Unknown tool: {}", event.tool_name)),
                commands: Vec::new(),
            };
        }
        let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&event.arguments_json) else {
            return AiToolCallResult {
                ok: false,
                output: String::new(),
                error: Some("Invalid JSON arguments".into()),
                commands: Vec::new(),
            };
        };
        let Some(text) = parsed.get("text").and_then(|v| v.as_str()) else {
            return AiToolCallResult {
                ok: false,
                output: String::new(),
                error: Some("Missing required 'text' argument".into()),
                commands: Vec::new(),
            };
        };
        ctx.kv_inc_u64("tool_calls");
        AiToolCallResult {
            ok: true,
            output: Self::analyze_text(text).to_string(),
            error: None,
            commands: Vec::new(),
        }
    }

    fn on_translate_blocks(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &TranslationHookEvent,
    ) -> TranslationHookDecision {
        let rules = Self::parse_glossary(&ctx.setting_str("glossary", ""));
        if rules.is_empty() {
            return TranslationHookDecision {
                blocks: event.blocks.clone(),
                skip_engine: false,
            };
        }
        let mut total_hits = 0usize;
        let blocks: Vec<TranslationBlockItem> = event
            .blocks
            .iter()
            .map(|b| {
                let (next_text, hits) = Self::apply_glossary(&b.text, &rules);
                total_hits += hits;
                TranslationBlockItem {
                    id: b.id.clone(),
                    text: next_text,
                }
            })
            .collect();
        if total_hits > 0 {
            ctx.kv_inc_u64("glossary_hits");
        }
        TranslationHookDecision {
            blocks,
            skip_engine: false,
        }
    }

    fn on_document_text(
        &mut self,
        ctx: &PluginContext<'_>,
        event: &DocumentHookEvent,
    ) -> DocumentHookDecision {
        let rules = Self::parse_glossary(&ctx.setting_str("glossary", ""));
        if rules.is_empty() {
            return DocumentHookDecision::default();
        }
        let (next_text, hits) = Self::apply_glossary(&event.text, &rules);
        if hits == 0 {
            return DocumentHookDecision::default();
        }
        ctx.kv_inc_u64("glossary_hits");
        DocumentHookDecision {
            text_override: Some(next_text),
            title_override: None,
        }
    }

    fn on_ui_render(
        &mut self,
        ctx: &PluginContext<'_>,
        _event: &UiRenderRequest,
    ) -> UiContributionSnapshot {
        let tuned = ctx.kv_get_u64("prompts_tuned");
        let calls = ctx.kv_get_u64("tool_calls");
        UiContributionSnapshot {
            menu_items: vec![PluginMenuItemDto {
                plugin_id: PLUGIN_ID.into(),
                action_id: "show_stats".into(),
                label: "Copilot stats".into(),
                label_ru: "Статистика Copilot".into(),
                subtitle: format!("Prompts: {tuned} · Tool calls: {calls}"),
                subtitle_ru: format!("Промптов: {tuned} · Вызовов: {calls}"),
                icon: "agent".into(),
                badge: "AI".into(),
            }],
            widgets: Vec::new(),
            theme_override: None,
            extra_cosmetic_css: String::new(),
            proxy_rules: Vec::new(),
        }
    }

    fn on_ui_action(&mut self, ctx: &PluginContext<'_>, event: &UiActionEvent) -> UiActionResult {
        if event.action_id == "show_stats" {
            let tuned = ctx.kv_get_u64("prompts_tuned");
            let calls = ctx.kv_get_u64("tool_calls");
            let hits = ctx.kv_get_u64("glossary_hits");
            return UiActionResult {
                toast: Some(format!(
                    "AI Copilot: {tuned} prompts, {calls} tool calls, {hits} glossary hits"
                )),
                toast_tone: "neutral".into(),
                commands: Vec::new(),
                dom_patch: None,
                refresh_ui: false,
            };
        }
        UiActionResult::default()
    }

    fn on_settings_changed(&mut self, ctx: &PluginContext<'_>, _event: &SettingsChangedEvent) {
        ctx.log_info("AI & Reader Copilot settings updated");
    }
}

export_plugin!(AiReaderCopilotPlugin);

#[cfg(test)]
mod tests {
    use super::*;
    use mbrowser_plugin_sdk::{HostApi, HttpFetchRequest, HttpFetchResponse};
    use std::cell::RefCell;
    use std::collections::BTreeMap;

    #[derive(Default)]
    struct TestHost {
        kv: RefCell<BTreeMap<String, String>>,
        settings: BTreeMap<String, serde_json::Value>,
        logs: RefCell<Vec<(String, String)>>,
    }

    impl HostApi for TestHost {
        fn kv_get(&self, key: &str) -> Option<String> {
            self.kv.borrow().get(key).cloned()
        }
        fn kv_set(&self, key: &str, value: &str) -> bool {
            self.kv.borrow_mut().insert(key.into(), value.into());
            true
        }
        fn kv_delete(&self, key: &str) -> bool {
            self.kv.borrow_mut().remove(key).is_some()
        }
        fn kv_list(&self, prefix: &str) -> Vec<String> {
            self.kv.borrow().keys().filter(|k| k.starts_with(prefix)).cloned().collect()
        }
        fn setting_value(&self, key: &str) -> Option<serde_json::Value> {
            self.settings.get(key).cloned()
        }
        fn log(&self, level: &str, message: &str) {
            self.logs.borrow_mut().push((level.into(), message.into()));
        }
        fn now_ms(&self) -> i64 {
            1_700_000_000_000
        }
        fn http_fetch(&self, _req: &HttpFetchRequest) -> HttpFetchResponse {
            HttpFetchResponse::default()
        }
        fn browser_query(&self, _query: &str, _arg_json: &str) -> Option<serde_json::Value> {
            None
        }
    }

    #[test]
    fn manifest_glossary_single_pass_and_text_analyzer() {
        let plugin = AiReaderCopilotPlugin;
        assert_eq!(plugin.manifest().id, PLUGIN_ID);

        let rules = AiReaderCopilotPlugin::parse_glossary("foo=bar\nbar=baz\nsame=same\n=empty\nno_equals\nRust Lang=Язык Rust");
        assert_eq!(rules.len(), 3);
        let (out, hits) = AiReaderCopilotPlugin::apply_glossary("foo and bar in Rust Lang", &rules);
        assert_eq!(out, "bar and baz in Язык Rust");
        assert_eq!(hits, 3);
        assert_eq!(AiReaderCopilotPlugin::apply_glossary("", &rules), ("".into(), 0));

        let empty_stats = AiReaderCopilotPlugin::analyze_text("");
        assert_eq!(empty_stats["words"], 0);
        assert_eq!(empty_stats["sentences"], 0);
        assert_eq!(empty_stats["estimatedReadingMinutes"], 0);

        let stats = AiReaderCopilotPlugin::analyze_text("Hello world! Second sentence.");
        assert_eq!(stats["words"], 4);
        assert_eq!(stats["sentences"], 2);
        assert_eq!(stats["estimatedReadingMinutes"], 1);
    }

    #[test]
    fn ai_translation_document_and_ui_hooks() {
        let mut plugin = AiReaderCopilotPlugin;
        let host = TestHost {
            settings: BTreeMap::from([
                ("system_instruction".into(), json!("Use bullets.")),
                ("response_footer".into(), json!("Line1\n*bold* <tag>")),
                ("glossary".into(), json!("MBrowser=МБраузер")),
            ]),
            ..Default::default()
        };
        let ctx = PluginContext::new(&host);

        let tuned = plugin.on_ai_prompt(&ctx, &AiPromptHookEvent { mode: "chat".into(), ..Default::default() });
        assert_eq!(tuned.system_addendum.as_deref(), Some("Use bullets."));
        assert_eq!(ctx.kv_get_u64("prompts_tuned"), 1);

        let resp = plugin.on_ai_response(&ctx, &AiResponseHookEvent { answer_text: "Answer".into(), ..Default::default() });
        let ans = resp.answer_override.unwrap();
        assert!(ans.starts_with("Answer\n\n"));
        assert!(!ans.contains('*') && !ans.contains('<') && !ans.contains('>'));

        assert!(!plugin.on_ai_tool_call(&ctx, &AiToolCallEvent { tool_name: "other".into(), ..Default::default() }).ok);
        assert!(!plugin.on_ai_tool_call(&ctx, &AiToolCallEvent { tool_name: "text_analyzer".into(), arguments_json: "{bad".into(), ..Default::default() }).ok);
        assert!(!plugin.on_ai_tool_call(&ctx, &AiToolCallEvent { tool_name: "text_analyzer".into(), arguments_json: "{}".into(), ..Default::default() }).ok);
        let tool_ok = plugin.on_ai_tool_call(&ctx, &AiToolCallEvent {
            tool_name: "text_analyzer".into(),
            arguments_json: r#"{"text":"One two."}"#.into(),
            ..Default::default()
        });
        assert!(tool_ok.ok);
        assert!(tool_ok.output.contains("\"words\":2"));

        let tr = plugin.on_translate_blocks(&ctx, &TranslationHookEvent {
            blocks: vec![TranslationBlockItem { id: "1".into(), text: "Try MBrowser today".into() }],
            ..Default::default()
        });
        assert_eq!(tr.blocks[0].text, "Try МБраузер today");

        let doc = plugin.on_document_text(&ctx, &DocumentHookEvent { text: "About MBrowser".into(), ..Default::default() });
        assert_eq!(doc.text_override.as_deref(), Some("About МБраузер"));
        assert_eq!(plugin.on_document_text(&ctx, &DocumentHookEvent { text: "No match".into(), ..Default::default() }).text_override, None);

        let snap = plugin.on_ui_render(&ctx, &UiRenderRequest::default());
        assert_eq!(snap.menu_items.len(), 1);
        assert!(snap.menu_items[0].subtitle.contains("Prompts: 1"));

        let toast = plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "show_stats".into(), ..Default::default() }).toast.unwrap();
        assert!(toast.contains("1 prompts, 1 tool calls, 2 glossary hits"));
        assert!(plugin.on_ui_action(&ctx, &UiActionEvent { action_id: "other".into(), ..Default::default() }).toast.is_none());

        let empty_host = TestHost::default();
        let empty_ctx = PluginContext::new(&empty_host);
        assert_eq!(plugin.on_ai_prompt(&empty_ctx, &AiPromptHookEvent::default()).system_addendum, None);
        assert_eq!(plugin.on_ai_response(&empty_ctx, &AiResponseHookEvent::default()).answer_override, None);
        assert_eq!(plugin.on_document_text(&empty_ctx, &DocumentHookEvent { text: "abc".into(), ..Default::default() }).text_override, None);
        assert_eq!(plugin.on_translate_blocks(&empty_ctx, &TranslationHookEvent {
            blocks: vec![TranslationBlockItem { id: "1".into(), text: "abc".into() }],
            ..Default::default()
        }).blocks[0].text, "abc");

        plugin.on_settings_changed(&ctx, &SettingsChangedEvent::default());
        assert!(host.logs.borrow().iter().any(|(_, m)| m.contains("updated")));
    }
}
