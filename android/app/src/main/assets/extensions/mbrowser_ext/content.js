// MBrowser Content Script: entrypoint, command dispatcher, and document_start bootstrap.
"use strict";

(() => {
  const C = globalThis.__mbContent;

  async function handleTabCommand(msg) {
    if (msg.command === "dubbing") return await C.dubbingCommand(msg);
    if (!C.topFrame && !["fetchImageBase64", "swapImageSrc", "updateImageTranslationBadges"].includes(msg.command)) {
      return { ok: false };
    }
    if (["extractTextBlocks", "captureSnapshot", "extractReader", "extractAgentContext", "offlineAgentSnapshot"].includes(msg.command) &&
        document.readyState === "loading") {
      await new Promise(resolve => document.addEventListener("DOMContentLoaded", resolve, { once: true }));
    }
    switch (msg.command) {
      case "bindPrivateTab":
        return browser.runtime.sendMessage({ type: "bindPrivateTab", policyId: msg.policyId });
      case "extractTextBlocks":
        return {
          documentId: C.documentId,
          url: location.href,
          language: document.documentElement?.lang || "",
          blocks: C.extractTextBlocks(Boolean(msg.includeFrames), Boolean(msg.visibleTextOnly)),
          images: msg.includeImages ? C.extractPageImages(Boolean(msg.visibleImagesOnly)) : []
        };
      case "applyTextTranslations":
        return { ok: true, appliedCount: C.applyTextTranslations(msg.items) };
      case "restoreOriginalText":
        if (msg.clearBadges) C.clearAllImageBadges();
        return { ok: true, restoredCount: await C.showTranslationVersion(true) };
      case "showTranslatedText":
        return { ok: true, appliedCount: await C.showTranslationVersion(false) };
      case "applyImageOverlays":
        return { ok: true, appliedCount: C.applyImageOverlays(msg.results) };
      case "updateImageTranslationBadges":
        C.updateImageTranslationBadges(msg.updates, Boolean(msg.clearAll));
        return { ok: true };
      case "setActiveImageTranslationWatch":
        C.setActiveImageTranslationWatch(Boolean(msg.enabled), msg.visibleOnly, msg.initialImages);
        return { ok: true };
      case "watchTextTranslation":
        C.watchTextTranslation(Boolean(msg.enabled), msg.initial);
        return { ok: true };
      case "ackTranslationDiscovery": {
        const failedSet = new Set(Array.isArray(msg.failedImageIds) ? msg.failedImageIds.filter(Boolean) : []);
        const failedBlocks = Array.isArray(msg.failedBlockIds) ? msg.failedBlockIds.filter(Boolean) : [];
        const isSkipped = Boolean(msg.skipped);
        if (failedSet.size > 0) {
          const now = Date.now();
          for (const failedId of failedSet) {
            const prevSrc = C.translatedWatchSources.get(failedId);
            C.translatedWatchSources.delete(failedId);
            if (!isSkipped && prevSrc) {
              const failKey = `${failedId}::${prevSrc}`;
              const prev = C.imageWatchFailures.get(failKey);
              C.imageWatchFailures.set(failKey, {
                count: (prev?.count || 0) + 1,
                nextRetryAt: now + 2500
              });
            }
          }
        }
        if (C.pendingTextDiscovery?.reportId === msg.reportId) {
          if (isSkipped) {
            C.releaseTextDiscovery();
          } else {
            for (const blockId of failedBlocks) {
              if (!C.translatedBlockText.has(blockId)) C.watchedText.delete(blockId);
            }
            C.pendingTextDiscovery = null;
            C.scheduleDiscoveredText();
          }
        } else if (failedBlocks.length > 0) {
          for (const blockId of failedBlocks) {
            if (!C.translatedBlockText.has(blockId)) C.watchedText.delete(blockId);
          }
        }
        if (C.pendingImageDiscovery?.reportId === msg.reportId) {
          C.pendingImageDiscovery = null;
          C.pendingImageDiscoveryStartedAt = 0;
          C.scheduleDiscoveredImagesReport(failedSet.size > 0 ? 500 : 120);
        }
        return { ok: true };
      }
      case "swapImageSrc":
        return { ok: await C.swapImageSrc(msg.imageId, msg.imageUrl, msg.dataUrl, msg.showTranslated, msg.imageVersion) };
      case "applyCachedImages": {
        let appliedCount = 0;
        for (const item of msg.items || []) {
          if (await C.applyCachedImageSwap(item.imageId, item.imageUrl, item.dataUrl, Boolean(item.force))) appliedCount++;
        }
        return { ok: appliedCount > 0, appliedCount };
      }
      case "setSiteCachedImagesMode":
        C.siteUseCachedImages = Boolean(msg.enabled);
        if (C.siteUseCachedImages) {
          C.checkedCacheUrls.clear();
          C.startImageObservers();
        } else {
          C.stopImageObservers();
          C.restoreAllCachedImages();
        }
        return { ok: true };
      case "fetchImageBase64":
        return await C.fetchImageBase64(msg.imageId, msg.imageUrl, Boolean(msg.bypassCache), Boolean(msg.offlineOnly));
      case "readCachedImage":
        if (msg.documentId !== C.documentId) return null;
        return await C.readCachedImage(msg.imageUrl, 768 * 1024);
      case "captureSnapshot":
        return await C.captureFullSnapshot(msg.includeAssets === true, msg.operationId, msg.extractImagesSeparately === true);
      case "captureCacheSnapshot":
        return await C.captureCacheSnapshot();
      case "extractReader":
        return C.extractReaderArticle();
      case "extractAgentContext": {
        const { text, url } = C.extractReaderArticle(18_000);
        return {
          text: C.redactAgentSecrets(text),
          url,
          domSummary: msg.includeDom ? C.redactAgentSecrets(C.extractDomSummary()) : ""
        };
      }
      case "extractDomSummary":
        return { url: location.href, domSummary: C.extractDomSummary() };
      case "offlineAgentSnapshot":
        return C.offlineAgentSnapshot();
      case "offlineAgentDomAction":
        return C.offlineAgentDomAction(msg);
      case "applyAgentPatch":
        C.applyAgentPatch(msg.css || "", msg.banner || "", msg.domOpsJson || "");
        return { ok: true };
      case "undoAgentPatch":
        C.undoAgentPatch();
        return { ok: true };
      case "applyPluginPatch": {
        if (msg.css || msg.banner || msg.domOpsJson) {
          C.applyAgentPatch(msg.css || "", msg.banner || "", msg.domOpsJson || "");
        }
        if (msg.allowJs === true && !C.isOfflineSnapshotLocation() && typeof msg.js === "string" && msg.js.trim()) {
          try {
            if (window.wrappedJSObject && typeof window.wrappedJSObject.eval === "function") {
              window.wrappedJSObject.eval(msg.js);
            }
          } catch (_) {}
        }
        return { ok: true };
      }
      case "undoPluginPatch":
        C.undoAgentPatch();
        return { ok: true };
      case "setPageFrozen":
        C.setPageFrozen(Boolean(msg.frozen));
        return { ok: true };
      case "trackOfflineScroll":
        C.offlineScrollActive = Boolean(msg.enabled);
        if (!C.offlineScrollActive) {
          C.offlineScrollDirty = false;
          if (C.offlineScrollTimer) {
            clearTimeout(C.offlineScrollTimer);
            C.offlineScrollTimer = null;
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
          C.suppressOfflineScroll = true;
          try {
            window.scrollTo(0, targetY);
          } finally {
            C.suppressOfflineScroll = false;
          }
          C.lastRestoredScrollY = Math.round(window.scrollY || targetY);
          C.lastRestoredScrollAt = Date.now();
        }
        return { ok: true };
      }
      case "replaceSelectedText":
        return { ok: C.replaceSelectedText(msg.id || "", msg.translatedText || "") };
      case "restoreSelectedText":
        return { ok: C.restoreSelectedText(msg.id || "") };
      case "fetchMediaBase64":
        return await C.fetchMediaBase64(msg.url || "");
      case "applyCosmeticCss":
        C.injectStyleRule("mbrowser-adblock-site-cosmetic", msg.css || "");
        C.recomputeAdblockCosmeticActive();
        C.reconcileCollapsedAdWrappers();
        if (C.adblockCosmeticActive) {
          C.sweepCosmeticAdWrappers();
          C.ensureAdCollapseObserver();
        } else if (!C.blockedElementUrls.size && !C.collapsedAdWrappers.size) {
          C.stopAdCollapseObserver();
        }
        return { ok: true };
      case "applyCosmeticResources": {
        if (msg.documentUrl) {
          const expectedBase = String(msg.documentUrl).split("#")[0];
          const currentBase = String(location.href).split("#")[0];
          if (expectedBase !== currentBase) return { ok: false, error: "document_changed" };
        }
        if (typeof msg.css === "string") {
          C.injectStyleRule("mbrowser-adblock-site-cosmetic", msg.css);
        }
        if (Array.isArray(msg.siteSelectors)) {
          C.activeSiteCosmeticSelectors = msg.siteSelectors
            .filter(s => typeof s === "string" && s.trim().length > 0)
            .slice(0, 120);
          C.structuralAdSelectors = C.activeSiteCosmeticSelectors.some(s => /[:+~]/.test(s));
        }
        if (typeof msg.script === "string" && msg.script.trim()) {
          C.injectPageScriptlet(msg.script);
        }
        C.recomputeAdblockCosmeticActive();
        C.reconcileCollapsedAdWrappers();
        if (C.adblockCosmeticActive) {
          C.sweepCosmeticAdWrappers();
          C.ensureAdCollapseObserver();
        } else if (!C.blockedElementUrls.size && !C.collapsedAdWrappers.size) {
          C.stopAdCollapseObserver();
        }
        return { ok: true };
      }
      case "setPageZoom":
        return { ok: C.applyPageZoom(msg.zoomPercent) };
      case "autofill":
        return { ok: C.autofillCredentials(msg.username || "", msg.password || "", msg.expectedHost || "") };
      case "getSelection":
        return { text: String(window.getSelection() || "").trim() };
      case "ensureFocusedInputVisible":
        return { ok: C.ensureFocusedInputVisible() };
      case "trimMemory":
        C.pruneDetachedState(Boolean(msg.aggressive));
        return { ok: true };
      case "networkRestored":
        C.triggerTransientImageRecoveryWave();
        return { ok: true };
      default:
        return { ok: false };
    }
  }

  C.handleTabCommand = handleTabCommand;
  C.connectToApp();
  C.startMemoryPruneTicker();
  C.installContentListeners();

  // One startup message per document. Subframes do not need CSS, zoom or image cache settings.
  const startupMessage = C.webPage
    ? { type: "getDocumentConfig", url: location.href, fingerprintApplied: Boolean(window.__mbFpApplied) }
    : { type: C.isOfflineSnapshotLocation() || window.__mbFpApplied ? "getUiLang" : "getFingerprintScript" };
  browser.runtime.sendMessage(startupMessage).then((resp) => {
    if (!resp) return;
    if (typeof resp.uiLang === "string" && resp.uiLang) C.extUiLang = resp.uiLang;
    if (resp.js && !window.__mbFpApplied && !C.isOfflineSnapshotLocation()) {
      C.applyFingerprintScript(resp.js);
    }
    if (!C.webPage) return;
    if (resp.css) {
      C.injectStyleRule("mbrowser-adblock-cosmetic", resp.css);
      C.adblockCosmeticActive = true;
      C.sweepCosmeticAdWrappers();
      C.ensureAdCollapseObserver();
    }
    if (typeof resp.zoomPercent === "number" && resp.zoomPercent !== 100) C.applyPageZoom(resp.zoomPercent);
    C.siteUseCachedImages = Boolean(resp.enabled);
    if (C.siteUseCachedImages) C.startImageObservers();
  }).catch(error => console.warn("MBrowser document setup failed", error.name));
})();
