pub mod ai_orchestrator;
pub mod bookmarks_and_privacy;
pub mod cache_and_archive;
pub mod i18n;
pub mod inpaint;
pub mod jni_bridge;
pub mod plugin_system;
pub mod proxy_and_adblock;
pub mod russian_g2p;
pub(crate) mod utc_time;
mod translation_core;
mod translation_document;
mod comic_archive;

use cache_and_archive::SitePartitionedCache;
use proxy_and_adblock::{
    default_adguard_rules, default_ublock_rules, AdBlockDecision, CosmeticResourcesDto,
    DualAdBlockEngine,
};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};

pub struct MBrowserKernel {
    /// Проверки запросов только читают движок и идут параллельно, запись нужна лишь при смене правил.
    pub adblock: RwLock<DualAdBlockEngine>,
    pub plugins: Arc<plugin_system::PluginManager>,
    cache: Mutex<KernelCache>,
}

enum KernelCache {
    Pending { bytes: u64, per_site: u64, directory: Option<PathBuf> },
    Loaded(Box<SitePartitionedCache>),
}

impl KernelCache {
    fn get(&mut self) -> &mut SitePartitionedCache {
        if let Self::Pending { bytes, per_site, directory } = self {
            *self = Self::Loaded(Box::new(SitePartitionedCache::new(*bytes, *per_site, directory.take())));
        }
        match self {
            Self::Loaded(cache) => cache,
            Self::Pending { .. } => unreachable!(),
        }
    }
}

impl MBrowserKernel {
    pub fn new(
        adguard_rules: Vec<String>,
        ublock_rules: Vec<String>,
        adguard_enabled: bool,
        ublock_enabled: bool,
        max_cache_bytes: u64,
        per_site_quota_bytes: u64,
        cache_dir: Option<PathBuf>,
    ) -> Self {
        let ag = if adguard_rules.is_empty() {
            default_adguard_rules()
        } else {
            adguard_rules
        };
        let ub = if ublock_rules.is_empty() {
            default_ublock_rules()
        } else {
            ublock_rules
        };
        let plugins = Arc::new(plugin_system::PluginManager::new());
        Self {
            adblock: RwLock::new(DualAdBlockEngine::new(&ag, &ub, adguard_enabled, ublock_enabled)),
            plugins,
            cache: Mutex::new(KernelCache::Pending {
                bytes: max_cache_bytes,
                per_site: per_site_quota_bytes,
                directory: cache_dir,
            }),
        }
    }

    pub fn reload_adblock(
        &self,
        adguard_rules: Vec<String>,
        ublock_rules: Vec<String>,
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) {
        // Разбор правил самый дорогой шаг: движок собирается вне блокировки, под ней только подмена.
        let rebuilt = DualAdBlockEngine::new(&adguard_rules, &ublock_rules, adguard_enabled, ublock_enabled);
        let mut guard = self.adblock.write().unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = rebuilt;
    }

    #[allow(clippy::too_many_arguments)]
    pub fn reload_adblock_from_files(
        &self,
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_files: &[String],
        ublock_files: &[String],
        custom_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
        cache_dir: Option<&Path>,
        fingerprint: Option<&str>,
    ) {
        let rebuilt = DualAdBlockEngine::from_files(
            adguard_rules,
            ublock_rules,
            adguard_files,
            ublock_files,
            custom_rules,
            adguard_enabled,
            ublock_enabled,
            cache_dir,
            fingerprint,
        );
        let mut guard = self.adblock.write().unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = rebuilt;
    }

    pub fn check_adblock(&self, url: &str, source_url: &str, request_type: &str) -> AdBlockDecision {
        self.check_adblock_for_context(url, source_url, request_type, false)
    }

    pub fn check_adblock_for_context(
        &self,
        url: &str,
        source_url: &str,
        request_type: &str,
        is_incognito: bool,
    ) -> AdBlockDecision {
        let mut decision = self
            .adblock
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .check_request(url, source_url, request_type);
        if self.plugins.has_hook(mbrowser_plugin_sdk::PluginHookKind::AdblockCheck) {
            let plugin_dec = self.plugins.dispatch_adblock_check(
                &mbrowser_plugin_sdk::AdBlockCheckEvent {
                    url: url.to_string(),
                    source_url: source_url.to_string(),
                    resource_type: request_type.to_string(),
                    currently_blocked: decision.blocked,
                    current_engine: decision.engine.clone(),
                    is_incognito,
                },
            );
            match plugin_dec.action {
                mbrowser_plugin_sdk::AdBlockOverrideAction::ForceBlock => {
                    decision.blocked = true;
                    decision.engine = "Plugin".into();
                    decision.matched_rule = plugin_dec.rule.or(plugin_dec.reason);
                }
                mbrowser_plugin_sdk::AdBlockOverrideAction::ForceAllow => {
                    decision.blocked = false;
                    decision.engine = "PluginAllow".into();
                    decision.matched_rule = plugin_dec.reason;
                }
                mbrowser_plugin_sdk::AdBlockOverrideAction::Pass => {}
            }
        }
        decision
    }

    pub fn cosmetic_css_for_url(&self, url: &str) -> String {
        self.adblock
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .cosmetic_css_for_url(url)
    }

    pub fn cosmetic_resources_for_url(&self, url: &str) -> CosmeticResourcesDto {
        self.cosmetic_resources_for_url_for_context(url, false)
    }

    pub fn cosmetic_resources_for_url_for_context(
        &self,
        url: &str,
        is_incognito: bool,
    ) -> CosmeticResourcesDto {
        let mut res = self
            .adblock
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .cosmetic_resources_for_url(url);
        if self.plugins.has_hook(mbrowser_plugin_sdk::PluginHookKind::UiRender) {
            let ui = self.plugins.dispatch_ui_render(&mbrowser_plugin_sdk::UiRenderRequest {
                active_url: url.to_string(),
                is_incognito,
                ..Default::default()
            });
            if !ui.extra_cosmetic_css.trim().is_empty() {
                if !res.css.is_empty() {
                    res.css.push('\n');
                }
                res.css.push_str(&ui.extra_cosmetic_css);
            }
        }
        res
    }

    pub fn put_site_cache(&self, host: &str, key: &str, kind: &str, payload: Vec<u8>) {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.get().put(host, key, kind, payload);
    }

    pub fn get_site_cache(&self, host: &str, key: &str, max_age_ms: Option<i64>) -> Option<Vec<u8>> {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.get().get(host, key, max_age_ms)
    }

    pub fn switch_cache_dir(&self, cache_dir: Option<PathBuf>, max_bytes: u64, per_site_bytes: u64) {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = KernelCache::Pending {
            bytes: max_bytes,
            per_site: per_site_bytes,
            directory: cache_dir,
        };
    }

    pub fn clear_site_cache(&self, host: &str) {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.get().clear_site(host);
    }

    pub fn clear_all_cache(&self) {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.get().clear_all();
    }

    pub fn update_cache_budgets(&self, max_bytes: u64, per_site_bytes: u64) {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        match &mut *guard {
            KernelCache::Pending { bytes, per_site, .. } => {
                *bytes = max_bytes;
                *per_site = per_site_bytes;
            }
            KernelCache::Loaded(cache) => cache.update_budgets(max_bytes, per_site_bytes),
        }
    }

    pub fn cache_stats_json(&self) -> String {
        let mut guard = self.cache.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.get().stats_json()
    }
}


#[cfg(test)]
mod lib_tests;
