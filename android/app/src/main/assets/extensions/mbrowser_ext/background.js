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
    blockedDomains: []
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
  cachedImagesDefault: true
};

let nativeConfigApplied = false;
let storageHydrated = false;
let resolveConfigReady = null;
const configReadyPromise = new Promise((resolve) => {
  resolveConfigReady = resolve;
});
// Safety timeout so boot never deadlocks permanently if native fails to start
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

// Hydrate last persisted config immediately on extension startup before nativePort finishes connecting
browser.storage.local.get(STORAGE_CONFIG_KEY).then((res) => {
  const saved = res && res[STORAGE_CONFIG_KEY];
  if (!nativeConfigApplied && saved && typeof saved === "object") {
    applyConfigObject(saved);
    storageHydrated = true;
    markConfigReady();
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
      handleNativeMessage(msg);
    });
    port.onDisconnect.addListener(() => {
      if (nativePort === port) nativePort = null;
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
  prepareRequestFilters();
}

function handleNativeMessage(msg) {
  if (msg?.type !== "updateConfig" || !msg.config) return;
  nativeConfigApplied = true;
  applyConfigObject(msg.config);
  markConfigReady();
  // Persist proxy/adblock config (without giant inline JS if needed, though small here) for instant next cold start
  try {
    browser.storage.local.set({
      [STORAGE_CONFIG_KEY]: {
        adblock: msg.config.adblock,
        proxy: msg.config.proxy,
        fingerprint: msg.config.fingerprint,
        cachedImageHosts: msg.config.cachedImageHosts,
        cachedImagesDefault: msg.config.cachedImagesDefault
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
  return u ? u.hostname.toLowerCase() : "";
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

function toGeckoProxyInfo(proxyCfg) {
  const epoch = Number(state.proxy?.networkEpoch) || 1;
  if (!proxyCfg || !proxyCfg.host || proxyCfg.protocol === "direct") {
    return {
      type: "direct",
      connectionIsolationKey: "mb-direct-" + epoch
    };
  }
  if (proxyCfg.protocol === "socks" || proxyCfg.protocol === "socks5") {
    const info = {
      type: "socks",
      host: proxyCfg.host,
      port: Number(proxyCfg.port) || 1080,
      proxyDNS: true,
      connectionIsolationKey: "mb-socks-" + epoch + "-" + (proxyCfg.username || "anon")
    };
    if (proxyCfg.username) info.username = proxyCfg.username;
    if (proxyCfg.password) info.password = proxyCfg.password;
    return info;
  }
  const info = {
    type: "http",
    host: proxyCfg.host,
    port: Number(proxyCfg.port) || 8080,
    connectionIsolationKey: "mb-http-" + epoch + "-" + (proxyCfg.username || "anon")
  };
  if (proxyCfg.username) {
    const credentials = new TextEncoder().encode(proxyCfg.username + ":" + (proxyCfg.password || ""));
    info.proxyAuthorizationHeader = "Basic " + btoa(String.fromCharCode(...credentials));
    info.connectionIsolationKey = "mb-http-" + epoch + "-" + info.proxyAuthorizationHeader;
  }
  return info;
}

let directRoute = { raw: null, info: { type: "direct", connectionIsolationKey: "mb-direct-1" } };
let globalRoute = directRoute;
let privateRoute = directRoute;
let siteRoutes = [];
let blockedDomainRules = new Map(); // domain -> Array<{ domain, pathPrefix, thirdParty, engine, rawRule }>
let requestHeaderOverrides = new Map();

function addRuleEntry(domain, pathPrefix, thirdParty, engine, rawRule) {
  if (!domain) return;
  let arr = blockedDomainRules.get(domain);
  if (!arr) {
    arr = [];
    blockedDomainRules.set(domain, arr);
  }
  arr.push({ domain, pathPrefix: pathPrefix || "", thirdParty: Boolean(thirdParty), engine, rawRule });
}

function parseRuleItem(item, engine) {
  if (!item) return;
  if (typeof item === "string") {
    const d = normalizedDomain(item);
    if (d) addRuleEntry(d, "", false, engine, "||" + d + "^");
    return;
  }
  const d = normalizedDomain(item.domain);
  if (d) {
    addRuleEntry(d, item.pathPrefix || "", Boolean(item.thirdParty), engine, item.raw || ("||" + d + "^"));
  }
}

function prepareRequestFilters() {
  const epoch = Number(state.proxy?.networkEpoch) || 1;
  directRoute = { raw: null, info: { type: "direct", connectionIsolationKey: "mb-direct-" + epoch } };
  const route = raw => raw ? { raw, info: toGeckoProxyInfo(raw) } : directRoute;
  globalRoute = route(state.proxy.globalProxy);
  privateRoute = route(state.proxy.incognitoDefaultProxy);
  siteRoutes = (state.proxy.siteRules || []).filter(rule => rule.enabled).map(rule => ({
    domain: normalizedDomain(rule.domainPattern),
    allResources: rule.proxyAllSubresources,
    route: route(rule.proxy)
  }));

  blockedDomainRules = new Map();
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
  const blockedCustom = new Set(["host", "content-length", "connection", "transfer-encoding", "proxy-authorization"]);
  if (fp.customHeaders && typeof fp.customHeaders === "object") {
    for (const [k, v] of Object.entries(fp.customHeaders)) {
      const cleanKey = String(k || "").trim();
      const cleanVal = String(v || "").trim();
      if (cleanKey && cleanVal && !blockedCustom.has(cleanKey.toLowerCase())) {
        overridePairs.push([cleanKey, cleanVal]);
      }
    }
  }
  requestHeaderOverrides = new Map(
    overridePairs.map(([name, value]) => [name.toLowerCase(), { name, value }])
  );
  syncListeners();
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

function selectProxy(details) {
  const reqHost = getHostname(details.url);
  if (isLoopbackHost(reqHost)) {
    return directRoute;
  }
  const topLevel = details.type === "main_frame";
  if (siteRoutes.length) {
    const docHost = getTopLevelHost(details);
    for (const rule of siteRoutes) {
      if (topLevel ? hostMatchesDomain(reqHost, rule.domain)
          : rule.allResources && (hostMatchesDomain(docHost, rule.domain) || hostMatchesDomain(reqHost, rule.domain))) {
        return rule.route;
      }
    }
  }
  if (details.incognito) {
    if (state.proxy?.incognitoActiveProxyEnabled === false) return directRoute;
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

function handleProxyRequest(details) {
  if (!nativeConfigApplied && !storageHydrated) {
    return configReadyPromise.then(() => selectProxy(details).info);
  }
  return selectProxy(details).info;
}

function handleAuthRequired(details) {
  if (!details.isProxy) return {};
  const proxy = selectProxy(details).raw;
  if (proxy?.protocol !== "http" || !proxy.username ||
      proxy.host.toLowerCase() !== details.challenger?.host?.toLowerCase() ||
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
  const host = parsed.hostname.toLowerCase();
  if (!host || isLoopbackHost(host)) return {};
  const isMainFrame = details.type === "main_frame";
  const topHost = isMainFrame ? host : getTopLevelHost(details);
  const isThirdParty = !isMainFrame && !isSameSiteHost(host, topHost);

  for (let candidate = host; candidate;) {
    const rules = blockedDomainRules.get(candidate);
    if (rules) {
      for (const r of rules) {
        if (r.thirdParty && (!isThirdParty || isMainFrame)) continue;
        if (r.pathPrefix && !parsed.pathname.startsWith(r.pathPrefix)) continue;
        recordBlocked(details, host, r.rawRule, r.engine);
        scheduleBlockedElementCollapse(details);
        return { cancel: true };
      }
    }
    const dot = candidate.indexOf(".");
    candidate = dot >= 0 ? candidate.slice(dot + 1) : "";
  }
  return {};
}

function handleBeforeSendHeaders(details) {
  if (isLoopbackHost(getHostname(details.url))) return {};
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
        if (refOrigin && reqOrigin && refOrigin !== reqOrigin) {
          changed = true;
          continue;
        }
      } else if (fp.referrerPolicy === "origin" || fp.referrerPolicy === "strict-origin") {
        const refOrigin = parseUrlSafe(header.value)?.origin;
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
    (Boolean(state.proxy.hasIncognitoTabs) && routeNeedsHttpAuth(privateRoute)) ||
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

  const needsAdblock = blockedDomainRules.size > 0;
  if (needsAdblock !== adblockListenerActive) {
    adblockListenerActive = needsAdblock;
    if (needsAdblock) browser.webRequest.onBeforeRequest.addListener(handleBeforeRequest, allRequests, ["blocking"]);
    else browser.webRequest.onBeforeRequest.removeListener(handleBeforeRequest);
  }

  const fp = state.fingerprint || {};
  pruneArchiveSessions();
  const needsHeaders = Boolean(state.proxy?.hasIncognitoTabs) ||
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

// Relay content script events back to Kotlin
browser.runtime.onMessage.addListener((msg, sender) => {
  if (msg && msg.type === "getFingerprintScript") {
    return Promise.resolve({
      js: (sender?.tab?.incognito ? state.fingerprint.incognitoAntiFingerprintJs : state.fingerprint.antiFingerprintJs) || ""
    });
  }
  if (msg && msg.type === "getSiteCacheConfig") {
    const host = getHostname(msg.url || "") || String(msg.host || "").toLowerCase().trim();
    if (isLoopbackHost(host)) return Promise.resolve({ enabled: false });
    return Promise.resolve({
      enabled: Boolean(!sender?.tab?.incognito && isCachedImageHost(host))
    });
  }
  if (msg && msg.type === "getCosmeticCss") {
    return Promise.resolve({
      css: String(state.adblock?.cosmeticCss || "")
    });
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
  postToNative({
    ...msg,
    tabUrl: sender?.tab?.url || ""
  });
  return Promise.resolve({ ok: true });
});

prepareRequestFilters();
connectNative();
