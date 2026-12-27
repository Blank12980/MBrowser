"use strict";

(() => {
  const C = globalThis.__mbContent;

  const UNIVERSAL_AD_SLOT_SELECTOR = [
    "ins.adsbygoogle", ".adsbygoogle", "[id^='yandex_rtb']", "[id*='yandex_rtb']",
    "[id^='adfox_']", "[id*='adfox_']", "[id^='google_ads_iframe']", "[name^='google_ads_iframe']",
    "[id^='div-gpt-ad']", "[data-ad-slot]", "[data-ad-unit]", "[data-ad-client]",
    "[data-ad-status='unfilled']", "[data-google-query-id]", ".ya-direct",
    ".ad-banner", ".ad-slot", ".ad-container", ".ad-wrapper", ".advert-block",
    ".advertisement", ".banner-ad", ".promo-banner", ".sponsored-content", ".sponsored-post",
    ".mgbox", ".taboola-widget", ".outbrain-widget",
    "[aria-label='Реклама']", "[aria-label='Advertisement']"
  ].join(", ");

  const AD_LABEL_ONLY_RE = /^(?:реклама|advertisement|sponsored|ad|ads|promo|рекламный\s+блок|партнёрский\s+материал)(?:\s*[·•:\-|]\s*[\d+a-zа-яё]{1,12})?$/i;

  function hasCollapsedAncestorWithin(node, boundaryEl) {
    let cur = node;
    while (cur && cur !== boundaryEl) {
      if (cur.dataset?.mbAdCollapsed === "1") return true;
      cur = cur.parentElement;
    }
    return false;
  }

  function hasHiddenDisplayWithin(node, boundaryEl) {
    let cur = node;
    while (cur && cur !== boundaryEl) {
      try {
        if (getComputedStyle(cur).display === "none") return true;
      } catch (_) {}
      cur = cur.parentElement;
    }
    return false;
  }

  function visibleNonCollapsedText(el) {
    let text = "";
    try {
      const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const val = (node.nodeValue || "").trim();
        if (!val) continue;
        const parent = node.parentElement;
        if (!parent || parent.closest("script, style, noscript")) continue;
        if (hasCollapsedAncestorWithin(parent, el) || hasHiddenDisplayWithin(parent, el)) continue;
        text += (text ? " " : "") + val;
        if (text.length > 40) return text;
      }
    } catch (_) {}
    return text.replace(/\s+/g, " ").trim();
  }

  function isEmptyAdWrapper(el) {
    if (!el || el.nodeType !== 1 || el === document.body || el === document.documentElement) return false;
    const tag = el.tagName;
    if (!/^(DIV|ASIDE|SECTION|INS|SPAN|FIGURE|P|A|LI)$/i.test(tag)) return false;
    if (el.matches("main, article, header, footer, nav, [role='main'], [role='navigation'], [role='banner']")) return false;
    try {
      const bg = getComputedStyle(el).backgroundImage || "";
      if (/url\(/i.test(bg)) return false;
    } catch (_) {}
    const visibleTxt = visibleNonCollapsedText(el);
    if (visibleTxt.length > 0 && !(visibleTxt.length <= 36 && AD_LABEL_ONLY_RE.test(visibleTxt))) {
      return false;
    }
    const media = el.querySelectorAll(
      "img, canvas, video, audio, svg, iframe, object, embed, input, textarea, select, button, [data-src], [data-original], [data-lazy-src]"
    );
    for (const child of media) {
      if (hasCollapsedAncestorWithin(child, el) || hasHiddenDisplayWithin(child, el)) continue;
      return false;
    }
    return true;
  }

  function collapseAdWrapper(wrapper) {
    if (!C.collapsedAdWrappers.has(wrapper)) {
      try {
        if (getComputedStyle(wrapper).display === "none") return false;
      } catch (_) {}
      C.collapsedAdWrappers.set(wrapper, {
        display: wrapper.style.getPropertyValue("display"),
        priority: wrapper.style.getPropertyPriority("display")
      });
    }
    wrapper.dataset.mbAdCollapsed = "1";
    wrapper.dataset.mbAdWrapper = "1";
    wrapper.style.setProperty("display", "none", "important");
    return true;
  }

  function restoreCollapsedWrapper(wrapper) {
    const saved = C.collapsedAdWrappers.get(wrapper);
    C.collapsedAdWrappers.delete(wrapper);
    if (!wrapper) return;
    if (saved && saved.display) {
      wrapper.style.setProperty("display", saved.display, saved.priority || "");
    } else {
      wrapper.style.removeProperty("display");
    }
    delete wrapper.dataset.mbAdCollapsed;
    delete wrapper.dataset.mbAdWrapper;
  }

  function wrapperDepth(el) {
    let depth = 0;
    let cur = el?.parentElement;
    while (cur) {
      depth++;
      cur = cur.parentElement;
    }
    return depth;
  }

  function reconcileCollapsedAdWrappers() {
    for (const slot of Array.from(C.collapsedCosmeticSlots)) {
      if (!slot?.isConnected) {
        C.collapsedCosmeticSlots.delete(slot);
        continue;
      }
      try {
        if (getComputedStyle(slot).display !== "none") {
          delete slot.dataset.mbAdCollapsed;
          C.collapsedCosmeticSlots.delete(slot);
        }
      } catch (_) {}
    }
    const wrappers = Array.from(C.collapsedAdWrappers.keys()).sort((a, b) => wrapperDepth(b) - wrapperDepth(a));
    for (const wrapper of wrappers) {
      if (!wrapper?.isConnected) {
        C.collapsedAdWrappers.delete(wrapper);
        continue;
      }
      const hasAdLeaf = Boolean(wrapper.querySelector("[data-mb-ad-collapsed='1']:not([data-mb-ad-wrapper='1'])"));
      if (!hasAdLeaf || !isEmptyAdWrapper(wrapper)) {
        restoreCollapsedWrapper(wrapper);
      }
    }
  }

  function collapseEmptyAdAncestors(el, includeSelf = false) {
    let parent = includeSelf ? el : el?.parentElement;
    for (let depth = 0; depth < 6 && parent; depth++) {
      if (!isEmptyAdWrapper(parent)) break;
      if (!collapseAdWrapper(parent)) break;
      parent = parent.parentElement;
    }
  }

  function collapseBlockedElement(el) {
    if (!el || el.dataset?.mbAdCollapsed === "1") return;
    el.dataset.mbAdCollapsed = "1";
    el.style.setProperty("display", "none", "important");
    collapseEmptyAdAncestors(el);
  }

  function collapseCosmeticElement(el) {
    if (el.dataset?.mbAdCollapsed === "1") return;
    if (getComputedStyle(el).display === "none") {
      el.dataset.mbAdCollapsed = "1";
      C.collapsedCosmeticSlots.add(el);
      collapseEmptyAdAncestors(el);
    }
  }

  function recomputeAdblockCosmeticActive() {
    C.adblockCosmeticActive = Boolean(
      document.getElementById("mbrowser-adblock-cosmetic") ||
      document.getElementById("mbrowser-adblock-site-cosmetic") ||
      C.activeSiteCosmeticSelectors.length
    );
  }

  function sweepCosmeticSelector(root, selector) {
    if (root !== document && root.matches(selector)) collapseCosmeticElement(root);
    if (!root.firstElementChild) return;
    for (const el of root.querySelectorAll(selector)) collapseCosmeticElement(el);
  }

  function sweepCosmeticAdWrappers(root = document) {
    if (!C.adblockCosmeticActive) return;
    sweepCosmeticSelector(root, UNIVERSAL_AD_SLOT_SELECTOR);
    if (!C.activeSiteCosmeticSelectors.length) return;
    try {
      sweepCosmeticSelector(root, C.activeSiteCosmeticSelectors.join(", "));
    } catch (err) {
      if (err.name !== "SyntaxError") throw err;
      // One unsupported selector must not disable its valid neighbours.
      for (const selector of C.activeSiteCosmeticSelectors) {
        try {
          sweepCosmeticSelector(root, selector);
        } catch (invalid) {
          if (invalid.name !== "SyntaxError") throw invalid;
        }
      }
    }
  }

  function stopAdCollapseObserver() {
    C.pendingAdRoots.clear();
    C.pendingAdRecheckTargets.clear();
    C.needsWrapperReconcile = false;
    C.fullAdSweep = false;
    if (C.adCollapseMutationTimer) {
      clearTimeout(C.adCollapseMutationTimer);
      C.adCollapseMutationTimer = null;
    }
    if (C.adCollapseObserver) {
      try { C.adCollapseObserver.disconnect(); } catch (_) {}
      C.adCollapseObserver = null;
    }
  }

  function scheduleAdMutationFlush() {
    if (C.adCollapseMutationTimer) return;
    C.adCollapseMutationTimer = setTimeout(flushAdMutations, 250);
  }

  function isStylesheetNode(node) {
    if (!node || node.nodeType !== Node.ELEMENT_NODE) return false;
    if (node.tagName === "STYLE") return true;
    return node.tagName === "LINK" && node.relList?.contains("stylesheet");
  }

  function recheckCollapsedContainer(target) {
    let cur = target;
    for (let depth = 0; depth < 6 && cur && cur !== document.body && cur !== document.documentElement; depth++) {
      if (cur.querySelector?.("[data-mb-ad-collapsed='1']:not([data-mb-ad-wrapper='1'])")) {
        collapseEmptyAdAncestors(cur, true);
        break;
      }
      cur = cur.parentElement;
    }
  }

  function flushAdMutations() {
    C.adCollapseMutationTimer = null;
    if (C.needsWrapperReconcile) {
      C.needsWrapperReconcile = false;
      reconcileCollapsedAdWrappers();
    }
    sweepBlockedElements();
    if (C.adblockCosmeticActive) {
      if (C.fullAdSweep) {
        sweepCosmeticAdWrappers();
      } else {
        for (const root of C.pendingAdRoots) {
          if (root.isConnected) sweepCosmeticAdWrappers(root);
        }
      }
    }
    for (const target of C.pendingAdRecheckTargets) {
      if (target.isConnected) recheckCollapsedContainer(target);
    }
    C.pendingAdRoots.clear();
    C.pendingAdRecheckTargets.clear();
    C.fullAdSweep = false;
    if (!C.adblockCosmeticActive && !C.blockedElementUrls.size && !C.collapsedAdWrappers.size) {
      stopAdCollapseObserver();
    }
  }

  function queueAdMutations(records) {
    // Relational selectors can change matches outside the inserted subtree.
    if (!C.fullAdSweep && C.adblockCosmeticActive && (C.structuralAdSelectors || records.length >= 64)) {
      C.fullAdSweep = true;
    }
    for (const record of records) {
      const targetEl = record.target?.nodeType === Node.ELEMENT_NODE
        ? record.target
        : record.target?.parentElement || null;
      if (C.collapsedAdWrappers.size > 0 && targetEl?.closest?.("[data-mb-ad-wrapper='1']")) {
        C.needsWrapperReconcile = true;
      }
      if (record.type === "characterData") {
        if (targetEl?.tagName === "STYLE") {
          C.fullAdSweep = true;
          C.needsWrapperReconcile = true;
        } else if (targetEl && !(record.target.nodeValue || "").trim() &&
            (C.collapsedCosmeticSlots.size > 0 || C.blockedElementUrls.size > 0)) {
          C.pendingAdRecheckTargets.add(targetEl);
        }
        continue;
      }
      if (record.removedNodes.length > 0 && targetEl) {
        C.pendingAdRecheckTargets.add(targetEl);
        for (const removed of record.removedNodes) {
          if (isStylesheetNode(removed)) {
            C.fullAdSweep = true;
            C.needsWrapperReconcile = true;
          }
        }
      }
      for (const node of record.addedNodes) {
        if (isStylesheetNode(node)) {
          C.fullAdSweep = true;
          C.needsWrapperReconcile = true;
          if (node.tagName === "LINK") {
            node.addEventListener("load", () => {
              C.fullAdSweep = true;
              C.needsWrapperReconcile = true;
              scheduleAdMutationFlush();
            }, { once: true });
          }
          continue;
        }
        if (node.nodeType !== Node.ELEMENT_NODE) continue;
        if (C.collapsedAdWrappers.size > 0 && node.closest?.("[data-mb-ad-wrapper='1']")) {
          C.needsWrapperReconcile = true;
        }
        if (!C.fullAdSweep && C.adblockCosmeticActive) {
          C.pendingAdRoots.add(node);
          if (C.pendingAdRoots.size >= 32) {
            C.pendingAdRoots.clear();
            C.fullAdSweep = true;
          }
        }
      }
    }
    if (!(C.fullAdSweep || C.pendingAdRoots.size || C.pendingAdRecheckTargets.size || C.needsWrapperReconcile || C.blockedElementUrls.size)) return;
    scheduleAdMutationFlush();
  }

  function ensureAdCollapseObserver() {
    if (!C.pageVisible || C.adCollapseObserver || !/^https?:$/i.test(location.protocol) || C.isOfflineSnapshotLocation()) return;
    if (!C.adblockCosmeticActive && !C.blockedElementUrls.size && !C.collapsedAdWrappers.size) return;
    const root = document.documentElement || document.body;
    if (!root || typeof MutationObserver !== "function") return;
    C.adCollapseObserver = new MutationObserver(queueAdMutations);
    C.adCollapseObserver.observe(root, { childList: true, subtree: true, characterData: true });
  }

  function sweepBlockedElements() {
    if (!C.blockedElementUrls.size) return;
    for (const frame of document.querySelectorAll("iframe")) {
      if (frame.dataset?.mbAdCollapsed === "1") continue;
      const u1 = frame.src || "";
      const u2 = C.resolveElementUrl(frame.getAttribute("src"), frame.baseURI);
      const u3 = C.resolveElementUrl(frame.getAttribute("data-src"), frame.baseURI);
      if (C.blockedElementUrls.get(u1) === "sub_frame" ||
          C.blockedElementUrls.get(u2) === "sub_frame" ||
          C.blockedElementUrls.get(u3) === "sub_frame") {
        collapseBlockedElement(frame);
      }
    }
    for (const img of document.querySelectorAll("img")) {
      if (img.dataset?.mbAdCollapsed === "1") continue;
      const candidates = [
        img.currentSrc || "",
        img.src || "",
        C.resolveElementUrl(img.getAttribute("src"), img.baseURI),
        C.resolveElementUrl(img.getAttribute("data-src"), img.baseURI),
        C.resolveElementUrl(img.getAttribute("data-original"), img.baseURI),
        C.resolveElementUrl(img.getAttribute("data-lazy-src"), img.baseURI)
      ];
      const match = candidates.some(u => {
        const t = u ? C.blockedElementUrls.get(u) : "";
        return t === "image" || t === "imageset";
      });
      if (match) collapseBlockedElement(img);
    }
    for (const obj of document.querySelectorAll("object, embed")) {
      if (obj.dataset?.mbAdCollapsed === "1") continue;
      const u1 = C.resolveElementUrl(obj.getAttribute("data"), obj.baseURI);
      const u2 = C.resolveElementUrl(obj.getAttribute("src"), obj.baseURI);
      if (C.blockedElementUrls.get(u1) === "object" || C.blockedElementUrls.get(u2) === "object") {
        collapseBlockedElement(obj);
      }
    }
  }

  Object.assign(C, {
    hasCollapsedAncestorWithin,
    hasHiddenDisplayWithin,
    visibleNonCollapsedText,
    isEmptyAdWrapper,
    collapseAdWrapper,
    restoreCollapsedWrapper,
    wrapperDepth,
    reconcileCollapsedAdWrappers,
    collapseEmptyAdAncestors,
    collapseBlockedElement,
    collapseCosmeticElement,
    recomputeAdblockCosmeticActive,
    sweepCosmeticSelector,
    sweepCosmeticAdWrappers,
    stopAdCollapseObserver,
    scheduleAdMutationFlush,
    isStylesheetNode,
    recheckCollapsedContainer,
    flushAdMutations,
    queueAdMutations,
    ensureAdCollapseObserver,
    sweepBlockedElements
  });
})();
