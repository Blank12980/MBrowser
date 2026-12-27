"use strict";

(() => {
  const C = globalThis.__mbContent;

  const BLOCKED_SET_TEXT_TAGS = new Set([
    "STYLE", "SCRIPT", "TITLE", "NOSCRIPT", "IFRAME", "OBJECT", "EMBED", "TEMPLATE", "LINK", "META", "BASE"
  ]);
  const PROTECTED_AGENT_IDS = new Set([
    "mbrowser-agent-style", "mbrowser-adblock-cosmetic", "mbrowser-adblock-site-cosmetic", "mbrowser-freeze-style"
  ]);
  const SAFE_STYLE_PROPS = new Set([
    "color", "background", "background-color", "display", "visibility", "opacity",
    "font-size", "font-family", "font-weight", "line-height", "margin", "margin-top",
    "margin-right", "margin-bottom", "margin-left", "padding", "padding-top",
    "padding-right", "padding-bottom", "padding-left", "border", "border-radius",
    "width", "max-width", "min-width", "height", "max-height", "min-height",
    "text-align", "position", "top", "right", "bottom", "left", "z-index",
    "flex", "gap", "overflow", "filter", "zoom"
  ]);
  const UNSAFE_CSS_VALUE_RE = /url\s*\(|image-set\s*\(|@import|expression\s*\(|javascript:|vbscript:|behavior\s*:|-moz-binding|\\|<\s*\/?\s*style\b/i;

  function freezeInteractionBlocker(ev) {
    if (!C.pageFrozen) return;
    if (ev.target?.closest?.("#mbrowser-agent-banner")) return;
    ev.preventDefault();
    ev.stopImmediatePropagation();
  }

  function setPageFrozen(frozen) {
    C.pageFrozen = Boolean(frozen);
    if (C.pageFrozen) {
      document.querySelectorAll("audio, video").forEach(m => { try { m.pause(); } catch (_) {} });
      C.injectStyleRule("mbrowser-freeze-style", "*, *::before, *::after { animation-play-state: paused !important; transition-duration: 0s !important; }");
      document.addEventListener("click", freezeInteractionBlocker, true);
      document.addEventListener("submit", freezeInteractionBlocker, true);
    } else {
      document.getElementById("mbrowser-freeze-style")?.remove();
      document.removeEventListener("click", freezeInteractionBlocker, true);
      document.removeEventListener("submit", freezeInteractionBlocker, true);
    }
    try {
      const targetWin = window.wrappedJSObject || window;
      const exportFn = (fn) => (typeof globalThis.exportFunction === "function" ? globalThis.exportFunction(fn, targetWin) : fn);
      if (C.pageFrozen && !targetWin.__mbOrigSetTimeout) {
        targetWin.__mbOrigSetTimeout = targetWin.setTimeout;
        targetWin.__mbOrigSetInterval = targetWin.setInterval;
        targetWin.__mbOrigRaf = targetWin.requestAnimationFrame;
        targetWin.setTimeout = exportFn(function () { return 0; });
        targetWin.setInterval = exportFn(function () { return 0; });
        targetWin.requestAnimationFrame = exportFn(function () { return 0; });
      } else if (!C.pageFrozen && targetWin.__mbOrigSetTimeout) {
        targetWin.setTimeout = targetWin.__mbOrigSetTimeout;
        targetWin.setInterval = targetWin.__mbOrigSetInterval;
        targetWin.requestAnimationFrame = targetWin.__mbOrigRaf;
        delete targetWin.__mbOrigSetTimeout;
        delete targetWin.__mbOrigSetInterval;
        delete targetWin.__mbOrigRaf;
      }
    } catch (_) {}
  }

  function undoAgentPatch() {
    document.getElementById("mbrowser-agent-style")?.remove();
    document.getElementById("mbrowser-agent-banner")?.remove();
    while (C.agentUndoSnapshots.length) {
      const snap = C.agentUndoSnapshots.pop();
      try {
        if (snap.type === "removeInserted") {
          snap.node?.remove();
        } else if (snap.type === "restoreParent") {
          snap.parent?.insertBefore(snap.el, snap.nextSibling || null);
        } else if (snap.type === "restoreAttr" && snap.el) {
          if (snap.prevStyle === null) snap.el.removeAttribute("style");
          else snap.el.setAttribute("style", snap.prevStyle);
          if (snap.hasText) {
            if (snap.prevFragment) snap.el.replaceChildren(snap.prevFragment);
            else snap.el.textContent = snap.prevText;
          }
        }
      } catch (_) {}
    }
  }

  function applySafeStyleDecls(el, rawStyle) {
    const str = String(rawStyle || "");
    if (!str || UNSAFE_CSS_VALUE_RE.test(str)) return;
    for (const part of str.split(";")) {
      const idx = part.indexOf(":");
      if (idx <= 0) continue;
      const prop = part.slice(0, idx).trim().toLowerCase();
      const val = part.slice(idx + 1).trim();
      if (!SAFE_STYLE_PROPS.has(prop) || !val || UNSAFE_CSS_VALUE_RE.test(val)) continue;
      el.style.setProperty(prop, val);
    }
  }

  function applyAgentPatch(css, bannerText, domOpsJson) {
    undoAgentPatch();
    let styleEl = document.getElementById("mbrowser-agent-style");
    if (css && !UNSAFE_CSS_VALUE_RE.test(String(css))) {
      if (!styleEl) {
        styleEl = document.createElement("style");
        styleEl.id = "mbrowser-agent-style";
        (document.head || document.documentElement).appendChild(styleEl);
      }
      styleEl.textContent = String(css);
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
      let ops = null;
      try {
        ops = typeof domOpsJson === "string" ? JSON.parse(domOpsJson) : domOpsJson;
      } catch (_) {}
      if (Array.isArray(ops)) {
        for (const op of ops.slice(0, 40)) {
          try {
            if (!op?.selector) continue;
            const els = document.querySelectorAll(String(op.selector));
            els.forEach(el => {
              if (op.action === "hide") {
                C.agentUndoSnapshots.push({ type: "restoreAttr", el, prevStyle: el.getAttribute("style"), hasText: false });
                el.style.display = "none";
              } else if (op.action === "remove") {
                C.agentUndoSnapshots.push({ type: "restoreParent", el, parent: el.parentNode, nextSibling: el.nextSibling });
                el.remove();
              } else if (op.action === "set_text") {
                const tag = String(el.tagName || "").toUpperCase();
                if (BLOCKED_SET_TEXT_TAGS.has(tag) || PROTECTED_AGENT_IDS.has(el.id)) return;
                const prevFragment = document.createDocumentFragment();
                while (el.firstChild) prevFragment.appendChild(el.firstChild);
                C.agentUndoSnapshots.push({
                  type: "restoreAttr",
                  el,
                  prevStyle: el.getAttribute("style"),
                  hasText: true,
                  prevFragment,
                  prevText: ""
                });
                el.textContent = String(op.value || "");
              } else if (op.action === "set_style") {
                C.agentUndoSnapshots.push({ type: "restoreAttr", el, prevStyle: el.getAttribute("style"), hasText: false });
                applySafeStyleDecls(el, op.value);
              } else if (op.action === "insert_html") {
                const wrap = document.createElement("div");
                wrap.dataset.mbrowserAgentNode = "1";
                wrap.textContent = String(op.value || "").replace(/<[^>]*>/g, "");
                el.insertAdjacentElement(op.position === "beforebegin" ? "beforebegin" : "beforeend", wrap);
                C.agentUndoSnapshots.push({ type: "removeInserted", node: wrap });
              }
            });
          } catch (_) {}
        }
      }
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
    let length = parts[0].length;
    const nodes = root.querySelectorAll("header, nav, main, article, section, aside, footer, h1, h2, h3, form, button, [id], [class]");
    const seen = new Set();
    for (const el of nodes) {
      if (length > 14000) break;
      if (el.closest("script, style, svg")) continue;
      const d = describe(el);
      const txt = (el.innerText || "").replace(/\s+/g, " ").trim().slice(0, 60);
      const line = txt ? `${d} "${txt}"` : d;
      if (!seen.has(line)) {
        seen.add(line);
        parts.push(line);
        length += line.length + 1;
      }
    }
    return parts.join("\n").slice(0, 16000);
  }

  function insertPointTextSpan(range, key, origText, translatedText) {
    const extracted = range.extractContents();
    const span = document.createElement("span");
    span.dataset.mbrowserPtId = key;
    span.dataset.mbrowserPtOrig = origText;
    span.textContent = String(translatedText || origText);
    range.insertNode(span);
    if (C.pointTextReplacements.size >= 20) {
      const oldest = C.pointTextReplacements.keys().next().value;
      if (oldest !== undefined) C.pointTextReplacements.delete(oldest);
    }
    C.pointTextReplacements.set(key, { span, originalFragment: extracted, restoredNodes: null, origText });
  }

  function replaceSelectedText(id, translatedText) {
    const key = String(id || "");
    const sel = window.getSelection();
    if (sel && sel.rangeCount > 0 && !sel.isCollapsed) {
      const range = sel.getRangeAt(0);
      const orig = sel.toString();
      if (orig.trim()) {
        insertPointTextSpan(range, key, orig, translatedText);
        sel.removeAllRanges();
        return true;
      }
    }
    const entry = C.pointTextReplacements.get(key);
    if (!entry) return false;
    if (entry.span?.isConnected) {
      entry.span.textContent = String(translatedText || entry.origText);
      return true;
    }
    const nodes = entry.restoredNodes;
    if (!nodes?.length || !nodes.every(n => n?.isConnected)) {
      C.pointTextReplacements.delete(key);
      return false;
    }
    const first = nodes[0];
    const last = nodes[nodes.length - 1];
    if (!first.parentNode || first.parentNode !== last.parentNode) {
      C.pointTextReplacements.delete(key);
      return false;
    }
    if (first !== last && !(first.compareDocumentPosition(last) & Node.DOCUMENT_POSITION_FOLLOWING)) {
      C.pointTextReplacements.delete(key);
      return false;
    }
    const range = document.createRange();
    range.setStartBefore(first);
    range.setEndAfter(last);
    insertPointTextSpan(range, key, entry.origText, translatedText);
    return true;
  }

  function restoreSelectedText(id) {
    const key = String(id || "");
    const entry = C.pointTextReplacements.get(key);
    const span = (entry?.span?.isConnected ? entry.span : null) ||
      document.querySelector(`[data-mbrowser-pt-id="${CSS.escape(key)}"]`);
    if (!span) return false;
    if (entry?.originalFragment) {
      const restoredNodes = Array.from(entry.originalFragment.childNodes);
      span.replaceWith(entry.originalFragment);
      C.pointTextReplacements.set(key, {
        span: null,
        originalFragment: null,
        restoredNodes,
        origText: entry.origText
      });
      return true;
    }
    const orig = span.dataset.mbrowserPtOrig || "";
    const textNode = document.createTextNode(orig);
    span.replaceWith(textNode);
    C.pointTextReplacements.set(key, {
      span: null,
      originalFragment: null,
      restoredNodes: [textNode],
      origText: orig
    });
    return true;
  }

  function agentVisible(element, inViewport = false) {
    if (!element || !element.isConnected) return false;
    if (element.closest("form, input, textarea, select, [contenteditable], [hidden], [inert], [aria-hidden='true']")) return false;
    if (element.checkVisibility && !element.checkVisibility({ opacityProperty: true, visibilityProperty: true })) return false;
    const style = getComputedStyle(element);
    if (style.visibility !== "visible" || style.display === "none") return false;
    if (parseFloat(style.opacity) <= 0.05 || parseFloat(style.fontSize) <= 1) return false;
    const rect = element.getBoundingClientRect();
    if (rect.width <= 1 || rect.height <= 1) return false;
    if (style.overflow === "hidden" && (rect.width <= 2 || rect.height <= 2)) return false;
    if (rect.right < -200 || rect.left > innerWidth + 200) return false;
    return !inViewport || (rect.bottom > 0 && rect.top < innerHeight && rect.right > 0 && rect.left < innerWidth);
  }

  function redactAgentSecrets(value) {
    return String(value || "")
      .replace(/(?:Bearer|Basic)\s+[A-Za-z0-9\-._~+/]+=*/gi, "[REDACTED]")
      .replace(/\beyJ[A-Za-z0-9_-]{4,}\.eyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\b/g, "[REDACTED_JWT]")
      .replace(/\b(?:sk-|AIza|ghp_|gho_|AKIA|xox[baprs]-)[A-Za-z0-9_-]{12,}/g, "[REDACTED_KEY]")
      .replace(/([?&](?:token|key|secret|auth|password|passwd|session|sig|access_token|api_key)=)[^&#\s"'()]+/gi, "$1[REDACTED]")
      .replace(/(?:password|passwd|token|api[_-]?key|secret)\s*[:=]\s*[^\s,;]+/gi, "[REDACTED]");
  }

  function agentReadableText(value) {
    return redactAgentSecrets(value).replace(/\s+/g, " ").trim();
  }

  function agentElementText(element, limit) {
    const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
    let result = "";
    for (let node = walker.nextNode(); node && result.length < limit; node = walker.nextNode()) {
      if (node.nodeValue.trim() && agentVisible(node.parentElement)) result += node.nodeValue + " ";
    }
    return agentReadableText(result).slice(0, limit);
  }

  function offlineAgentSnapshot() {
    const root = document.querySelector("article, main, [role='main']") || document.body;
    const paragraphs = [];
    let remaining = 2_000;
    if (root) {
      for (const element of Array.from(root.querySelectorAll("h1, h2, h3, h4, p, li, blockquote")).slice(0, 260)) {
        if (!agentVisible(element) || element.closest("nav, footer, aside") || element.querySelector("input, textarea, [contenteditable]")) continue;
        const paragraph = agentElementText(element, remaining);
        if (paragraph.length < 4 || paragraphs.includes(paragraph)) continue;
        paragraphs.push(paragraph);
        remaining -= paragraph.length;
        if (remaining <= 0) break;
      }
    }
    const links = [];
    for (const element of Array.from(document.querySelectorAll("a[href]")).slice(0, 350)) {
      if (!agentVisible(element, true)) continue;
      if (!element.href.startsWith("https://") && !element.href.startsWith("http://")) continue;
      const label = agentElementText(element, 100) || agentReadableText(element.getAttribute("aria-label") || "").slice(0, 100);
      if (!label) continue;
      links.push({ element, href: element.href, label });
      if (links.length >= 16) break;
    }
    C.agentDomLinks = links;
    return {
      documentId: C.documentId,
      documentUrl: location.href,
      revision: ++C.agentDomRevision,
      scrollY: Math.round(window.scrollY),
      text: paragraphs.join("\n"),
      links: links.map(({ label }, index) => ({ id: index + 1, label }))
    };
  }

  function offlineAgentDomAction(msg) {
    if (msg.revision !== C.agentDomRevision) return { error: "stale_snapshot" };
    if (msg.action === "resolve_link") {
      const entry = C.agentDomLinks[msg.elementId - 1];
      if (!entry || !agentVisible(entry.element, true) || entry.href !== entry.element.href) {
        return { error: "element_changed" };
      }
      return { href: entry.href };
    }
    if (msg.action === "scroll_up" || msg.action === "scroll_down") {
      const before = window.scrollY;
      window.scrollBy({ top: innerHeight * (msg.action === "scroll_up" ? -0.8 : 0.8), behavior: "instant" });
      return { moved: window.scrollY !== before };
    }
    return { error: "unsupported_action" };
  }

  Object.assign(C, {
    freezeInteractionBlocker,
    setPageFrozen,
    undoAgentPatch,
    applySafeStyleDecls,
    applyAgentPatch,
    extractDomSummary,
    insertPointTextSpan,
    replaceSelectedText,
    restoreSelectedText,
    agentVisible,
    redactAgentSecrets,
    agentReadableText,
    agentElementText,
    offlineAgentSnapshot,
    offlineAgentDomAction
  });
})();
