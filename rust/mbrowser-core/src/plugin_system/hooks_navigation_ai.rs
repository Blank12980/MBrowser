use super::*;

impl PluginManager {
    pub fn dispatch_before_navigate(&self, event: &NavigationEvent) -> NavigationDecision {
        if !self.has_hook(PluginHookKind::BeforeNavigate) {
            return NavigationDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return NavigationDecision::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::BeforeNavigate, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, granted)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::BeforeNavigate,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if let Ok(mut dec) = serde_json::from_slice::<NavigationDecision>(&raw) {
                dec.commands = filter_commands(&granted, dec.commands);
                if matches!(
                    dec.action,
                    NavigationAction::RewriteUrl | NavigationAction::OpenNewTab
                ) && !dec
                    .url
                    .as_deref()
                    .is_some_and(is_safe_http_redirect)
                {
                    dec.action = NavigationAction::Allow;
                    dec.url = None;
                }
                if dec.action == NavigationAction::OpenNewTab && event.is_incognito {
                    dec.incognito = true;
                }
                if dec.action != NavigationAction::Allow || !dec.commands.is_empty() {
                    return dec;
                }
            }
        }
        NavigationDecision::default()
    }

    pub fn dispatch_page_event(&self, event: &PageLifecycleEvent) -> PageActionBundle {
        if !self.has_hook(PluginHookKind::PageEvent) {
            return PageActionBundle::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return PageActionBundle::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::PageEvent, event.is_incognito);
        let mut merged = PageActionBundle::default();
        for (id, arc) in entries {
            let Some((raw, granted)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::PageEvent, &payload, event.is_incognito)
            else {
                continue;
            };
            if let Ok(mut bundle) = serde_json::from_slice::<PageActionBundle>(&raw) {
                filter_dom_patch(&granted, &mut bundle);
                if !bundle.css.trim().is_empty() {
                    if !merged.css.is_empty() {
                        merged.css.push('\n');
                    }
                    merged.css.push_str(&bundle.css);
                }
                if !bundle.banner.trim().is_empty() {
                    if !merged.banner.is_empty() {
                        merged.banner.push('\n');
                    }
                    merged.banner.push_str(bundle.banner.trim());
                }
                if !bundle.dom_ops_json.trim().is_empty() && bundle.dom_ops_json.trim() != "[]" {
                    merged.dom_ops_json =
                        merge_dom_ops_json(&merged.dom_ops_json, &bundle.dom_ops_json);
                }
                if !bundle.js.trim().is_empty() {
                    if !merged.js.is_empty() {
                        merged.js.push('\n');
                    }
                    merged.js.push_str(&bundle.js);
                    merged.js_owner_plugin_id = Some(id.clone());
                }
                merged.commands.extend(bundle.commands);
            }
        }
        merged
    }

    pub fn dispatch_tab_event(&self, event: &TabEvent) -> CommandsResult {
        if !self.has_hook(PluginHookKind::TabEvent) {
            return CommandsResult::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return CommandsResult::default();
        };
        let entries = self.ordered_eligible_entries(PluginHookKind::TabEvent, event.is_incognito);
        let mut merged = CommandsResult::default();
        for (id, arc) in entries {
            let Some((raw, granted)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::TabEvent, &payload, event.is_incognito)
            else {
                continue;
            };
            if let Ok(res) = serde_json::from_slice::<CommandsResult>(&raw) {
                merged.commands.extend(filter_commands(&granted, res.commands));
            }
        }
        merged
    }

    pub fn dispatch_download_intercept(&self, event: &DownloadEvent) -> DownloadDecision {
        if !self.has_hook(PluginHookKind::DownloadIntercept) {
            return DownloadDecision::default();
        }
        let Ok(payload) = serde_json::to_vec(event) else {
            return DownloadDecision::default();
        };
        let entries =
            self.ordered_eligible_entries(PluginHookKind::DownloadIntercept, event.is_incognito);
        for (id, arc) in entries {
            let Some((raw, _)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::DownloadIntercept,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if let Ok(mut dec) = serde_json::from_slice::<DownloadDecision>(&raw) {
                match dec.action {
                    DownloadAction::Block => return dec,
                    DownloadAction::Modify => {
                        dec.url = dec.url.filter(|u| is_safe_http_redirect(u));
                        dec.filename = dec
                            .filename
                            .and_then(|f| sanitize_download_filename(&f));
                        if dec.url.is_some() || dec.filename.is_some() {
                            return dec;
                        }
                    }
                    DownloadAction::Allow => {}
                }
            }
        }
        DownloadDecision::default()
    }

    pub fn dispatch_ai_prompt(&self, event: &AiPromptHookEvent) -> AiPromptHookDecision {
        if !self.has_hook(PluginHookKind::AiPrompt) {
            return AiPromptHookDecision::default();
        }
        let mut current = event.clone();
        let mut addendum = Vec::new();
        let mut extra_ctx = Vec::new();
        let entries = self.ordered_eligible_entries(PluginHookKind::AiPrompt, event.is_incognito);
        for (id, arc) in entries {
            let Ok(payload) = serde_json::to_vec(&current) else {
                break;
            };
            let Some((raw, _)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::AiPrompt, &payload, event.is_incognito)
            else {
                continue;
            };
            if let Ok(dec) = serde_json::from_slice::<AiPromptHookDecision>(&raw) {
                if dec.cancel_reason.is_some() {
                    return dec;
                }
                if let Some(p) = dec.prompt_override {
                    current.prompt = p;
                }
                if let Some(a) = dec.system_addendum.filter(|s| !s.trim().is_empty()) {
                    addendum.push(a);
                }
                if let Some(c) = dec.extra_context.filter(|s| !s.trim().is_empty()) {
                    extra_ctx.push(c);
                }
            }
        }
        AiPromptHookDecision {
            prompt_override: (current.prompt != event.prompt).then_some(current.prompt),
            system_addendum: (!addendum.is_empty()).then(|| addendum.join("\n\n")),
            extra_context: (!extra_ctx.is_empty()).then(|| extra_ctx.join("\n\n")),
            cancel_reason: None,
        }
    }

    pub fn dispatch_ai_response(&self, event: &AiResponseHookEvent) -> AiResponseHookDecision {
        self.dispatch_ai_response_attributed(event).0
    }

    pub fn dispatch_ai_response_attributed(
        &self,
        event: &AiResponseHookEvent,
    ) -> (AiResponseHookDecision, Vec<(String, mbrowser_plugin_sdk::HostCommand)>) {
        if !self.has_hook(PluginHookKind::AiResponse) {
            return (AiResponseHookDecision::default(), Vec::new());
        }
        let mut current = event.clone();
        let mut css = String::new();
        let mut banner: Option<String> = None;
        let mut dom_ops: Option<String> = None;
        let mut commands = Vec::new();
        let mut attributed = Vec::new();
        let entries = self.ordered_eligible_entries(PluginHookKind::AiResponse, event.is_incognito);
        for (id, arc) in entries {
            let Ok(payload) = serde_json::to_vec(&current) else {
                break;
            };
            let Some((raw, granted)) =
                self.invoke_plugin_arc(&id, &arc, PluginHookKind::AiResponse, &payload, event.is_incognito)
            else {
                continue;
            };
            if let Ok(dec) = serde_json::from_slice::<AiResponseHookDecision>(&raw) {
                if let Some(ans) = dec.answer_override {
                    current.answer_text = ans;
                }
                if granted.contains(&PluginCapability::DomWrite) {
                    if let Some(c) = dec
                        .dom_patch_css
                        .filter(|s| !s.trim().is_empty() && is_safe_declarative_css(s))
                    {
                        if !css.is_empty() {
                            css.push('\n');
                        }
                        css.push_str(&c);
                    }
                    if let Some(b) = dec.dom_patch_banner.filter(|s| !s.trim().is_empty()) {
                        match banner {
                            Some(ref mut existing) => {
                                existing.push('\n');
                                existing.push_str(b.trim());
                            }
                            None => banner = Some(b.trim().to_string()),
                        }
                    }
                    if let Some(ops) = dec
                        .dom_ops_json
                        .filter(|s| !s.trim().is_empty() && s.trim() != "[]")
                    {
                        dom_ops = Some(match dom_ops {
                            Some(ref existing) => merge_dom_ops_json(existing, &ops),
                            None => ops,
                        });
                    }
                }
                let filtered = filter_commands(&granted, dec.commands);
                for cmd in &filtered {
                    attributed.push((id.clone(), cmd.clone()));
                }
                commands.extend(filtered);
            }
        }
        (
            AiResponseHookDecision {
                answer_override: (current.answer_text != event.answer_text)
                    .then_some(current.answer_text),
                dom_patch_css: (!css.is_empty()).then_some(css),
                dom_patch_banner: banner,
                dom_ops_json: dom_ops,
                commands,
            },
            attributed,
        )
    }

    pub fn dispatch_ai_tool_call(&self, event: &AiToolCallEvent) -> AiToolCallResult {
        self.dispatch_ai_tool_call_attributed(event).0
    }

    pub fn dispatch_ai_tool_call_attributed(
        &self,
        event: &AiToolCallEvent,
    ) -> (AiToolCallResult, Option<String>) {
        if !self.has_hook(PluginHookKind::AiToolCall) {
            return (
                AiToolCallResult {
                    ok: false,
                    output: String::new(),
                    error: Some("No active plugins provide AI tools".into()),
                    commands: Vec::new(),
                },
                None,
            );
        }
        let found = {
            let st = self.state.read().unwrap_or_else(|p| p.into_inner());
            let tools = Self::collect_tools_from_state(&st, event.is_incognito);
            tools
                .iter()
                .find(|(t, _)| t.qualified_name == event.tool_name)
                .or_else(|| tools.iter().find(|(t, _)| t.tool_name == event.tool_name))
                .cloned()
        };
        let dynamic_found = if found.is_none() {
            event.tool_name.strip_prefix("plugin_").and_then(|rest| {
                let (safe_pid, raw_name) = rest.split_once("__")?;
                if raw_name.is_empty() {
                    return None;
                }
                let entries =
                    self.ordered_eligible_entries(PluginHookKind::AiToolCall, event.is_incognito);
                entries.into_iter().find_map(|(pid, arc)| {
                    let ok = sanitize_tool_segment(&pid) == safe_pid
                        && arc.lock().ok().is_some_and(|e| {
                            e.granted_set().contains(&PluginCapability::AiTools)
                        });
                    ok.then_some((pid, raw_name.to_string(), arc))
                })
            })
        } else {
            None
        };
        let (plugin_id, resolved_tool_name, entry_arc) = match (found, dynamic_found) {
            (Some((desc, arc)), _) => (desc.plugin_id, desc.tool_name, arc),
            (None, Some((pid, tname, arc))) => (pid, tname, arc),
            (None, None) => {
                return (
                    AiToolCallResult {
                        ok: false,
                        output: String::new(),
                        error: Some(format!("Plugin AI tool not found: {}", event.tool_name)),
                        commands: Vec::new(),
                    },
                    None,
                );
            }
        };
        let call_event = AiToolCallEvent {
            tool_name: resolved_tool_name,
            arguments_json: event.arguments_json.clone(),
            page_url: event.page_url.clone(),
            page_title: event.page_title.clone(),
            is_incognito: event.is_incognito,
        };
        let Ok(payload) = serde_json::to_vec(&call_event) else {
            return (
                AiToolCallResult {
                    ok: false,
                    output: String::new(),
                    error: Some("Failed to serialize AI tool call".into()),
                    commands: Vec::new(),
                },
                Some(plugin_id),
            );
        };
        let Some((raw, granted)) = self.invoke_plugin_arc(
            &plugin_id,
            &entry_arc,
            PluginHookKind::AiToolCall,
            &payload,
            event.is_incognito,
        ) else {
            return (
                AiToolCallResult {
                    ok: false,
                    output: String::new(),
                    error: Some("Plugin AI tool execution failed or trapped".into()),
                    commands: Vec::new(),
                },
                Some(plugin_id),
            );
        };
        let mut res: AiToolCallResult =
            serde_json::from_slice(&raw).unwrap_or_else(|e| AiToolCallResult {
                ok: false,
                output: String::new(),
                error: Some(format!("Invalid tool response JSON: {e}")),
                commands: Vec::new(),
            });
        res.commands = filter_commands(&granted, res.commands);
        (res, Some(plugin_id))
    }

    pub fn dispatch_translate_blocks(&self, event: &TranslationHookEvent) -> TranslationHookDecision {
        if !self.has_hook(PluginHookKind::TranslateBlocks) {
            return TranslationHookDecision {
                blocks: event.blocks.clone(),
                skip_engine: false,
            };
        }
        let mut current = event.clone();
        let mut skip_engine = false;
        let entries =
            self.ordered_eligible_entries(PluginHookKind::TranslateBlocks, event.is_incognito);
        for (id, arc) in entries {
            let Ok(payload) = serde_json::to_vec(&current) else {
                break;
            };
            let Some((raw, _)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::TranslateBlocks,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if let Ok(dec) = serde_json::from_slice::<TranslationHookDecision>(&raw) {
                if !dec.blocks.is_empty() {
                    current.blocks = dec.blocks;
                }
                if dec.skip_engine {
                    skip_engine = true;
                }
            }
        }
        TranslationHookDecision {
            blocks: current.blocks,
            skip_engine,
        }
    }

    pub fn dispatch_document_text(&self, event: &DocumentHookEvent) -> DocumentHookDecision {
        if !self.has_hook(PluginHookKind::DocumentText) {
            return DocumentHookDecision::default();
        }
        let mut current = event.clone();
        let mut changed_text = false;
        let mut title_override = None;
        let entries =
            self.ordered_eligible_entries(PluginHookKind::DocumentText, event.is_incognito);
        for (id, arc) in entries {
            let Ok(payload) = serde_json::to_vec(&current) else {
                break;
            };
            let Some((raw, _)) = self.invoke_plugin_arc(
                &id,
                &arc,
                PluginHookKind::DocumentText,
                &payload,
                event.is_incognito,
            ) else {
                continue;
            };
            if let Ok(dec) = serde_json::from_slice::<DocumentHookDecision>(&raw) {
                if let Some(txt) = dec.text_override {
                    current.text = txt;
                    changed_text = true;
                }
                if let Some(t) = dec.title_override {
                    current.title = t.clone();
                    title_override = Some(t);
                }
            }
        }
        DocumentHookDecision {
            text_override: changed_text.then_some(current.text),
            title_override,
        }
    }

}
