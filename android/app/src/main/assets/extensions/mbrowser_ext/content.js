// MBrowser Content Script: Anti-fingerprint injection, DOM block translation,
// Mode B coordinate image overlays, Mode C / Point-Translate image swapper,
// Audio ASR & Image long-press detection, Agent CSS/DOM patching, and Archive snapshotter.

(function () {
  "use strict";

  const textIds = new WeakMap();
  const originalBlockText = new Map();
  const translatedBlockText = new Map();
  const imageTranslations = new Map();
  const cachedImages = new Map();
  const imageVersions = new WeakMap();
  const loadingTranslation = new WeakSet();
  const restoringOriginal = new WeakMap();
  const originalImageBytes = new Map();
  const imageOverlays = new Map();
  const observedImageUrls = new Set();
  const checkedCacheUrls = new Set();
  const topFrame = window === window.top;
  let siteUseCachedImages = false;
  let observeImagesTimer = null;
  let lookupCacheTimer = null;
  let imageMutationObserver = null;
  let imageDomReadyListenerAttached = false;
  let imageFrameConnected = false;
  let lastLongPressedAudioUrl = "";

  const documentId = Math.random().toString(36).slice(2);
  let nativePort;
  let pageVisible = true;
  function postToApp(data) {
    try { nativePort?.postMessage(data); } catch (_) {}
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
          data = (msg.documentId && msg.documentId !== documentId) ||
            (msg.documentUrl && msg.documentUrl !== location.href)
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
        if (nativePort === port) nativePort = null;
        setTimeout(connectToApp, 500);
      });
    } catch (_) {
      setTimeout(connectToApp, 500);
    }
  }
  connectToApp();
  window.addEventListener("pagehide", () => {
    pageVisible = false;
    stopImageObservers();
    nativePort?.disconnect();
    nativePort = null;
  });
  window.addEventListener("pageshow", () => {
    pageVisible = true;
    connectToApp();
    if (siteUseCachedImages) startImageObservers();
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

  // Inject anti-fingerprinting script & global cosmetic adblock rules at document_start
  if (topFrame) {
    browser.runtime.sendMessage({ type: "getFingerprintScript" }).then((resp) => {
      if (resp && resp.js) {
        const script = document.createElement("script");
        script.textContent = resp.js;
        (document.documentElement || document.head || document.body)?.prepend(script);
        script.remove();
      }
    }).catch(() => {});
    if (/^https?:$/i.test(location.protocol)) {
      browser.runtime.sendMessage({ type: "getCosmeticCss" }).then((resp) => {
        if (resp && resp.css) injectStyleRule("mbrowser-adblock-cosmetic", resp.css);
      }).catch(() => {});
    }
  }

  // Track long-press on images, links, and audio elements
  document.addEventListener("contextmenu", (ev) => {
    const target = ev.target;
    if (!target) return;
    const preview = target.closest?.("[data-mb-image-preview], [data-mb-cached-preview]");
    const img = target.closest?.("img") || (preview && findImageElement(preview.dataset.mbImagePreview || preview.dataset.mbCachedPreview));
    if (img && sourceImageUrl(img)) {
      imageFrameConnected = true;
      connectToApp();
      const id = ensureImageId(img);
      const translation = currentImageTranslation(img);
      const cached = currentCachedImage(img);
      const parentLink = img.closest?.("a[href]");
      const linkUrl = resolveHttpHref(parentLink?.getAttribute("href"));
      postToApp({
        type: "contextImage",
        imageId: id,
        imageUrl: sourceImageUrl(img),
        displayedUrl: img.currentSrc || img.src,
        documentId,
        documentUrl: location.href,
        alt: img.alt || "",
        linkUrl,
        hasCachedTranslation: Boolean(translation?.dataUrl),
        showingTranslated: Boolean(translation?.restore),
        usingCachedImage: Boolean(cached?.restore)
      });
      return;
    }
    if (!topFrame) return;
    const audio = target.closest ? target.closest("audio, video") : null;
    if (audio && (audio.currentSrc || audio.src)) {
      lastLongPressedAudioUrl = audio.currentSrc || audio.src;
      postToApp({
        type: "contextAudio",
        audioUrl: lastLongPressedAudioUrl,
        title: audio.title || document.title || "Audio"
      });
      return;
    }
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

  function ensureImageId(img) {
    if (!img.dataset.mbImgId) {
      img.dataset.mbImgId = "img-" + Math.random().toString(36).slice(2, 10);
    }
    return img.dataset.mbImgId;
  }

  function extractTextBlocks() {
    const blocks = [];
    if (!document.body) return blocks;
    const exclusions = "script, style, noscript, svg, textarea, [contenteditable], [data-mb-overlay], [aria-hidden='true'], [hidden]";
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    const visibility = new WeakMap();
    for (let node = walker.nextNode(); node && blocks.length < 800; node = walker.nextNode()) {
      const parent = node.parentElement;
      const raw = node.nodeValue;
      if (!parent || !/\p{L}/u.test(raw)) continue;
      if (!visibility.has(parent)) {
        visibility.set(parent, !parent.closest(exclusions) && parent.getClientRects().length > 0 &&
          getComputedStyle(parent).visibility === "visible");
      }
      if (!visibility.get(parent)) continue;
      let id = textIds.get(node);
      if (id === undefined) {
        id = "blk-" + originalBlockText.size;
        textIds.set(node, id);
        originalBlockText.set(id, { node, raw });
      } else {
        updateOriginalText(id);
      }
      blocks.push({ id, text: originalBlockText.get(id).raw.trim() });
    }
    return blocks;
  }

  function updateOriginalText(id) {
    const original = originalBlockText.get(id);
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
      const text = item.translatedText?.trim();
      if (original.node.isConnected && text && item.sourceText === original.raw.trim()) {
        const translated = original.raw.match(/^\s*/)[0] + text + original.raw.match(/\s*$/)[0];
        translatedBlockText.set(item.id, translated);
        original.node.nodeValue = translated;
        applied++;
      }
    }
    return applied;
  }

  async function showTranslationVersion(showOriginal) {
    let changed = 0;
    for (const [id, translated] of translatedBlockText.entries()) {
      const { node, raw } = updateOriginalText(id);
      if (node.isConnected && translatedBlockText.has(id)) {
        node.nodeValue = showOriginal ? raw : translated;
        changed++;
      }
    }
    document.querySelectorAll("[data-mb-overlay]").forEach(el => { el.hidden = showOriginal; });
    await Promise.all([...imageTranslations.keys()].map(id => swapImageSrc(id, null, null, !showOriginal)));
    return changed;
  }

  function applyImageOverlays(results) {
    for (const item of results || []) {
      const img = document.querySelector(`[data-mb-img-id="${CSS.escape(item.imageId)}"]`);
      if (!img) continue;
      let wrapper = img.parentElement;
      if (!wrapper || !wrapper.dataset.mbImgWrapper) {
        wrapper = document.createElement("div");
        wrapper.dataset.mbImgWrapper = "1";
        wrapper.style.position = "relative";
        wrapper.style.display = "inline-block";
        wrapper.style.maxWidth = "100%";
        img.parentNode.insertBefore(wrapper, img);
        wrapper.appendChild(img);
      }
      wrapper.querySelectorAll("[data-mb-overlay]").forEach((n) => n.remove());
      imageOverlays.set(item.imageId, item.blocks || []);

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
        box.style.fontSize = "11px";
        box.style.lineHeight = "1.25";
        box.style.padding = "3px 5px";
        box.style.borderRadius = "4px";
        box.style.boxSizing = "border-box";
        box.style.pointerEvents = "none";
        box.textContent = blk.translatedText;
        wrapper.appendChild(box);
      }
    }
  }

  function findImageElement(imageId, imageUrl) {
    if (imageId) {
      const byId = document.querySelector(`[data-mb-img-id="${CSS.escape(imageId)}"]`);
      if (byId) return byId;
    }
    if (imageUrl) {
      for (const img of document.querySelectorAll("img")) {
        if (img.currentSrc === imageUrl || img.src === imageUrl || currentImageTranslation(img)?.source === imageUrl) {
          ensureImageId(img);
          return img;
        }
      }
    }
    return null;
  }

  function currentImageTranslation(img) {
    const state = imageTranslations.get(img.dataset.mbImgId);
    if (!state) return null;
    if (state.canvas?.isConnected || (state.restore && img.getAttribute("src") === state.dataUrl)) return state;
    if ((img.currentSrc || img.src) === state.source && (imageVersions.get(img) || 0) === state.imageVersion) return state;
    return null;
  }

  function currentCachedImage(img) {
    const state = cachedImages.get(img?.dataset?.mbImgId);
    if (!state) return null;
    if (state.canvas?.isConnected || (state.restore && img.getAttribute("src") === state.dataUrl)) return state;
    if ((img.currentSrc || img.src) === state.source) return state;
    return null;
  }

  function sourceImageUrl(img) {
    return currentImageTranslation(img)?.source || currentCachedImage(img)?.source || img.currentSrc || img.src;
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
      const anchor = img.closest("picture") || img;
      const style = getComputedStyle(img);
      const bounds = img.getBoundingClientRect();
      if (!anchor.isConnected || !bounds.width || !bounds.height ||
          (img.currentSrc || img.src) !== state.source) {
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
      canvas.style.width = style.width;
      canvas.style.height = style.height;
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
        canvas.remove();
        anchor.style.setProperty("display", display, priority);
        state.canvas = null;
      };
      return true;
    } catch (_) {
      return false;
    }
  }

  async function swapImageSrc(imageId, imageUrl, dataUrl, showTranslated, expectedVersion) {
    const img = findImageElement(imageId, imageUrl);
    if (!img) return false;
    const key = ensureImageId(img);
    let state = currentImageTranslation(img);
    if (!showTranslated) {
      if (!state?.restore) return false;
      state.restore();
      state.restore = null;
      return true;
    }
    const source = sourceImageUrl(img);
    const imageVersion = imageVersions.get(img) || 0;
    if (expectedVersion != null && expectedVersion !== imageVersion) return false;
    if (!dataUrl && !state?.dataUrl) return false;
    if (state?.restore && (!dataUrl || state.dataUrl === dataUrl)) return true;
    if (state?.restore) {
      state.restore();
      state.restore = null;
    }
    state = { source, imageVersion, dataUrl: dataUrl || state.dataUrl, restore: null, canvas: null };
    imageTranslations.set(key, state);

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
    loadingTranslation.add(img);
    try {
      pictureSources.forEach(node => node.removeAttribute("srcset"));
      img.removeAttribute("srcset");
      img.src = state.dataUrl;
      await img.decode();
      if (img.isConnected && img.getAttribute("src") === state.dataUrl) {
        state.restore = restore;
        return true;
      }
    } catch (_) {}
    finally { loadingTranslation.delete(img); }
    // A site can deny data: images. Restore the original source before rendering decoded pixels.
    if (!img.isConnected || img.getAttribute("src") !== state.dataUrl) return false;
    const restoreLoad = new Promise(resolve => {
      const timer = setTimeout(resolve, 500);
      img.addEventListener("load", () => { clearTimeout(timer); resolve(); }, { once: true });
    });
    restore();
    if (img.currentSrc !== source) await restoreLoad;
    state.imageVersion = imageVersions.get(img) || 0;
    return await drawImageReplacement(img, state);
  }

  async function applyCachedImageSwap(imageId, imageUrl, dataUrl, force) {
    const img = findImageElement(imageId, imageUrl);
    if (!img || !dataUrl) return false;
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

  function scheduleObserveLoadedImages() {
    if (!topFrame || document.hidden || !/^https?:$/i.test(location.protocol) || observedImageUrls.size >= 120) return;
    clearTimeout(observeImagesTimer);
    observeImagesTimer = setTimeout(() => {
      if (document.hidden) return;
      const batch = [];
      for (const img of document.querySelectorAll("img")) {
        const src = sourceImageUrl(img);
        if (!src || !/^https?:\/\//i.test(src)) continue;
        if (img.naturalWidth < 24 || img.naturalHeight < 24) continue;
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
    if (!topFrame || document.hidden || !siteUseCachedImages || !/^https?:$/i.test(location.protocol)) return;
    clearTimeout(lookupCacheTimer);
    lookupCacheTimer = setTimeout(() => {
      if (document.hidden) return;
      const batch = [];
      for (const img of document.querySelectorAll("img")) {
        const src = sourceImageUrl(img);
        if (!src || !/^https?:\/\//i.test(src)) continue;
        if (currentCachedImage(img)?.restore || currentImageTranslation(img)?.restore) continue;
        if (checkedCacheUrls.has(src)) continue;
        checkedCacheUrls.add(src);
        batch.push({ imageId: ensureImageId(img), url: src });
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

  if (topFrame && /^https?:$/i.test(location.protocol)) {
    browser.runtime.sendMessage({ type: "getSiteCacheConfig", url: location.href, host: location.hostname }).then((resp) => {
      siteUseCachedImages = Boolean(resp && resp.enabled);
      if (siteUseCachedImages) startImageObservers();
    }).catch(() => {});
    window.addEventListener("load", () => {
      if (!siteUseCachedImages) return;
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    });
  }

  document.addEventListener("load", (event) => {
    if (!siteUseCachedImages && !imageTranslations.size && !cachedImages.size) return;
    const img = event.target;
    if (!(img instanceof HTMLImageElement) || loadingTranslation.has(img)) return;
    const state = imageTranslations.get(img.dataset.mbImgId);
    if (state?.dataUrl === img.getAttribute("src")) return;
    const cached = cachedImages.get(img.dataset.mbImgId);
    if (cached?.dataUrl === img.getAttribute("src")) return;
    const version = (imageVersions.get(img) || 0) + 1;
    imageVersions.set(img, version);
    originalImageBytes.delete(img);
    const source = img.currentSrc || img.src;
    if (restoringOriginal.get(img) === source && state?.source === source) state.imageVersion = version;
    restoringOriginal.delete(img);
    if (state?.canvas && (source !== state.source || state.imageVersion !== version)) {
      state.restore?.();
      imageTranslations.delete(img.dataset.mbImgId);
    }
    if (siteUseCachedImages) {
      scheduleObserveLoadedImages();
      scheduleCacheLookup();
    }
  }, true);

  function fetchImageResource(url, XMLHttpRequestClass, timeout, useCookies) {
    return new Promise(resolve => {
      const request = new XMLHttpRequestClass();
      request.open("GET", url);
      request.responseType = "blob";
      request.timeout = timeout;
      request.withCredentials = useCookies;
      const limit = 12 * 1024 * 1024;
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

  async function fetchImageBase64(imageId, imageUrl, bypassCache) {
    const img = findImageElement(imageId, imageUrl);
    const targetUrl = (img && sourceImageUrl(img)) || imageUrl;
    const imageVersion = img ? imageVersions.get(img) || 0 : null;
    const info = {
      imageId: img ? ensureImageId(img) : "",
      sourceUrl: targetUrl || "",
      documentId,
      documentUrl: location.href,
      imageVersion,
      referrerPolicy: img?.referrerPolicy || Array.from(document.querySelectorAll('meta[name="referrer"]')).at(-1)?.content || ""
    };
    const saved = bypassCache ? null : originalImageBytes.get(img);
    if (saved && saved.url === targetUrl && saved.version === imageVersion) return { ...info, ...saved.result };
    const rememberResult = (dataUrl, mimeType) => {
      const result = { dataUrl, mimeType };
      if (img && dataUrl.length <= 1024 * 1024) {
        originalImageBytes.set(img, { url: targetUrl, version: imageVersion, result });
        if (originalImageBytes.size > 8) originalImageBytes.delete(originalImageBytes.keys().next().value);
      }
      return { ...info, ...result };
    };

    if (targetUrl?.startsWith("data:image/")) return rememberResult(targetUrl, targetUrl.slice(5).split(/[;,]/, 1)[0]);
    if (targetUrl) {
      let pageXHR;
      try { pageXHR = typeof content !== "undefined" ? content.XMLHttpRequest : null; } catch (_) {}
      // Try the browser document's cookies and referrer before the privileged cross-origin request.
      const fromPage = pageXHR && await fetchImageResource(targetUrl, pageXHR, 2300, true);
      const blob = fromPage || await fetchImageResource(targetUrl, XMLHttpRequest, 3400, true);
      if (blob) {
        const dataUrl = await blobAsDataUrl(blob);
        if (dataUrl) return rememberResult(dataUrl, blob.type);
      }
    }
    if (!bypassCache && img && targetUrl === (img.currentSrc || img.src) && img.naturalWidth && img.naturalHeight) {
      try {
        const scale = Math.min(1, 2048 / Math.max(img.naturalWidth, img.naturalHeight));
        const canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
        canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
        canvas.getContext("2d").drawImage(img, 0, 0, canvas.width, canvas.height);
        return rememberResult(canvas.toDataURL("image/png"), "image/png");
      } catch (_) {}
    }
    return info;
  }

  function extractPageImages() {
    const imgs = [];
    document.querySelectorAll("img").forEach((img) => {
      const src = sourceImageUrl(img);
      if (!src || img.naturalWidth < 32 || img.naturalHeight < 32) return;
      const id = ensureImageId(img);
      imgs.push({
        id,
        src,
        alt: img.alt || "",
        width: img.naturalWidth,
        height: img.naturalHeight
      });
    });
    return imgs;
  }

  const offlinePolicy = "default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:; media-src data:; base-uri 'none'; form-action 'none'";

  function fetchArchiveResource(url, text) {
    return new Promise((resolve) => {
      // Firefox MV2 gives content-script XHR access to permitted cross-origin resources.
      const request = new XMLHttpRequest();
      request.open("GET", url);
      request.responseType = text ? "text" : "blob";
      request.timeout = 6500;
      request.withCredentials = new URL(url).origin === location.origin;
      request.onprogress = (event) => {
        if (event.loaded > 4 * 1024 * 1024) request.abort();
      };
      request.onload = () => resolve(request.status >= 200 && request.status < 300
        ? { data: request.response, url: request.responseURL || url }
        : null);
      request.onerror = request.ontimeout = request.onabort = () => resolve(null);
      request.send();
    }).catch(() => null);
  }

  function blobAsDataUrl(blob) {
    return new Promise(resolve => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result || ""));
      reader.onerror = () => resolve("");
      reader.readAsDataURL(blob);
    });
  }

  async function captureFullSnapshot(includeAssets) {
    const clone = document.documentElement.cloneNode(true);
    const assets = new Map();
    const styles = new Map();
    const queue = [];
    const deadline = Date.now() + 15000;
    let active = 0;
    let bytes = 0;
    let skipped = 0;

    function nextRequest() {
      while (active < 8 && queue.length) {
        const { url, text, resolve } = queue.shift();
        if (Date.now() >= deadline) {
          resolve(null);
          continue;
        }
        active++;
        fetchArchiveResource(url, text).then(resolve).finally(() => {
          active--;
          nextRequest();
        });
      }
    }

    function loadResource(url, text) {
      return new Promise(resolve => {
        queue.push({ url, text, resolve });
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

    async function inlineAsset(value, base) {
      const url = resolveResource(value, base);
      if (!url || !includeAssets) return "";
      if (url.startsWith("data:")) return url;
      if (!assets.has(url)) {
        if (assets.size >= 220) {
          skipped++;
          return "";
        }
        assets.set(url, (async () => {
          const response = await loadResource(url, false);
          const blob = response?.data;
          if (!blob?.size || bytes + blob.size > 20 * 1024 * 1024 ||
              !/^(image\/|font\/|application\/(font|x-font|vnd\.ms-fontobject|octet-stream))/.test(blob.type)) {
            skipped++;
            return "";
          }
          bytes += blob.size;
          return blobAsDataUrl(blob);
        })());
      }
      return assets.get(url);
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
      css = css.replace(/@import\s+(?:url\(\s*(?:"([^"]*)"|'([^']*)'|([^\s)]+))\s*\)|"([^"]*)"|'([^']*)')\s*([^;]*);/gi,
        (_, a, b, c, d, e, conditions) => {
          const url = resolveResource(a || b || c || d || e, base);
          const token = `/* mbrowser import ${imports.length} */`;
          imports.push({ url, conditions });
          return token;
        });
      const rewritten = await replaceAsync(css, /url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*?))\s*\)/gi, async (match) => {
        const value = (match[1] || match[2] || match[3] || "").trim();
        if (value.startsWith("#")) return match[0];
        const data = value ? await inlineAsset(value, base) : "";
        return `url("${data}")`;
      });
      return replaceAsync(rewritten, /\/\* mbrowser import (\d+) \*\//g, async (match) => {
        const { url, conditions } = imports[Number(match[1])];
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
        styles.set(url, loadResource(url, true).then(response => {
          if (!response) skipped++;
          return response;
        }));
      }
      return styles.get(url);
    }

    const work = [];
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
      if (tag === "input" && ["password", "hidden"].includes(src.type)) el.removeAttribute("value");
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
      } else if (tag === "img" || tag === "image") {
        const attr = tag === "img" ? "src" : (el.hasAttribute("href") ? "href" : "xlink:href");
        const value = tag === "img" ? src.currentSrc || src.getAttribute("src") || src.getAttribute("data-src")
          : src.getAttribute(attr);
        el.removeAttribute(attr);
        el.removeAttribute("srcset");
        el.removeAttribute("loading");
        if (value) work.push(inlineAsset(value, document.baseURI).then(data => { if (data) el.setAttribute(attr, data); }));
      } else if (tag === "source") {
        el.remove();
      } else if (tag === "video" && src.poster) {
        el.removeAttribute("src");
        el.removeAttribute("poster");
        work.push(inlineAsset(src.poster, document.baseURI).then(data => { if (data) el.setAttribute("poster", data); }));
      } else if (tag === "a" || tag === "area") {
        const href = src.getAttribute("href");
        if (href && !href.startsWith("#")) {
          const url = resolveResource(href, document.baseURI);
          if (/^https?:/.test(url)) el.setAttribute("href", url); else el.removeAttribute("href");
        }
        el.removeAttribute("target");
      }
    }
    await Promise.all(work);
    const head = clone.querySelector("head");
    const policy = document.createElement("meta");
    policy.httpEquiv = "Content-Security-Policy";
    policy.content = offlinePolicy;
    const charset = document.createElement("meta");
    charset.setAttribute("charset", "utf-8");
    head.prepend(charset, policy);
    return {
      url: location.href,
      title: document.title,
      htmlSnapshot: "<!doctype html>" + clone.outerHTML,
      excerpt: (document.body?.innerText || "").trim().slice(0, 20000),
      skippedResources: skipped,
      stateJson: JSON.stringify({ scrollX: window.scrollX, scrollY: window.scrollY, formatVersion: 2 })
    };
  }

  function extractReaderArticle() {
    const root = document.querySelector("article, main, [role='main']") || document.body;
    const rawBlocks = [];
    const seen = new Set();
    if (root) {
      const nodes = root.querySelectorAll("h1, h2, h3, h4, p, li, blockquote, pre");
      for (const el of nodes) {
        if (el.closest("nav, header, footer, aside, script, style, noscript, [aria-hidden='true']")) continue;
        const text = (el.innerText || "").trim();
        if (text.length < 10 || seen.has(text)) continue;
        seen.add(text);
        rawBlocks.push(text);
        if (rawBlocks.length >= 200) break;
      }
      if (rawBlocks.length < 2) {
        const split = (root.innerText || "")
          .split(/\n{2,}/)
          .map((s) => s.trim())
          .filter((s) => s.length >= 16 && !seen.has(s));
        for (const p of split.slice(0, 200)) rawBlocks.push(p);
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
    const root = document.querySelector("article, main, [role='main']") || document.body;
    if (!root) return { url: location.href, htmlSnapshot: "" };
    const page = document.implementation.createHTMLDocument(document.title);
    const viewport = page.createElement("meta");
    viewport.name = "viewport";
    viewport.content = "width=device-width, initial-scale=1";
    page.head.append(viewport);
    const heading = page.createElement("h1");
    heading.textContent = document.title;
    page.body.append(heading);
    const article = page.createElement("article");
    page.body.append(article);
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    let characters = 0;
    let count = 0;
    for (let node = walker.nextNode(); node && count < 1400 && characters < 28000; node = walker.nextNode()) {
      count++;
      const el = node.parentElement;
      const text = node.nodeValue.trim();
      if (!text || !el || el.closest("nav, script, style, noscript, template, [hidden], [aria-hidden='true']")) continue;
      const paragraph = page.createElement("p");
      paragraph.textContent = text.slice(0, 28000 - characters);
      characters += paragraph.textContent.length;
      article.append(paragraph);
    }
    return { url: location.href, htmlSnapshot: characters ? "<!doctype html>" + page.documentElement.outerHTML : "" };
  }

  let lastScrollY = window.scrollY || 0;
  let scrollAccum = 0;
  let touchStartY = null;
  let draggingPage = false;
  let lastScrollDirection = null;
  let queuedScroll = null;
  let scrollNotification = null;

  function notifyWhenScrollSettles() {
    clearTimeout(scrollNotification);
    if (draggingPage || !queuedScroll) return;
    scrollNotification = setTimeout(() => {
      const { direction, scrollY } = queuedScroll;
      queuedScroll = null;
      if (lastScrollDirection === direction) return;
      lastScrollDirection = direction;
      postToApp({ type: "pageScroll", direction, scrollY });
    }, 90);
  }

  function publishScroll(direction, scrollY) {
    queuedScroll = { direction, scrollY };
    notifyWhenScrollSettles();
  }

  if (topFrame) window.addEventListener("touchstart", (ev) => {
    draggingPage = true;
    lastScrollDirection = null;
    scrollAccum = 0;
    queuedScroll = null;
    clearTimeout(scrollNotification);
    touchStartY = ev.touches && ev.touches[0] ? ev.touches[0].clientY : null;
  }, { passive: true });

  function finishScrollGesture() {
    draggingPage = false;
    touchStartY = null;
    notifyWhenScrollSettles();
  }

  if (topFrame) window.addEventListener("touchend", finishScrollGesture, { passive: true });
  if (topFrame) window.addEventListener("touchcancel", finishScrollGesture, { passive: true });
  if (topFrame) window.addEventListener("touchmove", (ev) => {
    if ((window.scrollY || 0) <= 16 && touchStartY != null && ev.touches && ev.touches[0]) {
      if (ev.touches[0].clientY - touchStartY >= 24) {
        touchStartY = null;
        publishScroll("up", 0);
      }
    }
  }, { passive: true });
  if (topFrame) window.addEventListener("scroll", () => {
    const y = window.scrollY || 0;
    const delta = y - lastScrollY;
    lastScrollY = y;
    if (y <= 12) {
      scrollAccum = 0;
      publishScroll("top", y);
      return;
    }
    if (delta === 0) return;
    if (queuedScroll) notifyWhenScrollSettles();
    scrollAccum = Math.sign(delta) === Math.sign(scrollAccum) ? scrollAccum + delta : delta;
    if (scrollAccum >= 40) {
      scrollAccum = 0;
      publishScroll("down", y);
    } else if (scrollAccum <= -24) {
      scrollAccum = 0;
      publishScroll("up", y);
    }
  }, { passive: true });

  function applyAgentPatch(css, bannerText) {
    let styleEl = document.getElementById("mbrowser-agent-style");
    if (css) {
      if (!styleEl) {
        styleEl = document.createElement("style");
        styleEl.id = "mbrowser-agent-style";
        document.head.appendChild(styleEl);
      }
      styleEl.textContent = css;
    } else if (styleEl) {
      styleEl.remove();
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
    } else if (bannerEl) {
      bannerEl.remove();
    }
  }

  function autofillCredentials(username, password) {
    const pwdInput = document.querySelector('input[type="password"]');
    if (!pwdInput) return false;
    const form = pwdInput.form || document;
    const userInput = form.querySelector('input[type="email"], input[type="text"], input[name*="user"], input[name*="login"]');
    if (userInput) {
      userInput.value = username;
      userInput.dispatchEvent(new Event("input", { bubbles: true }));
    }
    pwdInput.value = password;
    pwdInput.dispatchEvent(new Event("input", { bubbles: true }));
    return true;
  }

  async function handleTabCommand(msg) {
    if (!topFrame && !["fetchImageBase64", "swapImageSrc"].includes(msg.command)) return { ok: false };
    if (["extractTextBlocks", "captureSnapshot", "extractReader"].includes(msg.command) &&
        document.readyState === "loading") {
      await new Promise(resolve => document.addEventListener("DOMContentLoaded", resolve, { once: true }));
    }
    switch (msg.command) {
      case "extractTextBlocks":
        return { documentId, url: location.href, blocks: extractTextBlocks(), images: msg.includeImages ? extractPageImages() : [] };
      case "applyTextTranslations":
        return { ok: true, appliedCount: applyTextTranslations(msg.items) };
      case "restoreOriginalText":
        return { ok: true, restoredCount: await showTranslationVersion(true) };
      case "showTranslatedText":
        return { ok: true, appliedCount: await showTranslationVersion(false) };
      case "applyImageOverlays":
        applyImageOverlays(msg.results);
        return { ok: true };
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
        return await fetchImageBase64(msg.imageId, msg.imageUrl, Boolean(msg.bypassCache));
      case "captureSnapshot":
        return await captureFullSnapshot(msg.includeAssets === true);
      case "captureCacheSnapshot":
        return await captureCacheSnapshot();
      case "extractReader":
        return extractReaderArticle();
      case "applyAgentPatch":
        applyAgentPatch(msg.css || "", msg.banner || "");
        return { ok: true };
      case "applyCosmeticCss":
        injectStyleRule("mbrowser-adblock-site-cosmetic", msg.css || "");
        return { ok: true };
      case "autofill":
        return { ok: autofillCredentials(msg.username || "", msg.password || "") };
      case "getSelection":
        return { text: String(window.getSelection() || "").trim() };
      default:
        return { ok: false };
    }
  }

})();
