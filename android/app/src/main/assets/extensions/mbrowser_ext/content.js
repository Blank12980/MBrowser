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
  const translatedWatchSources = new Map();
  let activeImageTranslationWatch = false;
  let translateVisibleImages = false;
  let activeImageTranslationWatchTimer = null;
  let activeImageTranslationObserver = null;
  let activeImageGuardObserver = null;
  let textTranslationObserver = null;
  let textTranslationTimer = null;
  const watchedText = new Map();
  let discoverySequence = 0;
  let pendingTextDiscovery = null;
  let pendingImageDiscovery = null;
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
        if (nativePort === port) {
          nativePort = null;
          releaseTextDiscovery();
          releaseImageDiscovery();
        }
        setTimeout(connectToApp, 500);
      });
      scheduleDiscoveredText();
      scheduleDiscoveredImagesReport();
    } catch (_) {
      setTimeout(connectToApp, 500);
    }
  }
  connectToApp();
  window.addEventListener("pagehide", () => {
    pageVisible = false;
    stopImageObservers();
    releaseTextDiscovery();
    releaseImageDiscovery();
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

  // Inject anti-fingerprinting script in all frames & global cosmetic adblock rules at document_start
  browser.runtime.sendMessage({ type: "getFingerprintScript" }).then((resp) => {
    if (resp && resp.js) {
      let injected = false;
      try {
        if (window.wrappedJSObject && typeof window.wrappedJSObject.eval === "function") {
          window.wrappedJSObject.eval(resp.js);
          injected = true;
        }
      } catch (_) {}
      if (!injected) {
        const script = document.createElement("script");
        const nonceEl = document.querySelector("script[nonce]");
        if (nonceEl?.nonce) script.nonce = nonceEl.nonce;
        script.textContent = resp.js;
        (document.documentElement || document.head || document.body)?.prepend(script);
        script.remove();
      }
    }
  }).catch(() => {});
  if (topFrame && /^https?:$/i.test(location.protocol)) {
    browser.runtime.sendMessage({ type: "getCosmeticCss" }).then((resp) => {
      if (resp && resp.css) injectStyleRule("mbrowser-adblock-cosmetic", resp.css);
    }).catch(() => {});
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
    const audio = target.closest ? target.closest("audio, video") : null;
    const audioSrc = audio ? (audio.currentSrc || audio.src || audio.querySelector("source")?.src || "") : "";
    if (audio && audioSrc) {
      lastLongPressedAudioUrl = audioSrc;
      postToApp({
        type: "contextAudio",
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

  function ensureImageId(img) {
    if (!img.dataset.mbImgId) {
      img.dataset.mbImgId = "img-" + Math.random().toString(36).slice(2, 10);
    }
    return img.dataset.mbImgId;
  }

  function extractTextBlocks(includeFrames = false, visibleOnly = false) {
    const blocks = [];
    const roots = [document];
    if (includeFrames) {
      for (const frame of queryElementsDeep("iframe", document, [], true)) {
        try { if (frame.contentDocument?.body) roots.push(frame.contentDocument); } catch (_) {}
      }
    }
    const exclusions = "script, style, noscript, svg, textarea, pre, code, kbd, samp, [translate=no], [contenteditable], [data-mb-overlay], [aria-hidden='true'], [hidden]";
    const visibility = new WeakMap();
    for (const root of roots) {
      if (!root.body) continue;
      const walker = root.createTreeWalker(root.body, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node && blocks.length < 800; node = walker.nextNode()) {
      const parent = node.parentElement;
      const raw = node.nodeValue;
      if (!parent || !/\p{L}/u.test(raw)) continue;
      if (!visibility.has(parent)) {
        visibility.set(parent, !parent.closest(exclusions) && parent.getClientRects().length > 0 &&
          root.defaultView.getComputedStyle(parent).visibility === "visible");
      }
      if (!visibility.get(parent)) continue;
      if (visibleOnly) {
        const rect = parent.getBoundingClientRect();
        const height = root.defaultView.innerHeight || 800;
        if (rect.bottom < 0 || rect.top > height) continue;
      }
      let id = textIds.get(node);
      if (id === undefined) {
        id = "blk-" + originalBlockText.size;
        textIds.set(node, id);
        originalBlockText.set(id, { node, raw });
      } else {
        updateOriginalText(id);
      }
        blocks.push({
          id, text: originalBlockText.get(id).raw.trim(),
          language: parent.closest("[lang]")?.getAttribute("lang") || root.documentElement.lang || ""
        });
      }
    }
    return blocks;
  }

  function scheduleDiscoveredText() {
    if (!textTranslationObserver || pendingTextDiscovery || textTranslationTimer !== null || !nativePort) return;
    textTranslationTimer = setTimeout(() => {
      textTranslationTimer = null;
      if (!textTranslationObserver || pendingTextDiscovery || !nativePort) return;
      const blocks = extractTextBlocks(true, true).filter(item => watchedText.get(item.id) !== item.text).slice(0, 32);
      if (!blocks.length) return;
      blocks.forEach(item => watchedText.set(item.id, item.text));
      const reportId = String(++discoverySequence);
      pendingTextDiscovery = { reportId, blocks };
      postToApp({ type: "pageTextDiscovered", documentId, documentUrl: location.href, blocks, reportId });
    }, 500);
  }

  function watchTextTranslation(enabled, initial) {
    if (!enabled) {
      clearTimeout(textTranslationTimer);
      textTranslationTimer = null;
      textTranslationObserver?.disconnect();
      textTranslationObserver = null;
      window.removeEventListener("scroll", scheduleDiscoveredText);
      releaseTextDiscovery();
      return;
    }
    if (Array.isArray(initial)) {
      releaseTextDiscovery();
      watchedText.clear();
      initial.forEach(item => watchedText.set(item.id, item.text));
    }
    if (!textTranslationObserver) {
      textTranslationObserver = new MutationObserver(scheduleDiscoveredText);
      textTranslationObserver.observe(document.documentElement, { childList: true, subtree: true, characterData: true });
      window.addEventListener("scroll", scheduleDiscoveredText, { passive: true });
    }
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
    queryElementsDeep("[data-mb-overlay]", document, [], true).forEach(el => { el.hidden = showOriginal; });
    await Promise.all([...imageTranslations.keys()].map(id => swapImageSrc(id, null, null, !showOriginal)));
    return changed;
  }

  function applyImageOverlays(results) {
    let applied = 0;
    for (const item of results || []) {
      const target = findImageElement(item.imageId, item.imageUrl);
      if (!target) continue;
      if (item.imageVersion != null && (imageVersions.get(target) || 0) !== item.imageVersion) continue;
      if (item.imageUrl && resolveImageCandidateUrl(target) !== item.imageUrl) continue;
      const anchor = target.closest?.("picture") || target;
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
      imageOverlays.set(item.imageId, { source: resolveImageCandidateUrl(target), wrapper });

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
      applied++;
    }
    return applied;
  }

  function queryElementsDeep(selector, root = document, out = [], includeFrames = false) {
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

  function pickFirstUrlFromSrcset(srcset) {
    if (!srcset) return "";
    const parts = srcset.split(",").map(s => s.trim()).filter(Boolean);
    if (!parts.length) return "";
    const last = parts[parts.length - 1].split(/\s+/)[0];
    return last || parts[0].split(/\s+/)[0] || "";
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
    const direct = img.currentSrc || img.src;
    if (direct && !isPlaceholderImageUrl(direct) && (img.naturalWidth > 2 || !img.dataset?.src)) {
      return direct;
    }
    const lazyAttrs = [
      "data-src", "data-original", "data-lazy-src", "data-url", "data-echo",
      "data-hi-res-src", "data-actualsrc", "data-ks-lazyload"
    ];
    for (const attr of lazyAttrs) {
      const val = img.getAttribute(attr);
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
      const byId = queryElementsDeep(`[data-mb-img-id="${CSS.escape(imageId)}"]`, document, [], true)[0];
      if (byId) return byId;
    }
    if (imageUrl) {
      for (const img of queryElementsDeep("img, canvas")) {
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
    const state = imageTranslations.get(img.dataset.mbImgId);
    if (!state) return null;
    if (state.canvas?.isConnected || (state.restore && (img.getAttribute("src") === state.dataUrl ||
        (state.background && resolveImageCandidateUrl(img) === state.dataUrl)))) return state;
    if (resolveImageCandidateUrl(img) === state.source && (imageVersions.get(img) || 0) === state.imageVersion) return state;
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
        canvas.remove();
        anchor.style.setProperty("display", display, priority);
        state.canvas = null;
      };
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
        const tr = imageTranslations.get(img.dataset?.mbImgId);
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
      return true;
    }
    const source = sourceImageUrl(img);
    const imageVersion = imageVersions.get(img) || 0;
    if (expectedVersion != null && expectedVersion !== imageVersion && source !== imageUrl) {
      // Allow swap if canonical URL matches even if responsive srcset upgraded imageVersion
      if (!source || !imageUrl || source !== imageUrl) return false;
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
      showingTranslated: true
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
    loadingTranslation.add(img);
    try {
      ensureTranslatedSrcGuard();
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
    if (targetUrl && /^https?:/i.test(targetUrl)) {
      let pageXHR;
      try { pageXHR = typeof content !== "undefined" ? content.XMLHttpRequest : null; } catch (_) {}
      // Try the browser document's cookies and referrer before the privileged cross-origin request.
      const fromPage = pageXHR && await fetchImageResource(targetUrl, pageXHR, 8000, true);
      const blob = fromPage || await fetchImageResource(targetUrl, XMLHttpRequest, 12000, true);
      if (blob) {
        const dataUrl = await blobAsDataUrl(blob);
        if (dataUrl) return rememberResult(dataUrl, blob.type);
      }
    }
    if (!bypassCache && img && img.tagName === "IMG" && targetUrl === (img.currentSrc || img.src) && img.naturalWidth && img.naturalHeight) {
      try {
        return rememberResult(exportCanvasAspectPreserving(img, img.naturalWidth, img.naturalHeight), "image/png");
      } catch (_) {}
    }
    return info;
  }

  function isElementVisibleForTranslation(el) {
    const cs = getComputedStyle(el);
    if (cs.display === "none" || cs.visibility === "hidden" || cs.opacity === "0") return false;
    const rect = el.getBoundingClientRect();
    if (rect.width === 0 && rect.height === 0 && (!el.naturalWidth || !el.naturalHeight)) return false;
    return true;
  }

  function extractPageImages(visibleOnly = false) {
    const imgs = [];
    const seenIds = new Set();
    const vh = window.innerHeight || 800;

    for (const img of queryElementsDeep("img", document, [], visibleOnly)) {
      if (!isElementVisibleForTranslation(img)) continue;
      const rect = img.getBoundingClientRect();
      const inView = rect.bottom >= 0 && rect.top <= vh;
      if (visibleOnly && !inView) continue;
      if (img.loading === "lazy") img.loading = "eager";
      const src = sourceImageUrl(img);
      if (!src) continue;
      const natW = img.naturalWidth || Math.round(rect.width);
      const natH = img.naturalHeight || Math.round(rect.height);
      const maxDim = Math.max(natW, natH);
      const area = natW * natH;
      // Skip tiny decorative icons/avatars unless image hasn't finished sizing yet (data-src lazy panel)
      if ((natW > 0 && natH > 0) && (maxDim < 96 || area < 10000)) continue;
      const id = ensureImageId(img);
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      imgs.push({
        id,
        src,
        alt: img.alt || "",
        width: natW,
        height: natH,
        _sortPriority: inView ? 0 : 1,
        _top: rect.top + window.scrollY
      });
    }

    for (const canvas of queryElementsDeep("canvas", document, [], visibleOnly)) {
      if (canvas.dataset.mbImagePreview || !isElementVisibleForTranslation(canvas)) continue;
      const rect = canvas.getBoundingClientRect();
      if (rect.width < 160 || rect.height < 160 || canvas.width < 160 || canvas.height < 160) continue;
      const id = ensureImageId(canvas);
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      const inView = rect.bottom >= 0 && rect.top <= vh;
      if (visibleOnly && !inView) continue;
      imgs.push({
        id,
        src: "canvas://" + id,
        alt: canvas.getAttribute("aria-label") || "",
        width: canvas.width,
        height: canvas.height,
        _sortPriority: inView ? 0 : 1,
        _top: rect.top + window.scrollY
      });
    }

    if (visibleOnly) {
      const candidates = queryElementsDeep("svg, [style], div, section, figure, a", document, [], true).slice(0, 6000);
      for (const el of candidates) {
        if (el.matches("img, canvas, [data-mb-img-wrapper], [data-mb-overlay]") || el.closest("[data-mb-overlay]")) continue;
        const rect = el.getBoundingClientRect();
        if (rect.top > vh || rect.bottom < 0 || rect.width < 100 || rect.height < 65) continue;
        const src = sourceImageUrl(el);
        if (!src) continue;
        const id = ensureImageId(el);
        if (seenIds.has(id)) continue;
        seenIds.add(id);
        imgs.push({
          id, src, kind: el.localName === "svg" ? "svg" : "background",
          alt: el.getAttribute("aria-label") || "", width: rect.width, height: rect.height,
          _sortPriority: 0, _top: rect.top + window.scrollY
        });
      }
    }

    imgs.sort((a, b) => (a._sortPriority - b._sortPriority) || (a._top - b._top));
    return imgs.map(({ _sortPriority, _top, ...rest }) => rest);
  }

  function scheduleDiscoveredImagesReport() {
    if (!activeImageTranslationWatch || !topFrame || pendingImageDiscovery || activeImageTranslationWatchTimer !== null || !nativePort) return;
    activeImageTranslationWatchTimer = setTimeout(() => {
      activeImageTranslationWatchTimer = null;
      if (!activeImageTranslationWatch || pendingImageDiscovery || !nativePort) return;
      const fresh = extractPageImages(translateVisibleImages).filter(img => {
        if (translatedWatchSources.get(img.id) === img.src) return false;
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
      }).slice(0, 40);
      if (fresh.length) {
        fresh.forEach(img => translatedWatchSources.set(img.id, img.src));
        const reportId = String(++discoverySequence);
        pendingImageDiscovery = { reportId, images: fresh };
        postToApp({
          type: "pageImagesDiscovered",
          documentId,
          documentUrl: location.href,
          images: fresh,
          reportId
        });
      }
    }, 450);
  }

  function onWatchedImageLoad(ev) {
    if (activeImageTranslationWatch && ev.target?.tagName === "IMG") {
      scheduleDiscoveredImagesReport();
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
      window.removeEventListener("scroll", scheduleDiscoveredImagesReport);
      document.removeEventListener("load", onWatchedImageLoad, true);
      return;
    }
    translateVisibleImages = Boolean(visibleOnly);
    if (Array.isArray(initialImages)) {
      releaseImageDiscovery();
      translatedWatchSources.clear();
    }
    if (translateVisibleImages) {
      initialImages?.forEach(img => translatedWatchSources.set(img.id, img.src));
    } else {
      extractPageImages().forEach(img => translatedWatchSources.set(img.id, img.src));
    }
    if (!activeImageTranslationObserver && (document.body || document.documentElement)) {
      activeImageTranslationObserver = new MutationObserver(() => scheduleDiscoveredImagesReport());
      activeImageTranslationObserver.observe(document.body || document.documentElement, {
        childList: true,
        subtree: true,
        attributes: true,
        attributeFilter: ["src", "data-src", "srcset", "style", "class"]
      });
    }
    window.addEventListener("scroll", scheduleDiscoveredImagesReport, { passive: true });
    document.removeEventListener("load", onWatchedImageLoad, true);
    document.addEventListener("load", onWatchedImageLoad, true);
    if (translateVisibleImages) scheduleDiscoveredImagesReport();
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

  async function captureFullSnapshot(includeAssets, operationId, extractImagesSeparately = false) {
    const clone = document.documentElement.cloneNode(true);
    const assets = new Map();
    const extractedImages = [];
    const extractedByUrl = new Map();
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

    async function blobToRawBase64(blob) {
      const dataUrl = await blobAsDataUrl(blob);
      const comma = dataUrl.indexOf(",");
      return comma >= 0 ? dataUrl.slice(comma + 1) : "";
    }

    async function inlineAsset(value, base, asSeparateImage = false) {
      const url = resolveResource(value, base);
      if (!url || !includeAssets) return "";
      if (asSeparateImage && extractImagesSeparately) {
        if (extractedByUrl.has(url)) return extractedByUrl.get(url);
        if (extractedImages.length >= 160) {
          skipped++;
          return "";
        }
        const promise = (async () => {
          let b64 = "";
          if (url.startsWith("data:")) {
            const idx = url.indexOf(";base64,");
            if (idx > 0) b64 = url.slice(idx + 8);
          } else {
            const response = await loadResource(url, false);
            const blob = response?.data;
            if (!blob?.size || bytes + blob.size > 24 * 1024 * 1024 || !/^image\//.test(blob.type)) {
              skipped++;
              return "";
            }
            bytes += blob.size;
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
        if (value) work.push(inlineAsset(value, document.baseURI, tag === "img").then(data => { if (data) el.setAttribute(attr, data); }));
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
      if (t === "password" || t === "hidden") return;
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
      stateJson: JSON.stringify({
        scrollX: window.scrollX,
        scrollY: window.scrollY,
        formatVersion: 3,
        formValues,
        canvasCount: document.querySelectorAll("canvas").length
      })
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
    if (!document.body) return { url: location.href, htmlSnapshot: "" };
    const snap = await captureFullSnapshot(false, null, false);
    const html = (snap?.htmlSnapshot || "").trim();
    if (html.length > 0 && html.length <= 260_000) {
      return { url: location.href, htmlSnapshot: html };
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
    }, { passive: true, capture: true });
    document.addEventListener("click", (event) => {
      if (!event.isTrusted || event.detail === 0 ||
          event.target.closest?.("a,button,input,textarea,select,label,summary,details,[contenteditable],[role=button],[role=link],[role=tab],[role=menuitem],video,audio,canvas") ||
          !window.getSelection()?.isCollapsed) return;
      const now = performance.now();
      const x = event.clientX;
      const y = event.clientY;
      if (lastTap && now - lastTap.time <= 260 && Math.hypot(x - lastTap.x, y - lastTap.y) <= 32) {
        clearTimeout(tapTimer);
        tapTimer = null;
        lastTap = null;
        postToApp({ type: "pageScroll", direction: "doubleTap" });
        return;
      }
      clearTimeout(tapTimer);
      lastTap = { x, y, time: now };
      tapTimer = setTimeout(() => {
        tapTimer = null;
        lastTap = null;
        postToApp({ type: "pageScroll", direction: "tap" });
      }, 220);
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

  let offlineScrollActive = location.protocol === "file:";
  let offlineScrollTimer = null;
  function emitOfflineScroll() {
    if (!offlineScrollActive || !topFrame) return;
    const doc = document.documentElement;
    const maxScroll = Math.max(1, (doc?.scrollHeight || document.body?.scrollHeight || 1) - window.innerHeight);
    const scrollY = Math.max(0, Math.round(window.scrollY || 0));
    const scrollPct = Math.max(0, Math.min(100, Math.round((scrollY / maxScroll) * 100)));
    postToApp({ type: "offlineScroll", scrollPct, scrollY });
  }
  if (topFrame) {
    window.addEventListener("scroll", () => {
      if (!offlineScrollActive) return;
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
    if (!pwdInput || !/^https?:$/i.test(location.protocol)) return;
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

  let pwdCaptureDebounce = null;
  document.addEventListener("change", (ev) => {
    const target = ev.target;
    if (target?.matches?.('input[type="password"]') && target.value) {
      clearTimeout(pwdCaptureDebounce);
      pwdCaptureDebounce = setTimeout(() => tryEmitCapturedCredentials(target), 350);
    }
  }, true);

  document.addEventListener("click", (ev) => {
    const btn = ev.target?.closest?.('button, input[type="submit"], [role="button"]');
    if (!btn) return;
    const scope = btn.closest("form") || document;
    const pwd = scope.querySelector('input[type="password"]');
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

  let agentUndoSnapshots = [];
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

  function applyAgentPatch(css, bannerText, domOpsJson, jsCode) {
    undoAgentPatch();
    let styleEl = document.getElementById("mbrowser-agent-style");
    if (css) {
      if (!styleEl) {
        styleEl = document.createElement("style");
        styleEl.id = "mbrowser-agent-style";
        (document.head || document.documentElement).appendChild(styleEl);
      }
      styleEl.textContent = css;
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
                el.style.cssText += ";" + String(op.value || "");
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

    if (jsCode && String(jsCode).trim()) {
      try {
        const targetWin = window.wrappedJSObject || window;
        if (typeof targetWin.eval === "function") {
          targetWin.eval(String(jsCode));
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
    const nodes = root.querySelectorAll("header, nav, main, article, section, aside, footer, h1, h2, h3, form, button, [id], [class]");
    const seen = new Set();
    for (const el of nodes) {
      if (parts.join("\n").length > 14000) break;
      if (el.closest("script, style, svg")) continue;
      const d = describe(el);
      const txt = (el.innerText || "").replace(/\s+/g, " ").trim().slice(0, 60);
      const line = txt ? `${d} "${txt}"` : d;
      if (!seen.has(line)) {
        seen.add(line);
        parts.push(line);
      }
    }
    return parts.join("\n").slice(0, 16000);
  }

  function replaceSelectedText(id, translatedText) {
    const sel = window.getSelection();
    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) return false;
    const range = sel.getRangeAt(0);
    const orig = sel.toString();
    if (!orig.trim()) return false;
    const span = document.createElement("span");
    span.dataset.mbrowserPtId = String(id);
    span.dataset.mbrowserPtOrig = orig;
    span.textContent = String(translatedText || orig);
    range.deleteContents();
    range.insertNode(span);
    sel.removeAllRanges();
    return true;
  }

  function restoreSelectedText(id) {
    const span = document.querySelector(`[data-mbrowser-pt-id="${CSS.escape(String(id))}"]`);
    if (!span) return false;
    const orig = span.dataset.mbrowserPtOrig || "";
    span.replaceWith(document.createTextNode(orig));
    return true;
  }

  async function fetchMediaBase64(url) {
    try {
      const resp = await fetch(url, { credentials: "include" });
      if (!resp.ok) return { ok: false, error: `HTTP ${resp.status}` };
      const blob = await resp.blob();
      if (!blob || !blob.size || blob.size > 25 * 1024 * 1024) {
        return { ok: false, error: "Размер аудио превышает лимит 25 МБ" };
      }
      const dataUrl = await blobAsDataUrl(blob);
      const comma = dataUrl.indexOf(",");
      if (comma < 0) return { ok: false, error: "Не удалось прочитать аудио" };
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

  function autofillCredentials(username, password) {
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
    if (!topFrame && !["fetchImageBase64", "swapImageSrc"].includes(msg.command)) return { ok: false };
    if (["extractTextBlocks", "captureSnapshot", "extractReader"].includes(msg.command) &&
        document.readyState === "loading") {
      await new Promise(resolve => document.addEventListener("DOMContentLoaded", resolve, { once: true }));
    }
    switch (msg.command) {
      case "extractTextBlocks":
        return {
          documentId, url: location.href, language: document.documentElement?.lang || "",
          blocks: extractTextBlocks(Boolean(msg.includeFrames), Boolean(msg.visibleTextOnly)),
          images: msg.includeImages ? extractPageImages(Boolean(msg.visibleImagesOnly)) : [],
        };
      case "applyTextTranslations":
        return { ok: true, appliedCount: applyTextTranslations(msg.items) };
      case "restoreOriginalText":
        return { ok: true, restoredCount: await showTranslationVersion(true) };
      case "showTranslatedText":
        return { ok: true, appliedCount: await showTranslationVersion(false) };
      case "applyImageOverlays":
        return { ok: true, appliedCount: applyImageOverlays(msg.results) };
      case "setActiveImageTranslationWatch":
        setActiveImageTranslationWatch(Boolean(msg.enabled), msg.visibleOnly, msg.initialImages);
        return { ok: true };
      case "watchTextTranslation":
        watchTextTranslation(Boolean(msg.enabled), msg.initial);
        return { ok: true };
      case "ackTranslationDiscovery":
        if (pendingTextDiscovery?.reportId === msg.reportId) {
          pendingTextDiscovery = null;
          scheduleDiscoveredText();
        }
        if (pendingImageDiscovery?.reportId === msg.reportId) {
          pendingImageDiscovery = null;
          scheduleDiscoveredImagesReport();
        }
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
        return await captureFullSnapshot(msg.includeAssets === true, msg.operationId, msg.extractImagesSeparately === true);
      case "captureCacheSnapshot":
        return await captureCacheSnapshot();
      case "extractReader":
        return extractReaderArticle();
      case "extractDomSummary":
        return { domSummary: extractDomSummary() };
      case "applyAgentPatch":
        applyAgentPatch(msg.css || "", msg.banner || "", msg.domOpsJson || "", msg.js || "");
        return { ok: true };
      case "undoAgentPatch":
        undoAgentPatch();
        return { ok: true };
      case "setPageFrozen":
        setPageFrozen(Boolean(msg.frozen));
        return { ok: true };
      case "trackOfflineScroll":
        offlineScrollActive = Boolean(msg.enabled);
        return { ok: true };
      case "restoreScroll": {
        const y = Number(msg.scrollY) || 0;
        const pct = Number(msg.scrollPct) || 0;
        const maxScroll = Math.max(0, (document.documentElement?.scrollHeight || document.body?.scrollHeight || 0) - window.innerHeight);
        const targetY = y > 0 ? y : Math.round((pct / 100) * maxScroll);
        if (targetY > 0) window.scrollTo(0, targetY);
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
        return { ok: true };
      case "autofill":
        return { ok: autofillCredentials(msg.username || "", msg.password || "") };
      case "getSelection":
        return { text: String(window.getSelection() || "").trim() };
      case "ensureFocusedInputVisible":
        return { ok: ensureFocusedInputVisible() };
      default:
        return { ok: false };
    }
  }

})();
