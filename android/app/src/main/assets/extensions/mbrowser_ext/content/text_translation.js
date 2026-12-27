"use strict";

(() => {
  const C = globalThis.__mbContent;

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
      for (const frame of C.queryElementsDeep("iframe", doc, [], true)) {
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
        let id = C.textIds.get(node);
        let textTrimmed = "";
        if (id !== undefined) {
          const existing = C.originalBlockText.get(id);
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
          _seq: seq++
        });
      }
    }
    candidates.sort((a, b) => (a._prio - b._prio) || (a._seq - b._seq));
    const selected = candidates.slice(0, limit);
    return selected.map((item) => {
      let id = item.existingId;
      if (id === undefined) {
        id = "blk-" + (C.nextTextBlockId++);
        C.textIds.set(item.node, id);
        C.originalBlockText.set(id, { node: item.node, raw: item.raw });
      }
      return {
        id,
        text: item.text,
        language: item.language
      };
    });
  }

  function reapplyRevertedTranslations() {
    if (C.showingOriginalPage || !C.textTranslationObserver) return 0;
    let reapplied = 0;
    for (const [id, translated] of C.translatedBlockText.entries()) {
      const original = C.originalBlockText.get(id);
      if (!original?.node?.isConnected) continue;
      const current = original.node.nodeValue;
      if (current === translated) continue;
      if (current === original.raw || current.trim() === original.raw.trim()) {
        const count = C.blockRevertCounts.get(id) || 0;
        if (count >= C.MAX_BLOCK_REVERT_REAPPLIES) {
          original.raw = current;
          C.translatedBlockText.delete(id);
          C.blockRevertCounts.delete(id);
          continue;
        }
        const leading = (current.match(/^\s*/) || [""])[0];
        const trailing = (current.match(/\s*$/) || [""])[0];
        const nextTranslated = leading + translated.trim() + trailing;
        original.raw = current;
        C.translatedBlockText.set(id, nextTranslated);
        if (current !== nextTranslated) {
          C.blockRevertCounts.set(id, count + 1);
          original.node.nodeValue = nextTranslated;
          reapplied++;
        }
      } else {
        original.raw = current;
        C.translatedBlockText.delete(id);
        C.blockRevertCounts.delete(id);
      }
    }
    return reapplied;
  }

  function scheduleRevertReapply() {
    if (C.showingOriginalPage || !C.textTranslationObserver || C.revertReapplyTimer !== null) return;
    C.revertReapplyTimer = setTimeout(() => {
      C.revertReapplyTimer = null;
      reapplyRevertedTranslations();
    }, 60);
  }

  function onTextTranslationMutation() {
    syncWatchedTextFrames();
    scheduleRevertReapply();
    scheduleDiscoveredText();
  }

  function detachWatchedTextFrame(frame) {
    const entry = C.watchedTextFrames.get(frame);
    if (!entry) return;
    C.watchedTextFrames.delete(frame);
    try { entry.observer?.disconnect(); } catch (_) {}
    try { entry.win?.removeEventListener("scroll", scheduleDiscoveredText); } catch (_) {}
    try { entry.doc?.removeEventListener("scroll", scheduleDiscoveredText, true); } catch (_) {}
    try { frame?.removeEventListener("load", entry.onLoad); } catch (_) {}
  }

  function detachAllWatchedTextFrames() {
    for (const frame of Array.from(C.watchedTextFrames.keys())) {
      detachWatchedTextFrame(frame);
    }
  }

  function syncWatchedTextFrames() {
    if (!C.textTranslationObserver || typeof document === "undefined" || !document?.querySelectorAll) return;
    const liveFrames = new Set(C.queryElementsDeep("iframe", document, [], true));
    for (const frame of Array.from(C.watchedTextFrames.keys())) {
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
      const existing = C.watchedTextFrames.get(frame);
      if (existing && (existing.doc !== frameDoc || existing.win !== frameWin)) {
        detachWatchedTextFrame(frame);
      }
      if (C.watchedTextFrames.has(frame)) continue;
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
      C.watchedTextFrames.set(frame, { doc: frameDoc, win: frameWin, observer, onLoad });
    }
  }

  function scheduleDiscoveredText() {
    if (!C.textTranslationObserver || C.pendingTextDiscovery || C.textTranslationTimer !== null || !C.nativePort) return;
    C.textTranslationTimer = setTimeout(() => {
      C.textTranslationTimer = null;
      if (!C.textTranslationObserver || C.pendingTextDiscovery || !C.nativePort) return;
      reapplyRevertedTranslations();
      const blocks = extractTextBlocks(true, true, { limit: 64, skipWatched: C.watchedText });
      if (!blocks.length) return;
      blocks.forEach(item => C.watchedText.set(item.id, item.text));
      const reportId = String(++C.discoverySequence);
      C.pendingTextDiscovery = { reportId, blocks };
      C.postToApp({ type: "pageTextDiscovered", documentId: C.documentId, documentUrl: location.href, blocks, reportId });
    }, 220);
  }

  function watchTextTranslation(enabled, initial) {
    if (!enabled) {
      clearTimeout(C.textTranslationTimer);
      C.textTranslationTimer = null;
      clearTimeout(C.revertReapplyTimer);
      C.revertReapplyTimer = null;
      C.textTranslationObserver?.disconnect();
      C.textTranslationObserver = null;
      detachAllWatchedTextFrames();
      window.removeEventListener("scroll", scheduleDiscoveredText);
      releaseTextDiscovery();
      return;
    }
    C.showingOriginalPage = false;
    if (Array.isArray(initial)) {
      releaseTextDiscovery();
      C.watchedText.clear();
      C.initialWatchedText.clear();
      C.blockRevertCounts.clear();
      initial.forEach(item => {
        if (item?.id) {
          C.watchedText.set(item.id, item.text);
          C.initialWatchedText.set(item.id, item.text);
        }
      });
    } else {
      for (const [id, text] of Array.from(C.watchedText.entries())) {
        const isPending = C.pendingTextDiscovery?.blocks?.some(b => b.id === id);
        if (!isPending && !C.translatedBlockText.has(id) && C.initialWatchedText.get(id) !== text) {
          C.watchedText.delete(id);
        }
      }
    }
    if (!C.textTranslationObserver) {
      C.textTranslationObserver = new MutationObserver(onTextTranslationMutation);
      C.textTranslationObserver.observe(document.documentElement, { childList: true, subtree: true, characterData: true });
      window.addEventListener("scroll", scheduleDiscoveredText, { passive: true });
    }
    syncWatchedTextFrames();
    reapplyRevertedTranslations();
    scheduleDiscoveredText();
  }

  function releaseTextDiscovery() {
    C.pendingTextDiscovery?.blocks.forEach(block => {
      if (C.watchedText.get(block.id) === block.text) C.watchedText.delete(block.id);
    });
    C.pendingTextDiscovery = null;
  }

  function updateOriginalText(id) {
    const original = C.originalBlockText.get(id);
    if (!original) return null;
    const current = original.node.nodeValue;
    if (current !== original.raw && current !== C.translatedBlockText.get(id)) {
      original.raw = current;
      C.translatedBlockText.delete(id);
    }
    return original;
  }

  function applyTextTranslations(items) {
    let applied = 0;
    for (const item of items || []) {
      if (!C.originalBlockText.has(item.id)) continue;
      const original = updateOriginalText(item.id);
      if (!original) continue;
      const text = item.translatedText?.trim();
      if (original.node.isConnected && text && item.sourceText === original.raw.trim()) {
        const translated = original.raw.match(/^\s*/)[0] + text + original.raw.match(/\s*$/)[0];
        C.translatedBlockText.set(item.id, translated);
        original.node.nodeValue = translated;
        applied++;
      }
    }
    if (applied > 0) C.showingOriginalPage = false;
    return applied;
  }

  async function showTranslationVersion(showOriginal) {
    C.showingOriginalPage = Boolean(showOriginal);
    let changed = 0;
    for (const [id, translated] of Array.from(C.translatedBlockText.entries())) {
      const original = updateOriginalText(id);
      if (!original) {
        C.translatedBlockText.delete(id);
        continue;
      }
      const { node, raw } = original;
      if (node.isConnected && C.translatedBlockText.has(id)) {
        node.nodeValue = showOriginal ? raw : translated;
        changed++;
      }
    }
    C.queryElementsDeep("[data-mb-overlay]", document, [], true).forEach(el => { el.hidden = showOriginal; });
    await Promise.all([...C.imageTranslations.keys()].map(id => C.swapImageSrc(id, null, null, !showOriginal)));
    C.scheduleRepositionImageBadges();
    return changed;
  }

  Object.assign(C, {
    getParentOrShadowHost,
    closestDeep,
    isElementTranslatable,
    isElementContentEditable,
    isVisuallyHiddenElement,
    getElementRectInTopViewport,
    collectShadowSearchRoots,
    collectSearchRoots,
    extractTextBlocks,
    reapplyRevertedTranslations,
    scheduleRevertReapply,
    onTextTranslationMutation,
    detachWatchedTextFrame,
    detachAllWatchedTextFrames,
    syncWatchedTextFrames,
    scheduleDiscoveredText,
    watchTextTranslation,
    releaseTextDiscovery,
    updateOriginalText,
    applyTextTranslations,
    showTranslationVersion
  });
})();
