"use strict";

(() => {
  const C = globalThis.__mbContent;

  function startMemoryPruneTicker() {
    if (C.memoryPruneInterval || !C.pageVisible || !/^https?:$/i.test(location.protocol)) return;
    C.memoryPruneInterval = setInterval(() => {
      if (!C.pageVisible) return;
      if (C.cachedImages.size || C.imageTranslations.size || C.imageOverlays.size ||
          C.imageBadgeStates.size || C.originalBlockText.size || C.originalImageBytes.size) {
        pruneDetachedState(false);
      }
    }, 30_000);
  }

  function stopMemoryPruneTicker() {
    if (C.memoryPruneInterval) {
      clearInterval(C.memoryPruneInterval);
      C.memoryPruneInterval = null;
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

  function resetSpaNavigationCaches(currentBase) {
    C.lastTrackedBaseUrl = currentBase;
    C.observedImageUrls.clear();
    C.checkedCacheUrls.clear();
    C.imageWatchFailures.clear();
    C.blockedElementUrls.clear();
    C.activeSiteCosmeticSelectors = [];
    C.structuralAdSelectors = false;
    C.lastInjectedScriptlet = "";
    C.transientFailedImageUrls.clear();
    C.recomputeAdblockCosmeticActive();
  }

  function pruneDetachedState(aggressive = false) {
    const currentBase = location.href.split("#")[0];
    if (currentBase !== C.lastTrackedBaseUrl) {
      resetSpaNavigationCaches(currentBase);
    }
    let clearedCachedImages = false;
    for (const [id, entry] of C.cachedImages.entries()) {
      const target = C.findImageElement(id, entry?.source);
      const connected = Boolean(entry?.canvas?.isConnected || target?.isConnected);
      if (!connected) {
        releaseCanvasEntry(entry);
        C.cachedImages.delete(id);
        clearedCachedImages = true;
      } else if (aggressive && !C.pageVisible) {
        try { entry?.restore?.(); } catch (_) {}
        releaseCanvasEntry(entry);
        C.cachedImages.delete(id);
        clearedCachedImages = true;
      }
    }
    for (const [id, entry] of C.imageTranslations.entries()) {
      const target = C.findImageElement(id, entry?.source);
      if (!target || !target.isConnected) {
        releaseCanvasEntry(entry);
        C.imageTranslations.delete(id);
        C.translatedWatchSources.delete(id);
      }
    }
    C.maybeDisconnectTranslatedSrcGuard();
    for (const [id, entry] of C.imageOverlays.entries()) {
      if (!entry?.wrapper?.isConnected) {
        C.imageOverlays.delete(id);
      }
    }
    for (const [id, entry] of C.imageBadgeStates.entries()) {
      const target = C.getDisplayElementForImage(id, entry?.imageUrl);
      if (!entry?.badgeEl?.isConnected || !target || !target.isConnected) {
        try { entry?.badgeEl?.remove(); } catch (_) {}
        C.imageBadgeStates.delete(id);
      }
    }
    for (const [id, orig] of C.originalBlockText.entries()) {
      if (!orig?.node?.isConnected) {
        if (orig?.node) C.textIds.delete(orig.node);
        C.originalBlockText.delete(id);
        C.translatedBlockText.delete(id);
        C.blockRevertCounts.delete(id);
        C.watchedText.delete(id);
        C.initialWatchedText.delete(id);
      }
    }
    for (const [id, el] of C.imageElementsById.entries()) {
      if (!el?.isConnected) {
        C.imageElementsById.delete(id);
      }
    }
    for (const [key, rep] of C.pointTextReplacements.entries()) {
      const spanLive = Boolean(rep?.span?.isConnected);
      const nodesLive = Boolean(rep?.restoredNodes?.length && rep.restoredNodes.every(n => n?.isConnected));
      if (!spanLive && !nodesLive) {
        C.pointTextReplacements.delete(key);
      }
    }
    for (const wrapper of C.collapsedAdWrappers.keys()) {
      if (!wrapper?.isConnected) C.collapsedAdWrappers.delete(wrapper);
    }
    for (const slot of C.collapsedCosmeticSlots) {
      if (!slot?.isConnected) C.collapsedCosmeticSlots.delete(slot);
    }
    for (const img of C.originalImageBytes.keys()) {
      if (aggressive || !img?.isConnected) {
        C.originalImageBytes.delete(img);
      }
    }
    if (aggressive) {
      C.imageWatchFailures.clear();
      if (C.observedImageUrls.size > 80) C.observedImageUrls.clear();
      if (clearedCachedImages || C.checkedCacheUrls.size > 80) C.checkedCacheUrls.clear();
    } else {
      if (C.observedImageUrls.size > 200) C.observedImageUrls.clear();
      if (clearedCachedImages || C.checkedCacheUrls.size > 200) C.checkedCacheUrls.clear();
    }
  }

  function clearActiveImageRetryTimers() {
    for (const timer of C.activeImageRetryTimers) {
      clearTimeout(timer);
    }
    C.activeImageRetryTimers.clear();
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
    if (C.contentVisibleDebounceTimer) {
      clearTimeout(C.contentVisibleDebounceTimer);
      C.contentVisibleDebounceTimer = null;
    }
    if (C.contentVisibleCutoffTimer) {
      clearTimeout(C.contentVisibleCutoffTimer);
      C.contentVisibleCutoffTimer = null;
    }
    if (C.contentVisibleObserver) {
      try {
        C.contentVisibleObserver.disconnect();
      } catch (_) {}
      C.contentVisibleObserver = null;
    }
  }

  function maybeReportContentVisible() {
    if (C.contentVisibleReported || !C.topFrame || !C.nativePort || !C.pageVisible || document.hidden) return false;
    if (!/^https?:$/i.test(location.protocol) || C.isOfflineSnapshotLocation()) return false;
    if (!hasVisibleRenderedContent()) return false;
    C.contentVisibleReported = true;
    stopContentVisibleWatch();
    C.postToApp({ type: "pageContentVisible", documentId: C.documentId, documentUrl: location.href });
    return true;
  }

  function startContentVisibleWatch() {
    if (C.contentVisibleReported || !C.topFrame || !C.pageVisible || !/^https?:$/i.test(location.protocol) || C.isOfflineSnapshotLocation()) return;
    if (maybeReportContentVisible()) return;
    if (C.contentVisibleObserver || C.contentVisibleCutoffTimer) return;
    if (typeof MutationObserver === "function" && document.documentElement) {
      C.contentVisibleObserver = new MutationObserver(() => {
        if (C.contentVisibleDebounceTimer) return;
        C.contentVisibleDebounceTimer = setTimeout(() => {
          C.contentVisibleDebounceTimer = null;
          maybeReportContentVisible();
        }, 150);
      });
      C.contentVisibleObserver.observe(document.documentElement, { childList: true, subtree: true });
    }
    C.contentVisibleCutoffTimer = setTimeout(() => {
      if (!maybeReportContentVisible()) {
        stopContentVisibleWatch();
      }
    }, 2500);
  }

  function recordTransientImageFailure(url, reason, statusCode) {
    if (!url) return;
    if (C.transientFailedImageUrls.size >= 200) {
      C.transientFailedImageUrls.delete(C.transientFailedImageUrls.keys().next().value);
    }
    C.transientFailedImageUrls.set(url, { at: Date.now(), reason: reason || "", statusCode: statusCode || 0 });
  }

  function hasRecentTransientFailure(url) {
    if (!url) return false;
    if (navigator.onLine === false) return true;
    const entry = C.transientFailedImageUrls.get(url);
    if (!entry) return false;
    if (Date.now() - entry.at > C.TRANSIENT_IMAGE_URL_TTL_MS) {
      C.transientFailedImageUrls.delete(url);
      return false;
    }
    return true;
  }

  function executeTransientImageRetry(img, rawSrc, resolvedUrl) {
    if (!C.pageVisible || document.hidden) return;
    if (navigator.onLine === false) {
      const st = C.imageRetryState.get(img);
      if (st) st.deferredOffline = true;
      return;
    }
    if (!img || !img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
    if (img.getAttribute("src") !== rawSrc) return;
    if (!img.complete || img.naturalWidth > 0) return;
    if (C.blockedElementUrls.has(resolvedUrl)) return;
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
    let st = C.imageRetryState.get(img);
    if (!st || st.url !== resolvedUrl) {
      if (st?.timer) clearTimeout(st.timer);
      if (st?.waitingCheckTimer) clearTimeout(st.waitingCheckTimer);
      st = { url: resolvedUrl, attempts: 0, timer: null, waitingCheckTimer: null, deferredOffline: false };
      C.imageRetryState.set(img, st);
    }
    if (st.timer || st.attempts >= C.TRANSIENT_IMAGE_RETRY_DELAYS_MS.length) return;
    if (navigator.onLine === false) {
      st.deferredOffline = true;
      return;
    }
    st.deferredOffline = false;
    const delay = C.TRANSIENT_IMAGE_RETRY_DELAYS_MS[st.attempts];
    st.attempts += 1;
    const timer = setTimeout(() => {
      C.activeImageRetryTimers.delete(timer);
      st.timer = null;
      executeTransientImageRetry(img, rawSrc, resolvedUrl);
    }, delay);
    st.timer = timer;
    C.activeImageRetryTimers.add(timer);
  }

  function triggerTransientImageRecoveryWave() {
    if (!C.pageVisible || !/^https?:$/i.test(location.protocol) || C.isOfflineSnapshotLocation()) return;
    if (navigator.onLine === false) return;
    let scheduled = 0;
    for (const img of document.querySelectorAll("img")) {
      if (scheduled >= 12) break;
      if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") continue;
      if (!img.complete || img.naturalWidth > 0) continue;
      const rawSrc = img.getAttribute("src");
      if (!rawSrc || C.isPlaceholderImageUrl(rawSrc)) continue;
      const resolvedUrl = C.resolveElementUrl(rawSrc, img.baseURI);
      if (!/^https?:\/\//i.test(resolvedUrl) || C.blockedElementUrls.has(resolvedUrl)) continue;
      const st = C.imageRetryState.get(img);
      if (!st?.deferredOffline && !hasRecentTransientFailure(resolvedUrl)) continue;
      if (st?.attempts >= C.TRANSIENT_IMAGE_RETRY_DELAYS_MS.length && !st?.deferredOffline) continue;
      if (st) st.deferredOffline = false;
      const delayMs = scheduled * 300;
      scheduled += 1;
      const timer = setTimeout(() => {
        C.activeImageRetryTimers.delete(timer);
        executeTransientImageRetry(img, rawSrc, resolvedUrl);
      }, delayMs);
      C.activeImageRetryTimers.add(timer);
    }
  }

  Object.assign(C, {
    startMemoryPruneTicker,
    stopMemoryPruneTicker,
    releaseCanvasEntry,
    resetSpaNavigationCaches,
    pruneDetachedState,
    clearActiveImageRetryTimers,
    hasVisibleRenderedContent,
    stopContentVisibleWatch,
    maybeReportContentVisible,
    startContentVisibleWatch,
    recordTransientImageFailure,
    hasRecentTransientFailure,
    executeTransientImageRetry,
    scheduleTransientImageRetry,
    triggerTransientImageRecoveryWave
  });
})();
