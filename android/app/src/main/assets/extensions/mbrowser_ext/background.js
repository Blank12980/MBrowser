// MBrowser Built-in GeckoView Background Bridge
// Handles per-site & Incognito SOCKS5/HTTP proxying, AdGuard/uBlock request blocking,
// header/fingerprint enforcement, and native Kotlin <-> content.js command routing.

const NATIVE_APP = "mbrowser_ext";

let state = {
  adblock: {
    adGuardEnabled: true,
    uBlockEnabled: true,
    adGuardDomains: [
      "doubleclick.net",
      "googlesyndication.com",
      "googleadservices.com",
      "adservice.google.com",
      "adservice.google.ru",
      "mc.yandex.ru",
      "an.yandex.ru",
      "adfox.yandex.ru",
      "bs.yandex.ru",
      "yabs.yandex.ru",
      "ads.vk.com",
      "ad.mail.ru",
      "rs.mail.ru",
      "criteo.com",
      "outbrain.com",
      "taboola.com"
    ],
    uBlockDomains: [
      "google-analytics.com",
      "googletagmanager.com",
      "connect.facebook.net",
      "pixel.facebook.com",
      "hotjar.com",
      "cdn.segment.com",
      "api.segment.io",
      "mixpanel.com",
      "amplitude.com",
      "clarity.ms"
    ],
    cosmeticCss: "",
    blockedDomains: []
  },
  proxy: {
    globalProxy: null,
    incognitoDefaultProxy: null,
    hasIncognitoTabs: false,
    siteRules: [],
    incognitoTabPolicies: {}
  },
  fingerprint: {
    customUserAgent: "",
    acceptLanguage: "ru-RU,ru;q=0.9,en-US;q=0.7",
    sendClientHints: false,
    referrerPolicy: "strict-origin",
    sendDnt: true,
    sendGpc: true,
    blockThirdPartyCookies: true,
    antiFingerprintJs: "",
    incognitoAntiFingerprintJs: ""
  },
  cachedImageHosts: []
};

let nativePort = null;
function connectNative() {
  try {
    nativePort = browser.runtime.connectNative(NATIVE_APP);
    nativePort.onMessage.addListener((msg) => {
      handleNativeMessage(msg);
    });
    nativePort.onDisconnect.addListener(() => {
      nativePort = null;
      setTimeout(connectNative, 1500);
    });
  } catch (e) {
    setTimeout(connectNative, 1500);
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

function handleNativeMessage(msg) {
  if (msg?.type !== "updateConfig" || !msg.config) return;
  if (msg.config.adblock) state.adblock = msg.config.adblock;
  if (msg.config.proxy) state.proxy = msg.config.proxy;
  if (msg.config.fingerprint) state.fingerprint = msg.config.fingerprint;
  if (Array.isArray(msg.config.cachedImageHosts)) {
    state.cachedImageHosts = msg.config.cachedImageHosts
      .map(h => String(h || "").toLowerCase().trim())
      .filter(Boolean);
  }
  prepareRequestFilters();
  postToNative({ type: "configApplied", revision: msg.revision });
}

function getHostname(urlStr) {
  try {
    return new URL(urlStr).hostname.toLowerCase();
  } catch (_) {
    return "";
  }
}

function normalizedDomain(pattern) {
  return pattern.toLowerCase().trim().replace(/^\*\./, "");
}

function hostMatchesDomain(host, domain) {
  return domain && (host === domain || host.endsWith("." + domain));
}

function isCachedImageHost(host) {
  const clean = String(host || "").toLowerCase().trim();
  if (!clean || !Array.isArray(state.cachedImageHosts)) return false;
  return state.cachedImageHosts.some(pattern => hostMatchesDomain(clean, pattern));
}

function toGeckoProxyInfo(proxyCfg) {
  if (!proxyCfg || !proxyCfg.host || proxyCfg.protocol === "direct") {
    return { type: "direct" };
  }
  if (proxyCfg.protocol === "socks" || proxyCfg.protocol === "socks5") {
    const info = {
      type: "socks",
      host: proxyCfg.host,
      port: Number(proxyCfg.port) || 1080,
      proxyDNS: true
    };
    if (proxyCfg.username) info.username = proxyCfg.username;
    if (proxyCfg.password) info.password = proxyCfg.password;
    return info;
  }
  const info = {
    type: "http",
    host: proxyCfg.host,
    port: Number(proxyCfg.port) || 8080
  };
  if (proxyCfg.username) {
    const credentials = new TextEncoder().encode(proxyCfg.username + ":" + (proxyCfg.password || ""));
    info.proxyAuthorizationHeader = "Basic " + btoa(String.fromCharCode(...credentials));
    info.connectionIsolationKey = info.proxyAuthorizationHeader;
  }
  return info;
}

const directRoute = { raw: null, info: { type: "direct" } };
let globalRoute = directRoute;
let privateRoute = directRoute;
let siteRoutes = [];
let blockedHosts = new Map();
let requestHeaderOverrides = new Map();

function prepareRequestFilters() {
  const route = raw => raw ? { raw, info: toGeckoProxyInfo(raw) } : directRoute;
  globalRoute = route(state.proxy.globalProxy);
  privateRoute = route(state.proxy.incognitoDefaultProxy);
  siteRoutes = (state.proxy.siteRules || []).filter(rule => rule.enabled).map(rule => ({
    domain: normalizedDomain(rule.domainPattern),
    allResources: rule.proxyAllSubresources,
    route: route(rule.proxy)
  }));
  blockedHosts = new Map();
  if (state.adblock.adGuardEnabled) {
    for (const pattern of state.adblock.adGuardDomains || []) {
      const domain = normalizedDomain(pattern);
      if (domain) blockedHosts.set(domain, "AdGuard");
    }
  }
  if (state.adblock.uBlockEnabled) {
    for (const pattern of state.adblock.uBlockDomains || []) {
      const domain = normalizedDomain(pattern);
      if (domain && !blockedHosts.has(domain)) blockedHosts.set(domain, "uBlock Origin");
    }
  }
  if (!blockedHosts.size && Array.isArray(state.adblock.blockedDomains)) {
    for (const pattern of state.adblock.blockedDomains) {
      const domain = normalizedDomain(pattern);
      const isUBlock = /analytics|facebook|hotjar/.test(domain);
      const enabled = isUBlock ? state.adblock.uBlockEnabled : state.adblock.adGuardEnabled;
      if (domain && enabled) blockedHosts.set(domain, isUBlock ? "uBlock Origin" : "AdGuard");
    }
  }
  const fp = state.fingerprint;
  requestHeaderOverrides = new Map([
    ["User-Agent", fp.customUserAgent],
    ["Accept-Language", fp.acceptLanguage],
    ["DNT", fp.sendDnt ? "1" : ""],
    ["Sec-GPC", fp.sendGpc ? "1" : ""]
  ].filter(([, value]) => value).map(([name, value]) => [name.toLowerCase(), { name, value }]));
  syncListeners();
}

function getTopLevelHost(details) {
  if (details.type === "main_frame") return getHostname(details.url);
  const ancestors = details.frameAncestors;
  if (Array.isArray(ancestors) && ancestors.length) {
    const topHost = getHostname(ancestors[ancestors.length - 1]?.url);
    if (topHost) return topHost;
  }
  return getHostname(details.documentUrl || details.originUrl || details.url);
}

function selectProxy(details) {
  const topLevel = details.type === "main_frame";
  if (siteRoutes.length) {
    const reqHost = getHostname(details.url);
    const docHost = getTopLevelHost(details);
    for (const rule of siteRoutes) {
      if (topLevel ? hostMatchesDomain(reqHost, rule.domain)
          : rule.allResources && (hostMatchesDomain(docHost, rule.domain) || hostMatchesDomain(reqHost, rule.domain))) {
        return rule.route;
      }
    }
  }
  return details.incognito ? privateRoute : globalRoute;
}

const allRequests = { urls: ["<all_urls>"] };
const proxyAuthAttempts = new Set();

function handleProxyRequest(details) {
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
function recordBlocked(details, domain, rule, engine) {
  pendingBlockedCount++;
  if (blockedSample.length === 80) blockedSample.shift();
  blockedSample.push({ url: details.url, domain, rule, engine, timestampMs: Date.now() });
  if (pendingBlockedCount === 1) {
    setTimeout(() => {
      postToNative({ type: "adBlockedBatch", count: pendingBlockedCount, events: blockedSample.reverse() });
      blockedSample = [];
      pendingBlockedCount = 0;
    }, 120);
  }
}

function handleBeforeRequest(details) {
  const host = getHostname(details.url);
  for (let candidate = host; candidate;) {
    const engine = blockedHosts.get(candidate);
    if (engine) {
      recordBlocked(details, host, "||" + candidate + "^", engine);
      return { cancel: true };
    }
    const dot = candidate.indexOf(".");
    candidate = dot >= 0 ? candidate.slice(dot + 1) : "";
  }
  return {};
}

function handleBeforeSendHeaders(details) {
  const fp = state.fingerprint;
  const previous = details.requestHeaders;
  const next = [];
  const seenOverrides = new Set();
  let changed = false;
  for (const header of previous) {
    const name = header.name.toLowerCase();
    if ((!fp.sendClientHints && name.startsWith("sec-ch-ua")) ||
        (fp.referrerPolicy === "no-referrer" && name === "referer")) {
      changed = true;
      continue;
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
  for (const [name, header] of requestHeaderOverrides) {
    if (!seenOverrides.has(name)) {
      next.push(header);
      changed = true;
    }
  }
  return changed ? { requestHeaders: next } : {};
}

let proxyListenerActive = false;
let authListenerActive = false;
let adblockListenerActive = false;
let headerListenerActive = false;

function routeNeedsHttpAuth(route) {
  return Boolean(route?.raw && route.raw.protocol === "http" && route.raw.username);
}

function syncListeners() {
  const needsProxy = globalRoute !== directRoute ||
    (Boolean(state.proxy.hasIncognitoTabs) && privateRoute !== directRoute) ||
    siteRoutes.length > 0;
  if (needsProxy !== proxyListenerActive) {
    proxyListenerActive = needsProxy;
    if (needsProxy) browser.proxy.onRequest.addListener(handleProxyRequest, allRequests);
    else browser.proxy.onRequest.removeListener(handleProxyRequest);
  }

  const needsAuth = needsProxy && (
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

  const needsAdblock = blockedHosts.size > 0;
  if (needsAdblock !== adblockListenerActive) {
    adblockListenerActive = needsAdblock;
    if (needsAdblock) browser.webRequest.onBeforeRequest.addListener(handleBeforeRequest, allRequests, ["blocking"]);
    else browser.webRequest.onBeforeRequest.removeListener(handleBeforeRequest);
  }

  const fp = state.fingerprint;
  const needsHeaders = !fp.sendClientHints || fp.referrerPolicy === "no-referrer" || requestHeaderOverrides.size > 0;
  if (needsHeaders !== headerListenerActive) {
    headerListenerActive = needsHeaders;
    if (needsHeaders) browser.webRequest.onBeforeSendHeaders.addListener(handleBeforeSendHeaders, allRequests, ["blocking", "requestHeaders"]);
    else browser.webRequest.onBeforeSendHeaders.removeListener(handleBeforeSendHeaders);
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
    return Promise.resolve({
      enabled: Boolean(!sender?.tab?.incognito && isCachedImageHost(host))
    });
  }
  if (msg && msg.type === "getCosmeticCss") {
    return Promise.resolve({
      css: String(state.adblock?.cosmeticCss || "")
    });
  }
  postToNative({
    ...msg,
    tabUrl: sender?.tab?.url || ""
  });
  return Promise.resolve({ ok: true });
});

prepareRequestFilters();
connectNative();
