// MBrowser Content Script shared namespace, state, IPC bridge, and style/script helpers.
"use strict";

(() => {
  const LAZY_IMAGE_ATTRS = [
    "data-src", "data-original", "data-lazy-src", "data-url", "data-echo",
    "data-hi-res-src", "data-actualsrc", "data-ks-lazyload"
  ];
  const IMAGE_WATCH_ATTRS = ["src", "srcset", "data-srcset", ...LAZY_IMAGE_ATTRS, "style", "class", "hidden"];
  const topFrame = window === window.top;

  function isOfflineSnapshotLocation() {
    return location.protocol === "file:" ||
      ((location.hostname === "127.0.0.1" || location.hostname === "localhost") &&
        location.pathname.startsWith("/mb-offline/"));
  }

  const webPage = topFrame && /^https?:$/i.test(location.protocol) && !isOfflineSnapshotLocation();

  const C = {
    // Constants
    MAX_SRC_GUARD_RETRIES: 5,
    MAX_BLOCK_REVERT_REAPPLIES: 5,
    TRANSIENT_IMAGE_RETRY_DELAYS_MS: [1500, 3500, 7000],
    TRANSIENT_IMAGE_URL_TTL_MS: 45_000,
    LAZY_IMAGE_ATTRS,
    IMAGE_WATCH_ATTRS,
    offlinePolicy: "default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:; media-src data:; base-uri 'none'; form-action 'none'",
    topFrame,
    webPage,
    documentId: Math.random().toString(36).slice(2),

    // Shared collections
    textIds: new WeakMap(),
    originalBlockText: new Map(),
    translatedBlockText: new Map(),
    imageElementIds: new WeakMap(),
    imageElementsById: new Map(),
    imageTranslations: new Map(),
    cachedImages: new Map(),
    imageVersions: new WeakMap(),
    revealedPasswordInputs: new WeakSet(),
    blockRevertCounts: new Map(),
    loadingTranslation: new WeakSet(),
    restoringOriginal: new WeakMap(),
    originalImageBytes: new Map(),
    imageOverlays: new Map(),
    imageBadgeStates: new Map(),
    observedImageUrls: new Set(),
    checkedCacheUrls: new Set(),
    blockedElementUrls: new Map(),
    pendingAdRoots: new Set(),
    pendingAdRecheckTargets: new Set(),
    collapsedAdWrappers: new Map(),
    collapsedCosmeticSlots: new Set(),
    pointTextReplacements: new Map(),
    transientFailedImageUrls: new Map(),
    imageRetryState: new WeakMap(),
    activeImageRetryTimers: new Set(),
    translatedWatchSources: new Map(),
    imageWatchFailures: new Map(),
    watchedText: new Map(),
    initialWatchedText: new Map(),
    watchedTextFrames: new Map(),
    agentUndoSnapshots: [],
    agentDomLinks: [],

    // Shared mutable scalars / handles
    nextTextBlockId: 0,
    nextImageIdSeq: 0,
    imageBadgesLayer: null,
    imageBadgesRaf: 0,
    imageBadgesInterval: null,
    imageBadgesListenersAttached: false,
    showingOriginalPage: false,
    blockedCollapseRetryTimer: null,
    adblockCosmeticActive: false,
    activeSiteCosmeticSelectors: [],
    lastInjectedScriptlet: "",
    adCollapseObserver: null,
    adCollapseMutationTimer: null,
    needsWrapperReconcile: false,
    fullAdSweep: false,
    structuralAdSelectors: false,
    extUiLang: "en",
    cachedDataUriImageAllowed: null,
    contentVisibleReported: false,
    contentVisibleObserver: null,
    contentVisibleDebounceTimer: null,
    contentVisibleCutoffTimer: null,
    activeImageTranslationWatch: false,
    translateVisibleImages: false,
    activeImageTranslationWatchTimer: null,
    activeImageTranslationObserver: null,
    activeImageGuardObserver: null,
    textTranslationObserver: null,
    textTranslationTimer: null,
    revertReapplyTimer: null,
    discoverySequence: 0,
    pendingTextDiscovery: null,
    pendingImageDiscovery: null,
    pendingImageDiscoveryStartedAt: 0,
    siteUseCachedImages: false,
    observeImagesTimer: null,
    lookupCacheTimer: null,
    imageMutationObserver: null,
    imageDomReadyListenerAttached: false,
    imageFrameConnected: false,
    lastLongPressedAudioUrl: "",
    selectedMedia: null,
    dubbing: null,
    lastTrackedBaseUrl: location.href.split("#")[0],
    memoryPruneInterval: null,
    nativePort: null,
    pageVisible: true,
    tapTimer: null,
    lastTap: null,
    inputFocusTimer: null,
    inputSettleTimer: null,
    offlineScrollActive: isOfflineSnapshotLocation(),
    offlineScrollTimer: null,
    offlineScrollDirty: false,
    suppressOfflineScroll: false,
    lastRestoredScrollY: 0,
    lastRestoredScrollAt: 0,
    lastCapturedCredSig: "",
    inFlightCredSig: "",
    pageFrozen: false,
    agentDomRevision: 0
  };

  Object.defineProperty(globalThis, "__mbContent", {
    value: C,
    configurable: true,
    enumerable: false,
    writable: false
  });

  function extTr(en, ru) {
    return C.extUiLang === "ru" ? ru : en;
  }

  function postToApp(data) {
    try { C.nativePort?.postMessage(data); } catch (_) {}
  }

  function isSameDocumentForCommand(msg) {
    if (msg.documentId && msg.documentId !== C.documentId) return false;
    if (!msg.documentUrl) return true;
    if (msg.documentUrl === location.href) return true;
    const expectedBase = String(msg.documentUrl).split("#")[0];
    const currentBase = String(location.href).split("#")[0];
    if (expectedBase === currentBase) return true;
    if (msg.documentId && msg.documentId === C.documentId) {
      try {
        const expectedUrl = new URL(expectedBase);
        const currentUrl = new URL(currentBase);
        if (expectedUrl.protocol === "file:" && currentUrl.protocol === "file:") return true;
        if (expectedUrl.origin === currentUrl.origin) return true;
      } catch (_) {}
    }
    return false;
  }

  function compactImageSrcForIpc(el, rawSrc) {
    if (!rawSrc) return "";
    if (/^data:/i.test(rawSrc) && rawSrc.length > 2048 && el) {
      return "inline-img://" + C.ensureImageId(el);
    }
    return rawSrc;
  }

  function connectToApp() {
    if (C.nativePort || !C.pageVisible || (!C.topFrame && !C.imageFrameConnected)) return;
    try {
      const port = browser.runtime.connectNative("mbrowser_ext");
      C.nativePort = port;
      port.onMessage.addListener(async (msg) => {
        if (msg?.type !== "tabCommand") return;
        let data;
        try {
          data = !isSameDocumentForCommand(msg)
            ? { error: "document_changed" }
            : await C.handleTabCommand(msg);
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
        if (C.nativePort === port) {
          C.nativePort = null;
          C.stopDubbing();
          C.releaseTextDiscovery();
          C.releaseImageDiscovery();
        }
        setTimeout(connectToApp, 500);
      });
      C.startContentVisibleWatch();
      C.scheduleDiscoveredText();
      C.scheduleDiscoveredImagesReport();
    } catch (_) {
      setTimeout(connectToApp, 500);
    }
  }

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
    if (isOfflineSnapshotLocation()) return;
    const code = String(jsCode || "").trim();
    if (!code || code === C.lastInjectedScriptlet) return;
    C.lastInjectedScriptlet = code;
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

  Object.assign(C, {
    extTr,
    postToApp,
    isSameDocumentForCommand,
    isOfflineSnapshotLocation,
    compactImageSrcForIpc,
    connectToApp,
    injectStyleRule,
    resolveHttpHref,
    applyFingerprintScript,
    applyPageZoom,
    injectPageScriptlet,
    resolveElementUrl
  });
})();
