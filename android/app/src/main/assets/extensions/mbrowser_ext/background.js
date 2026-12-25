// MBrowser Built-in GeckoView Background Bridge
// Handles per-site & Incognito SOCKS5/HTTP proxying, AdGuard/uBlock request blocking,
// header/fingerprint enforcement, and native Kotlin <-> content.js command routing.

const NATIVE_APP = "mbrowser_ext";
const STORAGE_CONFIG_KEY = "mbrowser_ext_config_v2";

const state = {
  adblock: {
    adGuardEnabled: true,
    uBlockEnabled: true,
    adGuardRules: [],
    uBlockRules: [],
    adGuardDomains: [],
    uBlockDomains: [],
    cosmeticCss: "",
    blockedDomains: [],
    hasRustSubscriptions: false
  },
  proxy: {
    globalProxy: null,
    incognitoDefaultProxy: null,
    hasAnyIncognitoTabs: false,
    hasIncognitoTabs: false,
    incognitoActiveProxyEnabled: true,
    networkEpoch: 1,
    siteRules: [],
    incognitoTabPolicies: {}
  },
  fingerprint: {
    customUserAgent: "",
    desktopMode: false,
    acceptLanguage: "ru-RU,ru;q=0.9,en-US;q=0.7",
    sendClientHints: false,
    referrerPolicy: "strict-origin",
    sendDnt: true,
    sendGpc: true,
    blockThirdPartyCookies: true,
    customHeaders: {},
    antiFingerprintJs: "",
    incognitoAntiFingerprintJs: ""
  },
  cachedImageHosts: [],
  cachedImagesDefault: true,
  siteZoomLevels: {}
};

let nativeConfigApplied = false;
let nativeConnected = false;
let savedNoProxyConfirmed = false;
let resolveConfigReady = null;
const configReadyPromise = new Promise((resolve) => {
  resolveConfigReady = resolve;
});
// Bound boot waits. A timeout releases the waiters to cancel, never to assume direct.
setTimeout(() => {
  if (resolveConfigReady) {
    resolveConfigReady();
    resolveConfigReady = null;
  }
}, 3500);

function markConfigReady() {
  if (resolveConfigReady) {
    resolveConfigReady();
    resolveConfigReady = null;
  }
}

// Cached cosmetics can be used early. Only the current native profile can authorize network traffic.
browser.storage.local.get(STORAGE_CONFIG_KEY).then((res) => {
  const saved = res && res[STORAGE_CONFIG_KEY];
  if (!nativeConfigApplied && saved && typeof saved === "object") {
    const { adblock, fingerprint, cachedImagesDefault, cachedImageHosts, uiLang, hasProxyRoutes: savedHasProxy } = saved;
    if (savedHasProxy === false) {
      savedNoProxyConfirmed = true;
    }
    applyConfigObject({ adblock, fingerprint, cachedImagesDefault, cachedImageHosts, uiLang });
    syncListeners();
  }
}).catch(() => {});

let nativePort = null;
let connectRetryMs = 150;
let connectTimer = null;

function scheduleConnectNative() {
  if (connectTimer) return;
  const delay = connectRetryMs;
  connectRetryMs = Math.min(1000, connectRetryMs * 2);
  connectTimer = setTimeout(() => {
    connectTimer = null;
    connectNative();
  }, delay);
}

function connectNative() {
  if (nativePort) return;
  try {
    const port = browser.runtime.connectNative(NATIVE_APP);
    nativePort = port;
    connectRetryMs = 150;
    port.onMessage.addListener((msg) => {
      if (port === nativePort) handleNativeMessage(msg);
    });
    port.onDisconnect.addListener(() => {
      if (nativePort !== port) return;
      nativePort = null;
      nativeConnected = false;
      proxyAuthAttempts.clear();
      clearPendingAdblockChecks();
      scheduleConnectNative();
    });
  } catch (_) {
    scheduleConnectNative();
  }
}

function postToNative(payload) {
  try {
    if (nativePort) {
      nativePort.postMessage(payload);
    } else {
      browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch(() => {});
    }
  } catch (_) {}
}

function applyConfigObject(cfg) {
  if (!cfg) return;
  if (cfg.adblock) state.adblock = cfg.adblock;
  if (cfg.proxy) state.proxy = cfg.proxy;
  if (cfg.fingerprint) state.fingerprint = cfg.fingerprint;
  if (typeof cfg.cachedImagesDefault === "boolean") {
    state.cachedImagesDefault = cfg.cachedImagesDefault;
  }
  if (Array.isArray(cfg.cachedImageHosts)) {
    state.cachedImageHosts = cfg.cachedImageHosts
      .map(h => String(h || "").toLowerCase().trim())
      .filter(Boolean);
  }
  if (typeof cfg.uiLang === "string" && cfg.uiLang) {
    state.uiLang = cfg.uiLang;
  }
  if (cfg.siteZoomLevels && typeof cfg.siteZoomLevels === "object") {
    state.siteZoomLevels = cfg.siteZoomLevels;
  }
  prepareRequestFilters();
  syncEarlyFingerprintScript();
}

let registeredFpScript = null;
let fpScriptRegistrationSeq = 0;

function syncEarlyFingerprintScript() {
  if (typeof browser.contentScripts?.register !== "function") return;
  const normalJs = String(state.fingerprint?.antiFingerprintJs || "");
  const incogJs = String(state.fingerprint?.incognitoAntiFingerprintJs || "");
  const prev = registeredFpScript;
  registeredFpScript = null;
  if (prev && typeof prev.unregister === "function") {
    prev.unregister().catch(() => {});
  }
  const seq = ++fpScriptRegistrationSeq;
  if (!normalJs && !incogJs) return;
  const runner = `(function(){try{if(window.__mbFpApplied)return;if((location.hostname==="127.0.0.1"||location.hostname==="localhost")&&location.pathname.startsWith("/mb-offline/"))return;var isIncog=false;try{isIncog=Boolean(typeof browser!=="undefined"&&browser.extension&&browser.extension.inIncognitoContext);}catch(_){}var js=isIncog?${JSON.stringify(incogJs)}:${JSON.stringify(normalJs)};if(!js)return;if(window.wrappedJSObject&&typeof window.wrappedJSObject.eval==="function"){window.wrappedJSObject.eval(js);window.__mbFpApplied=true;}}catch(_){}})();`;
  browser.contentScripts.register({
    matches: ["http://*/*", "https://*/*"],
    js: [{ code: runner }],
    runAt: "document_start",
    allFrames: true,
    matchAboutBlank: true
  }).then((handle) => {
    if (seq === fpScriptRegistrationSeq) {
      registeredFpScript = handle;
    } else if (handle && typeof handle.unregister === "function") {
      handle.unregister().catch(() => {});
    }
  }).catch(() => {});
}

function handleNativeMessage(msg) {
  if (msg?.type === "checkAdblockResult" && typeof msg.requestId === "string") {
    resolvePendingAdblockCheck(msg);
    return;
  }
  if (msg?.type !== "updateConfig" || !msg.config) return;
  nativeConnected = false;
  savedNoProxyConfirmed = false;
  applyConfigObject(msg.config);
  nativeConfigApplied = true;
  syncListeners();
  nativeConnected = true;
  markConfigReady();
  const hasRoutes = Boolean(
    msg.config.proxy?.globalProxy ||
    msg.config.proxy?.incognitoDefaultProxy ||
    (Array.isArray(msg.config.proxy?.siteRules) && msg.config.proxy.siteRules.length > 0)
  );
  // Replacing the old object also removes proxy credentials persisted by older versions.
  try {
    browser.storage.local.set({
      [STORAGE_CONFIG_KEY]: {
        adblock: msg.config.adblock,
        fingerprint: msg.config.fingerprint,
        cachedImageHosts: msg.config.cachedImageHosts,
        cachedImagesDefault: msg.config.cachedImagesDefault,
        uiLang: msg.config.uiLang || state.uiLang || "en",
        siteZoomLevels: msg.config.siteZoomLevels || {},
        hasProxyRoutes: hasRoutes
      }
    }).catch(() => {});
  } catch (_) {}
  postToNative({ type: "configApplied", revision: msg.revision });
}

function parseUrlSafe(urlStr) {
  try {
    return new URL(urlStr);
  } catch (_) {
    return null;
  }
}

function getHostname(urlStr) {
  const u = parseUrlSafe(urlStr);
  return u ? u.hostname.toLowerCase().replace(/\.$/, "") : "";
}

function isLoopbackHost(host) {
  return host === "127.0.0.1" || host === "localhost" || host === "::1" || host === "[::1]";
}

function normalizedDomain(pattern) {
  return String(pattern || "").toLowerCase().trim().replace(/^\*\./, "");
}

function stripWww(host) {
  return host.startsWith("www.") ? host.slice(4) : host;
}

function hostMatchesDomain(host, domain) {
  if (!host || !domain) return false;
  if (host === domain || host.endsWith("." + domain)) return true;
  const bareHost = stripWww(host);
  const bareDomain = stripWww(domain);
  return Boolean(bareDomain) && (bareHost === bareDomain || bareHost.endsWith("." + bareDomain));
}

function isCachedImageHost(host) {
  const clean = String(host || "").toLowerCase().trim();
  if (!clean) return false;
  const list = Array.isArray(state.cachedImageHosts) ? state.cachedImageHosts : [];
  const optedOut = list.some(pattern => pattern.startsWith("!") && hostMatchesDomain(clean, pattern.slice(1)));
  if (optedOut) return false;
  const optedIn = list.some(pattern => !pattern.startsWith("!") && hostMatchesDomain(clean, pattern));
  if (optedIn) return true;
  return Boolean(state.cachedImagesDefault);
}

function unbracketHost(host) {
  return String(host || "").toLowerCase().replace(/^\[|\]$/g, "");
}

function toGeckoProxyInfo(proxyCfg, isolationKey) {
  const epoch = Number(state.proxy?.networkEpoch) || 1;
  const host = unbracketHost(proxyCfg.host);
  if (proxyCfg.protocol === "socks" || proxyCfg.protocol === "socks5") {
    const info = {
      type: "socks",
      host,
      port: Number(proxyCfg.port),
      proxyDNS: true,
      connectionIsolationKey: "mb-socks-" + epoch + "-" + isolationKey
    };
    if (proxyCfg.username) info.username = proxyCfg.username;
    if (proxyCfg.password) info.password = proxyCfg.password;
    return info;
  }
  const info = {
    type: "http",
    host,
    port: Number(proxyCfg.port),
    connectionIsolationKey: "mb-http-" + epoch + "-" + isolationKey
  };
  if (proxyCfg.username) {
    const credentials = new TextEncoder().encode(proxyCfg.username + ":" + (proxyCfg.password || ""));
    info.proxyAuthorizationHeader = "Basic " + btoa(String.fromCharCode(...credentials));
  }
  return info;
}

let directRoute = { raw: null, info: { type: "direct", connectionIsolationKey: "mb-direct-1" } };
// A canceled request must not return a direct proxy choice during parallel proxy resolution.
const blockedRoute = { blocked: true, info: { type: "socks", host: "127.0.0.1", port: 1, proxyDNS: true } };
let globalRoute = directRoute;
let privateRoute = directRoute;
const privateTabIds = new Map();
let siteRoutes = [];
let hasProxyRoutes = false;
let blockedDomainRules = new Map(); // domain -> Array<{ domain, pathPrefix, thirdParty, isException, important, types, excludedTypes, domains, excludedDomains, engine, rawRule }>
let exceptionDomainRules = new Map();
const adblockNativeCache = new Map();
const pendingAdblockChecks = new Map();
const inFlightAdblockChecks = new Map();
let adblockCheckSeq = 0;
let requestHeaderOverrides = new Map();

function clearPendingAdblockChecks() {
  for (const pending of pendingAdblockChecks.values()) {
    clearTimeout(pending.timer);
    pending.resolve(null);
  }
  pendingAdblockChecks.clear();
  inFlightAdblockChecks.clear();
}

function resolvePendingAdblockCheck(msg) {
  const pending = pendingAdblockChecks.get(msg.requestId);
  if (!pending) return;
  pendingAdblockChecks.delete(msg.requestId);
  clearTimeout(pending.timer);
  pending.resolve({
    blocked: Boolean(msg.blocked),
    engine: String(msg.engine || "AdGuard"),
    rule: String(msg.rule || ""),
  });
}

function addRuleEntry(domain, entry, targetMap) {
  if (!domain) return;
  let arr = targetMap.get(domain);
  if (!arr) {
    arr = [];
    targetMap.set(domain, arr);
  }
  arr.push(entry);
}

function normalizeResourceType(type) {
  switch (String(type || "").toLowerCase()) {
    case "sub_frame":
      return "subdocument";
    case "imageset":
      return "image";
    case "beacon":
      return "ping";
    case "main_frame":
      return "document";
    default:
      return String(type || "other").toLowerCase();
  }
}

function parseRuleItem(item, engine) {
  if (!item) return;
  if (typeof item === "string") {
    const d = normalizedDomain(item);
    if (d) {
      addRuleEntry(d, {
        domain: d, pathPrefix: "", thirdParty: false, firstPartyOnly: false, isException: false, important: false,
        types: [], excludedTypes: [], domains: [], excludedDomains: [], engine, rawRule: "||" + d + "^"
      }, blockedDomainRules);
    }
    return;
  }
  const d = normalizedDomain(item.domain);
  if (!d) return;
  const isException = Boolean(item.isException);
  const entry = {
    domain: d,
    pathPrefix: item.pathPrefix || "",
    thirdParty: Boolean(item.thirdParty),
    firstPartyOnly: Boolean(item.firstPartyOnly),
    isException,
    important: Boolean(item.important),
    types: Array.isArray(item.types) ? item.types : [],
    excludedTypes: Array.isArray(item.excludedTypes) ? item.excludedTypes : [],
    domains: Array.isArray(item.domains) ? item.domains : [],
    excludedDomains: Array.isArray(item.excludedDomains) ? item.excludedDomains : [],
    engine,
    rawRule: item.raw || ("||" + d + "^")
  };
  addRuleEntry(d, entry, isException ? exceptionDomainRules : blockedDomainRules);
}

function prepareRequestFilters() {
  const epoch = Number(state.proxy?.networkEpoch) || 1;
  directRoute = { raw: null, info: { type: "direct", connectionIsolationKey: "mb-direct-" + epoch } };
  const route = raw => {
    if (!raw || raw.protocol === "direct") return directRoute;
    const port = Number(raw.port);
    if (!["http", "socks", "socks5"].includes(raw.protocol) ||
        typeof raw.host !== "string" || !raw.host || /[\s/@?#]/.test(raw.host) ||
        !Number.isInteger(port) || port < 1 || port > 65535) {
      return state.proxy.killSwitch ? blockedRoute : directRoute;
    }
    return { raw, info: toGeckoProxyInfo(raw, raw.id || generateArchiveToken()) };
  };
  globalRoute = route(state.proxy.globalProxy);
  privateRoute = route(state.proxy.incognitoDefaultProxy);
  for (const [id, key] of privateTabIds) {
    if (typeof state.proxy.incognitoTabPolicies?.[key] !== "boolean") privateTabIds.delete(id);
  }
  siteRoutes = (state.proxy.siteRules || []).filter(rule => rule.enabled).map(rule => ({
    domain: normalizedDomain(rule.domainPattern),
    allResources: rule.proxyAllSubresources,
    route: route(rule.proxy)
  }));

  hasProxyRoutes = globalRoute !== directRoute ||
    (privateRoute !== directRoute && state.proxy.hasIncognitoTabs !== false) ||
    siteRoutes.some(r => r.route !== directRoute);

  blockedDomainRules = new Map();
  exceptionDomainRules = new Map();
  adblockNativeCache.clear();
  // Old replies may finish their original requests, never enter the new cache.
  inFlightAdblockChecks.clear();
  if (state.adblock.adGuardEnabled) {
    const structured = state.adblock.adGuardRules;
    if (Array.isArray(structured) && structured.length) {
      for (const item of structured) parseRuleItem(item, "AdGuard");
    } else {
      for (const pattern of state.adblock.adGuardDomains || []) parseRuleItem(pattern, "AdGuard");
    }
  }
  if (state.adblock.uBlockEnabled) {
    const structured = state.adblock.uBlockRules;
    if (Array.isArray(structured) && structured.length) {
      for (const item of structured) parseRuleItem(item, "uBlock Origin");
    } else {
      for (const pattern of state.adblock.uBlockDomains || []) parseRuleItem(pattern, "uBlock Origin");
    }
  }
  if (!blockedDomainRules.size && Array.isArray(state.adblock.blockedDomains)) {
    for (const pattern of state.adblock.blockedDomains) {
      const domain = normalizedDomain(pattern);
      const isUBlock = /analytics|facebook|hotjar/.test(domain);
      const enabled = isUBlock ? state.adblock.uBlockEnabled : state.adblock.adGuardEnabled;
      if (domain && enabled) parseRuleItem(domain, isUBlock ? "uBlock Origin" : "AdGuard");
    }
  }

  const fp = state.fingerprint || {};
  const overridePairs = [];
  if (!fp.desktopMode && fp.customUserAgent) {
    overridePairs.push(["User-Agent", fp.customUserAgent]);
  }
  if (fp.acceptLanguage) {
    overridePairs.push(["Accept-Language", fp.acceptLanguage]);
  }
  if (fp.sendDnt) {
    overridePairs.push(["DNT", "1"]);
  }
  if (fp.sendGpc) {
    overridePairs.push(["Sec-GPC", "1"]);
  }
  const blockedCustom = new Set([
    "host",
    "content-length",
    "connection",
    "transfer-encoding",
    "proxy-authorization",
    "proxy-connection",
    "cookie",
    "referer",
    "origin",
    "authorization",
    "x-mb-archive-token",
    "x-mb-archive-referer"
  ]);
  if (fp.customHeaders && typeof fp.customHeaders === "object") {
    for (const [k, v] of Object.entries(fp.customHeaders)) {
      const cleanKey = String(k || "").trim();
      const cleanVal = String(v || "").trim();
      const lowerKey = cleanKey.toLowerCase();
      if (
        cleanKey &&
        cleanVal &&
        !/[\r\n]/.test(cleanKey) &&
        !/[\r\n]/.test(cleanVal) &&
        !blockedCustom.has(lowerKey) &&
        !lowerKey.startsWith("sec-ch-ua")
      ) {
        overridePairs.push([cleanKey, cleanVal]);
      }
    }
  }
  requestHeaderOverrides = new Map(
    overridePairs.map(([name, value]) => [name.toLowerCase(), { name, value }])
  );
}

function getTopLevelHost(details) {
  if (details.type === "main_frame") return getHostname(details.url);
  const ancestors = details.frameAncestors;
  if (Array.isArray(ancestors) && ancestors.length) {
    const topHost = getHostname(ancestors[ancestors.length - 1]?.url);
    if (topHost) return topHost;
  }
  const docUrl = details.documentUrl || "";
  const originUrl = details.originUrl || "";
  if (details.tabId >= 0 && (originUrl.startsWith("moz-extension://") || !/^https?:/i.test(docUrl))) {
    pruneArchiveSessions();
    const archiveEntry = archiveTabHosts.get(details.tabId);
    if (archiveEntry && archiveEntry.expiresAt > Date.now() && archiveEntry.docHost) {
      return archiveEntry.docHost;
    }
  }
  return getHostname(docUrl || originUrl || details.url);
}

function selectProxy(details, reqHost = getHostname(details.url)) {
  if (isLoopbackHost(reqHost)) {
    return directRoute;
  }
  const topLevel = details.type === "main_frame";
  if (siteRoutes.length) {
    const docHost = topLevel ? "" : getTopLevelHost(details);
    const parent = docHost && siteRoutes.find(r => r.allResources && hostMatchesDomain(docHost, r.domain));
    if (state.proxy.killSwitch && parent && parent.route !== directRoute) return parent.route;
    const target = siteRoutes.find(r => (topLevel || r.allResources) && hostMatchesDomain(reqHost, r.domain));
    if (target || parent) return (target || parent).route;
  }
  if (details.incognito) {
    const policies = state.proxy.incognitoTabPolicies;
    const policy = policies?.[privateTabIds.get(details.tabId)];
    if (typeof policy === "boolean") {
      return policy === false ? directRoute : privateRoute;
    }
    const knownPolicies = policies && typeof policies === "object" ? Object.values(policies) : [];
    if (knownPolicies.length > 0 && knownPolicies.every(v => v === false)) {
      return directRoute;
    }
    if (!policies && (state.proxy.hasAnyIncognitoTabs || state.proxy.hasIncognitoTabs) && state.proxy.incognitoActiveProxyEnabled === false) {
      return directRoute;
    }
    return privateRoute;
  }
  return globalRoute;
}

const allRequests = { urls: ["<all_urls>"] };
const proxyAuthAttempts = new Set();
const archiveSessions = new Map();
const archiveTabHosts = new Map();

function pruneArchiveSessions() {
  const now = Date.now();
  for (const [token, entry] of archiveSessions) {
    if (!entry || entry.expiresAt <= now) {
      archiveSessions.delete(token);
      if (entry && entry.tabId >= 0) {
        const tabEntry = archiveTabHosts.get(entry.tabId);
        if (tabEntry) {
          tabEntry.count -= 1;
          if (tabEntry.count <= 0) archiveTabHosts.delete(entry.tabId);
        }
      }
    }
  }
  for (const [tabId, tabEntry] of archiveTabHosts) {
    if (!tabEntry || tabEntry.expiresAt <= now || tabEntry.count <= 0) {
      archiveTabHosts.delete(tabId);
    }
  }
}

function generateArchiveToken() {
  try {
    const bytes = new Uint8Array(16);
    crypto.getRandomValues(bytes);
    return Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
  } catch (_) {
    return Math.random().toString(36).slice(2) + Date.now().toString(36);
  }
}

function computeArchiveReferer(rawReferer, reqUrl, policy) {
  if (!rawReferer || policy === "no-referrer") return null;
  const refParsed = parseUrlSafe(rawReferer);
  const reqParsed = parseUrlSafe(reqUrl);
  if (!refParsed || !reqParsed || !/^https?:$/i.test(refParsed.protocol)) return null;
  if (refParsed.protocol === "https:" && reqParsed.protocol !== "https:") return null;
  const sameOrigin = refParsed.origin === reqParsed.origin;
  if (policy === "same-origin") return sameOrigin ? refParsed.href : null;
  if (policy === "origin" || policy === "strict-origin") return refParsed.origin + "/";
  return sameOrigin ? refParsed.href : refParsed.origin + "/";
}

function guardedRoute(details, host) {
  if (!nativeConfigApplied) return blockedRoute;
  if (!hasProxyRoutes && !(details.incognito && privateRoute !== directRoute)) return directRoute;
  const route = selectProxy(details, host);
  if (state.proxy.killSwitch && route !== directRoute && !nativeConnected) return blockedRoute;
  return route;
}

function proxyChoice(details) {
  const route = guardedRoute(details);
  // A terminating null excludes Gecko's default proxy from the fallback chain.
  return route.blocked || (state.proxy.killSwitch && route !== directRoute)
    ? [route.info, null] : route.info;
}

function handleProxyRequest(details) {
  if (nativeConfigApplied) return proxyChoice(details);
  if (isLoopbackHost(getHostname(details.url))) return directRoute.info;
  if (savedNoProxyConfirmed && !details.incognito) return directRoute.info;
  return configReadyPromise.then(() => proxyChoice(details));
}

function handleAuthRequired(details) {
  if (!details.isProxy) return {};
  const proxy = guardedRoute(details).raw;
  if (proxy?.protocol !== "http" || !proxy.username ||
      unbracketHost(proxy.host) !== unbracketHost(details.challenger?.host) ||
      Number(proxy.port) !== Number(details.challenger.port)) return {};
  if (proxyAuthAttempts.has(details.requestId)) return { cancel: true };
  proxyAuthAttempts.add(details.requestId);
  return { authCredentials: { username: proxy.username, password: proxy.password || "" } };
}

function handleAuthCleanup(details) {
  proxyAuthAttempts.delete(details.requestId);
}

let pendingBlockedCount = 0;
let blockedSample = [];
const COLLAPSIBLE_BLOCK_TYPES = new Set(["sub_frame", "image", "imageset", "object"]);
const pendingCollapseBatches = new Map();

function scheduleBlockedElementCollapse(details) {
  if (!details || details.tabId < 0 || !COLLAPSIBLE_BLOCK_TYPES.has(details.type)) return;
  const targetFrameId = details.type === "sub_frame"
    ? (typeof details.parentFrameId === "number" && details.parentFrameId >= 0 ? details.parentFrameId : 0)
    : (typeof details.frameId === "number" && details.frameId >= 0 ? details.frameId : 0);
  const key = `${details.tabId}:${targetFrameId}`;
  let batch = pendingCollapseBatches.get(key);
  if (!batch) {
    batch = { tabId: details.tabId, frameId: targetFrameId, items: new Map(), timer: null };
    pendingCollapseBatches.set(key, batch);
  }
  if (batch.items.size < 60) {
    batch.items.set(details.url, details.type);
  }
  if (!batch.timer) {
    batch.timer = setTimeout(() => {
      pendingCollapseBatches.delete(key);
      const items = Array.from(batch.items.entries(), ([url, type]) => ({ url, type }));
      if (!items.length) return;
      try {
        browser.tabs.sendMessage(
          batch.tabId,
          { type: "collapseBlockedElements", items },
          { frameId: batch.frameId }
        ).catch(() => {});
      } catch (_) {}
    }, 50);
  }
}

function recordBlocked(details, domain, rule, engine) {
  if (details?.incognito) return;
  pendingBlockedCount++;
  if (blockedSample.length === 80) blockedSample.shift();
  blockedSample.push({ url: details.url, domain, rule, engine, timestampMs: Date.now() });
  if (pendingBlockedCount === 1) {
    setTimeout(() => {
      postToNative({ type: "adBlockedBatch", count: pendingBlockedCount, events: blockedSample.reverse() });
      blockedSample = [];
      pendingBlockedCount = 0;
    }, 250);
  }
}

function isSameSiteHost(a, b) {
  if (!a || !b) return true;
  if (a === b) return true;
  const ba = stripWww(a);
  const bb = stripWww(b);
  return ba === bb || ba.endsWith("." + bb) || bb.endsWith("." + ba);
}

function handleBeforeRequest(details) {
  const parsed = parseUrlSafe(details.url);
  if (!parsed) return {};
  const host = parsed.hostname.toLowerCase().replace(/\.$/, "");
  if (!host || isLoopbackHost(host) || !/^(https?|wss?):$/.test(parsed.protocol)) return {};
  const adDecision = evalLocalAdblock(details, parsed, host);
  if (adDecision === true) return { cancel: true };
  if (adDecision === null && Boolean(state.adblock?.hasRustSubscriptions) && nativePort) {
    if (!nativeConfigApplied) {
      return configReadyPromise.then(() => nativeConfigApplied ? handleBeforeRequest(details) : { cancel: true });
    }
    if (state.proxy.killSwitch && guardedRoute(details, host).blocked) return { cancel: true };
    return queryNativeAdblock(details, host);
  }
  if (!nativeConfigApplied) {
    return configReadyPromise.then(() => nativeConfigApplied ? handleBeforeRequest(details) : { cancel: true });
  }
  if (state.proxy.killSwitch && guardedRoute(details, host).blocked) return { cancel: true };
  return {};
}

function hostMatchesDomainList(host, patterns) {
  if (!host) return false;
  for (const p of patterns) {
    if (host === p || host.endsWith("." + p)) return true;
  }
  return false;
}

function ruleMatchesRequest(r, parsed, isMainFrame, isThirdParty, reqType, topHost) {
  if (r.thirdParty && (!isThirdParty || isMainFrame)) return false;
  if (r.firstPartyOnly && isThirdParty) return false;
  if (r.pathPrefix && !parsed.pathname.startsWith(r.pathPrefix)) return false;
  if (r.types.length && !r.types.includes(reqType)) return false;
  if (r.excludedTypes.length && r.excludedTypes.includes(reqType)) return false;
  if (r.domains.length && !hostMatchesDomainList(topHost, r.domains)) return false;
  if (r.excludedDomains.length && hostMatchesDomainList(topHost, r.excludedDomains)) return false;
  return true;
}

function findMatchingRuleInMap(map, host, parsed, isMainFrame, isThirdParty, reqType, topHost, requireImportant = false) {
  for (let candidate = host; candidate;) {
    const rules = map.get(candidate);
    if (rules) {
      for (const r of rules) {
        if (requireImportant && !r.important) continue;
        if (ruleMatchesRequest(r, parsed, isMainFrame, isThirdParty, reqType, topHost)) return r;
      }
    }
    const dot = candidate.indexOf(".");
    candidate = dot >= 0 ? candidate.slice(dot + 1) : "";
  }
  return null;
}

function evalLocalAdblock(details, parsed, host) {
  if (!blockedDomainRules.size && !exceptionDomainRules.size) return null;
  const isMainFrame = details.type === "main_frame";
  const topHost = isMainFrame ? host : getTopLevelHost(details);
  const isThirdParty = !isMainFrame && !isSameSiteHost(host, topHost);
  const reqType = normalizeResourceType(details.type);

  const importantBlock = findMatchingRuleInMap(blockedDomainRules, host, parsed, isMainFrame, isThirdParty, reqType, topHost, true);
  if (importantBlock) {
    recordBlocked(details, host, importantBlock.rawRule, importantBlock.engine);
    scheduleBlockedElementCollapse(details);
    return true;
  }
  const exceptionMatch = findMatchingRuleInMap(exceptionDomainRules, host, parsed, isMainFrame, isThirdParty, reqType, topHost, false);
  if (exceptionMatch) return false;

  const blockMatch = findMatchingRuleInMap(blockedDomainRules, host, parsed, isMainFrame, isThirdParty, reqType, topHost, false);
  if (blockMatch) {
    recordBlocked(details, host, blockMatch.rawRule, blockMatch.engine);
    scheduleBlockedElementCollapse(details);
    return true;
  }
  return null;
}

function queryNativeAdblock(details, host) {
  const reqType = normalizeResourceType(details.type);
  const sourceUrl = details.documentUrl || details.originUrl || details.url;
  const cacheKey = `${Boolean(details.incognito)}|${reqType}|${getHostname(sourceUrl)}|${details.url}`;
  const cached = adblockNativeCache.get(cacheKey);
  if (cached) return applyAdblockDecision(details, host, cached);
  let check = inFlightAdblockChecks.get(cacheKey);
  if (!check) {
    const requestId = `ab-${++adblockCheckSeq}`;
    check = new Promise((resolve) => {
      const timer = setTimeout(() => {
        pendingAdblockChecks.delete(requestId);
        resolve(null);
      }, 120);
      pendingAdblockChecks.set(requestId, { resolve, timer });
    }).then((decision) => {
      if (inFlightAdblockChecks.get(cacheKey) !== check) return decision;
      inFlightAdblockChecks.delete(cacheKey);
      if (decision) {
        if (adblockNativeCache.size >= 2048) {
          adblockNativeCache.delete(adblockNativeCache.keys().next().value);
        }
        adblockNativeCache.set(cacheKey, decision);
      }
      return decision;
    });
    inFlightAdblockChecks.set(cacheKey, check);
    postToNative({ type: "checkAdblock", requestId, url: details.url, sourceUrl, resourceType: reqType });
  }
  return check.then(decision => applyAdblockDecision(details, host, decision));
}

function applyAdblockDecision(details, host, decision) {
  if (!decision?.blocked) return {};
  recordBlocked(details, host, decision.rule, decision.engine);
  scheduleBlockedElementCollapse(details);
  return { cancel: true };
}

function handleBeforeSendHeaders(details) {
  const host = getHostname(details.url);
  if (isLoopbackHost(host)) return {};
  const checkRoute = hasProxyRoutes || (details.incognito && privateRoute !== directRoute);
  if (checkRoute && state.proxy.killSwitch && /^(https?|wss?):/i.test(details.url)) {
    const expected = guardedRoute(details, host);
    const actual = details.proxyInfo;
    if (expected.blocked || (expected !== directRoute && (
      !actual || actual.type !== expected.info.type || actual.port !== expected.info.port ||
      unbracketHost(actual.host) !== unbracketHost(expected.info.host)
    ))) return { cancel: true };
  }
  const fp = state.fingerprint || {};
  const previous = details.requestHeaders || [];
  const next = [];
  const seenOverrides = new Set();
  const reqOrigin = parseUrlSafe(details.url)?.origin || "";
  let archiveToken = "";
  let archiveReferer = "";
  for (const header of previous) {
    const name = header.name.toLowerCase();
    if (name === "x-mb-archive-token") archiveToken = String(header.value || "");
    else if (name === "x-mb-archive-referer") archiveReferer = String(header.value || "");
  }
  let archiveSession = null;
  if (archiveToken) {
    pruneArchiveSessions();
    const candidate = archiveSessions.get(archiveToken);
    if (candidate && candidate.expiresAt > Date.now()) {
      archiveSession = candidate;
    }
  }
  const computedArchiveReferer = archiveSession
    ? computeArchiveReferer(archiveReferer || archiveSession.docUrl, details.url, fp.referrerPolicy)
    : null;
  let changed = Boolean(archiveToken || archiveReferer);
  for (const header of previous) {
    const name = header.name.toLowerCase();
    if (name === "x-mb-archive-token" || name === "x-mb-archive-referer") {
      changed = true;
      continue;
    }
    if (archiveSession && name === "origin" && String(header.value || "").startsWith("moz-extension://")) {
      changed = true;
      continue;
    }
    if (archiveSession && name === "referer") {
      changed = true;
      continue;
    }
    if (details.incognito && name === "cookie") {
      changed = true;
      continue;
    }
    if (!fp.sendClientHints && name.startsWith("sec-ch-ua")) {
      changed = true;
      continue;
    }
    if (!fp.sendDnt && name === "dnt") {
      changed = true;
      continue;
    }
    if (!fp.sendGpc && name === "sec-gpc") {
      changed = true;
      continue;
    }
    if (name === "referer" && header.value) {
      if (fp.referrerPolicy === "no-referrer") {
        changed = true;
        continue;
      }
      if (fp.referrerPolicy === "same-origin") {
        const refOrigin = parseUrlSafe(header.value)?.origin || "";
        if (!refOrigin || !reqOrigin || refOrigin !== reqOrigin) {
          changed = true;
          continue;
        }
      } else if (fp.referrerPolicy === "strict-origin-when-cross-origin") {
        const refParsed = parseUrlSafe(header.value);
        const reqParsed = parseUrlSafe(details.url);
        if (!refParsed || !reqParsed || (refParsed.protocol === "https:" && reqParsed.protocol !== "https:")) {
          changed = true;
          continue;
        }
        if (refParsed.origin !== reqParsed.origin) {
          const refOrigin = refParsed.origin;
          if (!refOrigin || refOrigin === "null") {
            changed = true;
            continue;
          }
          if (header.value !== refOrigin + "/") {
            next.push({ name: header.name, value: refOrigin + "/" });
            changed = true;
            continue;
          }
        }
      } else if (fp.referrerPolicy === "origin" || fp.referrerPolicy === "strict-origin") {
        const refParsed = parseUrlSafe(header.value);
        const reqParsed = parseUrlSafe(details.url);
        if (fp.referrerPolicy === "strict-origin" && refParsed?.protocol === "https:" && reqParsed?.protocol !== "https:") {
          changed = true;
          continue;
        }
        const refOrigin = refParsed?.origin;
        if (refOrigin && header.value !== refOrigin + "/") {
          next.push({ name: header.name, value: refOrigin + "/" });
          changed = true;
          continue;
        }
      }
    }
    const override = requestHeaderOverrides.get(name);
    if (override) {
      seenOverrides.add(name);
      if (header.value !== override.value) {
        next.push(override);
        changed = true;
        continue;
      }
    }
    next.push(header);
  }
  if (archiveSession && computedArchiveReferer) {
    next.push({ name: "Referer", value: computedArchiveReferer });
    changed = true;
  }
  for (const [name, header] of requestHeaderOverrides) {
    if (!seenOverrides.has(name)) {
      if (details.incognito && name === "cookie") continue;
      if (name === "referer" && (archiveSession || (fp.referrerPolicy && fp.referrerPolicy !== "default"))) continue;
      if (!fp.sendClientHints && name.startsWith("sec-ch-ua")) continue;
      next.push(header);
      changed = true;
    }
  }
  return changed ? { requestHeaders: next } : {};
}

function handleHeadersReceived(details) {
  if (!details.incognito || !Array.isArray(details.responseHeaders)) return {};
  let changed = false;
  const filtered = details.responseHeaders.filter(h => {
    if (h.name && h.name.toLowerCase() === "set-cookie") {
      changed = true;
      return false;
    }
    return true;
  });
  return changed ? { responseHeaders: filtered } : {};
}

let proxyListenerActive = false;
let authListenerActive = false;
let adblockListenerActive = false;
let headerListenerActive = false;
let responseCookieListenerActive = false;
let imageResilienceListenerActive = false;

const TRANSIENT_IMAGE_ERROR_RE = /(?:NET_RESET|NET_INTERRUPT|NET_TIMEOUT|PARTIAL_TRANSFER|CONNECTION_REFUSED|UNKNOWN_HOST|UNKNOWN_PROXY_HOST|PROXY_CONNECTION_REFUSED|PROXY_GATEWAY_TIMEOUT|PROXY_BAD_GATEWAY|OFFLINE|NET_EMPTY_RESPONSE|SOCKS)/i;
const TRANSIENT_IMAGE_STATUS_CODES = new Set([408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524]);
const IMAGE_RESILIENCE_FILTER = { urls: ["http://*/*", "https://*/*"], types: ["image", "imageset"] };
const pendingTransientImageErrors = new Map();

function queueTransientImageError(details, reason, statusCode) {
  if (!details || details.tabId < 0 || !details.url) return;
  const frameId = typeof details.frameId === "number" && details.frameId >= 0 ? details.frameId : 0;
  const key = `${details.tabId}:${frameId}`;
  let batch = pendingTransientImageErrors.get(key);
  if (!batch) {
    batch = { tabId: details.tabId, frameId, items: new Map(), timer: null };
    pendingTransientImageErrors.set(key, batch);
  }
  if (batch.items.size < 40) {
    batch.items.set(details.url, { url: details.url, reason, statusCode });
  }
  if (!batch.timer) {
    batch.timer = setTimeout(() => {
      pendingTransientImageErrors.delete(key);
      const items = Array.from(batch.items.values());
      if (!items.length) return;
      try {
        browser.tabs.sendMessage(
          batch.tabId,
          { type: "transientImageErrors", items },
          { frameId: batch.frameId }
        ).catch(() => {});
      } catch (_) {}
    }, 80);
  }
}

function handleImageErrorOccurred(details) {
  if (!details || details.tabId < 0 || !details.error) return;
  if (/ABORT/i.test(details.error)) return;
  if (TRANSIENT_IMAGE_ERROR_RE.test(details.error)) {
    queueTransientImageError(details, details.error, 0);
  }
}

function handleImageCompleted(details) {
  if (!details || details.tabId < 0) return;
  if (TRANSIENT_IMAGE_STATUS_CODES.has(details.statusCode)) {
    queueTransientImageError(details, "HTTP_" + details.statusCode, details.statusCode);
  }
}

function routeNeedsHttpAuth(route) {
  return Boolean(route?.raw && route.raw.protocol === "http" && route.raw.username);
}

function syncListeners() {
  // Always keep proxy listener active from boot so no request ever bypasses proxy gating
  if (!proxyListenerActive) {
    proxyListenerActive = true;
    browser.proxy.onRequest.addListener(handleProxyRequest, allRequests);
  }

  const needsAuth = (
    routeNeedsHttpAuth(globalRoute) ||
    routeNeedsHttpAuth(privateRoute) ||
    siteRoutes.some(r => routeNeedsHttpAuth(r.route))
  );
  if (needsAuth !== authListenerActive) {
    authListenerActive = needsAuth;
    if (needsAuth) {
      browser.webRequest.onAuthRequired.addListener(handleAuthRequired, allRequests, ["blocking"]);
      browser.webRequest.onCompleted.addListener(handleAuthCleanup, allRequests);
      browser.webRequest.onErrorOccurred.addListener(handleAuthCleanup, allRequests);
    } else {
      browser.webRequest.onAuthRequired.removeListener(handleAuthRequired);
      browser.webRequest.onCompleted.removeListener(handleAuthCleanup);
      browser.webRequest.onErrorOccurred.removeListener(handleAuthCleanup);
      proxyAuthAttempts.clear();
    }
  }

  const guardRequests = Boolean(state.proxy.killSwitch && hasProxyRoutes);
  const needsAdblock = !nativeConfigApplied || guardRequests || blockedDomainRules.size > 0 ||
    exceptionDomainRules.size > 0 || Boolean(state.adblock?.hasRustSubscriptions);
  if (needsAdblock !== adblockListenerActive) {
    adblockListenerActive = needsAdblock;
    if (needsAdblock) browser.webRequest.onBeforeRequest.addListener(handleBeforeRequest, allRequests, ["blocking"]);
    else browser.webRequest.onBeforeRequest.removeListener(handleBeforeRequest);
  }

  const fp = state.fingerprint || {};
  pruneArchiveSessions();
  const needsHeaders = guardRequests || Boolean(state.proxy?.hasAnyIncognitoTabs || state.proxy?.hasIncognitoTabs) ||
    archiveSessions.size > 0 ||
    !fp.sendClientHints ||
    !fp.sendDnt ||
    !fp.sendGpc ||
    Boolean(fp.referrerPolicy && fp.referrerPolicy !== "unsafe-url") ||
    requestHeaderOverrides.size > 0;
  if (needsHeaders !== headerListenerActive) {
    headerListenerActive = needsHeaders;
    if (needsHeaders) browser.webRequest.onBeforeSendHeaders.addListener(handleBeforeSendHeaders, allRequests, ["blocking", "requestHeaders"]);
    else browser.webRequest.onBeforeSendHeaders.removeListener(handleBeforeSendHeaders);
  }

  const needsIncognitoCookieStrip = Boolean(state.proxy?.hasAnyIncognitoTabs || state.proxy?.hasIncognitoTabs);
  if (needsIncognitoCookieStrip !== responseCookieListenerActive) {
    responseCookieListenerActive = needsIncognitoCookieStrip;
    if (needsIncognitoCookieStrip) {
      browser.webRequest.onHeadersReceived.addListener(handleHeadersReceived, allRequests, ["blocking", "responseHeaders"]);
    } else {
      browser.webRequest.onHeadersReceived.removeListener(handleHeadersReceived);
    }
  }

  if (!imageResilienceListenerActive) {
    imageResilienceListenerActive = true;
    browser.webRequest.onErrorOccurred.addListener(handleImageErrorOccurred, IMAGE_RESILIENCE_FILTER);
    browser.webRequest.onCompleted.addListener(handleImageCompleted, IMAGE_RESILIENCE_FILTER);
  }
}

const PRIVILEGED_RELAY_TYPES = new Set([
  "configApplied",
  "adBlockedBatch",
  "checkAdblock",
  "tabCommandResult",
  "credentialsSubmitted",
  "offlineScroll",
  "archiveProgress",
  "pageScroll",
  "pageContentVisible",
  "contextImage",
  "contextLink",
  "contextAudio",
  "pageImagesObserved",
  "lookupCachedImages",
  "pageImagesDiscovered",
  "pageTextDiscovered"
]);

function fingerprintScript(sender) {
  return (sender?.tab?.incognito ? state.fingerprint.incognitoAntiFingerprintJs : state.fingerprint.antiFingerprintJs) || "";
}

function imageCacheEnabled(host, sender) {
  return Boolean(host && !isLoopbackHost(host) && !sender?.tab?.incognito && isCachedImageHost(host));
}

function pageZoom(host) {
  const zoom = host && state.siteZoomLevels ? Number(state.siteZoomLevels[host]) || 100 : 100;
  return Math.max(50, Math.min(200, zoom));
}

// Relay content script events back to Kotlin
browser.runtime.onMessage.addListener((msg, sender) => {
  if (msg?.type === "bindPrivateTab") {
    const tabId = sender?.tab?.id;
    const validTabId = typeof tabId === "number" && tabId >= 0;
    if (sender?.tab?.incognito && sender.frameId === 0 && validTabId && typeof msg.policyId === "string") {
      privateTabIds.set(tabId, msg.policyId);
    }
    return Promise.resolve({
      ok: typeof msg.policyId === "string" && validTabId && privateTabIds.get(tabId) === msg.policyId
    });
  }
  if (msg?.type === "getDocumentConfig") {
    // At document_start the tab may still report the URL of the previous page.
    const host = getHostname(msg.url || "");
    return Promise.resolve({
      uiLang: state.uiLang || "en",
      js: msg.fingerprintApplied ? "" : fingerprintScript(sender),
      css: String(state.adblock?.cosmeticCss || ""),
      zoomPercent: pageZoom(host),
      enabled: imageCacheEnabled(host, sender)
    });
  }
  if (msg && msg.type === "getFingerprintScript") {
    return Promise.resolve({ js: fingerprintScript(sender), uiLang: state.uiLang || "en" });
  }
  if (msg && msg.type === "getUiLang") {
    return Promise.resolve({ uiLang: state.uiLang || "en" });
  }
  if (msg && msg.type === "getSiteCacheConfig") {
    const host = getHostname(msg.url || "") || String(msg.host || "").toLowerCase().trim();
    const uiLang = state.uiLang || "en";
    return Promise.resolve({ enabled: imageCacheEnabled(host, sender), uiLang });
  }
  if (msg && msg.type === "getCosmeticCss") {
    return Promise.resolve({
      css: String(state.adblock?.cosmeticCss || "")
    });
  }
  if (msg && msg.type === "getPageZoom") {
    return Promise.resolve({ zoomPercent: pageZoom(getHostname(msg.url || sender?.tab?.url || "")) });
  }
  if (msg && msg.type === "beginArchiveSession") {
    pruneArchiveSessions();
    const token = generateArchiveToken();
    const docUrl = String(msg.documentUrl || sender?.tab?.url || "");
    const docHost = getHostname(docUrl);
    const tabId = typeof sender?.tab?.id === "number" ? sender.tab.id : -1;
    const expiresAt = Date.now() + 120_000;
    archiveSessions.set(token, { tabId, docUrl, docHost, expiresAt });
    if (tabId >= 0 && docHost) {
      const existing = archiveTabHosts.get(tabId);
      archiveTabHosts.set(tabId, {
        docHost,
        count: (existing?.count || 0) + 1,
        expiresAt: Math.max(existing?.expiresAt || 0, expiresAt),
      });
    }
    syncListeners();
    return Promise.resolve({ token });
  }
  if (msg && msg.type === "endArchiveSession") {
    const token = String(msg.token || "");
    const entry = archiveSessions.get(token);
    if (entry) {
      archiveSessions.delete(token);
      if (entry.tabId >= 0) {
        const tabEntry = archiveTabHosts.get(entry.tabId);
        if (tabEntry) {
          tabEntry.count -= 1;
          if (tabEntry.count <= 0) archiveTabHosts.delete(entry.tabId);
        }
      }
    }
    pruneArchiveSessions();
    syncListeners();
    return Promise.resolve({ ok: true });
  }
  if (!msg || typeof msg.type !== "string" || PRIVILEGED_RELAY_TYPES.has(msg.type)) {
    return Promise.resolve({ ok: false });
  }
  postToNative({
    ...msg,
    tabUrl: sender?.tab?.url || ""
  });
  return Promise.resolve({ ok: true });
});

prepareRequestFilters();
syncListeners();
connectNative();
