// MBrowser Built-in GeckoView Background Bridge
// Handles per-site & Incognito SOCKS5/HTTP proxying, AdGuard/uBlock request blocking,
// header/fingerprint enforcement, and native Kotlin <-> content.js command routing.
"use strict";

(() => {
  const BG = globalThis.__mbBg;

  function applyConfigObject(cfg) {
    if (!cfg || typeof cfg !== "object") return;
    const state = BG.state;
    const nextState = {
      adblock: cfg.adblock && typeof cfg.adblock === "object" ? cfg.adblock : state.adblock,
      proxy: cfg.proxy && typeof cfg.proxy === "object" ? BG.normalizeProxyConfig(cfg.proxy) : state.proxy,
      fingerprint: cfg.fingerprint && typeof cfg.fingerprint === "object" ? cfg.fingerprint : state.fingerprint,
      cachedImagesDefault: typeof cfg.cachedImagesDefault === "boolean"
        ? cfg.cachedImagesDefault
        : state.cachedImagesDefault,
      cachedImageHosts: Array.isArray(cfg.cachedImageHosts)
        ? cfg.cachedImageHosts.map(h => String(h || "").toLowerCase().trim()).filter(Boolean)
        : state.cachedImageHosts,
      uiLang: typeof cfg.uiLang === "string" && cfg.uiLang ? cfg.uiLang : state.uiLang,
      siteZoomLevels: cfg.siteZoomLevels && typeof cfg.siteZoomLevels === "object"
        ? cfg.siteZoomLevels
        : state.siteZoomLevels,
      plugins: cfg.plugins && typeof cfg.plugins === "object"
        ? {
            hasNetworkIntercept: Boolean(cfg.plugins.hasNetworkIntercept),
            hasResponseHeaders: Boolean(cfg.plugins.hasResponseHeaders),
            hasAdblockOverride: Boolean(cfg.plugins.hasAdblockOverride)
          }
        : state.plugins
    };

    // Compile everything before mutating live state so a thrown error never leaves half-applied config.
    const compiled = BG.buildFiltersForState(nextState);
    state.adblock = nextState.adblock;
    state.proxy = nextState.proxy;
    state.fingerprint = nextState.fingerprint;
    state.cachedImagesDefault = nextState.cachedImagesDefault;
    state.cachedImageHosts = nextState.cachedImageHosts;
    if (nextState.uiLang) state.uiLang = nextState.uiLang;
    state.siteZoomLevels = nextState.siteZoomLevels;
    state.plugins = nextState.plugins;
    BG.commitFilters(compiled, nextState.proxy.incognitoTabPolicies);
    BG.syncEarlyFingerprintScript();
  }

  function handleNativeMessage(msg) {
    if (!msg || typeof msg !== "object" || typeof msg.type !== "string") return;
    if (msg.type === "checkAdblockResult" && typeof msg.requestId === "string") {
      BG.connectRetryMs = 150;
      BG.resolvePendingAdblockCheck(msg);
      return;
    }
    if (
      (msg.type === "pluginBeforeRequestResult" || msg.type === "pluginResponseHeadersResult") &&
      typeof msg.requestId === "string"
    ) {
      BG.connectRetryMs = 150;
      BG.resolvePendingPluginCheck(msg);
      return;
    }
    if (msg.type !== "updateConfig" || !msg.config || typeof msg.config !== "object") return;
    BG.nativeConnected = false;
    try {
      applyConfigObject(msg.config);
    } catch (err) {
      console.warn("MBrowser rejected malformed updateConfig", err?.message || err);
      return;
    }
    BG.connectRetryMs = 150;
    BG.nativeConfigApplied = true;
    syncListeners();
    BG.nativeConnected = true;
    BG.markConfigReady();
    const hasRoutes = Boolean(
      msg.config.proxy?.globalProxy ||
      msg.config.proxy?.incognitoDefaultProxy ||
      (Array.isArray(msg.config.proxy?.siteRules) && msg.config.proxy.siteRules.length > 0)
    );
    // Replacing the old object also removes proxy credentials persisted by older versions.
    try {
      browser.storage.local.set({
        [BG.STORAGE_CONFIG_KEY]: {
          adblock: msg.config.adblock,
          fingerprint: msg.config.fingerprint,
          cachedImageHosts: msg.config.cachedImageHosts,
          cachedImagesDefault: msg.config.cachedImagesDefault,
          uiLang: msg.config.uiLang || BG.state.uiLang || "en",
          siteZoomLevels: msg.config.siteZoomLevels || {},
          hasProxyRoutes: hasRoutes
        }
      }).catch(() => {});
    } catch (_) {}
    BG.postToNative({ type: "configApplied", revision: msg.revision });
  }

  function handleTabRemoved(tabId) {
    if (typeof tabId !== "number" || tabId < 0) return;
    BG.privateTabIds.delete(tabId);
    BG.tabTopHosts.delete(tabId);
    BG.archiveTabHosts.delete(tabId);
    for (const [token, entry] of BG.archiveSessions) {
      if (entry && entry.tabId === tabId) {
        BG.archiveSessions.delete(token);
      }
    }
    const prefix = `${tabId}:`;
    for (const [key, batch] of BG.pendingCollapseBatches) {
      if (key.startsWith(prefix)) {
        if (batch?.timer) clearTimeout(batch.timer);
        BG.pendingCollapseBatches.delete(key);
      }
    }
    for (const [key, batch] of BG.pendingTransientImageErrors) {
      if (key.startsWith(prefix)) {
        if (batch?.timer) clearTimeout(batch.timer);
        BG.pendingTransientImageErrors.delete(key);
      }
    }
  }

  function queueTransientImageError(details, reason, statusCode) {
    if (!details || details.tabId < 0 || !details.url) return;
    const frameId = typeof details.frameId === "number" && details.frameId >= 0 ? details.frameId : 0;
    const key = `${details.tabId}:${frameId}`;
    let batch = BG.pendingTransientImageErrors.get(key);
    if (!batch) {
      batch = { tabId: details.tabId, frameId, items: new Map(), timer: null };
      BG.pendingTransientImageErrors.set(key, batch);
    }
    if (batch.items.size < 40) {
      batch.items.set(details.url, { url: details.url, reason, statusCode });
    }
    if (!batch.timer) {
      batch.timer = setTimeout(() => {
        BG.pendingTransientImageErrors.delete(key);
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
    if (BG.TRANSIENT_IMAGE_ERROR_RE.test(details.error)) {
      queueTransientImageError(details, details.error, 0);
    }
  }

  function handleImageCompleted(details) {
    if (!details || details.tabId < 0) return;
    if (BG.TRANSIENT_IMAGE_STATUS_CODES.has(details.statusCode)) {
      queueTransientImageError(details, "HTTP_" + details.statusCode, details.statusCode);
    }
  }

  let proxyListenerActive = false;
  let authListenerActive = false;
  let adblockListenerActive = false;
  let headerListenerActive = false;
  let responseCookieListenerActive = false;
  let pluginCleanupListenerActive = false;
  let imageResilienceListenerActive = false;
  let tabRemovedListenerActive = false;

  function syncListeners() {
    if (!tabRemovedListenerActive && typeof browser.tabs?.onRemoved?.addListener === "function") {
      tabRemovedListenerActive = true;
      browser.tabs.onRemoved.addListener(handleTabRemoved);
    }

    // Always keep proxy listener active from boot so no request ever bypasses proxy gating
    if (!proxyListenerActive) {
      proxyListenerActive = true;
      browser.proxy.onRequest.addListener(BG.handleProxyRequest, BG.allRequests);
    }

    const needsAuth = (
      BG.routeNeedsHttpAuth(BG.globalRoute) ||
      BG.routeNeedsHttpAuth(BG.privateRoute) ||
      BG.siteRoutes.some(r => BG.routeNeedsHttpAuth(r.route))
    );
    if (needsAuth !== authListenerActive) {
      authListenerActive = needsAuth;
      if (needsAuth) {
        browser.webRequest.onAuthRequired.addListener(BG.handleAuthRequired, BG.allRequests, ["blocking"]);
        browser.webRequest.onCompleted.addListener(BG.handleAuthCleanup, BG.allRequests);
        browser.webRequest.onErrorOccurred.addListener(BG.handleAuthCleanup, BG.allRequests);
      } else {
        browser.webRequest.onAuthRequired.removeListener(BG.handleAuthRequired);
        browser.webRequest.onCompleted.removeListener(BG.handleAuthCleanup);
        browser.webRequest.onErrorOccurred.removeListener(BG.handleAuthCleanup);
        BG.proxyAuthAttempts.clear();
      }
    }

    const guardRequests = Boolean(BG.state.proxy.killSwitch && BG.hasProxyRoutes);
    const needsAdblock = !BG.nativeConfigApplied || guardRequests || BG.blockedDomainRules.size > 0 ||
      BG.exceptionDomainRules.size > 0 || Boolean(BG.state.adblock?.hasRustSubscriptions) ||
      Boolean(BG.state.plugins?.hasNetworkIntercept);
    if (needsAdblock !== adblockListenerActive) {
      adblockListenerActive = needsAdblock;
      if (needsAdblock) browser.webRequest.onBeforeRequest.addListener(BG.handleBeforeRequest, BG.allRequests, ["blocking"]);
      else browser.webRequest.onBeforeRequest.removeListener(BG.handleBeforeRequest);
    }

    BG.pruneArchiveSessions();
    // Always keep onBeforeSendHeaders active so x-mb-archive-* headers are always stripped
    // and remote-to-loopback / incognito / privacy policies can never bypass enforcement.
    if (!headerListenerActive) {
      headerListenerActive = true;
      browser.webRequest.onBeforeSendHeaders.addListener(BG.handleBeforeSendHeaders, BG.allRequests, ["blocking", "requestHeaders"]);
    }

    const needsPluginCleanup = Boolean(BG.state.plugins?.hasNetworkIntercept);
    if (needsPluginCleanup !== pluginCleanupListenerActive) {
      pluginCleanupListenerActive = needsPluginCleanup;
      BG.pluginCleanupListenerActive = pluginCleanupListenerActive;
      if (needsPluginCleanup) {
        browser.webRequest.onCompleted.addListener(BG.handlePluginReqCleanup, BG.allRequests);
        browser.webRequest.onErrorOccurred.addListener(BG.handlePluginReqCleanup, BG.allRequests);
      } else {
        browser.webRequest.onCompleted.removeListener(BG.handlePluginReqCleanup);
        browser.webRequest.onErrorOccurred.removeListener(BG.handlePluginReqCleanup);
        BG.pluginPendingReqHeaders.clear();
      }
    }

    const needsIncognitoCookieStrip = Boolean(BG.state.proxy?.hasAnyIncognitoTabs || BG.state.proxy?.hasIncognitoTabs) ||
      Boolean(BG.state.plugins?.hasResponseHeaders);
    if (needsIncognitoCookieStrip !== responseCookieListenerActive) {
      responseCookieListenerActive = needsIncognitoCookieStrip;
      if (needsIncognitoCookieStrip) {
        browser.webRequest.onHeadersReceived.addListener(BG.handleHeadersReceived, BG.allRequests, ["blocking", "responseHeaders"]);
      } else {
        browser.webRequest.onHeadersReceived.removeListener(BG.handleHeadersReceived);
      }
    }

    if (!imageResilienceListenerActive) {
      imageResilienceListenerActive = true;
      browser.webRequest.onErrorOccurred.addListener(handleImageErrorOccurred, BG.IMAGE_RESILIENCE_FILTER);
      browser.webRequest.onCompleted.addListener(handleImageCompleted, BG.IMAGE_RESILIENCE_FILTER);
    }
  }

  function fingerprintScript(sender) {
    return (sender?.tab?.incognito ? BG.state.fingerprint.incognitoAntiFingerprintJs : BG.state.fingerprint.antiFingerprintJs) || "";
  }

  function imageCacheEnabled(host, sender) {
    return Boolean(host && !BG.isLoopbackHost(host) && !sender?.tab?.incognito && BG.isCachedImageHost(host));
  }

  function pageZoom(host, sender) {
    if (sender?.tab?.incognito) return 100;
    const cleanHost = BG.canonicalizeIpOrHost(host);
    const rawZoom = cleanHost && BG.state.siteZoomLevels && Object.hasOwn(BG.state.siteZoomLevels, cleanHost)
      ? Number(BG.state.siteZoomLevels[cleanHost])
      : 100;
    const zoom = Number.isFinite(rawZoom) && rawZoom > 0 ? rawZoom : 100;
    return Math.max(50, Math.min(200, zoom));
  }

  BG.pluginCleanupListenerActive = pluginCleanupListenerActive;
  BG.applyConfigObject = applyConfigObject;
  BG.handleNativeMessage = handleNativeMessage;
  BG.handleTabRemoved = handleTabRemoved;
  BG.handleImageErrorOccurred = handleImageErrorOccurred;
  BG.handleImageCompleted = handleImageCompleted;
  BG.pageZoom = pageZoom;

  // Relay content script events back to Kotlin
  browser.runtime.onMessage.addListener((msg, sender) => {
    if (msg?.type === "bindPrivateTab") {
      const tabId = sender?.tab?.id;
      const validTabId = typeof tabId === "number" && tabId >= 0;
      if (sender?.tab?.incognito && sender.frameId === 0 && validTabId && typeof msg.policyId === "string" && msg.policyId) {
        const seenInPolicies = typeof BG.state.proxy?.incognitoTabPolicies?.[msg.policyId] === "boolean";
        BG.privateTabIds.set(tabId, { policyId: msg.policyId, seenInPolicies });
      }
      const current = validTabId ? BG.privateTabIds.get(tabId) : null;
      return Promise.resolve({
        ok: typeof msg.policyId === "string" && Boolean(msg.policyId) && validTabId && current?.policyId === msg.policyId
      });
    }
    if (msg?.type === "getDocumentConfig") {
      // At document_start the tab may still report the URL of the previous page.
      const host = BG.getHostname(msg.url || "");
      return Promise.resolve({
        uiLang: BG.state.uiLang || "en",
        js: msg.fingerprintApplied ? "" : fingerprintScript(sender),
        css: String(BG.state.adblock?.cosmeticCss || ""),
        zoomPercent: pageZoom(host, sender),
        enabled: imageCacheEnabled(host, sender)
      });
    }
    if (msg && msg.type === "getFingerprintScript") {
      return Promise.resolve({ js: fingerprintScript(sender), uiLang: BG.state.uiLang || "en" });
    }
    if (msg && msg.type === "getUiLang") {
      return Promise.resolve({ uiLang: BG.state.uiLang || "en" });
    }
    if (msg && msg.type === "getSiteCacheConfig") {
      const host = BG.getHostname(msg.url || "") || BG.canonicalizeIpOrHost(msg.host || "");
      const uiLang = BG.state.uiLang || "en";
      return Promise.resolve({ enabled: imageCacheEnabled(host, sender), uiLang });
    }
    if (msg && msg.type === "getCosmeticCss") {
      return Promise.resolve({ css: String(BG.state.adblock?.cosmeticCss || "") });
    }
    if (msg && msg.type === "getPageZoom") {
      return Promise.resolve({ zoomPercent: pageZoom(BG.getHostname(msg.url || sender?.tab?.url || ""), sender) });
    }
    if (msg && msg.type === "beginArchiveSession") {
      BG.pruneArchiveSessions();
      const token = BG.generateArchiveToken();
      if (!token) return Promise.resolve({ token: "" });
      const tabId = typeof sender?.tab?.id === "number" ? sender.tab.id : -1;
      const frameId = typeof sender?.frameId === "number" ? sender.frameId : 0;
      const incognito = Boolean(sender?.tab?.incognito);
      const isTopFrame = frameId === 0;
      const docUrl = String(msg.documentUrl || sender?.tab?.url || "");
      const docHost = BG.getHostname(docUrl);
      const expiresAt = Date.now() + 120_000;
      if (BG.archiveSessions.size >= BG.MAX_ARCHIVE_SESSIONS) {
        const oldestKey = BG.archiveSessions.keys().next().value;
        const oldest = BG.archiveSessions.get(oldestKey);
        BG.archiveSessions.delete(oldestKey);
        BG.releaseArchiveTabHost(oldest);
      }
      BG.archiveSessions.set(token, { tabId, frameId, incognito, isTopFrame, docUrl, docHost, expiresAt });
      // Only top-frame sessions may set archiveTabHosts so subframes cannot hijack top-level host attribution.
      if (tabId >= 0 && isTopFrame && docHost) {
        const existing = BG.archiveTabHosts.get(tabId);
        const count = existing && existing.incognito === incognito ? existing.count + 1 : 1;
        BG.archiveTabHosts.set(tabId, {
          docHost,
          incognito,
          count,
          expiresAt: Math.max(existing?.expiresAt || 0, expiresAt)
        });
      }
      syncListeners();
      return Promise.resolve({ token });
    }
    if (msg && msg.type === "endArchiveSession") {
      const token = String(msg.token || "");
      const entry = BG.archiveSessions.get(token);
      const reqTabId = typeof sender?.tab?.id === "number" ? sender.tab.id : -1;
      const reqFrameId = typeof sender?.frameId === "number" ? sender.frameId : 0;
      const reqIncognito = Boolean(sender?.tab?.incognito);
      if (entry && entry.tabId === reqTabId && entry.frameId === reqFrameId && entry.incognito === reqIncognito) {
        BG.archiveSessions.delete(token);
        BG.releaseArchiveTabHost(entry);
      }
      BG.pruneArchiveSessions();
      syncListeners();
      return Promise.resolve({ ok: true });
    }
    if (!msg || typeof msg.type !== "string" || BG.PRIVILEGED_RELAY_TYPES.has(msg.type)) {
      return Promise.resolve({ ok: false });
    }
    BG.postToNative({
      ...msg,
      tabUrl: sender?.tab?.url || ""
    });
    return Promise.resolve({ ok: true });
  });

  // Cached cosmetics can be used early. Only the current native profile can authorize network traffic.
  browser.storage.local.get(BG.STORAGE_CONFIG_KEY).then((res) => {
    const saved = res && res[BG.STORAGE_CONFIG_KEY];
    if (!BG.nativeConfigApplied && saved && typeof saved === "object") {
      const { adblock, fingerprint, cachedImagesDefault, cachedImageHosts, uiLang } = saved;
      try {
        applyConfigObject({ adblock, fingerprint, cachedImagesDefault, cachedImageHosts, uiLang });
        syncListeners();
      } catch (err) {
        console.warn("MBrowser failed to hydrate cached config", err?.message || err);
      }
    }
  }).catch(() => {});

  BG.prepareRequestFilters();
  syncListeners();
  BG.connectNative();
})();
