use serde::{Deserialize, Serialize};

mod adblock_engine;
mod proxy;
mod rules_and_urls;

pub use adblock_engine::*;
pub use proxy::*;
pub use rules_and_urls::*;

#[cfg(test)]
mod tests;
#[cfg(test)]
mod bughunt_regression_tests;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CleanUrlResult {
    pub clean_url: String,
    pub removed_params: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SiteProxyRule {
    pub domain_pattern: String,
    pub proxy_uri: String,
    pub enabled: bool,
    pub proxy_all_subresources: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedProxyConfig {
    pub protocol: String,
    pub host: String,
    pub port: u16,
    pub username: Option<String>,
    pub password: Option<String>,
    pub proxy_dns: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolvedProxyRoute {
    pub proxy_uri: Option<String>,
    pub reason: String,
    pub isolate_all_subresources: bool,
    pub parsed: Option<ParsedProxyConfig>,
    #[serde(default)]
    pub blocked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdBlockDecision {
    pub blocked: bool,
    pub engine: String,
    pub matched_rule: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct CosmeticResourcesDto {
    pub css: String,
    pub injected_script: String,
    pub generichide: bool,
    #[serde(default)]
    pub site_selectors: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyTestResult {
    pub reachable: bool,
    pub latency_ms: u64,
    pub error: Option<String>,
}
