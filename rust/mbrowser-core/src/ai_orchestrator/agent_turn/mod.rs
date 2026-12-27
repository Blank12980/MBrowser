use super::*;
use serde_json::Value;
use std::time::Duration;

mod orchestrate;
mod security_and_tools;
mod streaming;
mod tool_exec;
mod web_and_image;

#[cfg(test)]
mod tests;

use orchestrate::*;
use security_and_tools::*;
use streaming::*;
use tool_exec::*;
use web_and_image::*;

pub(super) type Sink<'a> = dyn FnMut(Value) -> Option<Value> + 'a;
pub(super) const STOPPED: &str = "__MBROWSER_AGENT_STOPPED__";
pub(super) const AGENT_DECISION_TIMEOUT: Duration = Duration::from_millis(750);
pub(super) const MAX_SSE_BUFFER_BYTES: usize = 256 * 1024;
pub(super) const MAX_REASONING_DETAILS_BYTES: usize = 256 * 1024;
pub(super) const MAX_REASONING_DETAILS_ENTRIES: usize = 64;
pub(super) const MAX_TOOL_CALL_ENTRIES: usize = 32;
pub(super) const MAX_TOOL_ARGS_BYTES: usize = 128 * 1024;
pub(super) const MAX_ANNOTATIONS_ENTRIES: usize = 64;
pub(super) const MAX_ERROR_BODY_BYTES: usize = 64 * 1024;
pub(super) const MAX_NON_SSE_BODY_BYTES: usize = 4 * 1024 * 1024;
pub(super) const MAX_AGENT_REF_B64_BYTES: usize = 24 * 1024 * 1024;
pub(super) const AGENT_MAX_TOKENS: u32 = 8192;


pub fn run_agent_turn(
    req: AgentRequestPayload,
    mut sink: impl FnMut(Value) -> Option<Value>,
) -> AgentTurnResponse {
    TOKIO_RT.block_on(async {
        let mut result = AgentTurnResponse {
            answer_text: String::new(),
            decision_summary: String::new(),
            sources: Vec::new(),
            dom_patch_css: None,
            dom_patch_banner: None,
            dom_ops_json: None,
            dom_patch_js: None,
            generated_image_data_url: None,
            logs: Vec::new(),
            reasoning_tokens: None,
            reasoning_text: String::new(),
            tool_events: Vec::new(),
            error: None,
        };
        if let Err(error) = execute_turn(&req, &mut result, &mut sink).await {
            let final_error = if error == STOPPED {
                crate::i18n::tr("Request stopped", "Запрос остановлен").to_string()
            } else {
                result.logs.push(AiRequestTelemetry {
                    id: now_id("agent-error"),
                    timestamp_ms: crate::utc_time::now_millis(),
                    feature: "agent".into(),
                    status: "error".into(),
                    model_name: req.primary_model.model_name,
                    role: req.primary_model.role,
                    proxy_used: proxy_label(&req.primary_model.proxy_uri),
                    error_message: Some(redact_secrets(&error)),
                    ..empty_telemetry()
                });
                error
            };
            result.error = Some(final_error);
        }
        result
    })
}
