pub mod ai_docs;
pub mod ai_ext;
pub mod navigation;
pub mod network;
pub mod ui;

pub use ai_docs::*;
pub use ai_ext::*;
pub use navigation::*;
pub use network::*;
pub use ui::*;

use serde::{Deserialize, Serialize};
use serde_json::Value;

/// Side-effect commands returned by plugins; host enforces capabilities on every command.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum HostCommand {
    ShowToast {
        message: String,
        #[serde(default)]
        tone: String,
    },
    OpenTab {
        url: String,
        #[serde(default)]
        incognito: bool,
    },
    NavigateTab {
        #[serde(default)]
        tab_id: String,
        url: String,
        #[serde(default)]
        replace_history: bool,
    },
    CloseTab {
        tab_id: String,
    },
    ReloadTab {
        #[serde(default)]
        tab_id: String,
    },
    AddBookmark {
        title: String,
        url: String,
        #[serde(default)]
        folder: String,
    },
    RemoveBookmark {
        url: String,
    },
    InjectDomPatch {
        #[serde(default)]
        tab_id: String,
        #[serde(default)]
        css: String,
        #[serde(default)]
        banner: String,
        #[serde(default)]
        dom_ops_json: String,
        #[serde(default)]
        js: String,
    },
    UpdateSetting {
        key: String,
        value: Value,
    },
    AddAdblockRules {
        rules: Vec<String>,
    },
    SetSiteZoom {
        host: String,
        zoom_pct: i32,
    },
    TriggerTranslatePage {
        #[serde(default)]
        target_lang: String,
    },
    ToggleReaderMode,
    StartDownload {
        url: String,
        #[serde(default)]
        filename_hint: String,
    },
}
