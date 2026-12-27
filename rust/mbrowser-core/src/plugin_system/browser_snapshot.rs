use mbrowser_plugin_sdk::PluginCapability;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};

const MAX_SNAPSHOT_LIST: usize = 128;

/// Non-secret snapshot of browser state pushed from Android for `host_browser_query`.
/// Never contains API keys, passwords, cookies, or SecureVault data.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginBrowserSnapshot {
    #[serde(default)]
    pub active_tab: Option<Value>,
    #[serde(default)]
    pub tabs: Vec<Value>,
    #[serde(default)]
    pub incognito_tabs: Vec<Value>,
    #[serde(default)]
    pub bookmarks: Vec<Value>,
    #[serde(default)]
    pub settings: BTreeMap<String, Value>,
    #[serde(default)]
    pub active_document: Option<Value>,
    #[serde(default)]
    pub ai_models: Vec<Value>,
}

impl PluginBrowserSnapshot {
    /// Bounds list sizes so an oversized snapshot cannot exhaust WASM host memory.
    pub fn clamp(&mut self) {
        self.tabs.truncate(MAX_SNAPSHOT_LIST);
        self.incognito_tabs.truncate(MAX_SNAPSHOT_LIST);
        self.bookmarks.truncate(MAX_SNAPSHOT_LIST);
        self.ai_models.truncate(MAX_SNAPSHOT_LIST);
        // Strip any accidental secret-like keys from settings.
        self.settings.retain(|k, _| {
            let lower = k.to_ascii_lowercase();
            !lower.contains("key")
                && !lower.contains("secret")
                && !lower.contains("token")
                && !lower.contains("password")
                && !lower.contains("cookie")
                && !lower.contains("auth")
        });
    }
}

pub(super) fn query_browser_snapshot(
    snapshot: &PluginBrowserSnapshot,
    plugin_id: &str,
    granted: &BTreeSet<PluginCapability>,
    is_incognito: bool,
    query: &str,
    _arg_json: &str,
) -> Option<Value> {
    match query.trim() {
        "active_tab"
            if granted.contains(&PluginCapability::TabsRead)
                || granted.contains(&PluginCapability::DomRead) =>
        {
            let tab = snapshot.active_tab.as_ref()?;
            let tab_incog = tab
                .get("isIncognito")
                .or_else(|| tab.get("incognito"))
                .and_then(Value::as_bool)
                .unwrap_or(false);
            if tab_incog != is_incognito {
                return None;
            }
            Some(tab.clone())
        }
        "tabs" if granted.contains(&PluginCapability::TabsRead) => {
            if is_incognito {
                Some(Value::Array(snapshot.incognito_tabs.clone()))
            } else {
                Some(Value::Array(snapshot.tabs.clone()))
            }
        }
        "bookmarks" if granted.contains(&PluginCapability::BookmarksRead) => {
            if is_incognito {
                Some(Value::Array(Vec::new()))
            } else {
                Some(Value::Array(snapshot.bookmarks.clone()))
            }
        }
        "settings" if granted.contains(&PluginCapability::SettingsRead) => {
            let map: serde_json::Map<String, Value> = snapshot
                .settings
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect();
            Some(Value::Object(map))
        }
        "active_document"
            if granted.contains(&PluginCapability::DocumentsHooks)
                || granted.contains(&PluginCapability::DomRead) =>
        {
            let doc = snapshot.active_document.as_ref()?;
            let doc_incog = doc
                .get("isIncognito")
                .or_else(|| doc.get("incognito"))
                .and_then(Value::as_bool)
                .unwrap_or(false);
            if is_incognito && !doc_incog {
                return None;
            }
            Some(doc.clone())
        }
        "ai_models"
            if granted.contains(&PluginCapability::AiModels)
                || granted.contains(&PluginCapability::AiRouting) =>
        {
            let sanitized: Vec<Value> = snapshot
                .ai_models
                .iter()
                .filter_map(|v| {
                    let obj = v.as_object()?;
                    let mut out = serde_json::Map::new();
                    for key in [
                        "id",
                        "modelName",
                        "displayName",
                        "role",
                        "supportsVision",
                        "isLocal",
                        "providerName",
                    ] {
                        if let Some(val) = obj.get(key) {
                            out.insert(key.to_string(), val.clone());
                        }
                    }
                    Some(Value::Object(out))
                })
                .collect();
            Some(Value::Array(sanitized))
        }
        "plugin_info" => Some(serde_json::json!({
            "id": plugin_id,
            "pluginId": plugin_id,
            "isIncognito": is_incognito,
            "grantedCapabilities": granted.iter().map(|c| c.wire_name()).collect::<Vec<_>>(),
        })),
        _ => None,
    }
}
