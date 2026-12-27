"use strict";

(() => {
  const C = globalThis.__mbContent;

  function hasGuardedImageTranslations() {
    for (const tr of C.imageTranslations.values()) {
      if (tr?.restore && tr.showingTranslated && tr.dataUrl && !tr.canvas && !tr.restoringFallback &&
          (tr.guardRetries || 0) < C.MAX_SRC_GUARD_RETRIES) {
        return true;
      }
    }
    return false;
  }

  function stopTranslatedSrcGuard() {
    if (C.activeImageGuardObserver) {
      try { C.activeImageGuardObserver.disconnect(); } catch (_) {}
      C.activeImageGuardObserver = null;
    }
  }

  function maybeDisconnectTranslatedSrcGuard() {
    if (!hasGuardedImageTranslations()) {
      stopTranslatedSrcGuard();
    }
  }

  function ensureTranslatedSrcGuard() {
    if (!C.pageVisible || C.activeImageGuardObserver || !hasGuardedImageTranslations()) return;
    C.activeImageGuardObserver = new MutationObserver((mutations) => {
      for (const m of mutations) {
        const img = m.target;
        if (!img || img.tagName !== "IMG") continue;
        const trackedId = C.getTrackedImageId(img);
        const tr = trackedId ? C.imageTranslations.get(trackedId) : null;
        if (tr?.restore && tr.showingTranslated && tr.dataUrl && !tr.canvas && !tr.restoringFallback &&
            img.getAttribute("src") !== tr.dataUrl) {
          if (C.restoringOriginal.get(img)) continue;
          const retries = tr.guardRetries || 0;
          if (retries >= C.MAX_SRC_GUARD_RETRIES) continue;
          tr.guardRetries = retries + 1;
          C.loadingTranslation.add(img);
          img.removeAttribute("srcset");
          img.src = tr.dataUrl;
          C.loadingTranslation.delete(img);
        }
      }
      maybeDisconnectTranslatedSrcGuard();
    });
    if (document.body || document.documentElement) {
      C.activeImageGuardObserver.observe(document.body || document.documentElement, {
        subtree: true,
        attributes: true,
        attributeFilter: ["src", "srcset"]
      });
    }
  }

  async function swapImageSrc(imageId, imageUrl, dataUrl, showTranslated, expectedVersion) {
    const img = C.findImageElement(imageId, imageUrl);
    if (!img) return false;
    const key = C.ensureImageId(img);
    let state = C.currentImageTranslation(img);
    if (!showTranslated) {
      if (!state?.restore) return false;
      state.showingTranslated = false;
      state.restore();
      state.restore = null;
      maybeDisconnectTranslatedSrcGuard();
      C.scheduleRepositionImageBadges();
      return true;
    }
    const source = C.sourceImageUrl(img);
    const imageVersion = C.imageVersions.get(img) || 0;
    if (expectedVersion != null && expectedVersion !== imageVersion) {
      return false;
    }
    if (!dataUrl && !state?.dataUrl) return false;
    if (state?.restore && (!dataUrl || state.dataUrl === dataUrl)) {
      state.showingTranslated = true;
      state.guardRetries = 0;
      ensureTranslatedSrcGuard();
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
      guardRetries: 0
    };
    C.imageTranslations.set(key, state);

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
      return await C.drawImageReplacement(img, state);
    }

    const pictureSources = Array.from(img.closest("picture")?.querySelectorAll("source") || []);
    const src = img.getAttribute("src");
    const srcset = img.getAttribute("srcset");
    const sourceSets = pictureSources.map(node => node.getAttribute("srcset"));
    const restore = () => {
      C.restoringOriginal.set(img, state.source);
      pictureSources.forEach((node, i) => C.restoreAttribute(node, "srcset", sourceSets[i]));
      C.restoreAttribute(img, "srcset", srcset);
      C.restoreAttribute(img, "src", src);
    };
    state.restore = restore;
    C.loadingTranslation.add(img);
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
        C.scheduleRepositionImageBadges();
        return true;
      }
    } catch (_) {}
    finally { C.loadingTranslation.delete(img); }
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
    state.imageVersion = C.imageVersions.get(img) || 0;
    const drawn = await C.drawImageReplacement(img, state);
    setTimeout(() => { state.restoringFallback = false; }, 1500);
    return drawn;
  }

  function canLoadDataImageUri() {
    if (C.cachedDataUriImageAllowed !== null) return Promise.resolve(C.cachedDataUriImageAllowed);
    return new Promise((resolve) => {
      const probe = new Image();
      let settled = false;
      const finish = (allowed) => {
        if (settled) return;
        settled = true;
        C.cachedDataUriImageAllowed = allowed;
        resolve(allowed);
      };
      const timer = setTimeout(() => finish(false), 300);
      probe.onload = () => { clearTimeout(timer); finish(true); };
      probe.onerror = () => { clearTimeout(timer); finish(false); };
      probe.src = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";
    });
  }

  async function applyCachedImageSwap(imageId, imageUrl, dataUrl, force) {
    const img = C.findImageElement(imageId, imageUrl);
    if (!img || !dataUrl) return false;
    if (!force && img.tagName === "IMG" && img.naturalWidth > 0) return false;
    const tr = C.currentImageTranslation(img);
    if (tr?.restore) {
      if (!force) return false;
      tr.restore();
      tr.restore = null;
    }
    const key = C.ensureImageId(img);
    const prev = C.currentCachedImage(img);
    if (prev?.restore && prev.dataUrl === dataUrl && !force) return true;
    if (prev?.restore) {
      prev.restore();
      prev.restore = null;
    }
    const source = C.sourceImageUrl(img);
    const state = { source, dataUrl, restore: null, canvas: null };
    C.cachedImages.set(key, state);

    const pictureSources = Array.from(img.closest("picture")?.querySelectorAll("source") || []);
    const src = img.getAttribute("src");
    if (!force && img.tagName === "IMG" && (!src || C.isPlaceholderImageUrl(src))) return false;
    const allowDataUri = await canLoadDataImageUri();
    if (!img.isConnected) return false;
    if (!force && img.tagName === "IMG" && img.naturalWidth > 0) return false;
    if (allowDataUri) {
      const srcset = img.getAttribute("srcset");
      const sourceSets = pictureSources.map(node => node.getAttribute("srcset"));
      const restore = () => {
        C.restoringOriginal.set(img, state.source);
        pictureSources.forEach((node, i) => C.restoreAttribute(node, "srcset", sourceSets[i]));
        C.restoreAttribute(img, "srcset", srcset);
        C.restoreAttribute(img, "src", src);
      };
      C.loadingTranslation.add(img);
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
      finally { C.loadingTranslation.delete(img); }
      if (!img.isConnected || img.getAttribute("src") !== dataUrl) return false;
      restore();
    }
    state.imageVersion = C.imageVersions.get(img) || 0;
    const ok = await C.drawImageReplacement(img, state);
    if (ok && state.canvas) {
      delete state.canvas.dataset.mbImagePreview;
      state.canvas.dataset.mbCachedPreview = key;
    }
    return ok;
  }

  function restoreAllCachedImages() {
    for (const state of C.cachedImages.values()) {
      try { state.restore?.(); } catch (_) {}
    }
    C.cachedImages.clear();
    C.checkedCacheUrls.clear();
  }

  function syncSpaBaseUrlForImageSets() {
    const currentBase = location.href.split("#")[0];
    if (currentBase !== C.lastTrackedBaseUrl) {
      C.resetSpaNavigationCaches(currentBase);
    }
    if (C.observedImageUrls.size >= 200) C.observedImageUrls.clear();
    if (C.checkedCacheUrls.size >= 200) C.checkedCacheUrls.clear();
  }

  function scheduleObserveLoadedImages() {
    syncSpaBaseUrlForImageSets();
    if (!C.topFrame || document.hidden || !/^https?:$/i.test(location.protocol) || C.observedImageUrls.size >= 120) return;
    clearTimeout(C.observeImagesTimer);
    C.observeImagesTimer = setTimeout(() => {
      if (document.hidden) return;
      syncSpaBaseUrlForImageSets();
      const batch = [];
      for (const img of document.querySelectorAll("img")) {
        const src = C.sourceImageUrl(img);
        if (!src || !/^https?:\/\//i.test(src)) continue;
        if (!img.complete || img.naturalWidth < 24 || img.naturalHeight < 24) continue;
        if (C.observedImageUrls.has(src)) continue;
        C.observedImageUrls.add(src);
        batch.push({ imageId: C.ensureImageId(img), url: src });
        if (batch.length >= 40) break;
      }
      if (batch.length) {
        C.postToApp({
          type: "pageImagesObserved",
          documentId: C.documentId,
          documentUrl: location.href,
          images: batch
        });
      }
    }, 900);
  }

  function scheduleCacheLookup() {
    syncSpaBaseUrlForImageSets();
    if (!C.topFrame || document.hidden || !C.siteUseCachedImages || !/^https?:$/i.test(location.protocol)) return;
    clearTimeout(C.lookupCacheTimer);
    C.lookupCacheTimer = setTimeout(() => {
      if (document.hidden) return;
      syncSpaBaseUrlForImageSets();
      const batch = [];
      for (const img of document.querySelectorAll("img")) {
        if (img.naturalWidth > 0) continue;
        const direct = img.currentSrc || img.src;
        if (!direct || C.isPlaceholderImageUrl(direct) || !/^https?:\/\//i.test(direct)) continue;
        if (C.currentCachedImage(img)?.restore || C.currentImageTranslation(img)?.restore) continue;
        if (C.checkedCacheUrls.has(direct)) continue;
        C.checkedCacheUrls.add(direct);
        batch.push({ imageId: C.ensureImageId(img), url: direct });
        if (batch.length >= 40) break;
      }
      if (batch.length) {
        C.postToApp({
          type: "lookupCachedImages",
          documentId: C.documentId,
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
    if (!C.topFrame || !C.siteUseCachedImages || !document.body || C.imageMutationObserver) return;
    C.imageMutationObserver = new MutationObserver((mutations) => {
      if (!C.siteUseCachedImages || !mutationTouchesImages(mutations)) return;
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    });
    C.imageMutationObserver.observe(document.body, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ["src", "srcset"]
    });
  }

  function handleDomReadyForImages() {
    if (!C.siteUseCachedImages) return;
    attachImageMutationObserver();
    scheduleObserveLoadedImages();
    scheduleCacheLookup();
  }

  function startImageObservers() {
    if (!C.topFrame || !C.siteUseCachedImages || !/^https?:$/i.test(location.protocol)) return;
    if (document.body) {
      attachImageMutationObserver();
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    } else if (!C.imageDomReadyListenerAttached) {
      C.imageDomReadyListenerAttached = true;
      document.addEventListener("DOMContentLoaded", handleDomReadyForImages, { once: true });
    }
  }

  function stopImageObservers() {
    clearTimeout(C.observeImagesTimer);
    C.observeImagesTimer = null;
    clearTimeout(C.lookupCacheTimer);
    C.lookupCacheTimer = null;
    if (C.imageMutationObserver) {
      C.imageMutationObserver.disconnect();
      C.imageMutationObserver = null;
    }
  }

  function releaseImageDiscovery() {
    C.pendingImageDiscovery?.images.forEach(img => {
      if (C.translatedWatchSources.get(img.id) === img.src) C.translatedWatchSources.delete(img.id);
    });
    C.pendingImageDiscovery = null;
    C.pendingImageDiscoveryStartedAt = 0;
  }

  Object.assign(C, {
    hasGuardedImageTranslations,
    stopTranslatedSrcGuard,
    maybeDisconnectTranslatedSrcGuard,
    ensureTranslatedSrcGuard,
    swapImageSrc,
    canLoadDataImageUri,
    applyCachedImageSwap,
    restoreAllCachedImages,
    syncSpaBaseUrlForImageSets,
    scheduleObserveLoadedImages,
    scheduleCacheLookup,
    mutationTouchesImages,
    attachImageMutationObserver,
    handleDomReadyForImages,
    startImageObservers,
    stopImageObservers,
    releaseImageDiscovery
  });
})();
