"use strict";

(() => {
  const NATIVE_APP = "mbrowser_ext";
  const STORAGE_CONFIG_KEY = "mbrowser_ext_config_v2";
  const MAX_PENDING_ADBLOCK_CHECKS = 512;
  const MAX_PENDING_PLUGIN_CHECKS = 256;
  const MAX_ARCHIVE_SESSIONS = 64;
  const MAX_TAB_TOP_HOSTS = 512;

  const RFC9110_TCHAR_RE = /^[!#$%&'*+\-.^_`|~0-9A-Za-z]{1,128}$/;
  const UNSAFE_HEADER_VALUE_RE = /[\x00-\x08\x0a-\x1f\x7f]/;
  const MAX_PLUGIN_HEADERS = 32;
  const LEGACY_CLIENT_HINTS = new Set([
    "device-memory", "dpr", "viewport-width", "width", "downlink", "ect", "rtt", "save-data"
  ]);
  const BLOCKED_CUSTOM_HEADERS = new Set([
    "host",
    "content-length",
    "connection",
    "keep-alive",
    "transfer-encoding",
    "te",
    "trailer",
    "upgrade",
    "proxy-authorization",
    "proxy-connection",
    "cookie",
    "cookie2",
    "referer",
    "origin",
    "authorization",
    "x-mb-archive-token",
    "x-mb-archive-referer"
  ]);
  const FORBIDDEN_PLUGIN_HEADERS = new Set([
    "host", "content-length", "connection", "keep-alive", "transfer-encoding",
    "te", "trailer", "upgrade", "proxy-authorization", "proxy-connection",
    "proxy-authenticate", "www-authenticate", "authorization",
    "cookie", "cookie2", "set-cookie", "set-cookie2", "origin", "referer", "dnt",
    "content-security-policy", "content-security-policy-report-only",
    "strict-transport-security", "x-frame-options", "x-content-type-options",
    "location", "refresh", "content-type", "content-encoding",
    "x-mb-archive-token", "x-mb-archive-referer"
  ]);
  const PLUGIN_REFLECTION_DOMAINS = [
    "nip.io", "sslip.io", "xip.io", "localtest.me", "lvh.me", "vcap.me", "localho.st"
  ];
  const COLLAPSIBLE_BLOCK_TYPES = new Set(["sub_frame", "image", "imageset", "object"]);
  const MULTI_LABEL_PUBLIC_SUFFIXES = new Set([
    "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
    "com.au", "net.au", "org.au", "edu.au", "gov.au",
    "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
    "co.nz", "org.nz", "net.nz",
    "com.br", "net.br", "org.br", "com.mx", "com.ar",
    "com.cn", "net.cn", "org.cn", "com.tw", "com.hk", "com.sg",
    "co.kr", "co.in", "net.in", "org.in", "co.za", "co.id", "co.th",
    "com.tr", "com.ua", "org.ua", "net.ua", "com.ru", "net.ru", "org.ru",
    "msk.ru", "spb.ru", "com.pl", "co.il", "eu.org",
    "github.io", "gitlab.io", "pages.dev", "workers.dev", "appspot.com",
    "cloudfront.net", "herokuapp.com", "vercel.app", "netlify.app",
    "web.app", "firebaseapp.com", "azurewebsites.net", "amazonaws.com",
    "r2.dev", "blogspot.com", "wordpress.com", "tumblr.com", "substack.com"
  ]);
  const TRANSIENT_IMAGE_ERROR_RE = /(?:NET_RESET|NET_INTERRUPT|NET_TIMEOUT|PARTIAL_TRANSFER|CONNECTION_REFUSED|UNKNOWN_HOST|UNKNOWN_PROXY_HOST|PROXY_CONNECTION_REFUSED|PROXY_GATEWAY_TIMEOUT|PROXY_BAD_GATEWAY|OFFLINE|NET_EMPTY_RESPONSE|SOCKS)/i;
  const TRANSIENT_IMAGE_STATUS_CODES = new Set([408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524]);
  const IMAGE_RESILIENCE_FILTER = { urls: ["http://*/*", "https://*/*"], types: ["image", "imageset"] };
  const PRIVILEGED_RELAY_TYPES = new Set([
    "configApplied",
    "adBlockedBatch",
    "checkAdblock",
    "pluginBeforeRequest",
    "pluginResponseHeaders",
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

  const initialDirectRoute = { raw: null, info: { type: "direct", connectionIsolationKey: "mb-direct-1" } };
  // A canceled request must not return a direct proxy choice during parallel proxy resolution.
  const blockedRoute = { blocked: true, info: { type: "socks", host: "127.0.0.1", port: 1, proxyDNS: true } };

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
      killSwitch: true,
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
    siteZoomLevels: {},
    plugins: {
      hasNetworkIntercept: false,
      hasResponseHeaders: false,
      hasAdblockOverride: false
    }
  };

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

  const BG = {
    NATIVE_APP,
    STORAGE_CONFIG_KEY,
    MAX_PENDING_ADBLOCK_CHECKS,
    MAX_PENDING_PLUGIN_CHECKS,
    MAX_ARCHIVE_SESSIONS,
    MAX_TAB_TOP_HOSTS,
    RFC9110_TCHAR_RE,
    UNSAFE_HEADER_VALUE_RE,
    MAX_PLUGIN_HEADERS,
    LEGACY_CLIENT_HINTS,
    BLOCKED_CUSTOM_HEADERS,
    FORBIDDEN_PLUGIN_HEADERS,
    PLUGIN_REFLECTION_DOMAINS,
    COLLAPSIBLE_BLOCK_TYPES,
    MULTI_LABEL_PUBLIC_SUFFIXES,
    TRANSIENT_IMAGE_ERROR_RE,
    TRANSIENT_IMAGE_STATUS_CODES,
    IMAGE_RESILIENCE_FILTER,
    PRIVILEGED_RELAY_TYPES,
    allRequests: { urls: ["<all_urls>"] },
    state,
    configReadyPromise,
    nativeConfigApplied: false,
    nativeConnected: false,
    nativePort: null,
    connectRetryMs: 150,
    connectTimer: null,
    registeredFpScript: null,
    fpScriptRegistrationSeq: 0,
    lastFpScriptKey: "",
    directRoute: initialDirectRoute,
    blockedRoute,
    globalRoute: initialDirectRoute,
    privateRoute: initialDirectRoute,
    privateTabIds: new Map(), // tabId -> { policyId, seenInPolicies }
    tabTopHosts: new Map(), // tabId -> { host, incognito }
    siteRoutes: [],
    hasProxyRoutes: false,
    blockedDomainRules: new Map(),
    exceptionDomainRules: new Map(),
    adblockNativeCache: new Map(),
    pendingAdblockChecks: new Map(),
    inFlightAdblockChecks: new Map(),
    adblockCheckSeq: 0,
    requestHeaderOverrides: new Map(),
    pendingPluginChecks: new Map(),
    pluginPendingReqHeaders: new Map(),
    pluginCheckSeq: 0,
    proxyAuthAttempts: new Set(),
    archiveSessions: new Map(),
    archiveTabHosts: new Map(),
    pendingBlockedCount: 0,
    blockedSample: [],
    pendingCollapseBatches: new Map(),
    pendingTransientImageErrors: new Map()
  };

  Object.defineProperty(globalThis, "__mbBg", {
    value: BG,
    configurable: true,
    enumerable: false,
    writable: false
  });

  BG.markConfigReady = function markConfigReady() {
    if (resolveConfigReady) {
      resolveConfigReady();
      resolveConfigReady = null;
    }
  };

  BG.scheduleConnectNative = function scheduleConnectNative() {
    if (BG.connectTimer) return;
    const delay = BG.connectRetryMs;
    BG.connectRetryMs = Math.min(1000, BG.connectRetryMs * 2);
    BG.connectTimer = setTimeout(() => {
      BG.connectTimer = null;
      BG.connectNative();
    }, delay);
  };

  BG.connectNative = function connectNative() {
    if (BG.nativePort) return;
    try {
      const port = browser.runtime.connectNative(NATIVE_APP);
      BG.nativePort = port;
      port.onMessage.addListener((msg) => {
        if (port === BG.nativePort) BG.handleNativeMessage(msg);
      });
      port.onDisconnect.addListener(() => {
        if (BG.nativePort !== port) return;
        BG.nativePort = null;
        BG.nativeConnected = false;
        BG.proxyAuthAttempts.clear();
        BG.clearPendingAdblockChecks();
        BG.clearPendingPluginChecks();
        BG.scheduleConnectNative();
      });
    } catch (_) {
      BG.scheduleConnectNative();
    }
  };

  BG.postToNative = function postToNative(payload, { allowOneShot = true } = {}) {
    try {
      if (BG.nativePort) {
        BG.nativePort.postMessage(payload);
        return true;
      }
      if (allowOneShot) {
        browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch(() => {});
        return true;
      }
      return false;
    } catch (err) {
      console.warn("MBrowser native post failed", payload?.type, err?.message || err);
      return false;
    }
  };

  BG.syncEarlyFingerprintScript = function syncEarlyFingerprintScript() {
    if (typeof browser.contentScripts?.register !== "function") return;
    const normalJs = String(BG.state.fingerprint?.antiFingerprintJs || "");
    const incogJs = String(BG.state.fingerprint?.incognitoAntiFingerprintJs || "");
    const nextKey = `${normalJs.length}:${normalJs}\0${incogJs.length}:${incogJs}`;
    if (nextKey === BG.lastFpScriptKey && (BG.registeredFpScript || (!normalJs && !incogJs))) {
      return;
    }
    const prev = BG.registeredFpScript;
    const seq = ++BG.fpScriptRegistrationSeq;
    BG.lastFpScriptKey = nextKey;
    if (!normalJs && !incogJs) {
      BG.registeredFpScript = null;
      if (prev && typeof prev.unregister === "function") {
        prev.unregister().catch(() => {});
      }
      return;
    }
    const runner = `(function(){try{if(window.__mbFpApplied)return;var h=(location.hostname||"").toLowerCase().replace(/^\\[|\\]$/g,"").replace(/\\.$/,"");if((h==="127.0.0.1"||h==="localhost"||h.endsWith(".localhost")||h==="::1")&&location.pathname.startsWith("/mb-offline/"))return;var isIncog=false;try{isIncog=Boolean(typeof browser!=="undefined"&&browser.extension&&browser.extension.inIncognitoContext);}catch(_){}var js=isIncog?${JSON.stringify(incogJs)}:${JSON.stringify(normalJs)};if(!js)return;if(window.wrappedJSObject&&typeof window.wrappedJSObject.eval==="function"){window.wrappedJSObject.eval(js);window.__mbFpApplied=true;}}catch(_){}})();`;
    browser.contentScripts.register({
      matches: ["http://*/*", "https://*/*"],
      js: [{ code: runner }],
      runAt: "document_start",
      allFrames: true,
      matchAboutBlank: true
    }).then((handle) => {
      if (seq === BG.fpScriptRegistrationSeq) {
        BG.registeredFpScript = handle;
        if (prev && prev !== handle && typeof prev.unregister === "function") {
          prev.unregister().catch(() => {});
        }
      } else if (handle && typeof handle.unregister === "function") {
        handle.unregister().catch(() => {});
      }
    }).catch(() => {
      if (seq === BG.fpScriptRegistrationSeq) {
        BG.lastFpScriptKey = "";
      }
    });
  };
})();
