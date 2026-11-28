// MBrowser Built-in GeckoView Background Bridge
// Handles per-site & Incognito SOCKS5/HTTP proxying, AdGuard/uBlock request blocking,
// header/fingerprint enforcement, and native Kotlin <-> content.js command routing.

const NATIVE_APP = "mbrowser_ext";

let state = {
  adblock: {
    adGuardEnabled: true,
    uBlockEnabled: true,
    blockedDomains: [
      "doubleclick.net",
      "googlesyndication.com",
      "googleadservices.com",
      "adservice.google.com",
      "mc.yandex.ru",
      "an.yandex.ru",
      "adfox.yandex.ru",
      "google-analytics.com",
      "googletagmanager.com",
      "connect.facebook.net",
      "pixel.facebook.com",
      "hotjar.com",
      "cdn.segment.com",
      "api.segment.io",
      "mixpanel.com",
      "amplitude.com",
      "clarity.ms",
      "taboola.com",
      "outbrain.com",
      "criteo.com"
    ]
  },
  proxy: {
    globalProxy: null,
    incognitoDefaultProxy: null,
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
    antiFingerprintJs: ""
  }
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
    // Fallback to sendNativeMessage if connectNative is unavailable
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
  if (!msg || !msg.type) return;
  if (msg.type === "updateConfig" && msg.config) {
    if (msg.config.adblock) state.adblock = msg.config.adblock;
    if (msg.config.proxy) state.proxy = msg.config.proxy;
    if (msg.config.fingerprint) state.fingerprint = msg.config.fingerprint;
    return;
  }
  if (msg.type === "tabCommand" && msg.command) {
    dispatchToActiveTab(msg);
  }
}

async function dispatchToActiveTab(msg) {
  try {
    const tabs = await browser.tabs.query({ active: true });
    for (const tab of tabs) {
      if (tab.id != null) {
        const resp = await browser.tabs.sendMessage(tab.id, msg).catch(() => null);
        if (msg.command === "extractReader" && resp && Array.isArray(resp.blocks)) {
          postToNative({
            type: "readerArticle",
            title: resp.title || "",
            url: resp.url || "",
            blocks: resp.blocks
          });
        }
      }
    }
  } catch (_) {}
}

function getHostname(urlStr) {
  try {
    return new URL(urlStr).hostname.toLowerCase();
  } catch (_) {
    return "";
  }
}

function domainMatches(host, pattern) {
  if (!host || !pattern) return false;
  const clean = pattern.toLowerCase().trim().replace(/^\*\./, "");
  return host === clean || host.endsWith("." + clean);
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
  return {
    type: "http",
    host: proxyCfg.host,
    port: Number(proxyCfg.port) || 8080
  };
}

// Per-site + Incognito full-connection proxy routing
browser.proxy.onRequest.addListener(
  (requestInfo) => {
    const reqHost = getHostname(requestInfo.url);
    const docHost = getHostname(requestInfo.documentUrl || requestInfo.originUrl || requestInfo.url);
    const targetHost = docHost || reqHost;

    // 1. Per-site rule: proxies ALL connections of that site (XHR, fetch, WS, images, scripts)
    for (const rule of state.proxy.siteRules || []) {
      if (!rule.enabled) continue;
      if (domainMatches(targetHost, rule.domainPattern) || domainMatches(reqHost, rule.domainPattern)) {
        if (rule.proxyAllSubresources || reqHost === targetHost) {
          return toGeckoProxyInfo(rule.proxy);
        }
      }
    }

    // 2. Incognito tab forced proxy (unless explicitly disabled)
    if (requestInfo.incognito) {
      const incEnabled = state.proxy.incognitoTabPolicies?.[String(requestInfo.tabId)] !== false;
      if (incEnabled && state.proxy.incognitoDefaultProxy) {
        return toGeckoProxyInfo(state.proxy.incognitoDefaultProxy);
      }
      return { type: "direct" };
    }

    // 3. Global proxy fallback
    if (state.proxy.globalProxy) {
      return toGeckoProxyInfo(state.proxy.globalProxy);
    }

    return { type: "direct" };
  },
  { urls: ["<all_urls>"] }
);

// AdGuard + uBlock Origin network blocking
browser.webRequest.onBeforeRequest.addListener(
  (details) => {
    const reqHost = getHostname(details.url);
    if (!reqHost) return {};
    const list = state.adblock.blockedDomains || [];
    for (const domain of list) {
      if (domainMatches(reqHost, domain)) {
        const engine = domain.includes("analytics") || domain.includes("facebook") || domain.includes("hotjar")
          ? "uBlock Origin"
          : "AdGuard";
        if ((engine === "AdGuard" && state.adblock.adGuardEnabled) ||
            (engine === "uBlock Origin" && state.adblock.uBlockEnabled)) {
          postToNative({
            type: "adBlocked",
            url: details.url,
            domain: reqHost,
            rule: "||" + domain + "^",
            engine
          });
          return { cancel: true };
        }
      }
    }
    return {};
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

// Outgoing request header customization + Incognito zero-cookie enforcement
browser.webRequest.onBeforeSendHeaders.addListener(
  (details) => {
    const fp = state.fingerprint || {};
    const headers = details.requestHeaders.filter((h) => {
      const name = h.name.toLowerCase();
      if (!fp.sendClientHints && name.startsWith("sec-ch-ua")) return false;
      if (details.incognito && name === "cookie") return false;
      if (fp.referrerPolicy === "no-referrer" && name === "referer") return false;
      return true;
    });

    const setOrReplace = (name, value) => {
      if (!value) return;
      const idx = headers.findIndex((h) => h.name.toLowerCase() === name.toLowerCase());
      if (idx >= 0) headers[idx].value = value;
      else headers.push({ name, value });
    };

    if (fp.customUserAgent) setOrReplace("User-Agent", fp.customUserAgent);
    if (fp.acceptLanguage) setOrReplace("Accept-Language", fp.acceptLanguage);
    if (fp.sendDnt) setOrReplace("DNT", "1");
    if (fp.sendGpc) setOrReplace("Sec-GPC", "1");

    return { requestHeaders: headers };
  },
  { urls: ["<all_urls>"] },
  ["blocking", "requestHeaders"]
);

// Incoming cookie & tracking header sanitization
browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    const fp = state.fingerprint || {};
    const docHost = getHostname(details.documentUrl || details.originUrl || details.url);
    const reqHost = getHostname(details.url);
    const isThirdParty = docHost && reqHost && !reqHost.endsWith(docHost) && !docHost.endsWith(reqHost);

    const headers = details.responseHeaders.filter((h) => {
      const name = h.name.toLowerCase();
      if (name === "set-cookie") {
        if (details.incognito) return false;
        if (fp.blockThirdPartyCookies && isThirdParty) return false;
      }
      return true;
    });
    return { responseHeaders: headers };
  },
  { urls: ["<all_urls>"] },
  ["blocking", "responseHeaders"]
);

// Relay content script events back to Kotlin
browser.runtime.onMessage.addListener((msg, sender) => {
  if (msg && msg.type === "getFingerprintScript") {
    return Promise.resolve({
      js: state.fingerprint.antiFingerprintJs || ""
    });
  }
  postToNative({
    ...msg,
    tabUrl: sender?.tab?.url || ""
  });
  return Promise.resolve({ ok: true });
});

connectNative();
