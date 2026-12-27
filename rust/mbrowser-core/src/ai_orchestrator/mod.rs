use once_cell::sync::Lazy;
use serde_json::Value;
use std::sync::Mutex;
use std::time::Instant;
use tokio::runtime::Runtime;

mod agent_turn;
mod benchmarks;
mod chat_and_decision;
mod http_client;
mod image_api;
mod image_overlay;
mod image_redraw;
mod media_and_search;
mod reasoning_and_parse;
mod text_translation;
mod transport_hook;
mod types;
mod url_and_redaction;

#[cfg(test)]
mod tests;

pub use agent_turn::run_agent_turn;
pub use benchmarks::*;
pub use chat_and_decision::*;
pub use image_overlay::*;
pub use image_redraw::*;
pub use media_and_search::*;
pub use reasoning_and_parse::*;
pub use text_translation::*;
pub use types::*;

pub(crate) use http_client::*;
use image_api::*;
pub(crate) use transport_hook::*;
pub(crate) use url_and_redaction::*;

pub(super) type OpenRouterModelsCacheEntry = Option<(Instant, Vec<Value>)>;

pub(super) static OPENROUTER_MODELS_CACHE: Lazy<Mutex<OpenRouterModelsCacheEntry>> =
    Lazy::new(|| Mutex::new(None));

pub(crate) static TOKIO_RT: Lazy<Runtime> = Lazy::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .enable_all()
        .build()
        .expect("Failed to initialize Tokio runtime")
});
