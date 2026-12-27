"use strict";

(() => {
  const C = globalThis.__mbContent;

  function installContentListeners() {
    if (C.topFrame && /^https?:$/i.test(location.protocol) && !C.isOfflineSnapshotLocation()) {
      if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", () => {
          C.maybeReportContentVisible();
          C.startContentVisibleWatch();
        }, { once: true });
      } else {
        C.startContentVisibleWatch();
      }
    }

    window.addEventListener("pagehide", () => {
      C.flushPendingOfflineScroll();
      C.stopDubbing();
      C.pageVisible = false;
      C.stopImageObservers();
      C.stopImageBadgesTicker();
      C.stopMemoryPruneTicker();
      C.stopContentVisibleWatch();
      C.stopAdCollapseObserver();
      C.stopTranslatedSrcGuard();
      if (C.activeImageTranslationObserver) {
        try { C.activeImageTranslationObserver.disconnect(); } catch (_) {}
        C.activeImageTranslationObserver = null;
      }
      clearTimeout(C.activeImageTranslationWatchTimer);
      C.activeImageTranslationWatchTimer = null;
      clearTimeout(C.textTranslationTimer);
      C.textTranslationTimer = null;
      clearTimeout(C.revertReapplyTimer);
      C.revertReapplyTimer = null;
      clearTimeout(C.inputFocusTimer);
      C.inputFocusTimer = null;
      clearTimeout(C.inputSettleTimer);
      C.inputSettleTimer = null;
      clearTimeout(C.tapTimer);
      C.tapTimer = null;
      clearTimeout(C.offlineScrollTimer);
      C.offlineScrollTimer = null;
      C.clearActiveImageRetryTimers();
      clearTimeout(C.blockedCollapseRetryTimer);
      C.blockedCollapseRetryTimer = null;
      C.pruneDetachedState(true);
      C.releaseTextDiscovery();
      C.releaseImageDiscovery();
      C.nativePort?.disconnect();
      C.nativePort = null;
    });

    if (C.topFrame) {
      document.addEventListener("visibilitychange", () => {
        if (document.visibilityState === "hidden") C.flushPendingOfflineScroll();
      });
    }

    window.addEventListener("pageshow", (event) => {
      C.pageVisible = true;
      C.connectToApp();
      C.startMemoryPruneTicker();
      C.startContentVisibleWatch();
      if (C.siteUseCachedImages) C.startImageObservers();
      if (C.imageBadgeStates.size > 0) {
        C.ensureImageBadgesLayer();
        C.scheduleRepositionImageBadges();
      }
      if (C.hasGuardedImageTranslations()) C.ensureTranslatedSrcGuard();
      if (C.activeImageTranslationWatch && !C.activeImageTranslationObserver && (document.body || document.documentElement)) {
        C.activeImageTranslationObserver = new MutationObserver(C.onActiveImageWatchMutation);
        C.activeImageTranslationObserver.observe(document.body || document.documentElement, {
          childList: true,
          subtree: true,
          attributes: true,
          attributeFilter: C.IMAGE_WATCH_ATTRS
        });
        C.scheduleDiscoveredImagesReport(250);
      }
      if (event.persisted) {
        C.sweepBlockedElements();
        C.sweepCosmeticAdWrappers();
        C.ensureAdCollapseObserver();
      }
    });

    window.addEventListener("online", () => C.triggerTransientImageRecoveryWave());

    if (/^https?:$/i.test(location.protocol) && !C.isOfflineSnapshotLocation()) {
      browser.runtime.onMessage.addListener((msg) => {
        if (msg?.type === "collapseBlockedElements" && Array.isArray(msg.items)) {
          for (const item of msg.items) {
            if (!item?.url || !item?.type) continue;
            if (C.blockedElementUrls.size >= 300) {
              C.blockedElementUrls.delete(C.blockedElementUrls.keys().next().value);
            }
            C.blockedElementUrls.set(item.url, item.type);
          }
          C.sweepBlockedElements();
          C.ensureAdCollapseObserver();
          clearTimeout(C.blockedCollapseRetryTimer);
          C.blockedCollapseRetryTimer = setTimeout(() => {
            C.blockedCollapseRetryTimer = null;
            C.sweepBlockedElements();
          }, 250);
        } else if (msg?.type === "transientImageErrors" && Array.isArray(msg.items)) {
          const urls = new Set();
          for (const item of msg.items) {
            if (!item?.url) continue;
            C.recordTransientImageFailure(item.url, item.reason, item.statusCode);
            urls.add(item.url);
          }
          if (urls.size) {
            for (const img of document.querySelectorAll("img")) {
              if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") continue;
              if (!img.complete || img.naturalWidth > 0) continue;
              const rawSrc = img.getAttribute("src");
              if (!rawSrc || C.isPlaceholderImageUrl(rawSrc)) continue;
              const resolvedUrl = C.resolveElementUrl(rawSrc, img.baseURI);
              if (!urls.has(resolvedUrl) || C.blockedElementUrls.has(resolvedUrl)) continue;
              C.scheduleTransientImageRetry(img, rawSrc, resolvedUrl);
            }
          }
        }
      });
    }

    document.addEventListener("contextmenu", (ev) => {
      const target = ev.target;
      if (!target) return;
      const preview = target.closest?.("[data-mb-image-preview], [data-mb-cached-preview]");
      const wrapperImg = target.closest?.("[data-mb-img-wrapper]")?.querySelector?.("img, canvas, svg");
      const trackedImg = target.closest?.("[data-mb-img-id]");
      const img = target.closest?.("img") ||
        (preview && C.findImageElement(preview.dataset.mbImagePreview || preview.dataset.mbCachedPreview)) ||
        wrapperImg || trackedImg;
      if (img && C.sourceImageUrl(img)) {
        C.imageFrameConnected = true;
        C.connectToApp();
        const id = C.ensureImageId(img);
        const translation = C.currentImageTranslation(img);
        const hasOverlay = C.imageOverlays.has(id);
        const cached = C.currentCachedImage(img);
        const parentLink = img.closest?.("a[href]");
        const linkUrl = C.resolveHttpHref(parentLink?.getAttribute("href"));
        C.postToApp({
          type: "contextImage",
          imageId: id,
          imageUrl: C.sourceImageUrl(img),
          displayedUrl: img.currentSrc || img.src || C.sourceImageUrl(img),
          documentId: C.documentId,
          documentUrl: location.href,
          alt: img.alt || img.getAttribute?.("aria-label") || "",
          linkUrl,
          hasCachedTranslation: Boolean(translation?.dataUrl || hasOverlay),
          showingTranslated: Boolean(translation?.restore || (hasOverlay && !C.showingOriginalPage)),
          usingCachedImage: Boolean(cached?.restore)
        });
        return;
      }
      const audio = target.closest ? target.closest("audio, video") : null;
      const audioSrc = audio ? (audio.currentSrc || audio.src || audio.querySelector("source")?.src || "") : "";
      if (audio && audioSrc) {
        C.imageFrameConnected = true;
        C.connectToApp();
        C.lastLongPressedAudioUrl = audioSrc;
        C.selectedMedia = audio;
        C.postToApp({ type: "contextAudio", documentId: C.documentId, audioUrl: audioSrc, title: audio.title || document.title || "Audio" });
        return;
      }
      if (!C.topFrame) return;
      const linkEl = target.closest?.("a[href], [data-href], [role='link'][href], button[formaction]");
      if (linkEl) {
        const rawHref = linkEl.getAttribute("href") || linkEl.getAttribute("data-href") || linkEl.getAttribute("formaction") || "";
        const url = C.resolveHttpHref(rawHref);
        if (url) {
          C.postToApp({
            type: "contextLink",
            url,
            title: (linkEl.getAttribute("title") || "").trim(),
            text: (linkEl.innerText || linkEl.textContent || "").trim().slice(0, 160)
          });
        }
      }
    }, true);

    if (C.webPage) {
      window.addEventListener("load", () => {
        if (!C.siteUseCachedImages) return;
        C.scheduleObserveLoadedImages();
        C.scheduleCacheLookup();
      });
    }

    document.addEventListener("load", (event) => {
      const img = event.target;
      if (img instanceof HTMLImageElement && !C.loadingTranslation.has(img)) {
        C.imageRetryState.delete(img);
        const loadedUrl = img.currentSrc || img.src || "";
        if (loadedUrl) C.transientFailedImageUrls.delete(loadedUrl);
        C.maybeReportContentVisible();
      }
      if (!C.siteUseCachedImages && !C.imageTranslations.size && !C.cachedImages.size && !C.imageOverlays.size) return;
      if (!(img instanceof HTMLImageElement) || C.loadingTranslation.has(img)) return;
      const trackedId = C.getTrackedImageId(img);
      const state = trackedId ? C.imageTranslations.get(trackedId) : null;
      if (state?.dataUrl === img.getAttribute("src")) return;
      const cached = trackedId ? C.cachedImages.get(trackedId) : null;
      if (cached?.dataUrl === img.getAttribute("src")) return;
      const version = (C.imageVersions.get(img) || 0) + 1;
      C.imageVersions.set(img, version);
      C.originalImageBytes.delete(img);
      const source = img.currentSrc || img.src;
      if (C.restoringOriginal.get(img) === source && state?.source === source) state.imageVersion = version;
      C.restoringOriginal.delete(img);
      const overlay = trackedId ? C.imageOverlays.get(trackedId) : null;
      if (overlay && source && source !== overlay.source) {
        overlay.wrapper?.querySelectorAll("[data-mb-overlay]").forEach(node => node.remove());
        C.imageOverlays.delete(trackedId);
      }
      if (state?.canvas && !state.restoringFallback && (source !== state.source || state.imageVersion !== version)) {
        state.restore?.();
        if (trackedId) C.imageTranslations.delete(trackedId);
        C.maybeDisconnectTranslatedSrcGuard();
      }
      if (cached?.canvas && source !== cached.source) {
        cached.restore?.();
        if (trackedId) C.cachedImages.delete(trackedId);
      }
      if (C.siteUseCachedImages) C.scheduleObserveLoadedImages();
    }, true);

    if (/^https?:$/i.test(location.protocol) && !C.isOfflineSnapshotLocation()) {
      document.addEventListener("error", (event) => {
        const img = event.target;
        if (!(img instanceof HTMLImageElement) || C.loadingTranslation.has(img)) return;
        if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
        if (!img.complete || img.naturalWidth > 0) return;
        const rawSrc = img.getAttribute("src");
        if (!rawSrc || C.isPlaceholderImageUrl(rawSrc)) return;
        const resolvedUrl = C.resolveElementUrl(rawSrc, img.baseURI);
        if (!/^https?:\/\//i.test(resolvedUrl) || C.blockedElementUrls.has(resolvedUrl)) return;
        if (C.siteUseCachedImages) {
          C.checkedCacheUrls.delete(resolvedUrl);
          C.scheduleCacheLookup();
        }
        if (C.hasRecentTransientFailure(resolvedUrl)) {
          C.scheduleTransientImageRetry(img, rawSrc, resolvedUrl);
          return;
        }
        let st = C.imageRetryState.get(img);
        if (!st || st.url !== resolvedUrl) {
          st = { url: resolvedUrl, attempts: 0, timer: null, waitingCheckTimer: null, deferredOffline: false };
          C.imageRetryState.set(img, st);
        }
        if (st.waitingCheckTimer || st.timer) return;
        const waitTimer = setTimeout(() => {
          C.activeImageRetryTimers.delete(waitTimer);
          st.waitingCheckTimer = null;
          if (!img.isConnected || img.dataset?.mbAdCollapsed === "1") return;
          if (!img.complete || img.naturalWidth > 0) return;
          if (img.getAttribute("src") !== rawSrc || C.blockedElementUrls.has(resolvedUrl)) return;
          if (C.hasRecentTransientFailure(resolvedUrl)) C.scheduleTransientImageRetry(img, rawSrc, resolvedUrl);
        }, 280);
        st.waitingCheckTimer = waitTimer;
        C.activeImageRetryTimers.add(waitTimer);
      }, true);
    }

    if (C.topFrame) {
      window.addEventListener("touchmove", () => {
        clearTimeout(C.tapTimer);
        C.tapTimer = null;
        C.lastTap = null;
      }, { passive: true, capture: true });
      document.addEventListener("click", (event) => {
        if (!event.isTrusted || event.detail === 0 ||
            event.target.closest?.("a,button,input,textarea,select,label,summary,details,[contenteditable],[role=button],[role=link],[role=tab],[role=menuitem],video,audio,canvas") ||
            !window.getSelection()?.isCollapsed) return;
        const now = performance.now();
        const x = event.clientX;
        const y = event.clientY;
        if (C.lastTap && now - C.lastTap.time <= 420 && Math.hypot(x - C.lastTap.x, y - C.lastTap.y) <= 48) {
          clearTimeout(C.tapTimer);
          C.tapTimer = null;
          C.lastTap = { x, y, time: now };
          return;
        }
        clearTimeout(C.tapTimer);
        C.lastTap = { x, y, time: now };
        C.tapTimer = setTimeout(() => {
          C.tapTimer = null;
          C.lastTap = null;
          C.postToApp({ type: "pageScroll", direction: "tap" });
        }, 260);
      }, { passive: true, capture: true });

      document.querySelectorAll?.('input[type="password"]').forEach(inp => C.revealedPasswordInputs.add(inp));
      document.addEventListener("focusin", (event) => {
        if (event.target?.tagName === "INPUT" && String(event.target.type || "").toLowerCase() === "password") {
          C.revealedPasswordInputs.add(event.target);
        }
        if (C.isEditableInput(event.target) || C.isEditableInput(C.getDeepActiveElement())) {
          C.scheduleEnsureFocusedInputVisible(120);
          setTimeout(C.ensureFocusedInputVisible, 300);
        }
      }, true);
      window.visualViewport?.addEventListener("resize", () => C.scheduleEnsureFocusedInputVisible(80));
      window.addEventListener("resize", () => C.scheduleEnsureFocusedInputVisible(80));

      window.addEventListener("scroll", () => {
        if (!C.offlineScrollActive || C.suppressOfflineScroll) return;
        const curY = Math.round(window.scrollY || 0);
        if (C.lastRestoredScrollAt > 0 && Date.now() - C.lastRestoredScrollAt < 250 && Math.abs(curY - C.lastRestoredScrollY) <= 2) {
          return;
        }
        C.offlineScrollDirty = true;
        if (C.offlineScrollTimer) return;
        C.offlineScrollTimer = setTimeout(() => {
          C.offlineScrollTimer = null;
          C.emitOfflineScroll();
        }, 600);
      }, { passive: true });
    }

    document.addEventListener("submit", (ev) => {
      if (!ev.isTrusted) return;
      const form = ev.target;
      if (!form?.querySelectorAll || !C.isSameOriginHttpsFormAction(form)) return;
      for (const pwd of form.querySelectorAll('input[type="password"]')) {
        if (pwd.value) {
          C.revealedPasswordInputs.add(pwd);
          C.tryEmitCapturedCredentials(pwd);
          break;
        }
      }
    }, true);

    document.addEventListener("click", (ev) => {
      if (!ev.isTrusted) return;
      const btn = ev.target?.closest?.('button[type="submit"], input[type="submit"]');
      if (!btn) return;
      const form = btn.closest("form");
      if (!form || !C.isSameOriginHttpsFormAction(form)) return;
      const pwd = form.querySelector('input[type="password"]');
      if (pwd && pwd.value) {
        C.revealedPasswordInputs.add(pwd);
        setTimeout(() => C.tryEmitCapturedCredentials(pwd), 120);
      }
    }, true);
  }

  Object.assign(C, { installContentListeners });
})();
