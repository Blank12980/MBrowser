"use strict";

(() => {
  const C = globalThis.__mbContent;

  function getTrackedImageId(img) {
    if (!img) return "";
    const mapped = C.imageElementIds.get(img);
    if (mapped) return mapped;
    const attr = img.dataset?.mbImgId || "";
    if (!attr) return "";
    const owner = C.imageElementsById.get(attr);
    return (!owner || owner === img) ? attr : "";
  }

  function ensureImageId(img) {
    if (!img) return "";
    const mapped = C.imageElementIds.get(img);
    if (mapped) {
      if (img.dataset.mbImgId !== mapped) img.dataset.mbImgId = mapped;
      C.imageElementsById.set(mapped, img);
      return mapped;
    }
    const existingAttr = img.dataset?.mbImgId || "";
    // Only reuse an existing attribute if this exact element currently owns it; otherwise allocate a fresh monotonic ID.
    let id = "";
    if (existingAttr && C.imageElementsById.get(existingAttr) === img) {
      id = existingAttr;
    } else {
      id = "img-" + (++C.nextImageIdSeq) + "-" + Math.random().toString(36).slice(2, 8);
      img.dataset.mbImgId = id;
    }
    C.imageElementIds.set(img, id);
    C.imageElementsById.set(id, img);
    return id;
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
      const view = img.ownerDocument?.defaultView;
      if (!view) return "";
      const bg = view.getComputedStyle(img).backgroundImage || "";
      const source = bg.match(/^url\("([^"]+)"\)$/)?.[1] || "";
      return /^(https?:|data:image\/)/i.test(source) ? source : "";
    }
    const hasLazyAttr = C.LAZY_IMAGE_ATTRS.some(attr => Boolean(img.getAttribute(attr)?.trim())) ||
      Boolean(img.getAttribute("data-srcset")?.trim());
    const direct = img.currentSrc || img.src;
    if (direct && !isPlaceholderImageUrl(direct) && (img.naturalWidth > 2 || !hasLazyAttr)) {
      return direct;
    }
    for (const attr of C.LAZY_IMAGE_ATTRS) {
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
      const tracked = C.imageElementsById.get(imageId);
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
    const state = id ? C.imageTranslations.get(id) : null;
    if (!state) return null;
    if (state.canvas?.isConnected || (state.restore && (img.getAttribute("src") === state.dataUrl ||
        (state.background && resolveImageCandidateUrl(img) === state.dataUrl)))) return state;
    if (resolveImageCandidateUrl(img) === state.source && (C.imageVersions.get(img) || 0) === state.imageVersion) return state;
    return null;
  }

  function currentCachedImage(img) {
    const id = getTrackedImageId(img);
    const state = id ? C.cachedImages.get(id) : null;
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
    if (!C.imageBadgesLayer || !C.imageBadgesLayer.isConnected) {
      C.imageBadgesLayer = document.createElement("div");
      C.imageBadgesLayer.dataset.mbImgBadges = "1";
      C.imageBadgesLayer.setAttribute("aria-hidden", "true");
      (document.body || document.documentElement)?.appendChild(C.imageBadgesLayer);
    }
    if (!C.imageBadgesListenersAttached) {
      C.imageBadgesListenersAttached = true;
      window.addEventListener("scroll", scheduleRepositionImageBadges, { passive: true });
      document.addEventListener("scroll", scheduleRepositionImageBadges, { passive: true, capture: true });
      window.addEventListener("resize", scheduleRepositionImageBadges, { passive: true });
    }
    if (!C.imageBadgesInterval) {
      C.imageBadgesInterval = setInterval(() => {
        if (C.imageBadgeStates.size > 0) scheduleRepositionImageBadges();
        else stopImageBadgesTicker();
      }, 380);
    }
    return C.imageBadgesLayer;
  }

  function stopImageBadgesTicker() {
    if (C.imageBadgesInterval) {
      clearInterval(C.imageBadgesInterval);
      C.imageBadgesInterval = null;
    }
    if (C.imageBadgesRaf) {
      cancelAnimationFrame(C.imageBadgesRaf);
      C.imageBadgesRaf = 0;
    }
  }

  function getDisplayElementForImage(imageId, imageUrl) {
    const img = findImageElement(imageId, imageUrl);
    if (!img) return null;
    const key = getTrackedImageId(img) || imageId;
    const tr = key ? C.imageTranslations.get(key) : null;
    if (tr?.canvas?.isConnected) return tr.canvas;
    const cached = key ? C.cachedImages.get(key) : null;
    if (cached?.canvas?.isConnected) return cached.canvas;
    return img;
  }

  function repositionImageBadges() {
    C.imageBadgesRaf = 0;
    if (C.imageBadgeStates.size === 0) {
      stopImageBadgesTicker();
      return;
    }
    const vw = window.innerWidth || document.documentElement?.clientWidth || 0;
    const vh = window.innerHeight || document.documentElement?.clientHeight || 0;
    function setStyleIfChanged(el, prop, value) {
      if (el.style[prop] !== value) el.style[prop] = value;
    }
    for (const [imageId, entry] of C.imageBadgeStates.entries()) {
      const el = entry.badgeEl;
      if (!el || !el.isConnected) {
        C.imageBadgeStates.delete(imageId);
        continue;
      }
      if (entry.mode === "done" && C.showingOriginalPage) {
        setStyleIfChanged(el, "display", "none");
        continue;
      }
      const target = getDisplayElementForImage(imageId, entry.imageUrl);
      if (!target || !target.isConnected) {
        try { el.remove(); } catch (_) {}
        C.imageBadgeStates.delete(imageId);
        continue;
      }
      const rect = target.getBoundingClientRect();
      if (rect.width < 44 || rect.height < 44 ||
          rect.bottom <= 10 || rect.top >= vh - 10 ||
          rect.right <= 10 || rect.left >= vw - 10) {
        setStyleIfChanged(el, "display", "none");
        continue;
      }
      const pinX = Math.min(vw - 4, Math.max(28, rect.right - 6));
      const pinY = Math.min(vh - 4, Math.max(28, rect.bottom - 6));
      setStyleIfChanged(el, "left", Math.round(pinX) + "px");
      setStyleIfChanged(el, "top", Math.round(pinY) + "px");
      setStyleIfChanged(el, "display", "flex");
    }
  }

  function scheduleRepositionImageBadges() {
    if (C.imageBadgeStates.size === 0 || C.imageBadgesRaf) return;
    C.imageBadgesRaf = requestAnimationFrame(repositionImageBadges);
  }

  function clearAllImageBadges() {
    for (const entry of C.imageBadgeStates.values()) {
      try { entry.badgeEl?.remove(); } catch (_) {}
    }
    C.imageBadgeStates.clear();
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
      const existing = C.imageBadgeStates.get(imageId);
      if (!stage || stage === "clear" || stage === "no_text" || stage === "failed") {
        if (existing) {
          try { existing.badgeEl?.remove(); } catch (_) {}
          C.imageBadgeStates.delete(imageId);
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
          lbl.textContent = C.extTr("Translated", "Переведено");
          badgeEl.appendChild(chk);
          badgeEl.appendChild(lbl);
        }
      }
      C.imageBadgeStates.set(imageId, {
        imageId,
        imageUrl: item.imageUrl || existing?.imageUrl || "",
        stage,
        mode,
        badgeEl
      });
    }
    scheduleRepositionImageBadges();
  }

  function applyImageOverlays(results) {
    let applied = 0;
    for (const item of results || []) {
      const target = findImageElement(item.imageId, item.imageUrl);
      if (!target) continue;
      const curSrc = resolveImageCandidateUrl(target);
      const curCompact = C.compactImageSrcForIpc(target, curSrc);
      const sourceMatched = !item.imageUrl || curSrc === item.imageUrl || curCompact === item.imageUrl ||
        currentImageTranslation(target)?.source === item.imageUrl;
      if (!sourceMatched) continue;
      if (item.imageVersion != null && (C.imageVersions.get(target) || 0) !== item.imageVersion) continue;
      const overlayKey = item.imageId || ensureImageId(target);
      const anchor = target.closest?.("picture") || target;
      if (!anchor.parentNode) continue;
      let wrapper = anchor.parentElement;
      if (!wrapper || !wrapper.dataset.mbImgWrapper) {
        wrapper = document.createElement("div");
        wrapper.dataset.mbImgWrapper = "1";
        wrapper.style.position = "relative";
        const anchorStyle = (anchor.ownerDocument?.defaultView || window).getComputedStyle?.(anchor);
        const displayMode = anchorStyle?.display || "";
        wrapper.style.display = (displayMode === "block" || displayMode === "flex" || displayMode === "inline-flex" || displayMode === "grid")
          ? displayMode
          : "inline-block";
        if (anchorStyle?.width && anchorStyle.width === "100%") wrapper.style.width = "100%";
        wrapper.style.maxWidth = "100%";
        anchor.parentNode.insertBefore(wrapper, anchor);
        wrapper.appendChild(anchor);
      }
      wrapper.querySelectorAll("[data-mb-overlay]").forEach((n) => n.remove());
      C.imageOverlays.set(overlayKey, { source: curCompact || curSrc, wrapper });

      const anchorRect = anchor.getBoundingClientRect();
      const refHeight = anchorRect.height || target.naturalHeight || 400;
      for (const blk of item.blocks || []) {
        const box = document.createElement("div");
        box.dataset.mbOverlay = "1";
        box.hidden = C.showingOriginalPage;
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

  Object.assign(C, {
    getTrackedImageId,
    ensureImageId,
    queryElementsDeep,
    isPlaceholderImageUrl,
    pickFirstUrlFromSrcset,
    resolveImageCandidateUrl,
    findImageElement,
    currentImageTranslation,
    currentCachedImage,
    sourceImageUrl,
    restoreAttribute,
    ensureImageBadgesLayer,
    stopImageBadgesTicker,
    getDisplayElementForImage,
    repositionImageBadges,
    scheduleRepositionImageBadges,
    clearAllImageBadges,
    updateImageTranslationBadges,
    applyImageOverlays,
    drawImageReplacement
  });
})();
