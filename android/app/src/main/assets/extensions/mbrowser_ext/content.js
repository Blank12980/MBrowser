// MBrowser Content Script: Anti-fingerprint injection, DOM block translation,
// Mode B coordinate image overlays, Mode C / Point-Translate image swapper,
// Audio ASR & Image long-press detection, Agent CSS/DOM patching, and Archive snapshotter.

(function () {
  "use strict";

  const textIds = new WeakMap();
  const originalBlockText = new Map();
  const translatedBlockText = new Map();
  let nextTextBlockId = 0;
  const imageElementIds = new WeakMap();
  const imageElementsById = new Map();
  let nextImageIdSeq = 0;
  const imageTranslations = new Map();
  const cachedImages = new Map();
  const imageVersions = new WeakMap();
  const loadingTranslation = new WeakSet();
  const restoringOriginal = new WeakMap();
  const originalImageBytes = new Map();
  const imageOverlays = new Map();
  const imageBadgeStates = new Map();
  let imageBadgesLayer = null;
  let imageBadgesRaf = 0;
  let imageBadgesInterval = null;
  let imageBadgesListenersAttached = false;
  let showingOriginalPage = false;
  const observedImageUrls = new Set();
  const checkedCacheUrls = new Set();
  const blockedElementUrls = new Map();
  let blockedCollapseRetryTimer = null;
  let adblockCosmeticActive = false;
  let activeSiteCosmeticSelectors = [];
  let lastInjectedScriptlet = "";
  let adCollapseObserver = null;
  let adCollapseMutationTimer = null;
  const pendingAdRoots = new Set();
  const pendingAdRecheckTargets = new Set();
  const collapsedAdWrappers = new Map();
  const collapsedCosmeticSlots = new Set();
  let needsWrapperReconcile = false;
  let fullAdSweep = false;
  let structuralAdSelectors = false;
  const pointTextReplacements = new Map();
  const TRANSIENT_IMAGE_RETRY_DELAYS_MS = [1500, 3500, 7000];
  const TRANSIENT_IMAGE_URL_TTL_MS = 45_000;
  const transientFailedImageUrls = new Map();
  let extUiLang = "en";
  function extTr(en, ru) {
    return extUiLang === "ru" ? ru : en;
  }
  const imageRetryState = new WeakMap();
  const activeImageRetryTimers = new Set();
  let cachedDataUriImageAllowed = null;
  let contentVisibleReported = false;
  let contentVisibleObserver = null;
  let contentVisibleDebounceTimer = null;
  let contentVisibleCutoffTimer = null;
  const translatedWatchSources = new Map();
  const imageWatchFailures = new Map();
  let activeImageTranslationWatch = false;
  let translateVisibleImages = false;
  let activeImageTranslationWatchTimer = null;
  let activeImageTranslationObserver = null;
  let activeImageGuardObserver = null;
  let textTranslationObserver = null;
  let textTranslationTimer = null;
  let revertReapplyTimer = null;
  const watchedText = new Map();
  const initialWatchedText = new Map();
  const watchedTextFrames = new Map();
  let discoverySequence = 0;
  let pendingTextDiscovery = null;
  let pendingImageDiscovery = null;
  let pendingImageDiscoveryStartedAt = 0;
  const topFrame = window === window.top;
  let siteUseCachedImages = false;
  let observeImagesTimer = null;
  let lookupCacheTimer = null;
  let imageMutationObserver = null;
  let imageDomReadyListenerAttached = false;
  let imageFrameConnected = false;
  let lastLongPressedAudioUrl = "";
  let selectedMedia = null;
  let dubbing = null;
  let lastTrackedBaseUrl = location.href.split("#")[0];
  let memoryPruneInterval = null;

  const documentId = Math.random().toString(36).slice(2);
  let nativePort;
  let pageVisible = true;
  function postToApp(data) {
    try { nativePort?.postMessage(data); } catch (_) {}
  }

  function isSameDocumentForCommand(msg) {
    if (msg.documentId && msg.documentId !== documentId) return false;
    if (!msg.documentUrl) return true;
    if (msg.documentUrl === location.href) return true;
    const expectedBase = String(msg.documentUrl).split("#")[0];
    const currentBase = String(location.href).split("#")[0];
    if (expectedBase === currentBase) return true;
    if (msg.documentId && msg.documentId === documentId) {
      try {
        const expectedUrl = new URL(expectedBase);
        const currentUrl = new URL(currentBase);
        if (expectedUrl.protocol === "file:" && currentUrl.protocol === "file:") return true;
        if (expectedUrl.origin === currentUrl.origin) return true;
      } catch (_) {}
    }
    return false;
  }

  function isOfflineSnapshotLocation() {
    return location.protocol === "file:" ||
      ((location.hostname === "127.0.0.1" || location.hostname === "localhost") &&
        location.pathname.startsWith("/mb-offline/"));
  }

  function compactImageSrcForIpc(el, rawSrc) {
    if (!rawSrc) return "";
    if (/^data:/i.test(rawSrc) && rawSrc.length > 2048 && el) {
      return "inline-img://" + ensureImageId(el);
    }
    return rawSrc;
  }

  function connectToApp() {
    if (nativePort || !pageVisible || (!topFrame && !imageFrameConnected)) return;
    try {
      const port = browser.runtime.connectNative("mbrowser_ext");
      nativePort = port;
      port.onMessage.addListener(async (msg) => {
        if (msg?.type !== "tabCommand") return;
        let data;
        try {
          data = !isSameDocumentForCommand(msg)
            ? { error: "document_changed" }
            : await handleTabCommand(msg);
        } catch (_) {
          data = { error: "content_command_failed" };
        }
        if (msg.requestId) {
          try {
            port.postMessage({ type: "tabCommandResult", requestId: msg.requestId, data });
          } catch (_) {}
        }
      });
      port.onDisconnect.addListener(() => {
        if (nativePort === port) {
          nativePort = null;
          stopDubbing();
          releaseTextDiscovery();
          releaseImageDiscovery();
        }
        setTimeout(connectToApp, 500);
      });
      startContentVisibleWatch();
      scheduleDiscoveredText();
      scheduleDiscoveredImagesReport();
    } catch (_) {
      setTimeout(connectToApp, 500);
    }
  }
  function startMemoryPruneTicker() {
    if (memoryPruneInterval || !pageVisible || !/^https?:$/i.test(location.protocol)) return;
    memoryPruneInterval = setInterval(() => {
      if (!pageVisible) return;
      if (cachedImages.size || imageTranslations.size || imageOverlays.size ||
          imageBadgeStates.size || originalBlockText.size || originalImageBytes.size) {
        pruneDetachedState(false);
      }
    }, 30_000);
  }

  function stopMemoryPruneTicker() {
    if (memoryPruneInterval) {
      clearInterval(memoryPruneInterval);
      memoryPruneInterval = null;
    }
  }

  function releaseCanvasEntry(entry) {
    if (!entry) return;
    if (entry.canvas) {
      try {
        entry.canvas.width = 0;
        entry.canvas.height = 0;
        entry.canvas.remove();
      } catch (_) {}
      entry.canvas = null;
    }
  }

  function pruneDetachedState(aggressive = false) {
    const currentBase = location.href.split("#")[0];
    if (currentBase !== lastTrackedBaseUrl) {
      lastTrackedBaseUrl = currentBase;
      observedImageUrls.clear();
      checkedCacheUrls.clear();
      imageWatchFailures.clear();
      blockedElementUrls.clear();
      activeSiteCosmeticSelectors = [];
      lastInjectedScriptlet = "";
      transientFailedImageUrls.clear();
    }
    for (const [id, entry] of cachedImages.entries()) {
      const target = findImageElement(id, entry?.source);
      const connected = Boolean(entry?.canvas?.isConnected || target?.isConnected);
      if (!connected) {
        releaseCanvasEntry(entry);
        cachedImages.delete(id);
      } else if (aggressive && !pageVisible) {
        try { entry?.restore?.(); } catch (_) {}
        releaseCanvasEntry(entry);
        cachedImages.delete(id);
      }
    }
    for (const [id, entry] of imageTranslations.entries()) {
      const target = findImageElement(id, entry?.source);
      if (!target || !target.isConnected) {
        releaseCanvasEntry(entry);
        imageTranslations.delete(id);
        translatedWatchSources.delete(id);
      }
    }
    for (const [id, entry] of imageOverlays.entries()) {
      if (!entry?.wrapper?.isConnected) {
        imageOverlays.delete(id);
      }
    }
    for (const [id, entry] of imageBadgeStates.entries()) {
      const target = getDisplayElementForImage(id, entry?.imageUrl);
      if (!entry?.badgeEl?.isConnected || !target || !target.isConnected) {
        try { entry?.badgeEl?.remove(); } catch (_) {}
        imageBadgeStates.delete(id);
      }
    }
    for (const [id, orig] of originalBlockText.entries()) {
      if (!orig?.node?.isConnected) {
        if (orig?.node) textIds.delete(orig.node);
        originalBlockText.delete(id);
        translatedBlockText.delete(id);
        watchedText.delete(id);
        initialWatchedText.delete(id);
      }
    }
    for (const [id, el] of imageElementsById.entries()) {
      if (!el?.isConnected) {
        imageElementsById.delete(id);
      }
    }
    for (const [key, rep] of pointTextReplacements.entries()) {
      const spanLive = Boolean(rep?.span?.isConnected);
      const nodesLive = Boolean(rep?.restoredNodes?.length && rep.restoredNodes.every(n => n?.isConnected));
      if (!spanLive && !nodesLive) {
        pointTextReplacements.delete(key);
      }
    }
    for (const wrapper of collapsedAdWrappers.keys()) {
      if (!wrapper?.isConnected) collapsedAdWrappers.delete(wrapper);
    }
    for (const slot of collapsedCosmeticSlots) {
      if (!slot?.isConnected) collapsedCosmeticSlots.delete(slot);
    }
    for (const img of originalImageBytes.keys()) {
      if (aggressive || !img?.isConnected) {
        originalImageBytes.delete(img);
      }
    }
    if (aggressive) {
      imageWatchFailures.clear();
      if (observedImageUrls.size > 80) observedImageUrls.clear();
      if (checkedCacheUrls.size > 80) checkedCacheUrls.clear();
    } else {
      if (observedImageUrls.size > 200) observedImageUrls.clear();
      if (checkedCacheUrls.size > 200) checkedCacheUrls.clear();
    }
  }

  function clearActiveImageRetryTimers() {
    for (const timer of activeImageRetryTimers) {
      clearTimeout(timer);
    }
    activeImageRetryTimers.clear();
  }

  function hasVisibleRenderedContent() {
    for (const img of document.images) {
      if (img.naturalWidth > 0 && img.naturalHeight > 0) return true;
    }
    if (document.readyState !== "loading" && document.body) {
      const txt = (document.body.innerText || "").trim();
      if (txt.length >= 20) return true;
      for (const el of document.querySelectorAll("canvas, svg, video")) {
        const rect = el.getBoundingClientRect();
        if (rect.width > 8 && rect.height > 8) return true;
      }
    }
    return false;
  }

  function stopContentVisibleWatch() {
    if (contentVisibleDebounceTimer) {
      clearTimeout(contentVisibleDebounceTimer);
      contentVisibleDebounceTimer = null;
    }
    if (contentVisibleCutoffTimer) {
      clearTimeout(contentVisibleCutoffTimer);
      contentVisibleCutoffTimer = null;
    }
    if (contentVisibleObserver) {
      try {
        contentVisibleObserver.disconnect();
      } catch (_) {}
      contentVisibleObserver = null;
    }
  }

  function maybeReportContentVisible() {
    if (contentVisibleReported || !topFrame || !nativePort || !pageVisible || document.hidden) return false;
    if (!/^https?:$/i.test(location.protocol) || isOfflineSnapshotLocation()) return false;
    if (!hasVisibleRenderedContent()) return false;
    contentVisibleReported = true;
    stopContentVisibleWatch();
    postToApp({ type: "pageContentVisible", documentId, documentUrl: location.href });
    return true;
  }

  function startContentVisibleWatch() {
    if (contentVisibleReported || !topFrame || !pageVisible || !/^https?:$/i.test(location.protocol) || isOfflineSnapshotLocation()) return;
    if (maybeReportContentVisible()) return;
    if (contentVisibleObserver || contentVisibleCutoffTimer) return;
    if (typeof MutationObserver === "function" && document.documentElement) {
      contentVisibleObserver = new MutationObserver(() => {
        if (contentVisibleDebounceTimer) return;
        contentVisibleDebounceTimer = setTimeout(() => {
          contentVisibleDebounceTimer = null;
          maybeReportContentVisible();
        }, 150);
      });
      contentVisibleObserver.observe(document.documentElement, { childList: true, subtree: true });
    }
    contentVisibleCutoffTimer = setTimeout(() => {
      if (!maybeReportContentVisible()) {
        stopContentVisibleWatch();
      }
    }, 2500);
  }

  connectToApp();
  startMemoryPruneTicker();
  if (topFrame && /^https?:$/i.test(location.protocol) && !isOfflineSnapshotLocation()) {
    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", () => {
        maybeReportContentVisible();
        startContentVisibleWatch();
      }, { once: true });
    } else {
      startContentVisibleWatch();
    }
  }
  window.addEventListener("pagehide", () => {
    flushPendingOfflineScroll();
    stopDubbing();
    pageVisible = false;
    stopImageObservers();
    stopImageBadgesTicker();
    stopMemoryPruneTicker();
    stopContentVisibleWatch();
    stopAdCollapseObserver();
    clearTimeout(revertReapplyTimer);
    revertReapplyTimer = null;
    clearActiveImageRetryTimers();
    clearTimeout(blockedCollapseRetryTimer);
    blockedCollapseRetryTimer = null;
    pruneDetachedState(true);
    releaseTextDiscovery();
    releaseImageDiscovery();
    nativePort?.disconnect();
    nativePort = null;
  });
  if (topFrame) {
    document.addEventListener("visibilitychange", () => {
      if (document.visibilityState === "hidden") {
        flushPendingOfflineScroll();
      }
    });
  }
  window.addEventListener("pageshow", (event) => {
    pageVisible = true;
    connectToApp();
    startMemoryPruneTicker();
    startContentVisibleWatch();
    if (siteUseCachedImages) startImageObservers();
    if (event.persisted) {
      sweepBlockedElements();
      sweepCosmeticAdWrappers();
      ensureAdCollapseObserver();
    }
  });
  window.addEventListener("online", () => {
    triggerTransientImageRecoveryWave();
  });

  function injectStyleRule(id, cssText) {
    let styleEl = document.getElementById(id);
    if (!cssText) {
      if (styleEl) styleEl.remove();
      return;
    }
    if (!styleEl) {
      styleEl = document.createElement("style");
      styleEl.id = id;
      (document.head || document.documentElement)?.appendChild(styleEl);
    }
    if (styleEl.textContent !== cssText) styleEl.textContent = cssText;
  }

  function resolveHttpHref(raw) {
    if (!raw) return "";
    try {
      const parsed = new URL(raw, location.href);
      return /^https?:$/i.test(parsed.protocol) ? parsed.href : "";
    } catch (_) {
      return "";
    }
  }

  // One startup message per document. Subframes do not need CSS, zoom or image cache settings.
  const webPage = topFrame && /^https?:$/i.test(location.protocol) && !isOfflineSnapshotLocation();
  const startupMessage = webPage
    ? { type: "getDocumentConfig", url: location.href, fingerprintApplied: Boolean(window.__mbFpApplied) }
    : { type: isOfflineSnapshotLocation() || window.__mbFpApplied ? "getUiLang" : "getFingerprintScript" };
  browser.runtime.sendMessage(startupMessage).then((resp) => {
    if (!resp) return;
    if (typeof resp.uiLang === "string" && resp.uiLang) extUiLang = resp.uiLang;
    if (resp.js && !window.__mbFpApplied && !isOfflineSnapshotLocation()) {
      applyFingerprintScript(resp.js);
    }
    if (!webPage) return;
    if (resp.css) {
      injectStyleRule("mbrowser-adblock-cosmetic", resp.css);
      adblockCosmeticActive = true;
      sweepCosmeticAdWrappers();
      ensureAdCollapseObserver();
    }
    if (typeof resp.zoomPercent === "number" && resp.zoomPercent !== 100) applyPageZoom(resp.zoomPercent);
    siteUseCachedImages = Boolean(resp.enabled);
    if (siteUseCachedImages) startImageObservers();
  }).catch(error => console.warn("MBrowser document setup failed", error.name));

  function applyFingerprintScript(js) {
    let injected = false;
    if (typeof window.wrappedJSObject?.eval === "function") {
      try {
        window.wrappedJSObject.eval(js);
        injected = true;
      } catch (error) {
        console.warn("MBrowser using script element fallback", error.name);
      }
    }
    if (!injected) {
      const script = document.createElement("script");
      const nonceEl = document.querySelector("script[nonce]");
      if (nonceEl?.nonce) script.nonce = nonceEl.nonce;
      script.textContent = js;
      (document.documentElement || document.head || document.body)?.prepend(script);
      script.remove();
    }
    window.__mbFpApplied = true;
  }

  function applyPageZoom(percent) {
    const clamped = Math.max(50, Math.min(200, Math.round(Number(percent) || 100)));
    const root = document.documentElement;
    if (!root) return false;
    root.style.zoom = clamped === 100 ? "" : `${clamped}%`;
    return true;
  }

  function injectPageScriptlet(jsCode) {
    const code = String(jsCode || "").trim();
    if (!code || code === lastInjectedScriptlet) return;
    lastInjectedScriptlet = code;
    try {
      if (window.wrappedJSObject && typeof window.wrappedJSObject.eval === "function") {
        window.wrappedJSObject.eval(code);
        return;
      }
    } catch (_) {}
    try {
      const script = document.createElement("script");
      const nonceEl = document.querySelector("script[nonce]");
      if (nonceEl?.nonce) script.nonce = nonceEl.nonce;
      script.textContent = code;
      (document.documentElement || document.head || document.body)?.prepend(script);
      script.remove();
    } catch (_) {}
  }

  function resolveElementUrl(raw, base) {
    if (!raw) return "";
    try {
      return new URL(raw, base || location.href).href;
    } catch (_) {
      return "";
    }
  }

  const UNIVERSAL_AD_SLOT_SELECTOR = [
    "ins.adsbygoogle", ".adsbygoogle", "[id^='yandex_rtb']", "[id*='yandex_rtb']",
    "[id^='adfox_']", "[id*='adfox_']", "[id^='google_ads_iframe']", "[name^='google_ads_iframe']",
    "[id^='div-gpt-ad']", "[data-ad-slot]", "[data-ad-unit]", "[data-ad-client]",
    "[data-ad-status='unfilled']", "[data-google-query-id]", ".ya-direct",
    ".ad-banner", ".ad-slot", ".ad-container", ".ad-wrapper", ".advert-block",
    ".advertisement", ".banner-ad", ".promo-banner", ".sponsored-content", ".sponsored-post",
    ".mgbox", ".taboola-widget", ".outbrain-widget",
    "[aria-label='Реклама']", "[aria-label='Advertisement']"
  ].join(", ");

  const AD_LABEL_ONLY_RE = /^(?:реклама|advertisement|sponsored|ad|ads|promo|рекламный\s+блок|партнёрский\s+материал)(?:\s*[·•:\-|]\s*[\d+a-zа-яё]{1,12})?$/i;

  function hasCollapsedAncestorWithin(node, boundaryEl) {
    let cur = node;
    while (cur && cur !== boundaryEl) {
      if (cur.dataset?.mbAdCollapsed === "1") return true;
      cur = cur.parentElement;
    }
    return false;
  }

  function hasHiddenDisplayWithin(node, boundaryEl) {
    let cur = node;
    while (cur && cur !== boundaryEl) {
      try {
        if (getComputedStyle(cur).display === "none") return true;
      } catch (_) {}
      cur = cur.parentElement;
    }
    return false;
  }

  function visibleNonCollapsedText(el) {
    let text = "";
    try {
      const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const val = (node.nodeValue || "").trim();
        if (!val) continue;
        const parent = node.parentElement;
        if (!parent || parent.closest("script, style, noscript")) continue;
        if (hasCollapsedAncestorWithin(parent, el) || hasHiddenDisplayWithin(parent, el)) continue;
        text += (text ? " " : "") + val;
        if (text.length > 40) return text;
      }
    } catch (_) {}
    return text.replace(/\s+/g, " ").trim();
  }

  function isEmptyAdWrapper(el) {
    if (!el || el.nodeType !== 1 || el === document.body || el === document.documentElement) return false;
    const tag = el.tagName;
    if (!/^(DIV|ASIDE|SECTION|INS|SPAN|FIGURE|P|A|LI)$/i.test(tag)) return false;
    if (el.matches("main, article, header, footer, nav, [role='main'], [role='navigation'], [role='banner']")) return false;
    try {
      const bg = getComputedStyle(el).backgroundImage || "";
      if (/url\(/i.test(bg)) return false;
    } catch (_) {}
    const visibleTxt = visibleNonCollapsedText(el);
    if (visibleTxt.length > 0 && !(visibleTxt.length <= 36 && AD_LABEL_ONLY_RE.test(visibleTxt))) {
      return false;
    }
    const media = el.querySelectorAll(
      "img, canvas, video, audio, svg, iframe, object, embed, input, textarea, select, button, [data-src], [data-original], [data-lazy-src]"
    );
    for (const child of media) {
      if (hasCollapsedAncestorWithin(child, el) || hasHiddenDisplayWithin(child, el)) continue;
      return false;
    }
    return true;
  }

  function collapseAdWrapper(wrapper) {
    if (!collapsedAdWrappers.has(wrapper)) {
      try {
        if (getComputedStyle(wrapper).display === "none") return false;
      } catch (_) {}
      collapsedAdWrappers.set(wrapper, {
        display: wrapper.style.getPropertyValue("display"),
        priority: wrapper.style.getPropertyPriority("display")
      });
    }
    wrapper.dataset.mbAdCollapsed = "1";
    wrapper.dataset.mbAdWrapper = "1";
    wrapper.style.setProperty("display", "none", "important");
    return true;
  }

  function restoreCollapsedWrapper(wrapper) {
    const saved = collapsedAdWrappers.get(wrapper);
    collapsedAdWrappers.delete(wrapper);
    if (!wrapper) return;
    if (saved && saved.display) {
      wrapper.style.setProperty("display", saved.display, saved.priority || "");
    } else {
      wrapper.style.removeProperty("display");
    }
    delete wrapper.dataset.mbAdCollapsed;
    delete wrapper.dataset.mbAdWrapper;
  }

  function wrapperDepth(el) {
    let depth = 0;
    let cur = el?.parentElement;
    while (cur) {
      depth++;
      cur = cur.parentElement;
    }
    return depth;
  }

  function reconcileCollapsedAdWrappers() {
    for (const slot of Array.from(collapsedCosmeticSlots)) {
      if (!slot?.isConnected) {
        collapsedCosmeticSlots.delete(slot);
        continue;
      }
      try {
        if (getComputedStyle(slot).display !== "none") {
          delete slot.dataset.mbAdCollapsed;
          collapsedCosmeticSlots.delete(slot);
        }
      } catch (_) {}
    }
    const wrappers = Array.from(collapsedAdWrappers.keys()).sort((a, b) => wrapperDepth(b) - wrapperDepth(a));
    for (const wrapper of wrappers) {
      if (!wrapper?.isConnected) {
        collapsedAdWrappers.delete(wrapper);
        continue;
      }
      const hasAdLeaf = Boolean(wrapper.querySelector("[data-mb-ad-collapsed='1']:not([data-mb-ad-wrapper='1'])"));
      if (!hasAdLeaf || !isEmptyAdWrapper(wrapper)) {
        restoreCollapsedWrapper(wrapper);
      }
    }
  }

  function collapseEmptyAdAncestors(el, includeSelf = false) {
    let parent = includeSelf ? el : el?.parentElement;
    for (let depth = 0; depth < 6 && parent; depth++) {
      if (!isEmptyAdWrapper(parent)) break;
      if (!collapseAdWrapper(parent)) break;
      parent = parent.parentElement;
    }
  }

  function collapseBlockedElement(el) {
    if (!el || el.dataset?.mbAdCollapsed === "1") return;
    el.dataset.mbAdCollapsed = "1";
    el.style.setProperty("display", "none", "important");
    collapseEmptyAdAncestors(el);
  }

  function collapseCosmeticElement(el) {
    if (el.dataset?.mbAdCollapsed === "1") return;
    if (getComputedStyle(el).display === "none") {
      el.dataset.mbAdCollapsed = "1";
      collapsedCosmeticSlots.add(el);
      collapseEmptyAdAncestors(el);
    }
  }

  function recomputeAdblockCosmeticActive() {
    adblockCosmeticActive = Boolean(
      document.getElementById("mbrowser-adblock-cosmetic") ||
      document.getElementById("mbrowser-adblock-site-cosmetic") ||
      activeSiteCosmeticSelectors.length
    );
  }

  function sweepCosmeticSelector(root, selector) {
    if (root !== document && root.matches(selector)) collapseCosmeticElement(root);
    if (!root.firstElementChild) return;
    for (const el of root.querySelectorAll(selector)) collapseCosmeticElement(el);
  }

  function sweepCosmeticAdWrappers(root = document) {
    if (!adblockCosmeticActive) return;
    sweepCosmeticSelector(root, UNIVERSAL_AD_SLOT_SELECTOR);
    if (!activeSiteCosmeticSelectors.length) return;
    try {
      sweepCosmeticSelector(root, activeSiteCosmeticSelectors.join(", "));
    } catch (err) {
      if (err.name !== "SyntaxError") throw err;
      // One unsupported selector must not disable its valid neighbours.
      for (const selector of activeSiteCosmeticSelectors) {
        try {
          sweepCosmeticSelector(root, selector);
        } catch (invalid) {
          if (invalid.name !== "SyntaxError") throw invalid;
        }
      }
    }
  }

  function stopAdCollapseObserver() {
    pendingAdRoots.clear();
    pendingAdRecheckTargets.clear();
    needsWrapperReconcile = false;
    fullAdSweep = false;
    if (adCollapseMutationTimer) {
      clearTimeout(adCollapseMutationTimer);
      adCollapseMutationTimer = null;
    }
    if (adCollapseObserver) {
      try { adCollapseObserver.disconnect(); } catch (_) {}
      adCollapseObserver = null;
    }
  }

  function scheduleAdMutationFlush() {
    if (adCollapseMutationTimer) return;
    adCollapseMutationTimer = setTimeout(flushAdMutations, 250);
  }

  function isStylesheetNode(node) {
    if (!node || node.nodeType !== Node.ELEMENT_NODE) return false;
    if (node.tagName === "STYLE") return true;
    return node.tagName === "LINK" && node.relList?.contains("stylesheet");
  }

  function recheckCollapsedContainer(target) {
    let cur = target;
    for (let depth = 0; depth < 6 && cur && cur !== document.body && cur !== document.documentElement; depth++) {
      if (cur.querySelector?.("[data-mb-ad-collapsed='1']:not([data-mb-ad-wrapper='1'])")) {
        collapseEmptyAdAncestors(cur, true);
        break;
      }
      cur = cur.parentElement;
    }
  }

  function flushAdMutations() {
    adCollapseMutationTimer = null;
    if (needsWrapperReconcile) {
      needsWrapperReconcile = false;
      reconcileCollapsedAdWrappers();
    }
    sweepBlockedElements();
    if (adblockCosmeticActive) {
      if (fullAdSweep) {
        sweepCosmeticAdWrappers();
      } else {
        for (const root of pendingAdRoots) {
          if (root.isConnected) sweepCosmeticAdWrappers(root);
        }
      }
    }
    for (const target of pendingAdRecheckTargets) {
      if (target.isConnected) recheckCollapsedContainer(target);
    }
    pendingAdRoots.clear();
    pendingAdRecheckTargets.clear();
    fullAdSweep = false;
    if (!adblockCosmeticActive && !blockedElementUrls.size && !collapsedAdWrappers.size) {
      stopAdCollapseObserver();
    }
  }

  function queueAdMutations(records) {
    // Relational selectors can change matches outside the inserted subtree.
    if (!fullAdSweep && adblockCosmeticActive && (structuralAdSelectors || records.length >= 64)) {
      fullAdSweep = true;
    }
    for (const record of records) {
      const targetEl = record.target?.nodeType === Node.ELEMENT_NODE
        ? record.target
        : record.target?.parentElement || null;
      if (collapsedAdWrappers.size > 0 && targetEl?.closest?.("[data-mb-ad-wrapper='1']")) {
        needsWrapperReconcile = true;
      }
      if (record.type === "characterData") {
        if (targetEl?.tagName === "STYLE") {
          fullAdSweep = true;
          needsWrapperReconcile = true;
        } else if (targetEl && !(record.target.nodeValue || "").trim() &&
            (collapsedCosmeticSlots.size > 0 || blockedElementUrls.size > 0)) {
          pendingAdRecheckTargets.add(targetEl);
        }
        continue;
      }
      if (record.removedNodes.length > 0 && targetEl) {
        pendingAdRecheckTargets.add(targetEl);
        for (const removed of record.removedNodes) {
          if (isStylesheetNode(removed)) {
            fullAdSweep = true;
            needsWrapperReconcile = true;
          }
        }
      }
      for (const node of record.addedNodes) {
        if (isStylesheetNode(node)) {
          fullAdSweep = true;
          needsWrapperReconcile = true;
          if (node.tagName === "LINK") {
            node.addEventListener("load", () => {
              fullAdSweep = true;
              needsWrapperReconcile = true;
              scheduleAdMutationFlush();
            }, { once: true });
          }
          continue;
        }
        if (node.nodeType !== Node.ELEMENT_NODE) continue;
        if (collapsedAdWrappers.size > 0 && node.closest?.("[data-mb-ad-wrapper='1']")) {
          needsWrapperReconcile = true;
        }
        if (!fullAdSweep && adblockCosmeticActive) {
          pendingAdRoots.add(node);
          if (pendingAdRoots.size >= 32) {
            pendingAdRoots.clear();
            fullAdSweep = true;
          }
        }
      }
    }
    if (!(fullAdSweep || pendingAdRoots.size || pendingAdRecheckTargets.size || needsWrapperReconcile || blockedElementUrls.size)) return;
    scheduleAdMutationFlush();
  }

  function ensureAdCollapseObserver() {
    if (!pageVisible || adCollapseObserver || !/^https?:$/i.test(location.protocol) || isOfflineSnapshotLocation()) return;
    if (!adblockCosmeticActive && !blockedElementUrls.size && !collapsedAdWrappers.size) return;
    const root = document.documentElement || document.body;
    if (!root || typeof MutationObserver !== "function") return;
    adCollapseObserver = new MutationObserver(queueAdMutations);
    adCollapseObserver.observe(root, { childList: true, subtree: true, characterData: true });
  }

  function sweepBlockedElements() {
    if (!blockedElementUrls.size) return;
    for (const frame of document.querySelectorAll("iframe")) {
      if (frame.dataset?.mbAdCollapsed === "1") continue;
      const u1 = frame.src || "";
      const u2 = resolveElementUrl(frame.getAttribute("src"), frame.baseURI);
      const u3 = resolveElementUrl(frame.getAttribute("data-src"), frame.baseURI);
      if (blockedElementUrls.get(u1) === "sub_frame" ||
          blockedElementUrls.get(u2) === "sub_frame" ||
          blockedElementUrls.get(u3) === "sub_frame") {
        collapseBlockedElement(frame);
      }
    }
    for (const img of document.querySelectorAll("img")) {
      if (img.dataset?.mbAdCollapsed === "1") continue;
      const candidates = [
        img.currentSrc || "",
        img.src || "",
        resolveElementUrl(img.getAttribute("src"), img.baseURI),
        resolveElementUrl(img.getAttribute("data-src"), img.baseURI),
        resolveElementUrl(img.getAttribute("data-original"), img.baseURI),
        resolveElementUrl(img.getAttribute("data-lazy-src"), img.baseURI),
      ];
      const match = candidates.some(u => {
        const t = u ? blockedElementUrls.get(u) : "";
        return t === "image" || t === "imageset";
      });
      if (match) collapseBlockedElement(img);
    }
    for (const obj of document.querySelectorAll("object, embed")) {
      if (obj.dataset?.mbAdCollapsed === "1") continue;
      const u1 = resolveElementUrl(obj.getAttribute("data"), obj.baseURI);
      const u2 = resolveElementUrl(obj.getAttribute("src"), obj.baseURI);
      if (blockedElementUrls.get(u1) === "object" || blockedElementUrls.get(u2) === "object") {
        collapseBlockedElement(obj);
      }
    }
  }

  function recordTransientImageFailure(url, reason, statusCode) {
    if (!url) return;
    if (transientFailedImageUrls.size >= 200) {
      transientFailedImageUrls.delete(transientFailedImageUrls.keys().next().value);
    }
    transientFailedImageUrls.set(url, { at: Date.now(), reason: reason || "", statusCode: statusCode || 0 });
  }

  function hasRecentTransientFailure(url) {
    if (!url) return false;
    if (navigator.onLine === false) return true;
    const entry = transientFailedImageUrls.get(url);
    if (!entry) return false;
    if (Date.now() - entry.at > TRANSIENT_IMAGE_URL_TTL_MS) {
      transientFailedImageUrls.delete(url);
      return false;
    }
    return true;
  }

  function executeTransientImageRetry(img, rawSrc, resolvedUrl) {
    if (!pageVisible || document.hidden) return;
    if (navigator.onLine === false) {
      const st = imageRetryState.get(img);
      if (st) st.deferredOffline = true;
      return;
    }
    if (!img || !img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
    if (img.getAttribute("src") !== rawSrc) return;
    if (!img.complete || img.naturalWidth > 0) return;
    if (blockedElementUrls.has(resolvedUrl)) return;
    const prevSrcset = img.getAttribute("srcset");
    img.removeAttribute("srcset");
    img.removeAttribute("src");
    requestAnimationFrame(() => {
      if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
      if (img.getAttribute("src") !== null) return;
      if (prevSrcset !== null) img.setAttribute("srcset", prevSrcset);
      img.setAttribute("src", rawSrc);
    });
  }

  function scheduleTransientImageRetry(img, rawSrc, resolvedUrl) {
    let st = imageRetryState.get(img);
    if (!st || st.url !== resolvedUrl) {
      if (st?.timer) clearTimeout(st.timer);
      if (st?.waitingCheckTimer) clearTimeout(st.waitingCheckTimer);
      st = { url: resolvedUrl, attempts: 0, timer: null, waitingCheckTimer: null, deferredOffline: false };
      imageRetryState.set(img, st);
    }
    if (st.timer || st.attempts >= TRANSIENT_IMAGE_RETRY_DELAYS_MS.length) return;
    if (navigator.onLine === false) {
      st.deferredOffline = true;
      return;
    }
    st.deferredOffline = false;
    const delay = TRANSIENT_IMAGE_RETRY_DELAYS_MS[st.attempts];
    st.attempts += 1;
    const timer = setTimeout(() => {
      activeImageRetryTimers.delete(timer);
      st.timer = null;
      executeTransientImageRetry(img, rawSrc, resolvedUrl);
    }, delay);
    st.timer = timer;
    activeImageRetryTimers.add(timer);
  }

  function triggerTransientImageRecoveryWave() {
    if (!pageVisible || !/^https?:$/i.test(location.protocol) || isOfflineSnapshotLocation()) return;
    if (navigator.onLine === false) return;
    let scheduled = 0;
    for (const img of document.querySelectorAll("img")) {
      if (scheduled >= 12) break;
      if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") continue;
      if (!img.complete || img.naturalWidth > 0) continue;
      const rawSrc = img.getAttribute("src");
      if (!rawSrc || isPlaceholderImageUrl(rawSrc)) continue;
      const resolvedUrl = resolveElementUrl(rawSrc, img.baseURI);
      if (!/^https?:\/\//i.test(resolvedUrl) || blockedElementUrls.has(resolvedUrl)) continue;
      const st = imageRetryState.get(img);
      if (!st?.deferredOffline && !hasRecentTransientFailure(resolvedUrl)) continue;
      if (st?.attempts >= TRANSIENT_IMAGE_RETRY_DELAYS_MS.length && !st?.deferredOffline) continue;
      if (st) st.deferredOffline = false;
      const delayMs = scheduled * 300;
      scheduled += 1;
      const timer = setTimeout(() => {
        activeImageRetryTimers.delete(timer);
        executeTransientImageRetry(img, rawSrc, resolvedUrl);
      }, delayMs);
      activeImageRetryTimers.add(timer);
    }
  }

  if (/^https?:$/i.test(location.protocol) && !isOfflineSnapshotLocation()) {
    browser.runtime.onMessage.addListener((msg) => {
      if (msg?.type === "collapseBlockedElements" && Array.isArray(msg.items)) {
        for (const item of msg.items) {
          if (!item?.url || !item?.type) continue;
          if (blockedElementUrls.size >= 300) {
            blockedElementUrls.delete(blockedElementUrls.keys().next().value);
          }
          blockedElementUrls.set(item.url, item.type);
        }
        sweepBlockedElements();
        ensureAdCollapseObserver();
        clearTimeout(blockedCollapseRetryTimer);
        blockedCollapseRetryTimer = setTimeout(() => {
          blockedCollapseRetryTimer = null;
          sweepBlockedElements();
        }, 250);
      } else if (msg?.type === "transientImageErrors" && Array.isArray(msg.items)) {
        const urls = new Set();
        for (const item of msg.items) {
          if (!item?.url) continue;
          recordTransientImageFailure(item.url, item.reason, item.statusCode);
          urls.add(item.url);
        }
        if (urls.size) {
          for (const img of document.querySelectorAll("img")) {
            if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") continue;
            if (!img.complete || img.naturalWidth > 0) continue;
            const rawSrc = img.getAttribute("src");
            if (!rawSrc || isPlaceholderImageUrl(rawSrc)) continue;
            const resolvedUrl = resolveElementUrl(rawSrc, img.baseURI);
            if (!urls.has(resolvedUrl) || blockedElementUrls.has(resolvedUrl)) continue;
            scheduleTransientImageRetry(img, rawSrc, resolvedUrl);
          }
        }
      }
    });
  }

  // Track long-press on images, links, and audio elements
  document.addEventListener("contextmenu", (ev) => {
    const target = ev.target;
    if (!target) return;
    const preview = target.closest?.("[data-mb-image-preview], [data-mb-cached-preview]");
    const wrapperImg = target.closest?.("[data-mb-img-wrapper]")?.querySelector?.("img, canvas, svg");
    const trackedImg = target.closest?.("[data-mb-img-id]");
    const img = target.closest?.("img") ||
      (preview && findImageElement(preview.dataset.mbImagePreview || preview.dataset.mbCachedPreview)) ||
      wrapperImg ||
      trackedImg;
    if (img && sourceImageUrl(img)) {
      imageFrameConnected = true;
      connectToApp();
      const id = ensureImageId(img);
      const translation = currentImageTranslation(img);
      const hasOverlay = imageOverlays.has(id);
      const cached = currentCachedImage(img);
      const parentLink = img.closest?.("a[href]");
      const linkUrl = resolveHttpHref(parentLink?.getAttribute("href"));
      postToApp({
        type: "contextImage",
        imageId: id,
        imageUrl: sourceImageUrl(img),
        displayedUrl: img.currentSrc || img.src || sourceImageUrl(img),
        documentId,
        documentUrl: location.href,
        alt: img.alt || img.getAttribute?.("aria-label") || "",
        linkUrl,
        hasCachedTranslation: Boolean(translation?.dataUrl || hasOverlay),
        showingTranslated: Boolean(translation?.restore || (hasOverlay && !showingOriginalPage)),
        usingCachedImage: Boolean(cached?.restore)
      });
      return;
    }
    const audio = target.closest ? target.closest("audio, video") : null;
    const audioSrc = audio ? (audio.currentSrc || audio.src || audio.querySelector("source")?.src || "") : "";
    if (audio && audioSrc) {
      imageFrameConnected = true;
      connectToApp();
      lastLongPressedAudioUrl = audioSrc;
      selectedMedia = audio;
      postToApp({
        type: "contextAudio", documentId,
        audioUrl: lastLongPressedAudioUrl,
        title: audio.title || document.title || "Audio"
      });
      return;
    }
    if (!topFrame) return;
    const linkEl = target.closest?.("a[href], [data-href], [role='link'][href], button[formaction]");
    if (linkEl) {
      const rawHref = linkEl.getAttribute("href") || linkEl.getAttribute("data-href") || linkEl.getAttribute("formaction") || "";
      const url = resolveHttpHref(rawHref);
      if (url) {
        postToApp({
          type: "contextLink",
          url,
          title: (linkEl.getAttribute("title") || "").trim(),
          text: (linkEl.innerText || linkEl.textContent || "").trim().slice(0, 160)
        });
      }
    }
  }, true);

  function getTrackedImageId(img) {
    if (!img) return "";
    const mapped = imageElementIds.get(img);
    if (mapped) return mapped;
    const attr = img.dataset?.mbImgId || "";
    if (!attr) return "";
    const owner = imageElementsById.get(attr);
    return (!owner || owner === img) ? attr : "";
  }

  function ensureImageId(img) {
    if (!img) return "";
    const mapped = imageElementIds.get(img);
    if (mapped) {
      if (img.dataset.mbImgId !== mapped) img.dataset.mbImgId = mapped;
      imageElementsById.set(mapped, img);
      return mapped;
    }
    const existingAttr = img.dataset?.mbImgId || "";
    let id = "";
    if (existingAttr && (!imageElementsById.has(existingAttr) || imageElementsById.get(existingAttr) === img)) {
      id = existingAttr;
    } else {
      id = "img-" + (++nextImageIdSeq) + "-" + Math.random().toString(36).slice(2, 8);
      img.dataset.mbImgId = id;
    }
    imageElementIds.set(img, id);
    imageElementsById.set(id, img);
    return id;
  }

  function getParentOrShadowHost(node) {
    if (!node) return null;
    if (node.parentElement) return node.parentElement;
    const root = node.getRootNode?.();
    if (root && root !== node && root.host) return root.host;
    return null;
  }

  function closestDeep(el, selector) {
    let cur = el;
    while (cur) {
      if (cur.matches?.(selector)) return cur;
      cur = getParentOrShadowHost(cur);
    }
    return null;
  }

  function isElementTranslatable(el) {
    let cur = el;
    while (cur) {
      if (cur.hasAttribute?.("translate")) {
        const val = (cur.getAttribute("translate") || "").trim().toLowerCase();
        if (val === "no") return false;
        if (val === "" || val === "yes") return true;
      }
      cur = getParentOrShadowHost(cur);
    }
    return true;
  }

  function isElementContentEditable(el) {
    let cur = el;
    while (cur) {
      if (cur.hasAttribute?.("contenteditable")) {
        const val = (cur.getAttribute("contenteditable") || "").trim().toLowerCase();
        if (val === "false") return false;
        if (val === "" || val === "true" || val === "plaintext-only") return true;
      }
      cur = getParentOrShadowHost(cur);
    }
    return el?.ownerDocument?.designMode === "on";
  }

  function isVisuallyHiddenElement(el) {
    let cur = el;
    let checkSelfVisibility = true;
    while (cur) {
      if (cur.hasAttribute?.("hidden") || cur.getAttribute?.("aria-hidden") === "true") return true;
      const view = cur.ownerDocument?.defaultView || window;
      try {
        const cs = view.getComputedStyle(cur);
        if (cs.display === "none" || cs.opacity === "0" || cs.contentVisibility === "hidden") return true;
        if (checkSelfVisibility) {
          if (cs.visibility === "hidden" || cs.visibility === "collapse") return true;
          if (cur.style?.visibility === "visible") checkSelfVisibility = false;
        }
      } catch (_) {}
      cur = getParentOrShadowHost(cur);
    }
    return false;
  }

  function getElementRectInTopViewport(el) {
    if (!el || !el.getBoundingClientRect) return null;
    const raw = el.getBoundingClientRect();
    let top = raw.top;
    let bottom = raw.bottom;
    let left = raw.left;
    let right = raw.right;
    let visTop = raw.top;
    let visBottom = raw.bottom;
    let win = el.ownerDocument?.defaultView || window;
    while (win && win !== window) {
      let frameEl = null;
      try { frameEl = win.frameElement; } catch (_) { return null; }
      if (!frameEl || !frameEl.isConnected || isVisuallyHiddenElement(frameEl)) return null;
      const fRect = frameEl.getBoundingClientRect();
      if (fRect.width === 0 && fRect.height === 0) return null;
      top += fRect.top;
      bottom += fRect.top;
      left += fRect.left;
      right += fRect.left;
      visTop = Math.max(visTop + fRect.top, fRect.top);
      visBottom = Math.min(visBottom + fRect.top, fRect.bottom);
      if (visBottom < visTop) {
        return {
          top, bottom, left, right, width: raw.width, height: raw.height,
          visTop: top, visBottom: top, clippedOut: true
        };
      }
      win = frameEl.ownerDocument?.defaultView || null;
    }
    return {
      top, bottom, left, right, width: raw.width, height: raw.height,
      visTop, visBottom, clippedOut: false
    };
  }

  function collectShadowSearchRoots(container, doc, out) {
    out.push({ container, doc });
    const all = container.querySelectorAll?.("*") || [];
    for (const el of all) {
      if (el.shadowRoot) {
        collectShadowSearchRoots(el.shadowRoot, doc, out);
      }
    }
  }

  function collectSearchRoots(doc, includeFrames = false) {
    const roots = [];
    if (doc?.body) {
      collectShadowSearchRoots(doc.body, doc, roots);
    }
    if (includeFrames) {
      for (const frame of queryElementsDeep("iframe", doc, [], true)) {
        try {
          if (frame.contentDocument?.body) {
            collectShadowSearchRoots(frame.contentDocument.body, frame.contentDocument, roots);
          }
        } catch (_) {}
      }
    }
    return roots;
  }

  function extractTextBlocks(includeFrames = false, visibleOnly = false, options = {}) {
    const limit = typeof options.limit === "number" && options.limit > 0 ? options.limit : 800;
    const skipWatched = options.skipWatched || null;
    const candidates = [];
    const roots = collectSearchRoots(document, includeFrames);
    const exclusions = "script, style, noscript, svg, textarea, pre, code, kbd, samp, [data-mb-overlay], [data-mb-img-badges], [aria-hidden='true'], [hidden]";
    const visibility = new WeakMap();
    const vh = window.innerHeight || 800;
    let seq = 0;
    for (const { container, doc } of roots) {
      const walker = doc.createTreeWalker(container, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const parent = node.parentElement || (node.parentNode?.host || null);
        const raw = node.nodeValue;
        if (!parent || !/\p{L}/u.test(raw)) continue;
        if (!visibility.has(parent)) {
          const allowed = !closestDeep(parent, exclusions) &&
            isElementTranslatable(parent) &&
            !isElementContentEditable(parent) &&
            !isVisuallyHiddenElement(parent) &&
            parent.getClientRects().length > 0;
          visibility.set(parent, allowed);
        }
        if (!visibility.get(parent)) continue;
        const rect = getElementRectInTopViewport(parent);
        if (!rect || rect.clippedOut) continue;
        const inView = rect.visBottom >= 0 && rect.visTop <= vh;
        if (visibleOnly) {
          if (rect.visBottom < -vh * 0.5 || rect.visTop > vh * 2.5) continue;
        }
        let id = textIds.get(node);
        let textTrimmed = "";
        if (id !== undefined) {
          const existing = originalBlockText.get(id);
          if (existing && existing.node === node) {
            updateOriginalText(id);
            textTrimmed = existing.raw.trim();
            if (skipWatched && skipWatched.get(id) === textTrimmed) continue;
          } else {
            id = undefined;
          }
        }
        if (id === undefined) {
          textTrimmed = raw.trim();
        }
        const langEl = closestDeep(parent, "[lang]");
        candidates.push({
          existingId: id,
          node,
          raw,
          text: textTrimmed,
          language: langEl?.getAttribute("lang") || doc.documentElement?.lang || "",
          _prio: inView ? 0 : 1,
          _seq: seq++,
        });
      }
    }
    candidates.sort((a, b) => (a._prio - b._prio) || (a._seq - b._seq));
    const selected = candidates.slice(0, limit);
    return selected.map((item) => {
      let id = item.existingId;
      if (id === undefined) {
        id = "blk-" + (nextTextBlockId++);
        textIds.set(item.node, id);
        originalBlockText.set(id, { node: item.node, raw: item.raw });
      }
      return {
        id,
        text: item.text,
        language: item.language,
      };
    });
  }

  function reapplyRevertedTranslations() {
    if (showingOriginalPage || !textTranslationObserver) return 0;
    let reapplied = 0;
    for (const [id, translated] of translatedBlockText.entries()) {
      const original = originalBlockText.get(id);
      if (!original?.node?.isConnected) continue;
      const current = original.node.nodeValue;
      if (current === translated) continue;
      if (current === original.raw || current.trim() === original.raw.trim()) {
        const leading = (current.match(/^\s*/) || [""])[0];
        const trailing = (current.match(/\s*$/) || [""])[0];
        const nextTranslated = leading + translated.trim() + trailing;
        original.raw = current;
        translatedBlockText.set(id, nextTranslated);
        if (current !== nextTranslated) {
          original.node.nodeValue = nextTranslated;
          reapplied++;
        }
      } else {
        original.raw = current;
        translatedBlockText.delete(id);
      }
    }
    return reapplied;
  }

  function scheduleRevertReapply() {
    if (showingOriginalPage || !textTranslationObserver || revertReapplyTimer !== null) return;
    revertReapplyTimer = setTimeout(() => {
      revertReapplyTimer = null;
      reapplyRevertedTranslations();
    }, 60);
  }

  function onTextTranslationMutation() {
    syncWatchedTextFrames();
    scheduleRevertReapply();
    scheduleDiscoveredText();
  }

  function detachWatchedTextFrame(frame) {
    const entry = watchedTextFrames.get(frame);
    if (!entry) return;
    watchedTextFrames.delete(frame);
    try { entry.observer?.disconnect(); } catch (_) {}
    try { entry.win?.removeEventListener("scroll", scheduleDiscoveredText); } catch (_) {}
    try { entry.doc?.removeEventListener("scroll", scheduleDiscoveredText, true); } catch (_) {}
    try { frame?.removeEventListener("load", entry.onLoad); } catch (_) {}
  }

  function detachAllWatchedTextFrames() {
    for (const frame of Array.from(watchedTextFrames.keys())) {
      detachWatchedTextFrame(frame);
    }
  }

  function syncWatchedTextFrames() {
    if (!textTranslationObserver || typeof document === "undefined" || !document?.querySelectorAll) return;
    const liveFrames = new Set(queryElementsDeep("iframe", document, [], true));
    for (const frame of Array.from(watchedTextFrames.keys())) {
      if (!liveFrames.has(frame) || !frame.isConnected) {
        detachWatchedTextFrame(frame);
      }
    }
    for (const frame of liveFrames) {
      let frameDoc = null;
      let frameWin = null;
      try {
        frameDoc = frame.contentDocument;
        frameWin = frame.contentWindow;
      } catch (_) {}
      const existing = watchedTextFrames.get(frame);
      if (existing && (existing.doc !== frameDoc || existing.win !== frameWin)) {
        detachWatchedTextFrame(frame);
      }
      if (watchedTextFrames.has(frame)) continue;
      const onLoad = () => {
        syncWatchedTextFrames();
        onTextTranslationMutation();
      };
      frame.addEventListener("load", onLoad);
      let observer = null;
      if (frameDoc?.documentElement && frameWin && typeof MutationObserver === "function") {
        observer = new MutationObserver(onTextTranslationMutation);
        observer.observe(frameDoc.documentElement, { childList: true, subtree: true, characterData: true });
        frameWin.addEventListener("scroll", scheduleDiscoveredText, { passive: true });
        frameDoc.addEventListener("scroll", scheduleDiscoveredText, { passive: true, capture: true });
      }
      watchedTextFrames.set(frame, { doc: frameDoc, win: frameWin, observer, onLoad });
    }
  }

  function scheduleDiscoveredText() {
    if (!textTranslationObserver || pendingTextDiscovery || textTranslationTimer !== null || !nativePort) return;
    textTranslationTimer = setTimeout(() => {
      textTranslationTimer = null;
      if (!textTranslationObserver || pendingTextDiscovery || !nativePort) return;
      reapplyRevertedTranslations();
      const blocks = extractTextBlocks(true, true, { limit: 64, skipWatched: watchedText });
      if (!blocks.length) return;
      blocks.forEach(item => watchedText.set(item.id, item.text));
      const reportId = String(++discoverySequence);
      pendingTextDiscovery = { reportId, blocks };
      postToApp({ type: "pageTextDiscovered", documentId, documentUrl: location.href, blocks, reportId });
    }, 220);
  }

  function watchTextTranslation(enabled, initial) {
    if (!enabled) {
      clearTimeout(textTranslationTimer);
      textTranslationTimer = null;
      clearTimeout(revertReapplyTimer);
      revertReapplyTimer = null;
      textTranslationObserver?.disconnect();
      textTranslationObserver = null;
      detachAllWatchedTextFrames();
      window.removeEventListener("scroll", scheduleDiscoveredText);
      releaseTextDiscovery();
      return;
    }
    showingOriginalPage = false;
    if (Array.isArray(initial)) {
      releaseTextDiscovery();
      watchedText.clear();
      initialWatchedText.clear();
      initial.forEach(item => {
        if (item?.id) {
          watchedText.set(item.id, item.text);
          initialWatchedText.set(item.id, item.text);
        }
      });
    } else {
      for (const [id, text] of Array.from(watchedText.entries())) {
        const isPending = pendingTextDiscovery?.blocks?.some(b => b.id === id);
        if (!isPending && !translatedBlockText.has(id) && initialWatchedText.get(id) !== text) {
          watchedText.delete(id);
        }
      }
    }
    if (!textTranslationObserver) {
      textTranslationObserver = new MutationObserver(onTextTranslationMutation);
      textTranslationObserver.observe(document.documentElement, { childList: true, subtree: true, characterData: true });
      window.addEventListener("scroll", scheduleDiscoveredText, { passive: true });
    }
    syncWatchedTextFrames();
    reapplyRevertedTranslations();
    scheduleDiscoveredText();
  }

  function releaseTextDiscovery() {
    pendingTextDiscovery?.blocks.forEach(block => {
      if (watchedText.get(block.id) === block.text) watchedText.delete(block.id);
    });
    pendingTextDiscovery = null;
  }

  function releaseImageDiscovery() {
    pendingImageDiscovery?.images.forEach(img => {
      if (translatedWatchSources.get(img.id) === img.src) translatedWatchSources.delete(img.id);
    });
    pendingImageDiscovery = null;
    pendingImageDiscoveryStartedAt = 0;
  }

  function updateOriginalText(id) {
    const original = originalBlockText.get(id);
    if (!original) return null;
    const current = original.node.nodeValue;
    if (current !== original.raw && current !== translatedBlockText.get(id)) {
      original.raw = current;
      translatedBlockText.delete(id);
    }
    return original;
  }

  function applyTextTranslations(items) {
    let applied = 0;
    for (const item of items || []) {
      if (!originalBlockText.has(item.id)) continue;
      const original = updateOriginalText(item.id);
      if (!original) continue;
      const text = item.translatedText?.trim();
      if (original.node.isConnected && text && item.sourceText === original.raw.trim()) {
        const translated = original.raw.match(/^\s*/)[0] + text + original.raw.match(/\s*$/)[0];
        translatedBlockText.set(item.id, translated);
        original.node.nodeValue = translated;
        applied++;
      }
    }
    if (applied > 0) showingOriginalPage = false;
    return applied;
  }

  function ensureImageBadgesLayer() {
    if (!document.getElementById("mbrowser-img-badges-style")) {
      const style = document.createElement("style");
      style.id = "mbrowser-img-badges-style";
      style.textContent =
        "@keyframes mbImgSpin{0%{transform:rotate(0deg)}100%{transform:rotate(360deg)}}" +
        "[data-mb-img-badges]{position:fixed;inset:0;pointer-events:none;z-index:2147483640;overflow:hidden;}" +
        "[data-mb-img-badge]{position:fixed;pointer-events:none;transform:translate(-100%,-100%);display:none;align-items:center;gap:4px;" +
        "border-radius:999px;box-sizing:border-box;font:600 10px/1 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;" +
        "letter-spacing:0.1px;white-space:nowrap;user-select:none;-webkit-user-select:none;box-shadow:0 2px 6px rgba(0,0,0,0.32);}" +
        "[data-mb-img-badge='loading']{background:rgba(16,18,22,0.82);border:1px solid rgba(255,255,255,0.22);padding:4px;width:22px;height:22px;justify-content:center;}" +
        "[data-mb-img-badge='loading'] .mb-spin{width:12px;height:12px;border:2px solid rgba(255,255,255,0.26);border-top-color:#60A5FA;border-radius:50%;animation:mbImgSpin 0.78s linear infinite;}" +
        "[data-mb-img-badge='done']{background:rgba(16,18,22,0.74);border:1px solid rgba(74,222,128,0.52);color:#DCFCE7;padding:3px 7px 3px 6px;}" +
        "[data-mb-img-badge='done'] .mb-chk{color:#4ADE80;font-weight:700;font-size:11px;line-height:1;}";
      (document.head || document.documentElement)?.appendChild(style);
    }
    if (!imageBadgesLayer || !imageBadgesLayer.isConnected) {
      imageBadgesLayer = document.createElement("div");
      imageBadgesLayer.dataset.mbImgBadges = "1";
      imageBadgesLayer.setAttribute("aria-hidden", "true");
      (document.body || document.documentElement)?.appendChild(imageBadgesLayer);
    }
    if (!imageBadgesListenersAttached) {
      imageBadgesListenersAttached = true;
      window.addEventListener("scroll", scheduleRepositionImageBadges, { passive: true });
      document.addEventListener("scroll", scheduleRepositionImageBadges, { passive: true, capture: true });
      window.addEventListener("resize", scheduleRepositionImageBadges, { passive: true });
    }
    if (!imageBadgesInterval) {
      imageBadgesInterval = setInterval(() => {
        if (imageBadgeStates.size > 0) scheduleRepositionImageBadges();
        else stopImageBadgesTicker();
      }, 380);
    }
    return imageBadgesLayer;
  }

  function stopImageBadgesTicker() {
    if (imageBadgesInterval) {
      clearInterval(imageBadgesInterval);
      imageBadgesInterval = null;
    }
    if (imageBadgesRaf) {
      cancelAnimationFrame(imageBadgesRaf);
      imageBadgesRaf = 0;
    }
  }

  function getDisplayElementForImage(imageId, imageUrl) {
    const img = findImageElement(imageId, imageUrl);
    if (!img) return null;
    const key = getTrackedImageId(img) || imageId;
    const tr = key ? imageTranslations.get(key) : null;
    if (tr?.canvas?.isConnected) return tr.canvas;
    const cached = key ? cachedImages.get(key) : null;
    if (cached?.canvas?.isConnected) return cached.canvas;
    return img;
  }

  function repositionImageBadges() {
    imageBadgesRaf = 0;
    if (imageBadgeStates.size === 0) {
      stopImageBadgesTicker();
      return;
    }
    const vw = window.innerWidth || document.documentElement?.clientWidth || 0;
    const vh = window.innerHeight || document.documentElement?.clientHeight || 0;
    for (const [imageId, entry] of imageBadgeStates.entries()) {
      const el = entry.badgeEl;
      if (!el || !el.isConnected) {
        imageBadgeStates.delete(imageId);
        continue;
      }
      if (entry.mode === "done" && showingOriginalPage) {
        el.style.display = "none";
        continue;
      }
      const target = getDisplayElementForImage(imageId, entry.imageUrl);
      if (!target || !target.isConnected) {
        try { el.remove(); } catch (_) {}
        imageBadgeStates.delete(imageId);
        continue;
      }
      const rect = target.getBoundingClientRect();
      if (rect.width < 44 || rect.height < 44 ||
          rect.bottom <= 10 || rect.top >= vh - 10 ||
          rect.right <= 10 || rect.left >= vw - 10) {
        el.style.display = "none";
        continue;
      }
      const pinX = Math.min(vw - 4, Math.max(28, rect.right - 6));
      const pinY = Math.min(vh - 4, Math.max(28, rect.bottom - 6));
      el.style.left = Math.round(pinX) + "px";
      el.style.top = Math.round(pinY) + "px";
      el.style.display = "flex";
    }
  }

  function scheduleRepositionImageBadges() {
    if (imageBadgeStates.size === 0 || imageBadgesRaf) return;
    imageBadgesRaf = requestAnimationFrame(repositionImageBadges);
  }

  function clearAllImageBadges() {
    for (const entry of imageBadgeStates.values()) {
      try { entry.badgeEl?.remove(); } catch (_) {}
    }
    imageBadgeStates.clear();
    stopImageBadgesTicker();
  }

  function updateImageTranslationBadges(updates, clearAll = false) {
    if (clearAll) clearAllImageBadges();
    if (!Array.isArray(updates) || !updates.length) return;
    const layer = ensureImageBadgesLayer();
    for (const item of updates) {
      const imageId = item?.imageId;
      if (!imageId) continue;
      const stage = String(item.stage || "");
      const existing = imageBadgeStates.get(imageId);
      if (!stage || stage === "clear" || stage === "no_text" || stage === "failed") {
        if (existing) {
          try { existing.badgeEl?.remove(); } catch (_) {}
          imageBadgeStates.delete(imageId);
        }
        continue;
      }
      const mode = stage === "done" ? "done" : "loading";
      let badgeEl = existing?.badgeEl;
      if (!badgeEl || !badgeEl.isConnected) {
        badgeEl = document.createElement("div");
        layer.appendChild(badgeEl);
      }
      if (existing?.mode !== mode) {
        badgeEl.dataset.mbImgBadge = mode;
        badgeEl.textContent = "";
        if (mode === "loading") {
          const spin = document.createElement("span");
          spin.className = "mb-spin";
          badgeEl.appendChild(spin);
        } else {
          const chk = document.createElement("span");
          chk.className = "mb-chk";
          chk.textContent = "✓";
          const lbl = document.createElement("span");
          lbl.textContent = extTr("Translated", "Переведено");
          badgeEl.appendChild(chk);
          badgeEl.appendChild(lbl);
        }
      }
      imageBadgeStates.set(imageId, {
        imageId,
        imageUrl: item.imageUrl || existing?.imageUrl || "",
        stage,
        mode,
        badgeEl,
      });
    }
    scheduleRepositionImageBadges();
  }

  async function showTranslationVersion(showOriginal) {
    showingOriginalPage = Boolean(showOriginal);
    let changed = 0;
    for (const [id, translated] of Array.from(translatedBlockText.entries())) {
      const original = updateOriginalText(id);
      if (!original) {
        translatedBlockText.delete(id);
        continue;
      }
      const { node, raw } = original;
      if (node.isConnected && translatedBlockText.has(id)) {
        node.nodeValue = showOriginal ? raw : translated;
        changed++;
      }
    }
    queryElementsDeep("[data-mb-overlay]", document, [], true).forEach(el => { el.hidden = showOriginal; });
    await Promise.all([...imageTranslations.keys()].map(id => swapImageSrc(id, null, null, !showOriginal)));
    scheduleRepositionImageBadges();
    return changed;
  }

  function applyImageOverlays(results) {
    let applied = 0;
    for (const item of results || []) {
      const target = findImageElement(item.imageId, item.imageUrl);
      if (!target) continue;
      const curSrc = resolveImageCandidateUrl(target);
      const curCompact = compactImageSrcForIpc(target, curSrc);
      const sourceMatched = !item.imageUrl || curSrc === item.imageUrl || curCompact === item.imageUrl ||
        currentImageTranslation(target)?.source === item.imageUrl;
      if (item.imageVersion != null && (imageVersions.get(target) || 0) !== item.imageVersion && !sourceMatched) continue;
      if (!sourceMatched) continue;
      const anchor = target.closest?.("picture") || target;
      if (!anchor.parentNode) continue;
      let wrapper = anchor.parentElement;
      if (!wrapper || !wrapper.dataset.mbImgWrapper) {
        wrapper = document.createElement("div");
        wrapper.dataset.mbImgWrapper = "1";
        wrapper.style.position = "relative";
        wrapper.style.display = "inline-block";
        wrapper.style.maxWidth = "100%";
        anchor.parentNode.insertBefore(wrapper, anchor);
        wrapper.appendChild(anchor);
      }
      wrapper.querySelectorAll("[data-mb-overlay]").forEach((n) => n.remove());
      imageOverlays.set(item.imageId, { source: curCompact || curSrc, wrapper });

      const anchorRect = anchor.getBoundingClientRect();
      const refHeight = anchorRect.height || target.naturalHeight || 400;
      for (const blk of item.blocks || []) {
        const box = document.createElement("div");
        box.dataset.mbOverlay = "1";
        box.style.position = "absolute";
        box.style.left = blk.xPct + "%";
        box.style.top = blk.yPct + "%";
        box.style.width = blk.wPct + "%";
        box.style.minHeight = blk.hPct + "%";
        box.style.background = blk.bgColor || "rgba(26,26,25,0.88)";
        box.style.color = blk.textColor || "#FBFBFA";
        const boxHeightPx = (Number(blk.hPct) || 5) * refHeight / 100;
        const fontPx = Math.max(10, Math.min(20, Math.round(boxHeightPx * 0.45)));
        box.style.fontSize = fontPx + "px";
        box.style.lineHeight = "1.2";
        box.style.padding = "3px 5px";
        box.style.borderRadius = "4px";
        box.style.boxSizing = "border-box";
        box.style.pointerEvents = "none";
        box.textContent = blk.translatedText;
        wrapper.appendChild(box);
      }
      applied++;
    }
    scheduleRepositionImageBadges();
    return applied;
  }

  function queryElementsDeep(selector, root = document, out = [], includeFrames = false) {
    if (!root?.querySelectorAll) return out;
    root.querySelectorAll(selector).forEach((el) => out.push(el));
    const all = root.querySelectorAll("*");
    for (const el of all) {
      if (el.shadowRoot) {
        queryElementsDeep(selector, el.shadowRoot, out, includeFrames);
      }
      if (includeFrames && el.tagName === "IFRAME") {
        try {
          if (el.contentDocument) queryElementsDeep(selector, el.contentDocument, out, true);
        } catch (_) {}
      }
    }
    return out;
  }

  function isPlaceholderImageUrl(url) {
    if (!url) return true;
    const lower = url.trim().toLowerCase();
    if (!lower || lower === "about:blank") return true;
    if (lower.startsWith("data:image/gif;base64,r0lgod")) return true;
    if (lower.startsWith("data:image/svg+xml") && lower.length < 300) return true;
    return false;
  }

  const LAZY_IMAGE_ATTRS = [
    "data-src", "data-original", "data-lazy-src", "data-url", "data-echo",
    "data-hi-res-src", "data-actualsrc", "data-ks-lazyload"
  ];
  const IMAGE_WATCH_ATTRS = ["src", "srcset", "data-srcset", ...LAZY_IMAGE_ATTRS, "style", "class", "hidden"];

  function pickFirstUrlFromSrcset(srcset) {
    if (!srcset) return "";
    const str = String(srcset);
    const len = str.length;
    const isSpace = ch => ch === " " || ch === "\t" || ch === "\n" || ch === "\f" || ch === "\r";
    const candidates = [];
    let pos = 0;
    while (pos < len) {
      while (pos < len && (isSpace(str[pos]) || str[pos] === ",")) pos++;
      if (pos >= len) break;
      const urlStart = pos;
      while (pos < len && !isSpace(str[pos])) pos++;
      let url = str.slice(urlStart, pos);
      if (url.endsWith(",")) {
        url = url.replace(/,+$/, "");
      } else {
        while (pos < len && isSpace(str[pos])) pos++;
        let inParens = false;
        while (pos < len) {
          const ch = str[pos];
          if (ch === "(") inParens = true;
          else if (ch === ")") inParens = false;
          else if (ch === "," && !inParens) {
            pos++;
            break;
          }
          pos++;
        }
      }
      if (url) candidates.push(url);
    }
    for (let i = candidates.length - 1; i >= 0; i--) {
      if (!isPlaceholderImageUrl(candidates[i])) return candidates[i];
    }
    return candidates[candidates.length - 1] || candidates[0] || "";
  }

  function resolveImageCandidateUrl(img) {
    if (!img) return "";
    if (img.tagName === "CANVAS") {
      return "canvas://" + ensureImageId(img);
    }
    if (img.localName === "svg") return "svg://" + ensureImageId(img);
    if (img.tagName !== "IMG") {
      const bg = img.ownerDocument.defaultView.getComputedStyle(img).backgroundImage || "";
      const source = bg.match(/^url\("([^"]+)"\)$/)?.[1] || "";
      return /^(https?:|data:image\/)/i.test(source) ? source : "";
    }
    const hasLazyAttr = LAZY_IMAGE_ATTRS.some(attr => Boolean(img.getAttribute(attr)?.trim())) ||
      Boolean(img.getAttribute("data-srcset")?.trim());
    const direct = img.currentSrc || img.src;
    if (direct && !isPlaceholderImageUrl(direct) && (img.naturalWidth > 2 || !hasLazyAttr)) {
      return direct;
    }
    for (const attr of LAZY_IMAGE_ATTRS) {
      const val = img.getAttribute(attr)?.trim();
      if (val && !isPlaceholderImageUrl(val)) {
        try { return new URL(val, img.baseURI).href; } catch (_) {}
      }
    }
    const srcsetVal = img.getAttribute("data-srcset") || img.getAttribute("srcset") ||
      img.closest?.("picture")?.querySelector("source[data-srcset], source[srcset]")?.getAttribute("data-srcset") ||
      img.closest?.("picture")?.querySelector("source[srcset]")?.getAttribute("srcset");
    const picked = pickFirstUrlFromSrcset(srcsetVal);
    if (picked && !isPlaceholderImageUrl(picked)) {
      try { return new URL(picked, img.baseURI).href; } catch (_) {}
    }
    return direct && !isPlaceholderImageUrl(direct) ? direct : "";
  }

  function findImageElement(imageId, imageUrl) {
    if (imageId) {
      const tracked = imageElementsById.get(imageId);
      if (tracked?.isConnected) return tracked;
      const escaped = CSS.escape(imageId);
      const fast = document.querySelector(`[data-mb-img-id="${escaped}"]`);
      if (fast && getTrackedImageId(fast) === imageId) return fast;
      const byId = queryElementsDeep(`[data-mb-img-id="${escaped}"]`, document, [], true).find(
        el => getTrackedImageId(el) === imageId
      );
      if (byId) return byId;
    }
    if (imageUrl) {
      for (const img of queryElementsDeep("img, canvas", document, [], true)) {
        if (img.currentSrc === imageUrl || img.src === imageUrl ||
            resolveImageCandidateUrl(img) === imageUrl ||
            currentImageTranslation(img)?.source === imageUrl) {
          ensureImageId(img);
          return img;
        }
      }
    }
    return null;
  }

  function currentImageTranslation(img) {
    const id = getTrackedImageId(img);
    const state = id ? imageTranslations.get(id) : null;
    if (!state) return null;
    if (state.canvas?.isConnected || (state.restore && (img.getAttribute("src") === state.dataUrl ||
        (state.background && resolveImageCandidateUrl(img) === state.dataUrl)))) return state;
    if (resolveImageCandidateUrl(img) === state.source && (imageVersions.get(img) || 0) === state.imageVersion) return state;
    return null;
  }

  function currentCachedImage(img) {
    const id = getTrackedImageId(img);
    const state = id ? cachedImages.get(id) : null;
    if (!state) return null;
    if (state.canvas?.isConnected || (state.restore && img.getAttribute("src") === state.dataUrl)) return state;
    if ((img.currentSrc || img.src) === state.source) return state;
    return null;
  }

  function sourceImageUrl(img) {
    return currentImageTranslation(img)?.source || currentCachedImage(img)?.source || resolveImageCandidateUrl(img);
  }

  function restoreAttribute(el, name, value) {
    if (value === null) el.removeAttribute(name);
    else el.setAttribute(name, value);
  }

  async function drawImageReplacement(img, state) {
    const data = state.dataUrl.match(/^data:(image\/[a-z0-9.+-]+);base64,(.+)$/i);
    if (!data || !img.isConnected) return false;
    try {
      const bytes = Uint8Array.from(atob(data[2]), byte => byte.charCodeAt(0));
      const bitmap = await createImageBitmap(new Blob([bytes], { type: data[1] }));
      const anchor = img.closest?.("picture") || img;
      const style = getComputedStyle(img);
      const bounds = img.getBoundingClientRect();
      const curSrc = img.tagName === "CANVAS" ? state.source : resolveImageCandidateUrl(img);
      if (!anchor.isConnected || (!bounds.width && !bounds.height && !img.naturalWidth) ||
          (img.tagName === "IMG" && curSrc && state.source && curSrc !== state.source && (img.currentSrc || img.src) !== state.source)) {
        bitmap.close();
        return false;
      }
      const canvas = document.createElement("canvas");
      canvas.dataset.mbImagePreview = ensureImageId(img);
      canvas.setAttribute("role", "img");
      canvas.setAttribute("aria-label", img.alt || "");
      canvas.width = bitmap.width;
      canvas.height = bitmap.height;
      canvas.getContext("2d").drawImage(bitmap, 0, 0);
      bitmap.close();
      canvas.style.width = style.width && style.width !== "auto" ? style.width : (bounds.width ? bounds.width + "px" : "100%");
      canvas.style.height = style.height && style.height !== "auto" ? style.height : "auto";
      canvas.style.maxWidth = "100%";
      canvas.style.objectFit = "contain";
      canvas.style.display = style.display === "inline" ? "inline-block" : style.display;
      canvas.style.verticalAlign = style.verticalAlign;
      canvas.style.margin = style.margin;
      canvas.style.borderRadius = style.borderRadius;
      const display = anchor.style.getPropertyValue("display");
      const priority = anchor.style.getPropertyPriority("display");
      anchor.before(canvas);
      anchor.style.setProperty("display", "none", "important");
      state.canvas = canvas;
      state.restore = () => {
        canvas.width = 0;
        canvas.height = 0;
        canvas.remove();
        anchor.style.setProperty("display", display, priority);
        state.canvas = null;
        scheduleRepositionImageBadges();
      };
      scheduleRepositionImageBadges();
      return true;
    } catch (_) {
      return false;
    }
  }

  function ensureTranslatedSrcGuard() {
    if (activeImageGuardObserver) return;
    activeImageGuardObserver = new MutationObserver((mutations) => {
      for (const m of mutations) {
        const img = m.target;
        if (!img || img.tagName !== "IMG") continue;
        const trackedId = getTrackedImageId(img);
        const tr = trackedId ? imageTranslations.get(trackedId) : null;
        if (tr?.restore && tr.showingTranslated && tr.dataUrl && img.getAttribute("src") !== tr.dataUrl) {
          if (restoringOriginal.get(img)) continue;
          loadingTranslation.add(img);
          img.removeAttribute("srcset");
          img.src = tr.dataUrl;
          loadingTranslation.delete(img);
        }
      }
    });
    if (document.body || document.documentElement) {
      activeImageGuardObserver.observe(document.body || document.documentElement, {
        subtree: true,
        attributes: true,
        attributeFilter: ["src", "srcset"]
      });
    }
  }

  async function swapImageSrc(imageId, imageUrl, dataUrl, showTranslated, expectedVersion) {
    const img = findImageElement(imageId, imageUrl);
    if (!img) return false;
    const key = ensureImageId(img);
    let state = currentImageTranslation(img);
    if (!showTranslated) {
      if (!state?.restore) return false;
      state.showingTranslated = false;
      state.restore();
      state.restore = null;
      scheduleRepositionImageBadges();
      return true;
    }
    const source = sourceImageUrl(img);
    const compactSource = compactImageSrcForIpc(img, source);
    const imageVersion = imageVersions.get(img) || 0;
    const urlMatches = source && imageUrl && (source === imageUrl || compactSource === imageUrl);
    if (expectedVersion != null && expectedVersion !== imageVersion && !urlMatches) {
      return false;
    }
    if (!dataUrl && !state?.dataUrl) return false;
    if (state?.restore && (!dataUrl || state.dataUrl === dataUrl)) {
      state.showingTranslated = true;
      return true;
    }
    if (state?.restore) {
      state.restore();
      state.restore = null;
    }
    state = {
      source,
      imageVersion,
      dataUrl: dataUrl || state.dataUrl,
      restore: null,
      canvas: null,
      showingTranslated: true,
      restoringFallback: false,
    };
    imageTranslations.set(key, state);

    if (img.tagName !== "IMG" && img.tagName !== "CANVAS" && img.localName !== "svg") {
      if (!/^data:image\/(png|jpeg|webp);base64,[a-z0-9+/=]+$/i.test(state.dataUrl)) return false;
      const old = img.style.getPropertyValue("background-image");
      const priority = img.style.getPropertyPriority("background-image");
      img.style.setProperty("background-image", `url("${state.dataUrl}")`, "important");
      state.background = true;
      state.restore = () => img.style.setProperty("background-image", old, priority);
      return true;
    }
    if (img.tagName !== "IMG") {
      return await drawImageReplacement(img, state);
    }

    const pictureSources = Array.from(img.closest("picture")?.querySelectorAll("source") || []);
    const src = img.getAttribute("src");
    const srcset = img.getAttribute("srcset");
    const sourceSets = pictureSources.map(node => node.getAttribute("srcset"));
    const restore = () => {
      restoringOriginal.set(img, state.source);
      pictureSources.forEach((node, i) => restoreAttribute(node, "srcset", sourceSets[i]));
      restoreAttribute(img, "srcset", srcset);
      restoreAttribute(img, "src", src);
    };
    state.restore = restore;
    loadingTranslation.add(img);
    try {
      ensureTranslatedSrcGuard();
      pictureSources.forEach(node => node.removeAttribute("srcset"));
      img.removeAttribute("srcset");
      img.src = state.dataUrl;
      await Promise.race([
        img.decode(),
        new Promise((_, reject) => setTimeout(() => reject(new Error("decode_timeout")), 2500))
      ]);
      if (img.isConnected && img.getAttribute("src") === state.dataUrl) {
        scheduleRepositionImageBadges();
        return true;
      }
    } catch (_) {}
    finally { loadingTranslation.delete(img); }
    // A site can deny data: images or reject decode. Restore original source cleanly before canvas draw fallback.
    state.restore = null;
    if (!img.isConnected) return false;
    state.restoringFallback = true;
    const restoreLoad = new Promise(resolve => {
      const timer = setTimeout(resolve, 600);
      img.addEventListener("load", () => { clearTimeout(timer); resolve(); }, { once: true });
    });
    restore();
    if (img.currentSrc !== source) await restoreLoad;
    state.imageVersion = imageVersions.get(img) || 0;
    const drawn = await drawImageReplacement(img, state);
    setTimeout(() => { state.restoringFallback = false; }, 1500);
    return drawn;
  }

  function canLoadDataImageUri() {
    if (cachedDataUriImageAllowed !== null) return Promise.resolve(cachedDataUriImageAllowed);
    return new Promise((resolve) => {
      const probe = new Image();
      let settled = false;
      const finish = (allowed) => {
        if (settled) return;
        settled = true;
        cachedDataUriImageAllowed = allowed;
        resolve(allowed);
      };
      const timer = setTimeout(() => finish(false), 300);
      probe.onload = () => { clearTimeout(timer); finish(true); };
      probe.onerror = () => { clearTimeout(timer); finish(false); };
      probe.src = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";
    });
  }

  async function applyCachedImageSwap(imageId, imageUrl, dataUrl, force) {
    const img = findImageElement(imageId, imageUrl);
    if (!img || !dataUrl) return false;
    if (!force && img.tagName === "IMG" && img.naturalWidth > 0) return false;
    const tr = currentImageTranslation(img);
    if (tr?.restore) {
      if (!force) return false;
      tr.restore();
      tr.restore = null;
    }
    const key = ensureImageId(img);
    const prev = currentCachedImage(img);
    if (prev?.restore && prev.dataUrl === dataUrl && !force) return true;
    if (prev?.restore) {
      prev.restore();
      prev.restore = null;
    }
    const source = sourceImageUrl(img);
    const state = { source, dataUrl, restore: null, canvas: null };
    cachedImages.set(key, state);

    const pictureSources = Array.from(img.closest("picture")?.querySelectorAll("source") || []);
    const src = img.getAttribute("src");
    if (!force && img.tagName === "IMG" && (!src || isPlaceholderImageUrl(src))) return false;
    const allowDataUri = await canLoadDataImageUri();
    if (!img.isConnected) return false;
    if (!force && img.tagName === "IMG" && img.naturalWidth > 0) return false;
    if (allowDataUri) {
      const srcset = img.getAttribute("srcset");
      const sourceSets = pictureSources.map(node => node.getAttribute("srcset"));
      const restore = () => {
        restoringOriginal.set(img, state.source);
        pictureSources.forEach((node, i) => restoreAttribute(node, "srcset", sourceSets[i]));
        restoreAttribute(img, "srcset", srcset);
        restoreAttribute(img, "src", src);
      };
      loadingTranslation.add(img);
      try {
        pictureSources.forEach(node => node.removeAttribute("srcset"));
        img.removeAttribute("srcset");
        img.src = dataUrl;
        await img.decode();
        if (img.isConnected && img.getAttribute("src") === dataUrl) {
          state.restore = restore;
          return true;
        }
      } catch (_) {}
      finally { loadingTranslation.delete(img); }
      if (!img.isConnected || img.getAttribute("src") !== dataUrl) return false;
      restore();
    }
    state.imageVersion = imageVersions.get(img) || 0;
    const ok = await drawImageReplacement(img, state);
    if (ok && state.canvas) {
      delete state.canvas.dataset.mbImagePreview;
      state.canvas.dataset.mbCachedPreview = key;
    }
    return ok;
  }

  function restoreAllCachedImages() {
    for (const state of cachedImages.values()) {
      try { state.restore?.(); } catch (_) {}
    }
    cachedImages.clear();
    checkedCacheUrls.clear();
  }

  function syncSpaBaseUrlForImageSets() {
    const currentBase = location.href.split("#")[0];
    if (currentBase !== lastTrackedBaseUrl) {
      lastTrackedBaseUrl = currentBase;
      observedImageUrls.clear();
      checkedCacheUrls.clear();
      blockedElementUrls.clear();
      transientFailedImageUrls.clear();
    }
    if (observedImageUrls.size >= 200) observedImageUrls.clear();
    if (checkedCacheUrls.size >= 200) checkedCacheUrls.clear();
  }

  function scheduleObserveLoadedImages() {
    syncSpaBaseUrlForImageSets();
    if (!topFrame || document.hidden || !/^https?:$/i.test(location.protocol) || observedImageUrls.size >= 120) return;
    clearTimeout(observeImagesTimer);
    observeImagesTimer = setTimeout(() => {
      if (document.hidden) return;
      syncSpaBaseUrlForImageSets();
      const batch = [];
      for (const img of document.querySelectorAll("img")) {
        const src = sourceImageUrl(img);
        if (!src || !/^https?:\/\//i.test(src)) continue;
        if (!img.complete || img.naturalWidth < 24 || img.naturalHeight < 24) continue;
        if (observedImageUrls.has(src)) continue;
        observedImageUrls.add(src);
        batch.push({ imageId: ensureImageId(img), url: src });
        if (batch.length >= 40) break;
      }
      if (batch.length) {
        postToApp({
          type: "pageImagesObserved",
          documentId,
          documentUrl: location.href,
          images: batch
        });
      }
    }, 900);
  }

  function scheduleCacheLookup() {
    syncSpaBaseUrlForImageSets();
    if (!topFrame || document.hidden || !siteUseCachedImages || !/^https?:$/i.test(location.protocol)) return;
    clearTimeout(lookupCacheTimer);
    lookupCacheTimer = setTimeout(() => {
      if (document.hidden) return;
      syncSpaBaseUrlForImageSets();
      const batch = [];
      for (const img of document.querySelectorAll("img")) {
        if (img.naturalWidth > 0) continue;
        const direct = img.currentSrc || img.src;
        if (!direct || isPlaceholderImageUrl(direct) || !/^https?:\/\//i.test(direct)) continue;
        if (currentCachedImage(img)?.restore || currentImageTranslation(img)?.restore) continue;
        if (checkedCacheUrls.has(direct)) continue;
        checkedCacheUrls.add(direct);
        batch.push({ imageId: ensureImageId(img), url: direct });
        if (batch.length >= 40) break;
      }
      if (batch.length) {
        postToApp({
          type: "lookupCachedImages",
          documentId,
          documentUrl: location.href,
          images: batch
        });
      }
    }, 150);
  }

  function mutationTouchesImages(mutations) {
    for (const m of mutations) {
      if (m.type === "attributes") {
        const name = m.target?.nodeName;
        if (name === "IMG" || name === "SOURCE") return true;
        continue;
      }
      for (const node of m.addedNodes) {
        if (node.nodeType !== 1) continue;
        const name = node.nodeName;
        if (name === "IMG" || name === "PICTURE" || node.querySelector?.("img")) return true;
      }
    }
    return false;
  }

  function attachImageMutationObserver() {
    if (!topFrame || !siteUseCachedImages || !document.body || imageMutationObserver) return;
    imageMutationObserver = new MutationObserver((mutations) => {
      if (!siteUseCachedImages || !mutationTouchesImages(mutations)) return;
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    });
    imageMutationObserver.observe(document.body, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ["src", "srcset"]
    });
  }

  function handleDomReadyForImages() {
    if (!siteUseCachedImages) return;
    attachImageMutationObserver();
    scheduleObserveLoadedImages();
    scheduleCacheLookup();
  }

  function startImageObservers() {
    if (!topFrame || !siteUseCachedImages || !/^https?:$/i.test(location.protocol)) return;
    if (document.body) {
      attachImageMutationObserver();
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    } else if (!imageDomReadyListenerAttached) {
      imageDomReadyListenerAttached = true;
      document.addEventListener("DOMContentLoaded", handleDomReadyForImages, { once: true });
    }
  }

  function stopImageObservers() {
    clearTimeout(observeImagesTimer);
    observeImagesTimer = null;
    clearTimeout(lookupCacheTimer);
    lookupCacheTimer = null;
    if (imageMutationObserver) {
      imageMutationObserver.disconnect();
      imageMutationObserver = null;
    }
  }

  if (webPage) {
    window.addEventListener("load", () => {
      if (!siteUseCachedImages) return;
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    });
  }

  document.addEventListener("load", (event) => {
    const img = event.target;
    if (img instanceof HTMLImageElement && !loadingTranslation.has(img)) {
      imageRetryState.delete(img);
      const loadedUrl = img.currentSrc || img.src || "";
      if (loadedUrl) transientFailedImageUrls.delete(loadedUrl);
      maybeReportContentVisible();
    }
    if (!siteUseCachedImages && !imageTranslations.size && !cachedImages.size) return;
    if (!(img instanceof HTMLImageElement) || loadingTranslation.has(img)) return;
    const trackedId = getTrackedImageId(img);
    const state = trackedId ? imageTranslations.get(trackedId) : null;
    if (state?.dataUrl === img.getAttribute("src")) return;
    const cached = trackedId ? cachedImages.get(trackedId) : null;
    if (cached?.dataUrl === img.getAttribute("src")) return;
    const version = (imageVersions.get(img) || 0) + 1;
    imageVersions.set(img, version);
    originalImageBytes.delete(img);
    const source = img.currentSrc || img.src;
    if (restoringOriginal.get(img) === source && state?.source === source) state.imageVersion = version;
    restoringOriginal.delete(img);
    if (state?.canvas && !state.restoringFallback && (source !== state.source || state.imageVersion !== version)) {
      state.restore?.();
      if (trackedId) imageTranslations.delete(trackedId);
    }
    if (cached?.canvas && source !== cached.source) {
      cached.restore?.();
      if (trackedId) cachedImages.delete(trackedId);
    }
    if (siteUseCachedImages) {
      scheduleObserveLoadedImages();
    }
  }, true);

  if (/^https?:$/i.test(location.protocol) && !isOfflineSnapshotLocation()) {
    document.addEventListener("error", (event) => {
      const img = event.target;
      if (!(img instanceof HTMLImageElement) || loadingTranslation.has(img)) return;
      if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
      if (!img.complete || img.naturalWidth > 0) return;
      const rawSrc = img.getAttribute("src");
      if (!rawSrc || isPlaceholderImageUrl(rawSrc)) return;
      const resolvedUrl = resolveElementUrl(rawSrc, img.baseURI);
      if (!/^https?:\/\//i.test(resolvedUrl) || blockedElementUrls.has(resolvedUrl)) return;
      if (siteUseCachedImages) {
        checkedCacheUrls.delete(resolvedUrl);
        scheduleCacheLookup();
      }
      if (hasRecentTransientFailure(resolvedUrl)) {
        scheduleTransientImageRetry(img, rawSrc, resolvedUrl);
        return;
      }
      let st = imageRetryState.get(img);
      if (!st || st.url !== resolvedUrl) {
        st = { url: resolvedUrl, attempts: 0, timer: null, waitingCheckTimer: null, deferredOffline: false };
        imageRetryState.set(img, st);
      }
      if (st.waitingCheckTimer || st.timer) return;
      const waitTimer = setTimeout(() => {
        activeImageRetryTimers.delete(waitTimer);
        st.waitingCheckTimer = null;
        if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
        if (!img.complete || img.naturalWidth > 0) return;
        if (img.getAttribute("src") !== rawSrc || blockedElementUrls.has(resolvedUrl)) return;
        if (hasRecentTransientFailure(resolvedUrl)) {
          scheduleTransientImageRetry(img, rawSrc, resolvedUrl);
        }
      }, 280);
      st.waitingCheckTimer = waitTimer;
      activeImageRetryTimers.add(waitTimer);
    }, true);
  }

  function fetchImageResource(url, XMLHttpRequestClass, timeout, useCookies) {
    return new Promise(resolve => {
      const request = new XMLHttpRequestClass();
      request.open("GET", url);
      request.responseType = "blob";
      request.timeout = timeout;
      request.withCredentials = useCookies;
      const limit = 24 * 1024 * 1024;
      request.onprogress = e => { if (e.loaded > limit) request.abort(); };
      request.onload = () => {
        const body = request.response;
        resolve(request.status >= 200 && request.status < 300 && body?.size && body.size <= limit &&
          (body.type.startsWith("image/") || body.type === "application/octet-stream" || !body.type) ? body : null);
      };
      request.onabort = request.ontimeout = request.onerror = () => resolve(null);
      request.send();
    }).catch(() => null);
  }

  function exportCanvasAspectPreserving(canvasOrImg, w, h) {
    const longSide = Math.max(w, h);
    const shortSide = Math.max(1, Math.min(w, h));
    const aspect = longSide / shortSide;
    let scale = 1;
    if (aspect <= 2.2) {
      scale = Math.min(1, 2048 / longSide);
    } else {
      scale = Math.min(1, 1600 / shortSide);
    }
    const tw = Math.max(1, Math.round(w * scale));
    const th = Math.max(1, Math.round(h * scale));
    const totalPx = tw * th;
    if (totalPx > 16000000) {
      const areaScale = Math.sqrt(16000000 / totalPx);
      scale *= areaScale;
    }
    const outW = Math.max(1, Math.round(w * scale));
    const outH = Math.max(1, Math.round(h * scale));
    const canvas = document.createElement("canvas");
    canvas.width = outW;
    canvas.height = outH;
    canvas.getContext("2d").drawImage(canvasOrImg, 0, 0, outW, outH);
    return canvas.toDataURL("image/png");
  }

  async function readCachedImage(imageUrl, maxBytes) {
    try {
      const url = new URL(imageUrl, location.href);
      if (url.origin !== location.origin || !/^https?:$/.test(url.protocol)) return null;
      const response = await fetch(url, {
        cache: "only-if-cached",
        mode: "same-origin",
        credentials: "omit",
        redirect: "error",
        signal: AbortSignal.timeout(1500)
      });
      if (!response.ok || !response.body) return null;
      const directives = (response.headers.get("Cache-Control") || "").toLowerCase().split(",").map(s => s.trim());
      const vary = (response.headers.get("Vary") || "").toLowerCase().split(",").map(s => s.trim()).filter(Boolean);
      const mime = response.headers.get("Content-Type")?.split(";", 1)[0]?.trim() || "";
      if (directives.some(s => /^(private|no-cache|no-store)(?:=|$)/.test(s)) ||
          vary.some(header => header !== "accept-encoding") || !mime.startsWith("image/")) return null;
      const maxAge = directives.map(s => /^max-age=(\d+)$/.exec(s)).find(Boolean);
      if (!maxAge) return null;
      const now = Date.now();
      const date = Date.parse(response.headers.get("Date"));
      const age = Number(response.headers.get("Age")) || 0;
      const expiresAt = now + Math.min(Number(maxAge[1]), 31536000) * 1000 -
        Math.max(0, age * 1000, Number.isFinite(date) ? now - date : 0);
      if (expiresAt <= now || Number(response.headers.get("Content-Length")) > maxBytes) return null;
      const reader = response.body.getReader();
      const chunks = [];
      let length = 0;
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        length += value.byteLength;
        if (length > maxBytes) {
          await reader.cancel();
          return null;
        }
        chunks.push(value);
      }
      if (!length) return null;
      const dataUrl = await blobAsDataUrl(new Blob(chunks, { type: mime }));
      return { documentId, sourceUrl: imageUrl, dataUrl, expiresAt };
    } catch (_) {
      return null;
    }
  }

  async function readBrowserCachedImageBlob(targetUrl, offlineOnly) {
    if (!targetUrl || !/^https?:/i.test(targetUrl)) return null;
    let pageFetch = null;
    try { pageFetch = typeof content !== "undefined" ? content.fetch : null; } catch (_) {}
    if (pageFetch) {
      try {
        const u = new URL(targetUrl, location.href);
        if (u.origin === location.origin) {
          const resp = await pageFetch(u.href, {
            cache: "only-if-cached",
            mode: "same-origin",
            credentials: "include",
            signal: AbortSignal.timeout(2000),
          });
          if (resp.ok) {
            const blob = await resp.blob();
            if (blob && blob.size > 0 && (!blob.type || blob.type.startsWith("image/") || blob.type === "application/octet-stream")) {
              return blob;
            }
          }
        }
      } catch (_) {}
    }
    try {
      const resp = await fetch(targetUrl, {
        cache: "only-if-cached",
        mode: "same-origin",
        credentials: "include",
        signal: AbortSignal.timeout(1500),
      });
      if (resp.ok) {
        const blob = await resp.blob();
        if (blob && blob.size > 0 && (!blob.type || blob.type.startsWith("image/") || blob.type === "application/octet-stream")) {
          return blob;
        }
      }
    } catch (_) {}
    if (!offlineOnly) {
      try {
        const resp = await fetch(targetUrl, {
          cache: "force-cache",
          credentials: "include",
          signal: AbortSignal.timeout(4000),
        });
        if (resp.ok) {
          const blob = await resp.blob();
          if (blob && blob.size > 0 && (!blob.type || blob.type.startsWith("image/") || blob.type === "application/octet-stream")) {
            return blob;
          }
        }
      } catch (_) {}
    }
    return null;
  }

  async function fetchImageBase64(imageId, imageUrl, bypassCache, offlineOnly = false) {
    const img = findImageElement(imageId, imageUrl);
    let targetUrl = (img && sourceImageUrl(img)) || imageUrl;
    if (targetUrl?.startsWith("inline-img://") && img) {
      targetUrl = sourceImageUrl(img);
    }
    const compactSource = compactImageSrcForIpc(img, targetUrl || "");
    const imageVersion = img ? imageVersions.get(img) || 0 : null;
    const info = {
      imageId: img ? ensureImageId(img) : "",
      sourceUrl: compactSource || "",
      documentId,
      documentUrl: location.href,
      imageVersion,
      referrerPolicy: img?.referrerPolicy || Array.from(document.querySelectorAll('meta[name="referrer"]')).at(-1)?.content || ""
    };
    if (img && img.tagName === "CANVAS" && img.width > 0 && img.height > 0) {
      try {
        const dataUrl = exportCanvasAspectPreserving(img, img.width, img.height);
        return { ...info, dataUrl, mimeType: "image/png" };
      } catch (_) {}
      return info;
    }
    if (img?.localName === "svg") {
      try {
        const box = img.getBoundingClientRect();
        const clone = img.cloneNode(true);
        clone.querySelectorAll("script, foreignObject").forEach(el => el.remove());
        const scale = Math.min(1, 2000 / Math.max(box.width, box.height));
        clone.setAttribute("width", Math.max(1, Math.round(box.width * scale)));
        clone.setAttribute("height", Math.max(1, Math.round(box.height * scale)));
        const encoded = new XMLSerializer().serializeToString(clone);
        const bitmap = await createImageBitmap(new Blob([encoded], { type: "image/svg+xml" }));
        try {
          return { ...info, dataUrl: exportCanvasAspectPreserving(bitmap, bitmap.width, bitmap.height), mimeType: "image/png" };
        } finally {
          bitmap.close();
        }
      } catch (_) { return info; }
    }
    const saved = bypassCache ? null : originalImageBytes.get(img);
    if (saved && (saved.url === targetUrl || saved.url === compactSource) && saved.version === imageVersion) {
      return { ...info, ...saved.result };
    }
    const rememberResult = (dataUrl, mimeType) => {
      const result = { dataUrl, mimeType };
      if (img && dataUrl.length <= 2 * 1024 * 1024) {
        originalImageBytes.set(img, { url: compactSource || targetUrl, version: imageVersion, result });
        while (originalImageBytes.size > 4) {
          originalImageBytes.delete(originalImageBytes.keys().next().value);
        }
      }
      return { ...info, ...result };
    };

    if (targetUrl?.startsWith("data:image/")) return rememberResult(targetUrl, targetUrl.slice(5).split(/[;,]/, 1)[0]);

    // 1. Capture already-decoded pixels from DOM without any network request.
    if (!bypassCache && img && img.tagName === "IMG" && img.complete && img.naturalWidth > 0 && img.naturalHeight > 0 &&
        (!targetUrl || targetUrl === (img.currentSrc || img.src))) {
      try {
        return rememberResult(exportCanvasAspectPreserving(img, img.naturalWidth, img.naturalHeight), "image/png");
      } catch (_) {}
    }

    // 2. Read from browser HTTP cache before issuing any network request.
    if (!bypassCache && targetUrl && /^https?:/i.test(targetUrl)) {
      const cachedBlob = await readBrowserCachedImageBlob(targetUrl, offlineOnly);
      if (cachedBlob) {
        const dataUrl = await blobAsDataUrl(cachedBlob);
        if (dataUrl) return rememberResult(dataUrl, cachedBlob.type || "image/png");
      }
    }

    // 3. Only if not already loaded/cached and offlineOnly is false, fall back to XHR.
    if (!offlineOnly && targetUrl && /^https?:/i.test(targetUrl)) {
      let pageXHR;
      try { pageXHR = typeof content !== "undefined" ? content.XMLHttpRequest : null; } catch (_) {}
      // Try the browser document's cookies and referrer before the privileged cross-origin request.
      const fromPage = pageXHR && await fetchImageResource(targetUrl, pageXHR, 5000, true);
      const blob = fromPage || await fetchImageResource(targetUrl, XMLHttpRequest, 7000, true);
      if (blob) {
        const dataUrl = await blobAsDataUrl(blob);
        if (dataUrl) return rememberResult(dataUrl, blob.type);
      }
    }
    return info;
  }

  function isElementVisibleForTranslation(el) {
    if (!el || isVisuallyHiddenElement(el)) return false;
    const rect = getElementRectInTopViewport(el);
    if (!rect) return false;
    if (rect.width === 0 && rect.height === 0 && (!el.naturalWidth || !el.naturalHeight)) {
      if (el.tagName === "IMG" && (!el.complete || Boolean(resolveImageCandidateUrl(el)))) {
        return true;
      }
      return false;
    }
    return true;
  }

  function extractPageImages(visibleOnly = false) {
    const imgs = [];
    const seenIds = new Set();
    const vh = window.innerHeight || 800;

    for (const img of queryElementsDeep("img", document, [], true)) {
      if (!isElementVisibleForTranslation(img)) continue;
      const rect = getElementRectInTopViewport(img);
      if (!rect || rect.clippedOut) continue;
      const inView = rect.visBottom >= 0 && rect.visTop <= vh;
      const nearView = rect.visBottom >= -vh && rect.visTop <= vh * 2;
      if (visibleOnly && !nearView) continue;
      const id = ensureImageId(img);
      const src = compactImageSrcForIpc(img, sourceImageUrl(img));
      if (!src) continue;
      const natW = img.naturalWidth || Math.round(rect.width);
      const natH = img.naturalHeight || Math.round(rect.height);
      const maxDim = Math.max(natW, natH);
      const area = natW * natH;
      // Skip tiny decorative icons/avatars unless image hasn't finished sizing yet (data-src lazy panel)
      if ((natW > 0 && natH > 0) && (maxDim < 96 || area < 10000)) continue;
      if (img.loading === "lazy") img.loading = "eager";
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      imgs.push({
        id,
        src,
        alt: img.alt || "",
        width: natW,
        height: natH,
        _sortPriority: inView ? 0 : (nearView ? 1 : 2),
        _top: rect.top + window.scrollY
      });
    }

    for (const canvas of queryElementsDeep("canvas", document, [], true)) {
      if (canvas.dataset.mbImagePreview || !isElementVisibleForTranslation(canvas)) continue;
      const rect = getElementRectInTopViewport(canvas);
      if (!rect || rect.clippedOut || rect.width < 160 || rect.height < 160 || canvas.width < 160 || canvas.height < 160) continue;
      const inView = rect.visBottom >= 0 && rect.visTop <= vh;
      const nearView = rect.visBottom >= -vh && rect.visTop <= vh * 2;
      if (visibleOnly && !nearView) continue;
      const id = ensureImageId(canvas);
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      imgs.push({
        id,
        src: "canvas://" + id,
        alt: canvas.getAttribute("aria-label") || "",
        width: canvas.width,
        height: canvas.height,
        _sortPriority: inView ? 0 : (nearView ? 1 : 2),
        _top: rect.top + window.scrollY
      });
    }

    const candidates = queryElementsDeep("svg, [style], div, section, figure, a", document, [], true).slice(0, 6000);
    for (const el of candidates) {
      if (el.matches("img, canvas, [data-mb-img-wrapper], [data-mb-overlay], [data-mb-img-badges], [data-mb-img-badge]") || el.closest("[data-mb-overlay], [data-mb-img-badges]")) continue;
      if (isVisuallyHiddenElement(el)) continue;
      const rect = getElementRectInTopViewport(el);
      if (!rect || rect.clippedOut || rect.visTop > vh * 2 || rect.visBottom < -vh || rect.width < 100 || rect.height < 65) continue;
      const rawSrc = sourceImageUrl(el);
      const src = compactImageSrcForIpc(el, rawSrc);
      if (!src) continue;
      const id = ensureImageId(el);
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      const inView = rect.visBottom >= 0 && rect.visTop <= vh;
      imgs.push({
        id, src, kind: el.localName === "svg" ? "svg" : "background",
        alt: el.getAttribute("aria-label") || "", width: rect.width, height: rect.height,
        _sortPriority: inView ? 0 : 1, _top: rect.top + window.scrollY
      });
    }

    imgs.sort((a, b) => (a._sortPriority - b._sortPriority) || (a._top - b._top));
    return imgs.map(({ _sortPriority, _top, ...rest }) => rest);
  }

  function scheduleDiscoveredImagesReport(delayMs = 200) {
    const delay = typeof delayMs === "number" && Number.isFinite(delayMs) ? delayMs : 200;
    if (!activeImageTranslationWatch || !topFrame || !nativePort) return;
    if (pendingImageDiscovery) {
      if (pendingImageDiscoveryStartedAt > 0 && Date.now() - pendingImageDiscoveryStartedAt > 60000) {
        releaseImageDiscovery();
      } else {
        return;
      }
    }
    if (activeImageTranslationWatchTimer !== null) return;
    activeImageTranslationWatchTimer = setTimeout(() => {
      activeImageTranslationWatchTimer = null;
      if (!activeImageTranslationWatch || pendingImageDiscovery || !nativePort) return;
      const now = Date.now();
      let hasCoolingFailure = false;
      const fresh = extractPageImages(translateVisibleImages).filter(img => {
        if (translatedWatchSources.get(img.id) === img.src) return false;
        const failKey = `${img.id}::${img.src}`;
        const failInfo = imageWatchFailures.get(failKey);
        if (failInfo) {
          if (failInfo.count >= 3) return false;
          if (now < failInfo.nextRetryAt) {
            hasCoolingFailure = true;
            return false;
          }
        }
        const el = findImageElement(img.id, img.src);
        const overlay = imageOverlays.get(img.id);
        if (overlay && overlay.source !== img.src) {
          overlay.wrapper.querySelectorAll("[data-mb-overlay]").forEach(node => node.remove());
          imageOverlays.delete(img.id);
        }
        if (el && (currentImageTranslation(el)?.restore || overlay?.source === img.src)) {
          translatedWatchSources.set(img.id, img.src);
          return false;
        }
        return true;
      }).slice(0, 24);
      if (fresh.length) {
        fresh.forEach(img => translatedWatchSources.set(img.id, img.src));
        const reportId = String(++discoverySequence);
        pendingImageDiscovery = { reportId, images: fresh };
        pendingImageDiscoveryStartedAt = Date.now();
        postToApp({
          type: "pageImagesDiscovered",
          documentId,
          documentUrl: location.href,
          images: fresh,
          reportId
        });
      } else if (hasCoolingFailure) {
        scheduleDiscoveredImagesReport(2500);
      }
    }, delay);
  }

  function onWatchedImageLoad(ev) {
    if (activeImageTranslationWatch && ev.target?.tagName === "IMG") {
      const id = getTrackedImageId(ev.target);
      if (id) {
        for (const key of Array.from(imageWatchFailures.keys())) {
          if (key.startsWith(`${id}::`)) imageWatchFailures.delete(key);
        }
      }
      scheduleDiscoveredImagesReport(200);
    }
  }

  function setActiveImageTranslationWatch(enabled, visibleOnly, initialImages) {
    activeImageTranslationWatch = Boolean(enabled);
    if (!enabled) {
      clearTimeout(activeImageTranslationWatchTimer);
      activeImageTranslationWatchTimer = null;
      activeImageTranslationObserver?.disconnect();
      activeImageTranslationObserver = null;
      releaseImageDiscovery();
      imageWatchFailures.clear();
      window.removeEventListener("scroll", scheduleDiscoveredImagesReport);
      document.removeEventListener("scroll", scheduleDiscoveredImagesReport, true);
      document.removeEventListener("load", onWatchedImageLoad, true);
      return;
    }
    translateVisibleImages = Boolean(visibleOnly);
    if (Array.isArray(initialImages)) {
      releaseImageDiscovery();
      translatedWatchSources.clear();
      imageWatchFailures.clear();
      initialImages.forEach(img => {
        if (img?.id && img?.src) translatedWatchSources.set(img.id, img.src);
      });
    }
    if (!activeImageTranslationObserver && (document.body || document.documentElement)) {
      activeImageTranslationObserver = new MutationObserver(() => scheduleDiscoveredImagesReport());
      activeImageTranslationObserver.observe(document.body || document.documentElement, {
        childList: true,
        subtree: true,
        attributes: true,
        attributeFilter: IMAGE_WATCH_ATTRS
      });
    }
    window.removeEventListener("scroll", scheduleDiscoveredImagesReport);
    window.addEventListener("scroll", scheduleDiscoveredImagesReport, { passive: true });
    document.removeEventListener("scroll", scheduleDiscoveredImagesReport, true);
    document.addEventListener("scroll", scheduleDiscoveredImagesReport, { passive: true, capture: true });
    document.removeEventListener("load", onWatchedImageLoad, true);
    document.addEventListener("load", onWatchedImageLoad, true);
    scheduleDiscoveredImagesReport(250);
  }

  const offlinePolicy = "default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:; media-src data:; base-uri 'none'; form-action 'none'";

  function sniffMimeFromBytes(u8, url) {
    if (!u8 || !u8.length) return "";
    if (u8.length >= 8 && u8[0] === 0x89 && u8[1] === 0x50 && u8[2] === 0x4E && u8[3] === 0x47 &&
        u8[4] === 0x0D && u8[5] === 0x0A && u8[6] === 0x1A && u8[7] === 0x0A) return "image/png";
    if (u8.length >= 3 && u8[0] === 0xFF && u8[1] === 0xD8 && u8[2] === 0xFF) return "image/jpeg";
    if (u8.length >= 6 && u8[0] === 0x47 && u8[1] === 0x49 && u8[2] === 0x46 && u8[3] === 0x38 &&
        (u8[4] === 0x37 || u8[4] === 0x39) && u8[5] === 0x61) return "image/gif";
    if (u8.length >= 12 && u8[0] === 0x52 && u8[1] === 0x49 && u8[2] === 0x46 && u8[3] === 0x46 &&
        u8[8] === 0x57 && u8[9] === 0x45 && u8[10] === 0x42 && u8[11] === 0x50) return "image/webp";
    if (u8.length >= 2 && u8[0] === 0x42 && u8[1] === 0x4D) return "image/bmp";
    if (u8.length >= 4 && u8[0] === 0x00 && u8[1] === 0x00 && u8[2] === 0x01 && u8[3] === 0x00) return "image/x-icon";
    if (u8.length >= 12 && u8[4] === 0x66 && u8[5] === 0x74 && u8[6] === 0x79 && u8[7] === 0x70) {
      const brand = String.fromCharCode(u8[8], u8[9], u8[10], u8[11]);
      if (brand === "avif" || brand === "avis") return "image/avif";
    }
    if (u8.length >= 4 && u8[0] === 0x77 && u8[1] === 0x4F && u8[2] === 0x46 && u8[3] === 0x32) return "font/woff2";
    if (u8.length >= 4 && u8[0] === 0x77 && u8[1] === 0x4F && u8[2] === 0x46 && u8[3] === 0x46) return "font/woff";
    if (u8.length >= 4 && u8[0] === 0x4F && u8[1] === 0x54 && u8[2] === 0x54 && u8[3] === 0x4F) return "font/otf";
    if (u8.length >= 4 && u8[0] === 0x00 && u8[1] === 0x01 && u8[2] === 0x00 && u8[3] === 0x00) return "font/ttf";
    let headText = "";
    try {
      headText = new TextDecoder("utf-8", { fatal: false }).decode(u8.subarray(0, 64)).trimStart().toLowerCase();
    } catch (_) {}
    if (headText.startsWith("<!doctype") || headText.startsWith("<html")) return "text/html";
    if (headText.startsWith("<svg") || (headText.startsWith("<?xml") && headText.includes("<svg"))) return "image/svg+xml";
    const cleanPath = String(url || "").split(/[?#]/, 1)[0].toLowerCase();
    if (cleanPath.endsWith(".svg")) return "image/svg+xml";
    if (cleanPath.endsWith(".webp")) return "image/webp";
    if (cleanPath.endsWith(".png")) return "image/png";
    if (cleanPath.endsWith(".jpg") || cleanPath.endsWith(".jpeg")) return "image/jpeg";
    if (cleanPath.endsWith(".gif")) return "image/gif";
    if (cleanPath.endsWith(".avif")) return "image/avif";
    if (cleanPath.endsWith(".woff2")) return "font/woff2";
    if (cleanPath.endsWith(".woff")) return "font/woff";
    if (cleanPath.endsWith(".ttf")) return "font/ttf";
    if (cleanPath.endsWith(".otf")) return "font/otf";
    return "";
  }

  async function resolveBlobMime(blob, url, expectedKind) {
    if (!blob || !blob.size) return "";
    let u8 = null;
    try {
      u8 = new Uint8Array(await blob.slice(0, 64).arrayBuffer());
    } catch (_) {}
    const sniffed = sniffMimeFromBytes(u8, url);
    if (sniffed === "text/html") return "";
    const declared = String(blob.type || "").split(";", 1)[0].trim().toLowerCase();
    if (declared === "text/html" || declared === "application/xhtml+xml") return "";
    const generic = !declared || declared === "application/octet-stream" ||
      declared === "binary/octet-stream" || declared === "text/plain";
    const resolved = !generic ? declared : (sniffed || "");
    if (!resolved) return "";
    if (expectedKind === "image") {
      return resolved.startsWith("image/") ? resolved : "";
    }
    if (/^(image\/|font\/|application\/(font|x-font|vnd\.ms-fontobject))/.test(resolved)) {
      return resolved;
    }
    return sniffed && /^(image\/|font\/)/.test(sniffed) ? sniffed : "";
  }

  function blobAsTypedDataUrl(blob, mime) {
    const typed = mime && blob.type !== mime ? new Blob([blob], { type: mime }) : blob;
    return blobAsDataUrl(typed);
  }

  function exportCanvasForArchive(canvasOrImg, w, h) {
    if (!w || !h) return "";
    let scale = 1;
    const totalPx = w * h;
    if (totalPx > 16_000_000) {
      scale = Math.sqrt(16_000_000 / totalPx);
    }
    const outW = Math.max(1, Math.round(w * scale));
    const outH = Math.max(1, Math.round(h * scale));
    const canvas = document.createElement("canvas");
    canvas.width = outW;
    canvas.height = outH;
    canvas.getContext("2d").drawImage(canvasOrImg, 0, 0, outW, outH);
    const webp = canvas.toDataURL("image/webp", 0.92);
    if (webp && webp.startsWith("data:image/webp")) return webp;
    return canvas.toDataURL("image/png");
  }

  function captureLoadedImgViaCanvas(img) {
    if (!img || img.tagName !== "IMG" || !img.complete || !img.naturalWidth || !img.naturalHeight) return "";
    try {
      return exportCanvasForArchive(img, img.naturalWidth, img.naturalHeight);
    } catch (_) {
      return "";
    }
  }

  async function fetchArchiveViaPageCache(url, text, maxBytes) {
    let pageFetch = null;
    try {
      pageFetch = typeof content !== "undefined" && typeof content.fetch === "function" ? content.fetch : null;
    } catch (_) {}
    if (!pageFetch) return null;
    try {
      const response = await pageFetch(url, {
        cache: "force-cache",
        credentials: "include",
        signal: AbortSignal.timeout(8000),
      });
      if (!response.ok) return null;
      if (text) {
        const body = await response.text();
        if (body.length > maxBytes) return null;
        return { data: body, url: response.url || url };
      }
      const blob = await response.blob();
      if (!blob?.size || blob.size > maxBytes) return null;
      return { data: blob, url: response.url || url };
    } catch (_) {
      return null;
    }
  }

  function sendArchiveXhr(url, text, archiveToken, kind, maxBytes, withCredentials) {
    return new Promise((resolve) => {
      const request = new XMLHttpRequest();
      request.open("GET", url);
      request.responseType = text ? "text" : "blob";
      request.timeout = 12000;
      request.withCredentials = withCredentials;
      if (archiveToken) {
        try {
          request.setRequestHeader("X-MB-Archive-Token", archiveToken);
          request.setRequestHeader("X-MB-Archive-Referer", location.href);
        } catch (_) {}
      }
      if (kind === "image") {
        try {
          request.setRequestHeader("Accept", "image/avif,image/webp,image/png,image/svg+xml,image/*;q=0.8,*/*;q=0.5");
        } catch (_) {}
      }
      request.onprogress = (event) => {
        if (event.loaded > maxBytes) request.abort();
      };
      request.onload = () => {
        if (request.status >= 200 && request.status < 300 && request.response != null) {
          if (!text && request.response.size > maxBytes) {
            resolve(null);
            return;
          }
          resolve({ data: request.response, url: request.responseURL || url });
        } else {
          resolve(null);
        }
      };
      request.onerror = request.ontimeout = request.onabort = () => resolve(null);
      request.send();
    }).catch(() => null);
  }

  async function fetchArchiveResource(url, text, archiveToken = "", kind = "other", maxBytes = 12 * 1024 * 1024) {
    const cached = await fetchArchiveViaPageCache(url, text, maxBytes);
    if (cached) return cached;
    if (!/^https?:/i.test(url)) return null;
    // Firefox MV2 gives content-script XHR access to permitted cross-origin resources;
    // try with credentials + page Referer (via background.js), then without credentials on failure.
    const withCreds = await sendArchiveXhr(url, text, archiveToken, kind, maxBytes, true);
    if (withCreds) return withCreds;
    return sendArchiveXhr(url, text, archiveToken, kind, maxBytes, false);
  }

  function blobAsDataUrl(blob) {
    return new Promise(resolve => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result || ""));
      reader.onerror = () => resolve("");
      reader.readAsDataURL(blob);
    });
  }

  async function captureFullSnapshot(includeAssets, operationId, extractImagesSeparately = false) {
    let archiveToken = "";
    if (includeAssets && /^https?:$/i.test(location.protocol)) {
      try {
        const resp = await Promise.race([
          browser.runtime.sendMessage({ type: "beginArchiveSession", documentUrl: location.href }),
          new Promise(resolve => setTimeout(() => resolve(null), 1500)),
        ]);
        archiveToken = resp?.token || "";
      } catch (_) {}
    }

    const IMAGE_MAX_SINGLE = 12 * 1024 * 1024;
    const IMAGE_BUDGET = extractImagesSeparately ? 64 * 1024 * 1024 : 44 * 1024 * 1024;
    const MAX_IMAGES = 350;
    const CSS_ASSET_MAX_SINGLE = 6 * 1024 * 1024;
    const CSS_BUDGET = 12 * 1024 * 1024;
    const MAX_CSS_ASSETS = 150;

    const clone = document.documentElement.cloneNode(true);
    const assets = new Map();
    const extractedImages = [];
    const extractedByUrl = new Map();
    const pendingAssets = [];
    const pendingByKey = new Map();
    const styles = new Map();
    const highQueue = [];
    const lowQueue = [];
    const deadline = Date.now() + 45000;
    const docReferrerPolicy = Array.from(document.querySelectorAll('meta[name="referrer"]')).at(-1)?.content || "";
    let active = 0;
    let imageBytes = 0;
    let cssBytes = 0;
    let skipped = 0;

    function nextRequest() {
      while (active < 8 && (highQueue.length || lowQueue.length)) {
        const item = highQueue.length ? highQueue.shift() : lowQueue.shift();
        const { url, text, kind, maxBytes, resolve } = item;
        if (Date.now() >= deadline) {
          resolve(null);
          continue;
        }
        active++;
        fetchArchiveResource(url, text, archiveToken, kind, maxBytes).then(resolve).finally(() => {
          active--;
          nextRequest();
        });
      }
    }

    function loadResource(url, text, kind = "other", priority = "low", maxBytes = CSS_ASSET_MAX_SINGLE) {
      return new Promise(resolve => {
        const entry = { url, text, kind, maxBytes, resolve };
        if (priority === "high") highQueue.push(entry);
        else lowQueue.push(entry);
        nextRequest();
      });
    }

    function resolveResource(value, base) {
      try {
        const url = new URL(value, base);
        return ["http:", "https:", "data:", "blob:"].includes(url.protocol) ? url.href : "";
      } catch (_) {
        return "";
      }
    }

    function registerPendingImage(url, referrerPolicy) {
      if (!/^https?:/i.test(url)) return "";
      const key = `${url}::${referrerPolicy || ""}`;
      if (pendingByKey.has(key)) return pendingByKey.get(key);
      const token = `mb-pending-asset://img_${pendingAssets.length}/`;
      pendingByKey.set(key, token);
      pendingAssets.push({
        token,
        url,
        referrerPolicy: referrerPolicy || docReferrerPolicy || "",
        kind: "image",
      });
      return token;
    }

    function encodeBytesToBase64(bytes) {
      let binary = "";
      for (let i = 0; i < bytes.length; i += 0x8000) {
        binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
      }
      return btoa(binary);
    }

    function utf8BytesFromString(str) {
      const encoded = encodeURIComponent(str);
      const out = [];
      for (let i = 0; i < encoded.length; i++) {
        if (encoded[i] === "%" && i + 2 < encoded.length) {
          out.push(Number.parseInt(encoded.slice(i + 1, i + 3), 16));
          i += 2;
        } else {
          out.push(encoded.charCodeAt(i));
        }
      }
      return new Uint8Array(out);
    }

    function decodePercentBytes(payload) {
      try {
        return utf8BytesFromString(decodeURIComponent(payload));
      } catch (_) {
        const out = [];
        for (let i = 0; i < payload.length; i++) {
          if (payload[i] === "%" && i + 2 < payload.length) {
            const hex = payload.slice(i + 1, i + 3);
            if (/^[0-9a-fA-F]{2}$/.test(hex)) {
              out.push(Number.parseInt(hex, 16));
              i += 2;
              continue;
            }
          }
          for (const b of utf8BytesFromString(payload[i])) out.push(b);
        }
        return new Uint8Array(out);
      }
    }

    function dataUrlToBase64(dataUrl) {
      if (!dataUrl || !dataUrl.startsWith("data:")) return "";
      const comma = dataUrl.indexOf(",");
      if (comma <= 0) return "";
      const meta = dataUrl.slice(5, comma);
      const payload = dataUrl.slice(comma + 1);
      if (/;base64$/i.test(meta)) {
        return payload.trim();
      }
      if (!/^image\//i.test(meta)) return "";
      const bytes = decodePercentBytes(payload);
      return bytes.length ? encodeBytesToBase64(bytes) : "";
    }

    function storeInlineOrSeparateDataUrl(key, dataUrl, asSeparateImage) {
      if (!dataUrl || !dataUrl.startsWith("data:")) return "";
      if (!asSeparateImage || !extractImagesSeparately) return dataUrl;
      if (extractedByUrl.has(key)) return extractedByUrl.get(key);
      if (extractedImages.length >= MAX_IMAGES) {
        skipped++;
        return "";
      }
      const b64 = dataUrlToBase64(dataUrl);
      if (!b64) return "";
      const name = `img_${extractedImages.length}`;
      extractedImages.push({ filename: name, data: b64 });
      const path = `assets/${name}.asset`;
      extractedByUrl.set(key, Promise.resolve(path));
      return path;
    }

    async function blobToRawBase64(blob) {
      const dataUrl = await blobAsDataUrl(blob);
      const comma = dataUrl.indexOf(",");
      return comma >= 0 ? dataUrl.slice(comma + 1) : "";
    }

    async function inlineAsset(value, base, asSeparateImage = false, expectedKind = "other") {
      const url = resolveResource(value, base);
      if (!url || !includeAssets) return "";
      if (asSeparateImage && extractImagesSeparately) {
        if (extractedByUrl.has(url)) return extractedByUrl.get(url);
        if (extractedImages.length >= MAX_IMAGES) {
          skipped++;
          return "";
        }
        const promise = (async () => {
          let b64 = "";
          if (url.startsWith("data:")) {
            b64 = dataUrlToBase64(url);
          } else {
            const response = await loadResource(url, false, "image", "high", IMAGE_MAX_SINGLE);
            const blob = response?.data;
            const mime = await resolveBlobMime(blob, url, "image");
            if (!blob?.size || !mime || imageBytes + blob.size > IMAGE_BUDGET) {
              return "";
            }
            imageBytes += blob.size;
            b64 = await blobToRawBase64(blob);
          }
          if (!b64) return "";
          const name = `img_${extractedImages.length}`;
          extractedImages.push({ filename: name, data: b64 });
          return `assets/${name}.asset`;
        })();
        extractedByUrl.set(url, promise);
        return promise;
      }
      if (url.startsWith("data:")) return url;
      const isImageKind = expectedKind === "image";
      const cacheKey = `${isImageKind ? "img" : "res"}:${url}`;
      if (!assets.has(cacheKey)) {
        if (isImageKind ? extractedByUrl.size + assets.size >= MAX_IMAGES + MAX_CSS_ASSETS : assets.size >= MAX_IMAGES + MAX_CSS_ASSETS) {
          skipped++;
          return "";
        }
        assets.set(cacheKey, (async () => {
          const maxSingle = isImageKind ? IMAGE_MAX_SINGLE : CSS_ASSET_MAX_SINGLE;
          const response = await loadResource(url, false, isImageKind ? "image" : "other", isImageKind ? "high" : "low", maxSingle);
          const blob = response?.data;
          const mime = await resolveBlobMime(blob, url, isImageKind ? "image" : "other");
          if (!blob?.size || !mime) {
            if (!isImageKind) skipped++;
            return "";
          }
          if (isImageKind) {
            if (imageBytes + blob.size > IMAGE_BUDGET) return "";
            imageBytes += blob.size;
          } else {
            if (cssBytes + blob.size > CSS_BUDGET) {
              skipped++;
              return "";
            }
            cssBytes += blob.size;
          }
          return blobAsTypedDataUrl(blob, mime);
        })());
      }
      return assets.get(cacheKey);
    }

    async function inlineImageElement(srcEl, value, asSeparateImage) {
      const url = resolveResource(value, document.baseURI);
      if (!url || !includeAssets) return "";
      const inlineResult = await inlineAsset(url, document.baseURI, asSeparateImage, "image");
      if (inlineResult) return inlineResult;
      const canvasDataUrl = captureLoadedImgViaCanvas(srcEl);
      if (canvasDataUrl) {
        return storeInlineOrSeparateDataUrl(`canvas-img:${url}`, canvasDataUrl, asSeparateImage);
      }
      const pendingToken = registerPendingImage(url, srcEl?.referrerPolicy || "");
      if (pendingToken) return pendingToken;
      skipped++;
      return "";
    }

    async function replaceAsync(text, pattern, replace) {
      const matches = Array.from(text.matchAll(pattern));
      const values = await Promise.all(matches.map(replace));
      let pos = 0;
      let result = "";
      for (let i = 0; i < matches.length; i++) {
        result += text.slice(pos, matches[i].index) + values[i];
        pos = matches[i].index + matches[i][0].length;
      }
      return result + text.slice(pos);
    }

    async function rewriteCss(css, base, ancestors = []) {
      const imports = [];
      const importNonce = `${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 10)}`;
      css = css.replace(/@import\s+(?:url\(\s*(?:"([^"]*)"|'([^']*)'|([^\s)]+))\s*\)|"([^"]*)"|'([^']*)')\s*([^;]*);/gi,
        (_, a, b, c, d, e, conditions) => {
          const url = resolveResource(a || b || c || d || e, base);
          const token = `/* mb_imp_${importNonce}_${imports.length} */`;
          imports.push({ url, conditions });
          return token;
        });
      const rewritten = await replaceAsync(css, /url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*?))\s*\)/gi, async (match) => {
        const value = (match[1] || match[2] || match[3] || "").trim();
        if (value.startsWith("#")) return match[0];
        const data = value ? await inlineAsset(value, base) : "";
        const safeData = data.replace(/\\/g, "\\\\").replace(/"/g, "%22").replace(/[\r\n]/g, "");
        return `url("${safeData}")`;
      });
      const tokenRe = new RegExp(`/\\* mb_imp_${importNonce}_(\\d+) \\*/`, "g");
      return replaceAsync(rewritten, tokenRe, async (match) => {
        const entry = imports[Number(match[1])];
        if (!entry) return "";
        const { url, conditions } = entry;
        if (!url || ancestors.length >= 5 || ancestors.includes(url)) return "";
        const loaded = await loadStyle(url);
        if (!loaded) return "";
        const rule = await rewriteCss(loaded.data, loaded.url, [...ancestors, url]);
        // @import permits media queries, layer() and supports().
        let rest = conditions.trim();
        let layer;
        let supports;
        rest = rest.replace(/^layer(?:\(([^)]*)\))?\s*/i, (_, name) => { layer = name || ""; return ""; });
        rest = rest.replace(/^supports\((.*)\)\s*(?=\s|$)/i, (_, condition) => { supports = condition; return ""; });
        let result = rest ? `@media ${rest} { ${rule} }` : rule;
        if (supports) result = `@supports (${supports}) { ${result} }`;
        if (layer !== undefined) result = `@layer ${layer} { ${result} }`;
        return result;
      });
    }

    function loadStyle(url) {
      if (!styles.has(url)) {
        if (styles.size >= 60) return Promise.resolve(null);
        styles.set(url, loadResource(url, true, "other", "low", CSS_ASSET_MAX_SINGLE).then(response => {
          if (!response) skipped++;
          return response;
        }));
      }
      return styles.get(url);
    }

    const work = [];
    try {
      const originals = document.documentElement.querySelectorAll("*");
      const copies = clone.querySelectorAll("*");
      for (let i = 0; i < copies.length; i++) {
        const el = copies[i];
        const src = originals[i];
        const tag = el.localName;
        if (["script", "iframe", "frame", "object", "embed", "portal", "base"].includes(tag) ||
            (tag === "meta" && el.hasAttribute("http-equiv"))) {
          el.remove();
          continue;
        }
        for (const attr of Array.from(el.attributes)) {
          if (/^on/i.test(attr.name) || ["srcdoc", "ping", "autoplay", "formaction"].includes(attr.name)) {
            el.removeAttribute(attr.name);
          }
        }
        if (tag === "input") {
          const inpType = String(src.type || "").toLowerCase();
          if (["password", "hidden", "file"].includes(inpType)) {
            el.removeAttribute("value");
          } else if (inpType === "checkbox" || inpType === "radio") {
            if (src.checked) el.setAttribute("checked", "");
            else el.removeAttribute("checked");
          } else if (!["button", "submit", "reset", "image"].includes(inpType)) {
            const val = String(src.value ?? "").slice(0, 500);
            if (val) el.setAttribute("value", val);
            else el.removeAttribute("value");
          }
        } else if (tag === "textarea") {
          el.textContent = String(src.value ?? "").slice(0, 5000);
        } else if (tag === "option") {
          if (src.selected) el.setAttribute("selected", "");
          else el.removeAttribute("selected");
        }
        if (el.hasAttribute("style")) {
          work.push(rewriteCss(el.getAttribute("style"), document.baseURI).then(css => el.setAttribute("style", css)));
        }
        if (tag === "style") {
          work.push(rewriteCss(el.textContent, document.baseURI).then(css => { el.textContent = css.replace(/<\/style/gi, "<\\/style"); }));
        } else if (tag === "link") {
          if (includeAssets && src.relList.contains("stylesheet") && !src.disabled && src.href) {
            const style = document.createElement("style");
            if (src.media) style.media = src.media;
            el.replaceWith(style);
            work.push((async () => {
              let css;
              try { css = Array.from(src.sheet.cssRules, rule => rule.cssText).join("\n"); } catch (_) {}
              const loaded = css === undefined ? await loadStyle(src.href) : { data: css, url: src.sheet?.href || src.href };
              if (loaded) style.textContent = (await rewriteCss(loaded.data, loaded.url, [loaded.url])).replace(/<\/style/gi, "<\\/style");
            })());
          } else {
            el.remove();
          }
        } else if (tag === "canvas") {
          if (src.dataset?.mbImagePreview || src.dataset?.mbCachedPreview) {
            el.remove();
            continue;
          }
          if (includeAssets && src.width > 0 && src.height > 0) {
            try {
              const canvasDataUrl = exportCanvasForArchive(src, src.width, src.height);
              if (canvasDataUrl && imageBytes + canvasDataUrl.length <= IMAGE_BUDGET) {
                imageBytes += canvasDataUrl.length;
                const replacement = document.createElement("img");
                for (const attrName of ["id", "class", "style", "width", "height"]) {
                  const val = el.getAttribute(attrName);
                  if (val) replacement.setAttribute(attrName, val);
                }
                const label = src.getAttribute("aria-label") || "";
                if (label) replacement.setAttribute("alt", label);
                const srcVal = storeInlineOrSeparateDataUrl(`canvas:${i}`, canvasDataUrl, true);
                if (srcVal) replacement.setAttribute("src", srcVal);
                el.replaceWith(replacement);
              }
            } catch (_) {}
          }
        } else if (tag === "img" || tag === "image") {
          const attr = tag === "img" ? "src" : (el.hasAttribute("href") ? "href" : "xlink:href");
          const activeTranslation = tag === "img" ? currentImageTranslation(src) : null;
          const activeCached = tag === "img" ? currentCachedImage(src) : null;
          const activeDataUrl = (activeTranslation?.restore && activeTranslation?.dataUrl) ||
            (activeCached?.restore && activeCached?.dataUrl) || "";
          if (activeDataUrl && activeDataUrl.startsWith("data:")) {
            if (el.style?.display === "none") el.style.removeProperty("display");
            const picParent = el.parentElement;
            if (picParent?.localName === "picture" && picParent.style?.display === "none") {
              picParent.style.removeProperty("display");
            }
          }
          for (const cleanupAttr of [attr, "srcset", "loading", "decoding", "data-src", "data-lazy-src", "data-original", "data-srcset"]) {
            el.removeAttribute(cleanupAttr);
          }
          if (activeDataUrl && activeDataUrl.startsWith("data:")) {
            const key = `active:${i}:${src.dataset?.mbImgId || ""}`;
            const stored = storeInlineOrSeparateDataUrl(key, activeDataUrl, tag === "img");
            if (stored) el.setAttribute(attr, stored);
            continue;
          }
          const value = tag === "img"
            ? (resolveImageCandidateUrl(src) || src.currentSrc || src.getAttribute("src") || src.getAttribute("data-src") || "")
            : src.getAttribute(attr);
          if (value) {
            work.push(inlineImageElement(src, value, tag === "img").then(data => {
              if (data) el.setAttribute(attr, data);
            }));
          }
        } else if (tag === "source") {
          el.remove();
        } else if (tag === "video" && src.poster) {
          el.removeAttribute("src");
          el.removeAttribute("poster");
          work.push(inlineImageElement(src, src.poster, false).then(data => { if (data) el.setAttribute("poster", data); }));
        } else if (tag === "a" || tag === "area") {
          const href = src.getAttribute("href");
          if (href && !href.startsWith("#")) {
            const url = resolveResource(href, document.baseURI);
            if (/^https?:/.test(url)) el.setAttribute("href", url); else el.removeAttribute("href");
          }
          el.removeAttribute("target");
        }
      }
      let completed = 0;
      let lastUpdate = 0;
      const sendProgress = () => {
        if (operationId) postToApp({ type: "archiveProgress", operationId, completed, total: work.length });
      };
      sendProgress();
      await Promise.all(work.map(promise => promise.finally(() => {
        completed++;
        const now = performance.now();
        if (now - lastUpdate >= 120 || completed === work.length) {
          lastUpdate = now;
          sendProgress();
        }
      })));
    } finally {
      if (archiveToken) {
        browser.runtime.sendMessage({ type: "endArchiveSession", token: archiveToken }).catch(() => {});
      }
    }
    const head = clone.querySelector("head") || clone.insertBefore(document.createElement("head"), clone.firstChild);
    const policy = document.createElement("meta");
    policy.httpEquiv = "Content-Security-Policy";
    policy.content = offlinePolicy;
    const charset = document.createElement("meta");
    charset.setAttribute("charset", "utf-8");
    head.prepend(charset, policy);
    const formValues = [];
    document.querySelectorAll("input, textarea, select").forEach((inp, idx) => {
      if (formValues.length >= 80) return;
      const t = (inp.type || "").toLowerCase();
      if (t === "password" || t === "hidden" || t === "file") return;
      const val = inp.type === "checkbox" || inp.type === "radio" ? String(Boolean(inp.checked)) : String(inp.value || "");
      if (val) formValues.push({ idx, name: inp.name || inp.id || "", value: val.slice(0, 500) });
    });
    return {
      url: location.href,
      title: document.title,
      htmlSnapshot: "<!doctype html>" + clone.outerHTML,
      excerpt: (document.body?.innerText || "").trim().slice(0, 20000),
      skippedResources: skipped,
      images: extractedImages,
      pendingAssets,
      stateJson: JSON.stringify({
        scrollX: window.scrollX,
        scrollY: window.scrollY,
        formatVersion: 3,
        formAttributesEmbedded: true,
        formValues,
        canvasCount: document.querySelectorAll("canvas").length
      })
    };
  }

  function extractReaderArticle(maxChars = Infinity) {
    const root = document.querySelector("article, main, [role='main']") || document.body;
    const rawBlocks = [];
    const seen = new Set();
    let length = 0;
    if (root) {
      const nodes = root.querySelectorAll("h1, h2, h3, h4, p, li, blockquote, pre");
      for (const el of nodes) {
        if (el.closest("nav, header, footer, aside, script, style, noscript, [aria-hidden='true']")) continue;
        const text = (el.innerText || "").trim();
        if (text.length < 10 || seen.has(text)) continue;
        seen.add(text);
        rawBlocks.push(text.slice(0, maxChars - length));
        length += rawBlocks[rawBlocks.length - 1].length + 2;
        if (length >= maxChars || rawBlocks.length >= 200) break;
      }
      if (length < maxChars && rawBlocks.length < 2) {
        const split = (root.innerText || "")
          .split(/\n{2,}/)
          .map((s) => s.trim())
          .filter((s) => s.length >= 16 && !seen.has(s));
        for (const p of split.slice(0, 200)) {
          rawBlocks.push(p.slice(0, maxChars - length));
          length += rawBlocks[rawBlocks.length - 1].length + 2;
          if (length >= maxChars) break;
        }
      }
    }
    return {
      title: document.title || "",
      url: location.href,
      text: rawBlocks.join("\n\n"),
      blocks: rawBlocks
    };
  }

  async function captureCacheSnapshot() {
    await new Promise(resolve => requestIdleCallback(resolve, { timeout: 1000 }));
    if (!document.body) return { url: location.href, htmlSnapshot: "" };
    const heavyDom = document.querySelectorAll("img").length > 25 || document.getElementsByTagName("*").length > 2500;
    if (!heavyDom) {
      const snap = await captureFullSnapshot(false, null, false);
      const html = (snap?.htmlSnapshot || "").trim();
      if (html.length > 0 && html.length <= 260_000) {
        return { url: location.href, htmlSnapshot: html };
      }
    }
    const root = document.querySelector("article, main, [role='main']") || document.body;
    const page = document.implementation.createHTMLDocument(document.title);
    const viewport = page.createElement("meta");
    viewport.name = "viewport";
    viewport.content = "width=device-width, initial-scale=1";
    page.head.append(viewport);
    const baseStyle = page.createElement("style");
    baseStyle.textContent = "body{font-family:system-ui,sans-serif;max-width:740px;margin:20px auto;padding:0 16px;line-height:1.55;color:#20251F;background:#FDFCF8;}h1{font-size:1.5rem;}p{margin:0.75em 0;}";
    page.head.append(baseStyle);
    const heading = page.createElement("h1");
    heading.textContent = document.title;
    page.body.append(heading);
    const article = page.createElement("article");
    page.body.append(article);
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    let characters = 0;
    let count = 0;
    for (let node = walker.nextNode(); node && count < 1800 && characters < 48000; node = walker.nextNode()) {
      count++;
      const el = node.parentElement;
      const text = node.nodeValue.trim();
      if (!text || !el || el.closest("nav, script, style, noscript, template, [hidden], [aria-hidden='true']")) continue;
      const paragraph = page.createElement("p");
      paragraph.textContent = text.slice(0, 48000 - characters);
      characters += paragraph.textContent.length;
      article.append(paragraph);
    }
    return { url: location.href, htmlSnapshot: characters ? "<!doctype html>" + page.documentElement.outerHTML : "" };
  }

  let tapTimer = null;
  let lastTap = null;
  if (topFrame) {
    window.addEventListener("touchmove", () => {
      clearTimeout(tapTimer);
      tapTimer = null;
      lastTap = null;
    }, { passive: true, capture: true });
    document.addEventListener("click", (event) => {
      if (!event.isTrusted || event.detail === 0 ||
          event.target.closest?.("a,button,input,textarea,select,label,summary,details,[contenteditable],[role=button],[role=link],[role=tab],[role=menuitem],video,audio,canvas") ||
          !window.getSelection()?.isCollapsed) return;
      const now = performance.now();
      const x = event.clientX;
      const y = event.clientY;
      if (lastTap && now - lastTap.time <= 420 && Math.hypot(x - lastTap.x, y - lastTap.y) <= 48) {
        clearTimeout(tapTimer);
        tapTimer = null;
        lastTap = { x, y, time: now };
        return;
      }
      clearTimeout(tapTimer);
      lastTap = { x, y, time: now };
      tapTimer = setTimeout(() => {
        tapTimer = null;
        lastTap = null;
        postToApp({ type: "pageScroll", direction: "tap" });
      }, 260);
    }, { passive: true, capture: true });
  }

  let inputFocusTimer = null;
  let inputSettleTimer = null;
  function getDeepActiveElement() {
    let el = document.activeElement;
    while (el && el.shadowRoot && el.shadowRoot.activeElement) {
      el = el.shadowRoot.activeElement;
    }
    return el;
  }
  function isEditableInput(el) {
    if (!el || el.nodeType !== 1) return false;
    if (el.matches?.("input, textarea, select, [contenteditable], [role='textbox'], [role='searchbox']")) {
      return el.tagName !== "INPUT" || !/^(hidden|checkbox|radio|button|submit|reset|file|range|color)$/i.test(el.type || "");
    }
    return Boolean(el.isContentEditable);
  }
  function ensureFocusedInputVisible() {
    const el = getDeepActiveElement();
    if (!isEditableInput(el)) return false;
    const wrapper = el.closest?.("[role='search'], form, .search, .search-bar, .search-box");
    const target = wrapper && wrapper.getBoundingClientRect().height <= 92 ? wrapper : el;
    const rect = target.getBoundingClientRect();
    if (!rect.width && !rect.height) return false;
    const vv = window.visualViewport;
    const vh = vv ? vv.height : window.innerHeight;
    const vTop = vv ? vv.offsetTop : 0;
    const topSafe = vTop + 16;
    const bottomSafe = vTop + vh - 28;
    if (rect.bottom > bottomSafe || rect.top < topSafe) {
      try {
        target.scrollIntoView({ behavior: "smooth", block: "center", inline: "nearest" });
      } catch (_) {
        target.scrollIntoView(false);
      }
      clearTimeout(inputSettleTimer);
      inputSettleTimer = setTimeout(() => {
        const after = target.getBoundingClientRect();
        const vvNow = window.visualViewport;
        const vhNow = vvNow ? vvNow.height : window.innerHeight;
        const vTopNow = vvNow ? vvNow.offsetTop : 0;
        const bottomNow = vTopNow + vhNow - 28;
        const topNow = vTopNow + 16;
        if (after.bottom > bottomNow) {
          window.scrollBy(0, after.bottom - bottomNow + 16);
        } else if (after.top < topNow) {
          window.scrollBy(0, after.top - topNow - 16);
        }
      }, 180);
    }
    return true;
  }
  function scheduleEnsureFocusedInputVisible(delayMs) {
    clearTimeout(inputFocusTimer);
    inputFocusTimer = setTimeout(ensureFocusedInputVisible, delayMs);
  }
  if (topFrame) {
    document.addEventListener("focusin", (event) => {
      if (isEditableInput(event.target) || isEditableInput(getDeepActiveElement())) {
        scheduleEnsureFocusedInputVisible(120);
        setTimeout(ensureFocusedInputVisible, 300);
      }
    }, true);
    window.visualViewport?.addEventListener("resize", () => scheduleEnsureFocusedInputVisible(80));
    window.addEventListener("resize", () => scheduleEnsureFocusedInputVisible(80));
  }

  let offlineScrollActive = isOfflineSnapshotLocation();
  let offlineScrollTimer = null;
  let offlineScrollDirty = false;
  let suppressOfflineScroll = false;
  let lastRestoredScrollY = 0;
  let lastRestoredScrollAt = 0;
  function emitOfflineScroll() {
    if (!offlineScrollActive || !topFrame) return;
    offlineScrollDirty = false;
    const doc = document.documentElement;
    const maxScroll = Math.max(1, (doc?.scrollHeight || document.body?.scrollHeight || 1) - window.innerHeight);
    const scrollY = Math.max(0, Math.round(window.scrollY || 0));
    const scrollPct = Math.max(0, Math.min(100, Math.round((scrollY / maxScroll) * 100)));
    postToApp({ type: "offlineScroll", scrollPct, scrollY });
  }
  function flushPendingOfflineScroll() {
    if (offlineScrollTimer) {
      clearTimeout(offlineScrollTimer);
      offlineScrollTimer = null;
    }
    if (offlineScrollDirty && offlineScrollActive && topFrame && nativePort) {
      emitOfflineScroll();
    }
  }
  if (topFrame) {
    window.addEventListener("scroll", () => {
      if (!offlineScrollActive || suppressOfflineScroll) return;
      const curY = Math.round(window.scrollY || 0);
      if (lastRestoredScrollAt > 0 && Date.now() - lastRestoredScrollAt < 250 && Math.abs(curY - lastRestoredScrollY) <= 2) {
        return;
      }
      offlineScrollDirty = true;
      if (offlineScrollTimer) return;
      offlineScrollTimer = setTimeout(() => {
        offlineScrollTimer = null;
        emitOfflineScroll();
      }, 600);
    }, { passive: true });
  }

  let lastCapturedCredSig = "";
  function findUsernameForPassword(pwdInput) {
    const scope = pwdInput.form || pwdInput.closest("form, main, section, div") || document;
    const candidates = Array.from(scope.querySelectorAll(
      'input[type="email"], input[autocomplete*="username"], input[name*="user" i], input[name*="login" i], input[name*="mail" i], input[name*="phone" i], input[type="text"], input[type="tel"]'
    ));
    let best = "";
    for (const inp of candidates) {
      if (inp === pwdInput || inp.disabled || inp.type === "hidden") continue;
      const v = String(inp.value || "").trim();
      if (v) best = v;
    }
    return best;
  }

  function tryEmitCapturedCredentials(pwdInput) {
    if (!topFrame || !pwdInput || !/^https:$/i.test(location.protocol) || isOfflineSnapshotLocation()) return;
    const password = String(pwdInput.value || "");
    if (!password) return;
    const username = findUsernameForPassword(pwdInput);
    const host = (location.hostname || "").toLowerCase();
    if (!host) return;
    const sig = `${host}::${username}::${password}`;
    if (sig === lastCapturedCredSig) return;
    lastCapturedCredSig = sig;
    postToApp({
      type: "credentialsSubmitted",
      host,
      username,
      password
    });
  }

  document.addEventListener("submit", (ev) => {
    const form = ev.target;
    if (!form?.querySelectorAll) return;
    const pwds = form.querySelectorAll('input[type="password"]');
    for (const pwd of pwds) {
      if (pwd.value) {
        tryEmitCapturedCredentials(pwd);
        break;
      }
    }
  }, true);

  document.addEventListener("click", (ev) => {
    const btn = ev.target?.closest?.('button[type="submit"], input[type="submit"], button:not([type])');
    if (!btn) return;
    const form = btn.closest("form");
    if (!form) return;
    const pwd = form.querySelector('input[type="password"]');
    if (pwd && pwd.value) {
      setTimeout(() => tryEmitCapturedCredentials(pwd), 120);
    }
  }, true);

  let pageFrozen = false;
  function freezeInteractionBlocker(ev) {
    if (!pageFrozen) return;
    if (ev.target?.closest?.("#mbrowser-agent-banner")) return;
    ev.preventDefault();
    ev.stopImmediatePropagation();
  }
  function setPageFrozen(frozen) {
    pageFrozen = Boolean(frozen);
    if (pageFrozen) {
      document.querySelectorAll("audio, video").forEach(m => { try { m.pause(); } catch (_) {} });
      injectStyleRule("mbrowser-freeze-style", "*, *::before, *::after { animation-play-state: paused !important; transition-duration: 0s !important; }");
      document.addEventListener("click", freezeInteractionBlocker, true);
      document.addEventListener("submit", freezeInteractionBlocker, true);
    } else {
      document.getElementById("mbrowser-freeze-style")?.remove();
      document.removeEventListener("click", freezeInteractionBlocker, true);
      document.removeEventListener("submit", freezeInteractionBlocker, true);
    }
    try {
      const targetWin = window.wrappedJSObject || window;
      if (pageFrozen && !targetWin.__mbOrigSetTimeout) {
        targetWin.__mbOrigSetTimeout = targetWin.setTimeout;
        targetWin.__mbOrigSetInterval = targetWin.setInterval;
        targetWin.__mbOrigRaf = targetWin.requestAnimationFrame;
        targetWin.setTimeout = function() { return 0; };
        targetWin.setInterval = function() { return 0; };
        targetWin.requestAnimationFrame = function() { return 0; };
      } else if (!pageFrozen && targetWin.__mbOrigSetTimeout) {
        targetWin.setTimeout = targetWin.__mbOrigSetTimeout;
        targetWin.setInterval = targetWin.__mbOrigSetInterval;
        targetWin.requestAnimationFrame = targetWin.__mbOrigRaf;
        delete targetWin.__mbOrigSetTimeout;
        delete targetWin.__mbOrigSetInterval;
        delete targetWin.__mbOrigRaf;
      }
    } catch (_) {}
  }

  const agentUndoSnapshots = [];
  function undoAgentPatch() {
    document.getElementById("mbrowser-agent-style")?.remove();
    document.getElementById("mbrowser-agent-banner")?.remove();
    while (agentUndoSnapshots.length) {
      const snap = agentUndoSnapshots.pop();
      try {
        if (snap.type === "removeInserted") {
          snap.node?.remove();
        } else if (snap.type === "restoreParent") {
          snap.parent?.insertBefore(snap.el, snap.nextSibling || null);
        } else if (snap.type === "restoreAttr" && snap.el) {
          if (snap.prevStyle === null) snap.el.removeAttribute("style");
          else snap.el.setAttribute("style", snap.prevStyle);
          if (snap.hasText) snap.el.textContent = snap.prevText;
        }
      } catch (_) {}
    }
  }

  const SAFE_STYLE_PROPS = new Set([
    "color", "background", "background-color", "display", "visibility", "opacity",
    "font-size", "font-family", "font-weight", "line-height", "margin", "margin-top",
    "margin-right", "margin-bottom", "margin-left", "padding", "padding-top",
    "padding-right", "padding-bottom", "padding-left", "border", "border-radius",
    "width", "max-width", "min-width", "height", "max-height", "min-height",
    "text-align", "position", "top", "right", "bottom", "left", "z-index",
    "flex", "gap", "overflow", "filter", "zoom",
  ]);
  const UNSAFE_CSS_VALUE_RE = /url\s*\(|image-set\s*\(|@import|expression\s*\(|javascript:|vbscript:|behavior\s*:|-moz-binding|\\|<\s*\/?\s*style\b/i;

  function applySafeStyleDecls(el, rawStyle) {
    const str = String(rawStyle || "");
    if (!str || UNSAFE_CSS_VALUE_RE.test(str)) return;
    for (const part of str.split(";")) {
      const idx = part.indexOf(":");
      if (idx <= 0) continue;
      const prop = part.slice(0, idx).trim().toLowerCase();
      const val = part.slice(idx + 1).trim();
      if (!SAFE_STYLE_PROPS.has(prop) || !val || UNSAFE_CSS_VALUE_RE.test(val)) continue;
      el.style.setProperty(prop, val);
    }
  }

  function applyAgentPatch(css, bannerText, domOpsJson) {
    undoAgentPatch();
    let styleEl = document.getElementById("mbrowser-agent-style");
    if (css && !UNSAFE_CSS_VALUE_RE.test(String(css))) {
      if (!styleEl) {
        styleEl = document.createElement("style");
        styleEl.id = "mbrowser-agent-style";
        (document.head || document.documentElement).appendChild(styleEl);
      }
      styleEl.textContent = String(css);
    }

    let bannerEl = document.getElementById("mbrowser-agent-banner");
    if (bannerText) {
      if (!bannerEl) {
        bannerEl = document.createElement("div");
        bannerEl.id = "mbrowser-agent-banner";
        bannerEl.style.cssText =
          "position:sticky;top:0;z-index:999999;padding:8px 14px;background:#1A1A19;color:#FBFBFA;font:12px/1.4 sans-serif;border-bottom:1px solid #3A3A36;";
        document.body?.prepend(bannerEl);
      }
      bannerEl.textContent = bannerText;
    }

    if (domOpsJson) {
      try {
        const ops = typeof domOpsJson === "string" ? JSON.parse(domOpsJson) : domOpsJson;
        if (Array.isArray(ops)) {
          for (const op of ops.slice(0, 40)) {
            if (!op?.selector) continue;
            const els = document.querySelectorAll(String(op.selector));
            els.forEach(el => {
              if (op.action === "hide") {
                agentUndoSnapshots.push({ type: "restoreAttr", el, prevStyle: el.getAttribute("style"), hasText: false });
                el.style.display = "none";
              } else if (op.action === "remove") {
                agentUndoSnapshots.push({ type: "restoreParent", el, parent: el.parentNode, nextSibling: el.nextSibling });
                el.remove();
              } else if (op.action === "set_text") {
                agentUndoSnapshots.push({ type: "restoreAttr", el, prevStyle: el.getAttribute("style"), hasText: true, prevText: el.textContent });
                el.textContent = String(op.value || "");
              } else if (op.action === "set_style") {
                agentUndoSnapshots.push({ type: "restoreAttr", el, prevStyle: el.getAttribute("style"), hasText: false });
                applySafeStyleDecls(el, op.value);
              } else if (op.action === "insert_html") {
                const wrap = document.createElement("div");
                wrap.dataset.mbrowserAgentNode = "1";
                wrap.textContent = String(op.value || "").replace(/<[^>]*>/g, "");
                el.insertAdjacentElement(op.position === "beforebegin" ? "beforebegin" : "beforeend", wrap);
                agentUndoSnapshots.push({ type: "removeInserted", node: wrap });
              }
            });
          }
        }
      } catch (_) {}
    }
  }

  function extractDomSummary() {
    const parts = [];
    const describe = (el) => {
      let s = el.tagName.toLowerCase();
      if (el.id) s += `#${el.id}`;
      if (el.classList?.length) {
        s += "." + Array.from(el.classList).slice(0, 3).join(".");
      }
      return s;
    };
    const root = document.body || document.documentElement;
    if (!root) return "";
    const cs = getComputedStyle(root);
    parts.push(`bodyStyle: bg=${cs.backgroundColor} color=${cs.color} font=${cs.fontFamily}`);
    let length = parts[0].length;
    const nodes = root.querySelectorAll("header, nav, main, article, section, aside, footer, h1, h2, h3, form, button, [id], [class]");
    const seen = new Set();
    for (const el of nodes) {
      if (length > 14000) break;
      if (el.closest("script, style, svg")) continue;
      const d = describe(el);
      const txt = (el.innerText || "").replace(/\s+/g, " ").trim().slice(0, 60);
      const line = txt ? `${d} "${txt}"` : d;
      if (!seen.has(line)) {
        seen.add(line);
        parts.push(line);
        length += line.length + 1;
      }
    }
    return parts.join("\n").slice(0, 16000);
  }

  function insertPointTextSpan(range, key, origText, translatedText) {
    const extracted = range.extractContents();
    const span = document.createElement("span");
    span.dataset.mbrowserPtId = key;
    span.dataset.mbrowserPtOrig = origText;
    span.textContent = String(translatedText || origText);
    range.insertNode(span);
    if (pointTextReplacements.size >= 20) {
      const oldest = pointTextReplacements.keys().next().value;
      if (oldest !== undefined) pointTextReplacements.delete(oldest);
    }
    pointTextReplacements.set(key, { span, originalFragment: extracted, restoredNodes: null, origText });
  }

  function replaceSelectedText(id, translatedText) {
    const key = String(id || "");
    const sel = window.getSelection();
    if (sel && sel.rangeCount > 0 && !sel.isCollapsed) {
      const range = sel.getRangeAt(0);
      const orig = sel.toString();
      if (orig.trim()) {
        insertPointTextSpan(range, key, orig, translatedText);
        sel.removeAllRanges();
        return true;
      }
    }
    const entry = pointTextReplacements.get(key);
    if (!entry) return false;
    if (entry.span?.isConnected) {
      entry.span.textContent = String(translatedText || entry.origText);
      return true;
    }
    const nodes = entry.restoredNodes;
    if (!nodes?.length || !nodes.every(n => n?.isConnected)) {
      pointTextReplacements.delete(key);
      return false;
    }
    const first = nodes[0];
    const last = nodes[nodes.length - 1];
    if (!first.parentNode || first.parentNode !== last.parentNode) {
      pointTextReplacements.delete(key);
      return false;
    }
    if (first !== last && !(first.compareDocumentPosition(last) & Node.DOCUMENT_POSITION_FOLLOWING)) {
      pointTextReplacements.delete(key);
      return false;
    }
    const range = document.createRange();
    range.setStartBefore(first);
    range.setEndAfter(last);
    insertPointTextSpan(range, key, entry.origText, translatedText);
    return true;
  }

  let agentDomRevision = 0;
  let agentDomLinks = [];

  function agentVisible(element, inViewport = false) {
    if (!element || !element.isConnected) return false;
    if (element.closest("form, input, textarea, select, [contenteditable], [hidden], [inert], [aria-hidden='true']")) return false;
    if (element.checkVisibility && !element.checkVisibility({ opacityProperty: true, visibilityProperty: true })) return false;
    const style = getComputedStyle(element);
    if (style.visibility !== "visible" || style.display === "none") return false;
    if (parseFloat(style.opacity) <= 0.05 || parseFloat(style.fontSize) <= 1) return false;
    const rect = element.getBoundingClientRect();
    if (rect.width <= 1 || rect.height <= 1) return false;
    if (style.overflow === "hidden" && (rect.width <= 2 || rect.height <= 2)) return false;
    if (rect.right < -200 || rect.left > innerWidth + 200) return false;
    return !inViewport || (rect.bottom > 0 && rect.top < innerHeight && rect.right > 0 && rect.left < innerWidth);
  }

  function redactAgentSecrets(value) {
    return String(value || "")
      .replace(/(?:Bearer|Basic)\s+[A-Za-z0-9\-._~+/]+=*/gi, "[REDACTED]")
      .replace(/\beyJ[A-Za-z0-9_-]{4,}\.eyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\b/g, "[REDACTED_JWT]")
      .replace(/\b(?:sk-|AIza|ghp_|gho_|AKIA|xox[baprs]-)[A-Za-z0-9_-]{12,}/g, "[REDACTED_KEY]")
      .replace(/([?&](?:token|key|secret|auth|password|passwd|session|sig|access_token|api_key)=)[^&#\s"'()]+/gi, "$1[REDACTED]")
      .replace(/(?:password|passwd|token|api[_-]?key|secret)\s*[:=]\s*[^\s,;]+/gi, "[REDACTED]");
  }

  function agentReadableText(value) {
    return redactAgentSecrets(value).replace(/\s+/g, " ").trim();
  }

  function agentElementText(element, limit) {
    const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
    let result = "";
    for (let node = walker.nextNode(); node && result.length < limit; node = walker.nextNode()) {
      if (node.nodeValue.trim() && agentVisible(node.parentElement)) result += node.nodeValue + " ";
    }
    return agentReadableText(result).slice(0, limit);
  }

  function offlineAgentSnapshot() {
    const root = document.querySelector("article, main, [role='main']") || document.body;
    const paragraphs = [];
    let remaining = 2_000;
    if (root) {
      for (const element of Array.from(root.querySelectorAll("h1, h2, h3, h4, p, li, blockquote")).slice(0, 260)) {
        if (!agentVisible(element) || element.closest("nav, footer, aside") || element.querySelector("input, textarea, [contenteditable]")) continue;
        const paragraph = agentElementText(element, remaining);
        if (paragraph.length < 4 || paragraphs.includes(paragraph)) continue;
        paragraphs.push(paragraph);
        remaining -= paragraph.length;
        if (remaining <= 0) break;
      }
    }
    const links = [];
    for (const element of Array.from(document.querySelectorAll("a[href]")).slice(0, 350)) {
      if (!agentVisible(element, true)) continue;
      if (!element.href.startsWith("https://") && !element.href.startsWith("http://")) continue;
      const label = agentElementText(element, 100) || agentReadableText(element.getAttribute("aria-label") || "").slice(0, 100);
      if (!label) continue;
      links.push({ element, href: element.href, label });
      if (links.length >= 16) break;
    }
    agentDomLinks = links;
    return {
      documentId, documentUrl: location.href, revision: ++agentDomRevision,
      scrollY: Math.round(window.scrollY),
      text: paragraphs.join("\n"),
      links: links.map(({ label }, index) => ({ id: index + 1, label })),
    };
  }

  function offlineAgentDomAction(msg) {
    if (msg.revision !== agentDomRevision) return { error: "stale_snapshot" };
    if (msg.action === "resolve_link") {
      const entry = agentDomLinks[msg.elementId - 1];
      if (!entry || !agentVisible(entry.element, true) || entry.href !== entry.element.href) {
        return { error: "element_changed" };
      }
      return { href: entry.href };
    }
    if (msg.action === "scroll_up" || msg.action === "scroll_down") {
      const before = window.scrollY;
      window.scrollBy({ top: innerHeight * (msg.action === "scroll_up" ? -0.8 : 0.8), behavior: "instant" });
      return { moved: window.scrollY !== before };
    }
    return { error: "unsupported_action" };
  }

  function restoreSelectedText(id) {
    const key = String(id || "");
    const entry = pointTextReplacements.get(key);
    const span = (entry?.span?.isConnected ? entry.span : null) ||
      document.querySelector(`[data-mbrowser-pt-id="${CSS.escape(key)}"]`);
    if (!span) return false;
    if (entry?.originalFragment) {
      const restoredNodes = Array.from(entry.originalFragment.childNodes);
      span.replaceWith(entry.originalFragment);
      pointTextReplacements.set(key, {
        span: null,
        originalFragment: null,
        restoredNodes,
        origText: entry.origText
      });
      return true;
    }
    const orig = span.dataset.mbrowserPtOrig || "";
    const textNode = document.createTextNode(orig);
    span.replaceWith(textNode);
    pointTextReplacements.set(key, {
      span: null,
      originalFragment: null,
      restoredNodes: [textNode],
      origText: orig
    });
    return true;
  }

  function mediaSource(el) {
    return el.currentSrc || el.src || el.querySelector("source")?.src || "";
  }

  function stopDubVoice(session) {
    if (session.voice) {
      session.voice.stop();
      session.voice.disconnect();
      session.voice = null;
    }
  }

  function applyDubVolume(s, speaking) {
    const level = s.volume * (speaking ? 0.15849 : 1);
    s.applied = level;
    if (s.media.volume !== level) s.media.volume = level;
    s.applied = s.media.volume;
  }

  function removeSubtitleOverlay(s) {
    if (s.subtitleEl && s.subtitleEl.parentNode) s.subtitleEl.parentNode.removeChild(s.subtitleEl);
    s.subtitleEl = null;
  }

  function renderSubtitleOverlay(s, text) {
    if (!text) return;
    let el = s.subtitleEl;
    if (!el || !el.isConnected) {
      el = document.createElement("div");
      el.id = "__mbrowser_live_subtitle";
      Object.assign(el.style, {
        position: "fixed", left: "6%", right: "6%", bottom: "11%", zIndex: "2147483647",
        padding: "8px 14px", borderRadius: "10px", background: "rgba(15, 23, 42, 0.84)",
        color: "#F8FAFC", fontSize: "15px", lineHeight: "1.35", textAlign: "center",
        fontFamily: "system-ui, sans-serif", pointerEvents: "none", boxShadow: "0 4px 16px rgba(0,0,0,0.35)"
      });
      (document.body || document.documentElement).appendChild(el);
      s.subtitleEl = el;
    }
    el.textContent = text;
  }

  function hasCaptureStream(el) {
    return typeof el.mozCaptureStream === "function" || typeof el.captureStream === "function";
  }

  function isHlsOrLiveUrl(url) {
    return /\.m3u8(?:[?#]|$)/i.test(url);
  }

  function stopLiveCapture(s) {
    if (s.liveProcessor) {
      s.liveProcessor.onaudioprocess = null;
      s.liveProcessor.disconnect();
      s.liveProcessor = null;
    }
    if (s.liveSource) {
      s.liveSource.disconnect();
      s.liveSource = null;
    }
  }

  function downsampleMonoToInt16(input, inRate, outRate) {
    if (inRate === outRate) {
      const exact = new Int16Array(input.length);
      for (let i = 0; i < input.length; i++) {
        exact[i] = Math.max(-32768, Math.min(32767, Math.round(input[i] * 32768)));
      }
      return exact;
    }
    const step = inRate / outRate;
    const len = Math.max(1, Math.floor(input.length / step));
    const out = new Int16Array(len);
    for (let i = 0; i < len; i++) {
      const idx = Math.min(input.length - 1, Math.floor(i * step));
      out[i] = Math.max(-32768, Math.min(32767, Math.round(input[idx] * 32768)));
    }
    return out;
  }

  function flushLivePcm(s) {
    if (!s.liveSamples || !s.liveSamples.length || !s.loopbackUrl) return;
    const total = s.liveSamples.reduce((acc, a) => acc + a.length, 0);
    if (!total) return;
    const merged = new Int16Array(total);
    let offset = 0;
    for (const part of s.liveSamples) {
      merged.set(part, offset);
      offset += part.length;
    }
    const atMs = s.liveStartMs != null ? s.liveStartMs : Math.round((s.media.currentTime || 0) * 1000);
    s.liveSamples = [];
    s.liveStartMs = null;
    const url = s.loopbackUrl + "/live-pcm?session=" + encodeURIComponent(s.id) + "&at=" + atMs + "&rate=16000";
    fetch(url, {
      method: "POST",
      headers: { "X-MBrowser-Token": s.token, "Content-Type": "application/octet-stream" },
      body: merged.buffer
    }).catch(() => {});
  }

  function startLiveAudioCapture(s) {
    if (s.liveSource || !s.loopbackUrl || !hasCaptureStream(s.media)) return false;
    try {
      const stream = s.media.mozCaptureStream ? s.media.mozCaptureStream() : s.media.captureStream();
      s.liveSource = s.context.createMediaStreamSource(stream);
      s.liveProcessor = s.context.createScriptProcessor(4096, 1, 1);
      s.liveSamples = [];
      s.liveStartMs = null;
      s.liveProcessor.onaudioprocess = ev => {
        if (dubbing !== s || s.media.paused) return;
        const ch = ev.inputBuffer.getChannelData(0);
        const int16 = downsampleMonoToInt16(ch, s.context.sampleRate || 48000, 16000);
        if (s.liveStartMs == null) s.liveStartMs = Math.round((s.media.currentTime || 0) * 1000);
        s.liveSamples.push(int16);
        const collected = s.liveSamples.reduce((acc, a) => acc + a.length, 0);
        if (collected >= 24000) flushLivePcm(s);
      };
      s.liveSource.connect(s.liveProcessor);
      s.liveProcessor.connect(s.context.destination);
      s.streamMode = "live_capture";
      return true;
    } catch (_e) {
      stopLiveCapture(s);
      return false;
    }
  }

  function stopDubbing() {
    const s = dubbing;
    if (!s) return;
    dubbing = null;
    clearInterval(s.tick);
    s.pending?.abort();
    stopLiveCapture(s);
    removeSubtitleOverlay(s);
    stopDubVoice(s);
    if (s.media.volume === s.applied) applyDubVolume(s, false);
    for (const name of s.events) s.media.removeEventListener(name, s.sync);
    document.removeEventListener("click", s.unlock, true);
    document.removeEventListener("keydown", s.unlock, true);
    document.removeEventListener("touchstart", s.unlock, true);
    s.context.close().catch(() => { s.failed = true; });
    if (s.resume && s.media.isConnected && mediaSource(s.media) === s.url) {
      s.media.play().catch(() => { s.resume = false; });
    }
  }

  function syncDubbing(s) {
    if (dubbing !== s) return;
    const el = s.media;
    if (!el.isConnected || mediaSource(el) !== s.url || Date.now() > s.expires) {
      stopDubbing();
      return;
    }
    if (el.volume !== s.applied) {
      s.volume = el.volume;
      s.gain.gain.value = s.volume;
      applyDubVolume(s, !!s.voice);
    }
    const now = el.currentTime;
    if (s.streamMode !== "live_capture" && !s.eof && now >= s.until && !el.paused && !el.ended) {
      s.resume = true;
      el.pause();
    }
    const clip = s.clips.find(c => now >= c.at && now < c.end);
    const silent = el.paused || el.ended || el.muted || el.seeking || el.readyState < 3 || !clip;
    if (silent) {
      stopDubVoice(s);
      applyDubVolume(s, false);
      return;
    }
    const rate = el.playbackRate;
    const drift = s.voice ? Math.abs(s.anchor + (s.context.currentTime - s.started) * s.rate - now) : Infinity;
    if (s.voice && s.voice.buffer === clip.audio && s.rate === rate && drift < 0.12) return;
    stopDubVoice(s);
    if (s.context.state !== "running") {
      applyDubVolume(s, false);
      return;
    }
    s.voice = s.context.createBufferSource();
    s.voice.buffer = clip.audio;
    s.voice.playbackRate.value = rate;
    s.voice.connect(s.gain);
    s.rate = rate;
    s.started = s.context.currentTime;
    s.anchor = now;
    s.voice.start(0, now - clip.at);
    applyDubVolume(s, true);
  }

  function startDubbing(msg) {
    const all = Array.from(document.querySelectorAll("audio,video"));
    const el = msg.url ? (selectedMedia?.isConnected && mediaSource(selectedMedia) === msg.url
      ? selectedMedia : all.find(m => mediaSource(m) === msg.url)) : all.find(m => !m.paused) || all[0];
    if (!el || el.mediaKeys || !/^(https?:|blob:)/i.test(mediaSource(el))) return { error: "no_media" };
    stopDubbing();
    const context = new AudioContext();
    const gain = context.createGain();
    gain.gain.value = el.volume;
    gain.connect(context.destination);
    const srcUrl = mediaSource(el);
    const s = {
      id: msg.session, url: srcUrl, media: el, context, gain, volume: el.volume,
      loopbackUrl: msg.loopbackUrl || "", token: msg.token || "", streamMode: "range",
      clips: [], since: el.currentTime, until: el.currentTime, expires: Date.now() + 15000, resume: !el.paused,
      applied: el.volume, events: ["pause", "playing", "ratechange", "volumechange", "seeking", "seeked", "waiting", "ended"]
    };
    dubbing = s;
    // Gecko can defer AudioContext activation until a trusted gesture inside this document.
    s.unlock = () => {
      if (s.context.state !== "running") s.context.resume().then(() => syncDubbing(s)).catch(() => { s.failed = true; });
    };
    document.addEventListener("click", s.unlock, true);
    document.addEventListener("keydown", s.unlock, true);
    document.addEventListener("touchstart", s.unlock, true);
    s.sync = () => syncDubbing(s);
    for (const name of s.events) el.addEventListener(name, s.sync);
    const useLiveCapture = !!(s.loopbackUrl && hasCaptureStream(el) && (isHlsOrLiveUrl(srcUrl) || msg.liveCapture));
    if (useLiveCapture && startLiveAudioCapture(s)) {
      if (el.paused) el.play().catch(() => {});
    } else if (!msg.transcribeOnly) {
      el.pause();
    }
    s.tick = setInterval(s.sync, 60);
    s.unlock();
    return { documentId, time: el.currentTime, title: el.title || document.title, streamMode: s.streamMode };
  }

  async function deliverMediaBytes(s, bytesOrBlob, total, reqId) {
    if (s.loopbackUrl && reqId) {
      const body = bytesOrBlob instanceof Uint8Array ? bytesOrBlob : new Uint8Array(await bytesOrBlob.arrayBuffer());
      const url = s.loopbackUrl + "/upload?session=" + encodeURIComponent(s.id) + "&req=" + encodeURIComponent(reqId);
      const resp = await fetch(url, {
        method: "POST",
        headers: { "X-MBrowser-Token": s.token, "Content-Type": "application/octet-stream" },
        body
      });
      if (!resp.ok) return { error: "upload" };
      return { total, uploaded: true, size: body.length };
    }
    const blob = bytesOrBlob instanceof Blob ? bytesOrBlob : new Blob([bytesOrBlob]);
    return { total, data: (await blobAsDataUrl(blob)).split(",")[1] };
  }

  // Read only the selected element. Never accept an arbitrary fetch URL from a range request.
  async function readMediaRange(s, start, size, reqId) {
    if (!Number.isSafeInteger(start) || start < 0 || !Number.isInteger(size) || size < 1 || size > 524288) {
      return { error: "range" };
    }
    if (s.whole) {
      if (start >= s.whole.size) return { error: "range" };
      return await deliverMediaBytes(s, s.whole.slice(start, start + size), s.whole.size, reqId);
    }
    const ctrl = new AbortController();
    s.pending = ctrl;
    const timeout = setTimeout(() => ctrl.abort(), 12000);
    try {
      const response = await fetch(s.url, {
        headers: { Range: "bytes=" + start + "-" + (start + size - 1) },
        credentials: "include", signal: ctrl.signal
      });
      const rawLength = response.headers.get("Content-Length");
      const length = rawLength != null && rawLength !== "" ? Number(rawLength) : NaN;
      const range = /^bytes (\d+)-(\d+)\/(\d+)$/i.exec(response.headers.get("Content-Range") || "");
      const full = response.status === 200 && start === 0 && length > 0 && length <= 16 * 1024 * 1024;
      if (s.url.startsWith("blob:") && response.status === 200 && start === 0 && !Number.isFinite(length)) {
        const wholeBlob = await response.blob();
        if (!wholeBlob || !wholeBlob.size || wholeBlob.size > 16 * 1024 * 1024 || s !== dubbing) return { error: "range" };
        s.whole = wholeBlob;
        return await deliverMediaBytes(s, wholeBlob.slice(0, size), wholeBlob.size, reqId);
      }
      if (!full && (response.status !== 206 || !range || +range[1] !== start || +range[2] >= start + size ||
          +range[2] < start || +range[3] <= +range[2])) {
        if (s.loopbackUrl && hasCaptureStream(s.media) && startLiveAudioCapture(s)) {
          return { liveCapture: true };
        }
        return { error: "unseekable" };
      }
      const expected = full ? length : +range[2] - start + 1;
      const reader = response.body.getReader();
      const bytes = new Uint8Array(expected);
      let n = 0;
      while (true) {
        const part = await reader.read();
        if (part.done) break;
        if (n + part.value.length > expected) return { error: "range" };
        bytes.set(part.value, n);
        n += part.value.length;
      }
      if (n !== expected || s !== dubbing) return { error: "range" };
      if (full) s.whole = new Blob([bytes]);
      const slice = full && bytes.length > size ? bytes.slice(0, size) : bytes;
      return await deliverMediaBytes(s, slice, full ? length : +range[3], reqId);
    } catch (err) {
      if (s.url.startsWith("blob:") && s.loopbackUrl && hasCaptureStream(s.media) && startLiveAudioCapture(s)) {
        return { liveCapture: true };
      }
      throw err;
    } finally {
      clearTimeout(timeout);
      ctrl.abort();
      s.pending = null;
    }
  }

  async function decodeDubCueBuffer(s, item) {
    if (item.cueId && s.loopbackUrl) {
      const url = s.loopbackUrl + "/cue?session=" + encodeURIComponent(s.id) + "&id=" + encodeURIComponent(item.cueId);
      const resp = await fetch(url, { headers: { "X-MBrowser-Token": s.token } });
      if (!resp.ok) return null;
      const buf = await resp.arrayBuffer();
      const samples = Math.floor(buf.byteLength / 2);
      if (samples <= 0) return null;
      const view = new DataView(buf);
      const audio = s.context.createBuffer(1, samples, 16000);
      const track = audio.getChannelData(0);
      for (let i = 0; i < samples; i++) track[i] = view.getInt16(i * 2, true) / 32768;
      return audio;
    }
    const raw = atob(item.data || "");
    const samples = Math.floor(raw.length / 2);
    if (samples <= 0) return null;
    const audio = s.context.createBuffer(1, samples, 16000);
    const track = audio.getChannelData(0);
    for (let i = 0; i < samples; i++) {
      const value = raw.charCodeAt(i * 2) | raw.charCodeAt(i * 2 + 1) << 8;
      track[i] = (value << 16 >> 16) / 32768;
    }
    return audio;
  }

  async function dubbingCommand(msg) {
    if (msg.action === "start") return startDubbing(msg);
    const s = dubbing;
    if (!s || s.id !== msg.session || s.failed || mediaSource(s.media) !== s.url) return { error: "expired" };
    s.expires = Date.now() + 15000;
    if (msg.action === "stop") {
      flushLivePcm(s);
      stopDubbing();
      return { ok: true };
    }
    if (msg.action === "subtitle") {
      renderSubtitleOverlay(s, msg.text || "");
      return { ok: true };
    }
    if (msg.action === "read") return await readMediaRange(s, msg.offset, msg.size, msg.req || "");
    if (msg.action === "reset") {
      stopDubVoice(s);
      s.clips = [];
      s.since = s.media.currentTime;
      s.eof = false;
      s.until = s.media.currentTime;
      syncDubbing(s);
    }
    if (msg.action === "push") {
      const now = s.media.currentTime;
      s.since = Math.max(s.since, now - 20);
      s.clips = s.clips.filter(c => c.end >= s.since);
      for (const item of msg.clips) {
        const audio = await decodeDubCueBuffer(s, item);
        if (dubbing !== s || s.failed) return { error: "expired" };
        if (audio) {
          const at = item.at / 1000;
          s.clips.push({ at, end: at + audio.duration, audio });
        }
      }
      if (dubbing !== s || s.failed) return { error: "expired" };
      s.until = msg.until / 1000;
      s.eof = msg.eof;
      if (s.resume && (now < s.until || s.eof)) {
        s.resume = false;
        s.media.play().catch(() => { s.resume = false; });
      }
      syncDubbing(s);
    }
    return {
      time: s.media.currentTime, since: s.since, ended: s.media.ended,
      paused: s.media.paused, audio: s.context.state, streamMode: s.streamMode
    };
  }

  async function fetchMediaBase64(url) {
    const MAX_MEDIA_BYTES = 25 * 1024 * 1024;
    try {
      const parsed = new URL(url, location.href);
      if (!/^https?:$/i.test(parsed.protocol)) {
        return { ok: false, error: extTr("Unsupported audio URL scheme", "Неподдерживаемая схема URL аудио") };
      }
      const resp = await fetch(parsed.href, { credentials: "include" });
      if (!resp.ok) return { ok: false, error: `HTTP ${resp.status}` };
      const declaredLen = Number(resp.headers?.get?.("content-length") || "0");
      if (Number.isFinite(declaredLen) && declaredLen > MAX_MEDIA_BYTES) {
        return {
          ok: false,
          error: extTr("Audio size exceeds the 25 MB limit", "Размер аудио превышает лимит 25 МБ"),
        };
      }
      let blob;
      if (resp.body && typeof resp.body.getReader === "function") {
        const reader = resp.body.getReader();
        const chunks = [];
        let total = 0;
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          if (value && value.byteLength) {
            total += value.byteLength;
            if (total > MAX_MEDIA_BYTES) {
              await reader.cancel().catch(() => {});
              return {
                ok: false,
                error: extTr("Audio size exceeds the 25 MB limit", "Размер аудио превышает лимит 25 МБ"),
              };
            }
            chunks.push(value);
          }
        }
        if (total <= 0) {
          return { ok: false, error: extTr("Failed to read audio", "Не удалось прочитать аудио") };
        }
        blob = new Blob(chunks, { type: resp.headers?.get?.("content-type") || "audio/mpeg" });
      } else {
        blob = await resp.blob();
        if (!blob || !blob.size || blob.size > MAX_MEDIA_BYTES) {
          return {
            ok: false,
            error: extTr("Audio size exceeds the 25 MB limit", "Размер аудио превышает лимит 25 МБ"),
          };
        }
      }
      const dataUrl = await blobAsDataUrl(blob);
      const comma = dataUrl.indexOf(",");
      if (comma < 0) return { ok: false, error: extTr("Failed to read audio", "Не удалось прочитать аудио") };
      return {
        ok: true,
        base64: dataUrl.slice(comma + 1),
        mimeType: blob.type || "audio/mpeg",
      };
    } catch (e) {
      return { ok: false, error: String(e?.message || e || "fetch error") };
    }
  }

  function setNativeInputValue(el, value) {
    const proto = el.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
    if (setter) setter.call(el, value);
    else el.value = value;
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }

  function autofillCredentials(username, password, expectedHost) {
    if (!/^https?:$/i.test(location.protocol) || isOfflineSnapshotLocation()) return false;
    const currentHost = (location.hostname || "").toLowerCase().replace(/\.$/, "");
    const targetHost = String(expectedHost || "").trim().toLowerCase().replace(/\.$/, "");
    if (!currentHost || !targetHost) return false;
    if (currentHost !== targetHost && !currentHost.endsWith("." + targetHost)) return false;
    const pwdInput = document.querySelector('input[type="password"]');
    if (!pwdInput) return false;
    const form = pwdInput.form || document;
    const userInput = form.querySelector('input[type="email"], input[autocomplete*="username"], input[name*="user" i], input[name*="login" i], input[type="text"]');
    if (userInput && username) {
      setNativeInputValue(userInput, username);
    }
    setNativeInputValue(pwdInput, password);
    return true;
  }

  async function handleTabCommand(msg) {
    if (msg.command === "dubbing") return await dubbingCommand(msg);
    if (!topFrame && !["fetchImageBase64", "swapImageSrc", "updateImageTranslationBadges"].includes(msg.command)) return { ok: false };
    if (["extractTextBlocks", "captureSnapshot", "extractReader", "extractAgentContext", "offlineAgentSnapshot"].includes(msg.command) &&
        document.readyState === "loading") {
      await new Promise(resolve => document.addEventListener("DOMContentLoaded", resolve, { once: true }));
    }
    switch (msg.command) {
      case "bindPrivateTab":
        return browser.runtime.sendMessage({ type: "bindPrivateTab", policyId: msg.policyId });
      case "extractTextBlocks":
        return {
          documentId, url: location.href, language: document.documentElement?.lang || "",
          blocks: extractTextBlocks(Boolean(msg.includeFrames), Boolean(msg.visibleTextOnly)),
          images: msg.includeImages ? extractPageImages(Boolean(msg.visibleImagesOnly)) : [],
        };
      case "applyTextTranslations":
        return { ok: true, appliedCount: applyTextTranslations(msg.items) };
      case "restoreOriginalText":
        if (msg.clearBadges) clearAllImageBadges();
        return { ok: true, restoredCount: await showTranslationVersion(true) };
      case "showTranslatedText":
        return { ok: true, appliedCount: await showTranslationVersion(false) };
      case "applyImageOverlays":
        return { ok: true, appliedCount: applyImageOverlays(msg.results) };
      case "updateImageTranslationBadges":
        updateImageTranslationBadges(msg.updates, Boolean(msg.clearAll));
        return { ok: true };
      case "setActiveImageTranslationWatch":
        setActiveImageTranslationWatch(Boolean(msg.enabled), msg.visibleOnly, msg.initialImages);
        return { ok: true };
      case "watchTextTranslation":
        watchTextTranslation(Boolean(msg.enabled), msg.initial);
        return { ok: true };
      case "ackTranslationDiscovery": {
        const failedSet = new Set(Array.isArray(msg.failedImageIds) ? msg.failedImageIds.filter(Boolean) : []);
        const failedBlocks = Array.isArray(msg.failedBlockIds) ? msg.failedBlockIds.filter(Boolean) : [];
        const isSkipped = Boolean(msg.skipped);
        if (failedSet.size > 0) {
          const now = Date.now();
          for (const failedId of failedSet) {
            const prevSrc = translatedWatchSources.get(failedId);
            translatedWatchSources.delete(failedId);
            if (!isSkipped && prevSrc) {
              const failKey = `${failedId}::${prevSrc}`;
              const prev = imageWatchFailures.get(failKey);
              imageWatchFailures.set(failKey, {
                count: (prev?.count || 0) + 1,
                nextRetryAt: now + 2500,
              });
            }
          }
        }
        if (pendingTextDiscovery?.reportId === msg.reportId) {
          if (isSkipped) {
            releaseTextDiscovery();
          } else {
            for (const blockId of failedBlocks) {
              if (!translatedBlockText.has(blockId)) watchedText.delete(blockId);
            }
            pendingTextDiscovery = null;
            scheduleDiscoveredText();
          }
        } else if (failedBlocks.length > 0) {
          for (const blockId of failedBlocks) {
            if (!translatedBlockText.has(blockId)) watchedText.delete(blockId);
          }
        }
        if (pendingImageDiscovery?.reportId === msg.reportId) {
          pendingImageDiscovery = null;
          pendingImageDiscoveryStartedAt = 0;
          scheduleDiscoveredImagesReport(failedSet.size > 0 ? 500 : 120);
        }
        return { ok: true };
      }
      case "swapImageSrc":
        return { ok: await swapImageSrc(msg.imageId, msg.imageUrl, msg.dataUrl, msg.showTranslated, msg.imageVersion) };
      case "applyCachedImages": {
        let appliedCount = 0;
        for (const item of msg.items || []) {
          if (await applyCachedImageSwap(item.imageId, item.imageUrl, item.dataUrl, Boolean(item.force))) appliedCount++;
        }
        return { ok: appliedCount > 0, appliedCount };
      }
      case "setSiteCachedImagesMode":
        siteUseCachedImages = Boolean(msg.enabled);
        if (siteUseCachedImages) {
          checkedCacheUrls.clear();
          startImageObservers();
        } else {
          stopImageObservers();
          restoreAllCachedImages();
        }
        return { ok: true };
      case "fetchImageBase64":
        return await fetchImageBase64(msg.imageId, msg.imageUrl, Boolean(msg.bypassCache), Boolean(msg.offlineOnly));
      case "readCachedImage":
        if (msg.documentId !== documentId) return null;
        return await readCachedImage(msg.imageUrl, 768 * 1024);
      case "captureSnapshot":
        return await captureFullSnapshot(msg.includeAssets === true, msg.operationId, msg.extractImagesSeparately === true);
      case "captureCacheSnapshot":
        return await captureCacheSnapshot();
      case "extractReader":
        return extractReaderArticle();
      case "extractAgentContext": {
        const { text, url } = extractReaderArticle(18_000);
        return { text: redactAgentSecrets(text), url, domSummary: msg.includeDom ? redactAgentSecrets(extractDomSummary()) : "" };
      }
      case "extractDomSummary":
        return { url: location.href, domSummary: extractDomSummary() };
      case "offlineAgentSnapshot":
        return offlineAgentSnapshot();
      case "offlineAgentDomAction":
        return offlineAgentDomAction(msg);
      case "applyAgentPatch":
        applyAgentPatch(msg.css || "", msg.banner || "", msg.domOpsJson || "");
        return { ok: true };
      case "undoAgentPatch":
        undoAgentPatch();
        return { ok: true };
      case "setPageFrozen":
        setPageFrozen(Boolean(msg.frozen));
        return { ok: true };
      case "trackOfflineScroll":
        offlineScrollActive = Boolean(msg.enabled);
        if (!offlineScrollActive) {
          offlineScrollDirty = false;
          if (offlineScrollTimer) {
            clearTimeout(offlineScrollTimer);
            offlineScrollTimer = null;
          }
        }
        return { ok: true };
      case "restoreScroll": {
        const y = Math.max(0, Number(msg.scrollY) || 0);
        const pct = Math.max(0, Math.min(100, Number(msg.scrollPct) || 0));
        const maxScroll = Math.max(0, (document.documentElement?.scrollHeight || document.body?.scrollHeight || 0) - window.innerHeight);
        let targetY = 0;
        if (maxScroll > 0) {
          const pctY = Math.round((pct / 100) * maxScroll);
          const impliedPct = (y / maxScroll) * 100;
          if (y > 0 && (pct <= 0 || (y <= maxScroll && Math.abs(impliedPct - pct) <= 15))) {
            targetY = y;
          } else {
            targetY = pctY;
          }
        }
        if (targetY > 0) {
          suppressOfflineScroll = true;
          try {
            window.scrollTo(0, targetY);
          } finally {
            suppressOfflineScroll = false;
          }
          lastRestoredScrollY = Math.round(window.scrollY || targetY);
          lastRestoredScrollAt = Date.now();
        }
        return { ok: true };
      }
      case "replaceSelectedText":
        return { ok: replaceSelectedText(msg.id || "", msg.translatedText || "") };
      case "restoreSelectedText":
        return { ok: restoreSelectedText(msg.id || "") };
      case "fetchMediaBase64":
        return await fetchMediaBase64(msg.url || "");
      case "applyCosmeticCss":
        injectStyleRule("mbrowser-adblock-site-cosmetic", msg.css || "");
        recomputeAdblockCosmeticActive();
        reconcileCollapsedAdWrappers();
        if (adblockCosmeticActive) {
          sweepCosmeticAdWrappers();
          ensureAdCollapseObserver();
        } else if (!blockedElementUrls.size && !collapsedAdWrappers.size) {
          stopAdCollapseObserver();
        }
        return { ok: true };
      case "applyCosmeticResources": {
        if (typeof msg.css === "string") {
          injectStyleRule("mbrowser-adblock-site-cosmetic", msg.css);
        }
        if (Array.isArray(msg.siteSelectors)) {
          activeSiteCosmeticSelectors = msg.siteSelectors
            .filter(s => typeof s === "string" && s.trim().length > 0)
            .slice(0, 120);
          structuralAdSelectors = activeSiteCosmeticSelectors.some(s => /[:+~]/.test(s));
        }
        if (typeof msg.script === "string" && msg.script.trim()) {
          injectPageScriptlet(msg.script);
        }
        recomputeAdblockCosmeticActive();
        reconcileCollapsedAdWrappers();
        if (adblockCosmeticActive) {
          sweepCosmeticAdWrappers();
          ensureAdCollapseObserver();
        } else if (!blockedElementUrls.size && !collapsedAdWrappers.size) {
          stopAdCollapseObserver();
        }
        return { ok: true };
      }
      case "setPageZoom":
        return { ok: applyPageZoom(msg.zoomPercent) };
      case "autofill":
        return { ok: autofillCredentials(msg.username || "", msg.password || "", msg.expectedHost || "") };
      case "getSelection":
        return { text: String(window.getSelection() || "").trim() };
      case "ensureFocusedInputVisible":
        return { ok: ensureFocusedInputVisible() };
      case "trimMemory":
        pruneDetachedState(Boolean(msg.aggressive));
        return { ok: true };
      case "networkRestored":
        triggerTransientImageRecoveryWave();
        return { ok: true };
      default:
        return { ok: false };
    }
  }

})();
