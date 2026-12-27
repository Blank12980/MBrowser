"use strict";

(() => {
  const C = globalThis.__mbContent;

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
      const dataUrl = await C.blobAsDataUrl(new Blob(chunks, { type: mime }));
      return { documentId: C.documentId, sourceUrl: imageUrl, dataUrl, expiresAt };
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
            signal: AbortSignal.timeout(2000)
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
        signal: AbortSignal.timeout(1500)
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
          signal: AbortSignal.timeout(4000)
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
    const img = C.findImageElement(imageId, imageUrl);
    let targetUrl = (img && C.sourceImageUrl(img)) || imageUrl;
    if (targetUrl?.startsWith("inline-img://") && img) {
      targetUrl = C.sourceImageUrl(img);
    }
    const compactSource = C.compactImageSrcForIpc(img, targetUrl || "");
    const imageVersion = img ? C.imageVersions.get(img) || 0 : null;
    const info = {
      imageId: img ? C.ensureImageId(img) : "",
      sourceUrl: compactSource || "",
      documentId: C.documentId,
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
    const saved = bypassCache ? null : C.originalImageBytes.get(img);
    if (saved && (saved.url === targetUrl || saved.url === compactSource) && saved.version === imageVersion) {
      return { ...info, ...saved.result };
    }
    const rememberResult = (dataUrl, mimeType) => {
      const result = { dataUrl, mimeType };
      if (img && dataUrl.length <= 2 * 1024 * 1024) {
        C.originalImageBytes.set(img, { url: compactSource || targetUrl, version: imageVersion, result });
        while (C.originalImageBytes.size > 4) {
          C.originalImageBytes.delete(C.originalImageBytes.keys().next().value);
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
        const dataUrl = await C.blobAsDataUrl(cachedBlob);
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
        const dataUrl = await C.blobAsDataUrl(blob);
        if (dataUrl) return rememberResult(dataUrl, blob.type);
      }
    }
    return info;
  }

  function isElementVisibleForTranslation(el) {
    if (!el || C.isVisuallyHiddenElement(el)) return false;
    const rect = C.getElementRectInTopViewport(el);
    if (!rect) return false;
    if (rect.width === 0 && rect.height === 0 && (!el.naturalWidth || !el.naturalHeight)) {
      if (el.tagName === "IMG" && (!el.complete || Boolean(C.resolveImageCandidateUrl(el)))) {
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

    for (const img of C.queryElementsDeep("img", document, [], true)) {
      if (!isElementVisibleForTranslation(img)) continue;
      const rect = C.getElementRectInTopViewport(img);
      if (!rect || rect.clippedOut) continue;
      const inView = rect.visBottom >= 0 && rect.visTop <= vh;
      const nearView = rect.visBottom >= -vh && rect.visTop <= vh * 2;
      if (visibleOnly && !nearView) continue;
      const id = C.ensureImageId(img);
      const src = C.compactImageSrcForIpc(img, C.sourceImageUrl(img));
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

    for (const canvas of C.queryElementsDeep("canvas", document, [], true)) {
      if (canvas.dataset.mbImagePreview || !isElementVisibleForTranslation(canvas)) continue;
      const rect = C.getElementRectInTopViewport(canvas);
      if (!rect || rect.clippedOut || rect.width < 160 || rect.height < 160 || canvas.width < 160 || canvas.height < 160) continue;
      const inView = rect.visBottom >= 0 && rect.visTop <= vh;
      const nearView = rect.visBottom >= -vh && rect.visTop <= vh * 2;
      if (visibleOnly && !nearView) continue;
      const id = C.ensureImageId(canvas);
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

    const candidates = C.queryElementsDeep("svg, [style], div, section, figure, a", document, [], true).slice(0, 6000);
    for (const el of candidates) {
      if (el.matches("img, canvas, [data-mb-img-wrapper], [data-mb-overlay], [data-mb-img-badges], [data-mb-img-badge]") || el.closest("[data-mb-overlay], [data-mb-img-badges]")) continue;
      if (C.isVisuallyHiddenElement(el)) continue;
      const rect = C.getElementRectInTopViewport(el);
      if (!rect || rect.clippedOut || rect.visTop > vh * 2 || rect.visBottom < -vh || rect.width < 100 || rect.height < 65) continue;
      const rawSrc = C.sourceImageUrl(el);
      const src = C.compactImageSrcForIpc(el, rawSrc);
      if (!src) continue;
      const id = C.ensureImageId(el);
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
    if (!C.activeImageTranslationWatch || !C.topFrame || !C.nativePort) return;
    if (C.pendingImageDiscovery) {
      if (C.pendingImageDiscoveryStartedAt > 0 && Date.now() - C.pendingImageDiscoveryStartedAt > 60000) {
        C.releaseImageDiscovery();
      } else {
        return;
      }
    }
    if (C.activeImageTranslationWatchTimer !== null) return;
    C.activeImageTranslationWatchTimer = setTimeout(() => {
      C.activeImageTranslationWatchTimer = null;
      if (!C.activeImageTranslationWatch || C.pendingImageDiscovery || !C.nativePort) return;
      const now = Date.now();
      let hasCoolingFailure = false;
      const fresh = extractPageImages(C.translateVisibleImages).filter(img => {
        if (C.translatedWatchSources.get(img.id) === img.src) return false;
        const failKey = `${img.id}::${img.src}`;
        const failInfo = C.imageWatchFailures.get(failKey);
        if (failInfo) {
          if (failInfo.count >= 3) return false;
          if (now < failInfo.nextRetryAt) {
            hasCoolingFailure = true;
            return false;
          }
        }
        const el = C.findImageElement(img.id, img.src);
        const overlay = C.imageOverlays.get(img.id);
        if (overlay && overlay.source !== img.src) {
          overlay.wrapper.querySelectorAll("[data-mb-overlay]").forEach(node => node.remove());
          C.imageOverlays.delete(img.id);
        }
        if (el && (C.currentImageTranslation(el)?.restore || overlay?.source === img.src)) {
          C.translatedWatchSources.set(img.id, img.src);
          return false;
        }
        return true;
      }).slice(0, 24);
      if (fresh.length) {
        fresh.forEach(img => C.translatedWatchSources.set(img.id, img.src));
        const reportId = String(++C.discoverySequence);
        C.pendingImageDiscovery = { reportId, images: fresh };
        C.pendingImageDiscoveryStartedAt = Date.now();
        C.postToApp({
          type: "pageImagesDiscovered",
          documentId: C.documentId,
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
    if (C.activeImageTranslationWatch && ev.target?.tagName === "IMG") {
      const id = C.getTrackedImageId(ev.target);
      if (id) {
        for (const key of Array.from(C.imageWatchFailures.keys())) {
          if (key.startsWith(`${id}::`)) C.imageWatchFailures.delete(key);
        }
      }
      scheduleDiscoveredImagesReport(200);
    }
  }

  function onActiveImageWatchMutation(mutations) {
    if (Array.isArray(mutations) && mutations.length > 0 && mutations.every(m => {
      const target = m.target?.nodeType === 1 ? m.target : m.target?.parentElement;
      return Boolean(target?.closest?.("[data-mb-img-badges], [data-mb-overlay]"));
    })) {
      return;
    }
    scheduleDiscoveredImagesReport();
  }

  function setActiveImageTranslationWatch(enabled, visibleOnly, initialImages) {
    C.activeImageTranslationWatch = Boolean(enabled);
    if (!enabled) {
      clearTimeout(C.activeImageTranslationWatchTimer);
      C.activeImageTranslationWatchTimer = null;
      C.activeImageTranslationObserver?.disconnect();
      C.activeImageTranslationObserver = null;
      C.releaseImageDiscovery();
      C.imageWatchFailures.clear();
      window.removeEventListener("scroll", scheduleDiscoveredImagesReport);
      document.removeEventListener("scroll", scheduleDiscoveredImagesReport, true);
      document.removeEventListener("load", onWatchedImageLoad, true);
      return;
    }
    C.translateVisibleImages = Boolean(visibleOnly);
    if (Array.isArray(initialImages)) {
      C.releaseImageDiscovery();
      C.translatedWatchSources.clear();
      C.imageWatchFailures.clear();
      initialImages.forEach(img => {
        if (img?.id && img?.src) C.translatedWatchSources.set(img.id, img.src);
      });
    }
    if (!C.activeImageTranslationObserver && (document.body || document.documentElement)) {
      C.activeImageTranslationObserver = new MutationObserver(onActiveImageWatchMutation);
      C.activeImageTranslationObserver.observe(document.body || document.documentElement, {
        childList: true,
        subtree: true,
        attributes: true,
        attributeFilter: C.IMAGE_WATCH_ATTRS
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

  Object.assign(C, {
    fetchImageResource,
    exportCanvasAspectPreserving,
    readCachedImage,
    readBrowserCachedImageBlob,
    fetchImageBase64,
    isElementVisibleForTranslation,
    extractPageImages,
    scheduleDiscoveredImagesReport,
    onWatchedImageLoad,
    onActiveImageWatchMutation,
    setActiveImageTranslationWatch
  });
})();
