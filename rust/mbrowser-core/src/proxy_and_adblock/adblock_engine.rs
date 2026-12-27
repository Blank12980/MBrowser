use super::{
    default_scriptlet_resources, format_chunked_cosmetic_css, is_valid_standard_css_selector,
    AdBlockDecision, CosmeticResourcesDto, MAX_SITE_SELECTORS,
};
use adblock::lists::{FilterSet, ParseOptions};
use adblock::{request::Request, Engine};
use serde::{Deserialize, Serialize};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
struct CachedGenericCosmetics {
    adguard: Vec<String>,
    ublock: Vec<String>,
}

static ADBLOCK_TMP_SEQ: AtomicU64 = AtomicU64::new(1);


const MAX_SUBSCRIPTION_FILE_BYTES: u64 = 16 * 1024 * 1024;
const ADBLOCK_CACHE_FP_FILE: &str = "adblock_v2.sha256";
pub(super) const ADBLOCK_CACHE_AG_FILE: &str = "adblock_ag_v1.dat";
const ADBLOCK_CACHE_UB_FILE: &str = "adblock_ub_v1.dat";
const ADBLOCK_CACHE_COSMETIC_FILE: &str = "adblock_cosmetic_v2.json";

pub struct DualAdBlockEngine {
    adguard: Engine,
    ublock: Engine,
    adguard_enabled: bool,
    ublock_enabled: bool,
    adguard_generic_cosmetic: Vec<String>,
    ublock_generic_cosmetic: Vec<String>,
}

pub(super) fn extract_generic_cosmetic_selectors_from_str(list_text: &str) -> Vec<String> {
    list_text
        .lines()
        .filter_map(|line| {
            let trimmed = line.trim();
            let raw_body = trimmed
                .strip_prefix("##")
                .or_else(|| trimmed.strip_prefix("*##"))?;
            if raw_body.starts_with("+js") || raw_body.starts_with('^') {
                return None;
            }
            let sel = raw_body.trim();
            if is_valid_standard_css_selector(sel) {
                Some(sel.to_string())
            } else {
                None
            }
        })
        .collect()
}

fn build_engine_from_text(list_text: String) -> Engine {
    let mut filter_set = FilterSet::new(false);
    if !list_text.trim().is_empty() {
        filter_set.add_filter_list(list_text, ParseOptions::default());
    }
    let mut engine = Engine::new_with_filter_set(filter_set);
    engine.use_resources(default_scriptlet_resources());
    engine
}

fn combine_rule_sources(base_rules: &[String], files: &[String], custom_rules: &[String]) -> String {
    let mut out = String::new();
    for rule in base_rules {
        if !rule.is_empty() {
            out.push_str(rule);
            out.push('\n');
        }
    }
    for path in files {
        let Ok(meta) = fs::metadata(path) else {
            continue;
        };
        if !meta.is_file() || meta.len() > MAX_SUBSCRIPTION_FILE_BYTES {
            continue;
        }
        if let Ok(content) = fs::read_to_string(path) {
            out.push_str(&content);
            if !content.ends_with('\n') {
                out.push('\n');
            }
        }
    }
    for rule in custom_rules {
        if !rule.is_empty() {
            out.push_str(rule);
            out.push('\n');
        }
    }
    out
}

fn write_atomic_bytes(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let pid = std::process::id();
    let base_name = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "adblock".to_string());
    let mut tmp = None;
    let mut file = None;
    for _ in 0..16 {
        let seq = ADBLOCK_TMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let candidate = path
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .map(|p| p.join(format!("{base_name}.{pid}.{seq}.tmp")))
            .unwrap_or_else(|| PathBuf::from(format!("{base_name}.{pid}.{seq}.tmp")));
        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&candidate)
        {
            Ok(f) => {
                tmp = Some(candidate);
                file = Some(f);
                break;
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    let (Some(tmp_path), Some(mut f)) = (tmp, file) else {
        return Err(std::io::Error::new(
            std::io::ErrorKind::AlreadyExists,
            "Failed to allocate unique temporary adblock cache file",
        ));
    };
    let res = f
        .write_all(bytes)
        .and_then(|()| f.sync_all())
        .and_then(|()| {
            drop(f);
            fs::rename(&tmp_path, path)
        });
    if res.is_err() {
        let _ = fs::remove_file(&tmp_path);
    }
    res
}

fn try_load_cached_engines(
    cache_dir: &Path,
    fingerprint: &str,
) -> Option<(Engine, Engine, CachedGenericCosmetics)> {
    if fingerprint.trim().is_empty() {
        return None;
    }
    let fp_path = cache_dir.join(ADBLOCK_CACHE_FP_FILE);
    let stored_fp = fs::read_to_string(fp_path).ok()?;
    if stored_fp.trim() != fingerprint.trim() {
        return None;
    }
    let ag_bytes = fs::read(cache_dir.join(ADBLOCK_CACHE_AG_FILE)).ok()?;
    let ub_bytes = fs::read(cache_dir.join(ADBLOCK_CACHE_UB_FILE)).ok()?;
    let cos_bytes = fs::read(cache_dir.join(ADBLOCK_CACHE_COSMETIC_FILE)).ok()?;
    let cosmetics: CachedGenericCosmetics = serde_json::from_slice(&cos_bytes).ok()?;

    let mut ag = Engine::default();
    ag.deserialize(&ag_bytes).ok()?;
    ag.use_resources(default_scriptlet_resources());

    let mut ub = Engine::default();
    ub.deserialize(&ub_bytes).ok()?;
    ub.use_resources(default_scriptlet_resources());

    Some((ag, ub, cosmetics))
}

fn save_cached_engines(
    cache_dir: &Path,
    fingerprint: &str,
    ag: &Engine,
    ub: &Engine,
    cosmetics: &CachedGenericCosmetics,
) {
    if fingerprint.trim().is_empty() {
        return;
    }
    let Ok(cos_json) = serde_json::to_vec(cosmetics) else {
        return;
    };
    // Invalidate fingerprint first so a partial write can never load mixed-version engines.
    let fp_path = cache_dir.join(ADBLOCK_CACHE_FP_FILE);
    let _ = fs::remove_file(&fp_path);

    let ag_bytes = ag.serialize();
    let ub_bytes = ub.serialize();
    if write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_AG_FILE), &ag_bytes).is_ok()
        && write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_UB_FILE), &ub_bytes).is_ok()
        && write_atomic_bytes(&cache_dir.join(ADBLOCK_CACHE_COSMETIC_FILE), &cos_json).is_ok()
    {
        let _ = write_atomic_bytes(&fp_path, fingerprint.as_bytes());
    }
}

impl DualAdBlockEngine {
    pub fn new(
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) -> Self {
        let ag_text = adguard_rules.join("\n");
        let ub_text = ublock_rules.join("\n");
        let ag_generic = extract_generic_cosmetic_selectors_from_str(&ag_text);
        let ub_generic = extract_generic_cosmetic_selectors_from_str(&ub_text);
        Self {
            adguard: build_engine_from_text(ag_text),
            ublock: build_engine_from_text(ub_text),
            adguard_enabled,
            ublock_enabled,
            adguard_generic_cosmetic: ag_generic,
            ublock_generic_cosmetic: ub_generic,
        }
    }

    pub fn reload(
        &mut self,
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
    ) {
        *self = Self::new(adguard_rules, ublock_rules, adguard_enabled, ublock_enabled);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn from_files(
        adguard_rules: &[String],
        ublock_rules: &[String],
        adguard_files: &[String],
        ublock_files: &[String],
        custom_rules: &[String],
        adguard_enabled: bool,
        ublock_enabled: bool,
        cache_dir: Option<&Path>,
        fingerprint: Option<&str>,
    ) -> Self {
        if let (Some(dir), Some(fp)) = (cache_dir, fingerprint) {
            if let Some((ag, ub, cosmetics)) = try_load_cached_engines(dir, fp) {
                return Self {
                    adguard: ag,
                    ublock: ub,
                    adguard_enabled,
                    ublock_enabled,
                    adguard_generic_cosmetic: cosmetics.adguard,
                    ublock_generic_cosmetic: cosmetics.ublock,
                };
            }
        }

        let ag_text = combine_rule_sources(adguard_rules, adguard_files, custom_rules);
        let ub_text = combine_rule_sources(ublock_rules, ublock_files, custom_rules);
        let mut ag_generic = extract_generic_cosmetic_selectors_from_str(&ag_text);
        ag_generic.sort();
        ag_generic.dedup();
        let mut ub_generic = extract_generic_cosmetic_selectors_from_str(&ub_text);
        ub_generic.sort();
        ub_generic.dedup();

        let ag_engine = build_engine_from_text(ag_text);
        let ub_engine = build_engine_from_text(ub_text);

        if let (Some(dir), Some(fp)) = (cache_dir, fingerprint) {
            let cosmetics = CachedGenericCosmetics {
                adguard: ag_generic.clone(),
                ublock: ub_generic.clone(),
            };
            save_cached_engines(dir, fp, &ag_engine, &ub_engine, &cosmetics);
        }

        Self {
            adguard: ag_engine,
            ublock: ub_engine,
            adguard_enabled,
            ublock_enabled,
            adguard_generic_cosmetic: ag_generic,
            ublock_generic_cosmetic: ub_generic,
        }
    }

    pub fn check_request(&self, url: &str, source_url: &str, request_type: &str) -> AdBlockDecision {
        let Ok(req) = Request::new(url, source_url, request_type, "GET") else {
            return AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            };
        };

        let mut any_exception = false;
        let mut normal_hit: Option<(&str, Option<String>)> = None;

        if self.adguard_enabled {
            let res = self.adguard.check_network_request(&req);
            if res.exception.is_some() {
                any_exception = true;
            }
            if res.should_block() {
                let rule = res.filter.as_ref().map(|f| format!("{f:?}"));
                if res.important {
                    return AdBlockDecision {
                        blocked: true,
                        engine: "AdGuard".into(),
                        matched_rule: rule,
                    };
                }
                normal_hit = Some(("AdGuard", rule));
            }
        }

        if self.ublock_enabled {
            let res = self.ublock.check_network_request(&req);
            if res.exception.is_some() {
                any_exception = true;
            }
            if res.should_block() {
                let rule = res.filter.as_ref().map(|f| format!("{f:?}"));
                if res.important {
                    return AdBlockDecision {
                        blocked: true,
                        engine: "uBlock Origin".into(),
                        matched_rule: rule,
                    };
                }
                if normal_hit.is_none() {
                    normal_hit = Some(("uBlock Origin", rule));
                }
            }
        }

        if any_exception {
            return AdBlockDecision {
                blocked: false,
                engine: "none".into(),
                matched_rule: None,
            };
        }

        if let Some((engine, matched_rule)) = normal_hit {
            return AdBlockDecision {
                blocked: true,
                engine: engine.into(),
                matched_rule,
            };
        }

        AdBlockDecision {
            blocked: false,
            engine: "none".into(),
            matched_rule: None,
        }
    }

    pub fn cosmetic_resources_for_url(&self, url: &str) -> CosmeticResourcesDto {
        use std::collections::HashSet;

        let ag_res = self
            .adguard_enabled
            .then(|| self.adguard.url_cosmetic_resources(url));
        let ub_res = self
            .ublock_enabled
            .then(|| self.ublock.url_cosmetic_resources(url));

        let any_generichide = ag_res.as_ref().is_some_and(|r| r.generichide)
            || ub_res.as_ref().is_some_and(|r| r.generichide);

        let generic_all: HashSet<&str> = self
            .adguard_generic_cosmetic
            .iter()
            .chain(self.ublock_generic_cosmetic.iter())
            .map(String::as_str)
            .collect();

        let mut exceptions: HashSet<String> = HashSet::new();
        let mut site_selectors: Vec<String> = Vec::new();
        let mut scripts: Vec<String> = Vec::new();

        for res in [ag_res, ub_res].into_iter().flatten() {
            exceptions.extend(res.exceptions);
            for sel in res.hide_selectors {
                if !is_valid_standard_css_selector(&sel) {
                    continue;
                }
                // Engines without $generichide include misc generic selectors in hide_selectors.
                // Exclude known generic selectors from site_selectors so they never leak across
                // engines under $generichide or evict real hostname-specific rules on truncation.
                if !res.generichide && generic_all.contains(sel.as_str()) {
                    continue;
                }
                site_selectors.push(sel);
            }
            if !res.injected_script.trim().is_empty() {
                scripts.push(res.injected_script);
            }
        }

        let mut selectors: Vec<String> = Vec::new();
        if !any_generichide {
            if self.adguard_enabled {
                selectors.extend(self.adguard_generic_cosmetic.iter().cloned());
            }
            if self.ublock_enabled {
                selectors.extend(self.ublock_generic_cosmetic.iter().cloned());
            }
        } else {
            site_selectors.retain(|s| !generic_all.contains(s.as_str()));
        }
        site_selectors.retain(|s| !exceptions.contains(s));
        selectors.extend(site_selectors.iter().cloned());
        selectors.retain(|s| is_valid_standard_css_selector(s) && !exceptions.contains(s));
        selectors.sort();
        selectors.dedup();
        site_selectors.sort();
        site_selectors.dedup();
        site_selectors.truncate(MAX_SITE_SELECTORS);
        let css = format_chunked_cosmetic_css(&selectors);
        CosmeticResourcesDto {
            css,
            injected_script: scripts.join("\n"),
            generichide: any_generichide,
            site_selectors,
        }
    }

    pub fn cosmetic_css_for_url(&self, url: &str) -> String {
        self.cosmetic_resources_for_url(url).css
    }
}
