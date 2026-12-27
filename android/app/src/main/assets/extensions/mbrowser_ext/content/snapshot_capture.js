"use strict";

(() => {
  const C = globalThis.__mbContent;

  async function captureFullSnapshot(includeAssets, operationId, extractImagesSeparately = false) {
    let archiveToken = "";
    if (includeAssets && /^https?:$/i.test(location.protocol)) {
      try {
        const resp = await Promise.race([
          browser.runtime.sendMessage({ type: "beginArchiveSession", documentUrl: location.href }),
          new Promise(resolve => setTimeout(() => resolve(null), 1500))
        ]);
        archiveToken = resp?.token || "";
      } catch (_) {}
    }

    const clone = document.documentElement.cloneNode(true);
    const docReferrerPolicy = Array.from(document.querySelectorAll('meta[name="referrer"]')).at(-1)?.content || "";
    const snap = C.createSnapshotSession({
      includeAssets,
      extractImagesSeparately,
      archiveToken,
      docReferrerPolicy
    });

    document.querySelectorAll('input[type="password"]').forEach(inp => C.revealedPasswordInputs.add(inp));

    const work = [];
    const removedNodes = new WeakSet();
    function hasRemovedAncestor(node) {
      let cur = node.parentNode;
      while (cur && cur !== clone) {
        if (removedNodes.has(cur)) return true;
        cur = cur.parentNode;
      }
      return false;
    }

    try {
      const originals = document.documentElement.querySelectorAll("*");
      const copies = clone.querySelectorAll("*");
      for (let i = 0; i < copies.length; i++) {
        const el = copies[i];
        const src = originals[i];
        if (!el || !src || hasRemovedAncestor(el)) continue;
        const tag = el.localName;
        if (["script", "iframe", "frame", "object", "embed", "portal", "base"].includes(tag) ||
            (tag === "meta" && el.hasAttribute("http-equiv"))) {
          removedNodes.add(el);
          el.remove();
          continue;
        }
        if (tag === "template" && el.content) {
          C.sanitizeTemplateSubtree(el.content);
        }
        for (const attr of Array.from(el.attributes)) {
          if (/^on/i.test(attr.name) || ["srcdoc", "ping", "autoplay", "formaction"].includes(attr.name)) {
            el.removeAttribute(attr.name);
          }
        }
        if (tag === "form") {
          el.removeAttribute("action");
        }
        if (tag === "input") {
          const inpType = String(src.type || "").toLowerCase();
          if (inpType === "password") C.revealedPasswordInputs.add(src);
          if (!includeAssets || C.isSensitiveFormField(src)) {
            el.removeAttribute("value");
            if (inpType === "checkbox" || inpType === "radio") el.removeAttribute("checked");
          } else if (inpType === "checkbox" || inpType === "radio") {
            if (src.checked) el.setAttribute("checked", "");
            else el.removeAttribute("checked");
          } else {
            const val = String(src.value ?? "").slice(0, 500);
            if (val) el.setAttribute("value", val);
            else el.removeAttribute("value");
          }
        } else if (tag === "textarea") {
          el.textContent = (!includeAssets || C.isSensitiveFormField(src)) ? "" : String(src.value ?? "").slice(0, 5000);
        } else if (tag === "option") {
          if (includeAssets && src.selected) el.setAttribute("selected", "");
          else el.removeAttribute("selected");
        }
        if (el.hasAttribute("style") && tag !== "canvas") {
          work.push(snap.rewriteCss(el.getAttribute("style"), document.baseURI).then(css => el.setAttribute("style", css)));
        }
        if (tag === "style") {
          work.push(snap.rewriteCss(el.textContent, document.baseURI).then(css => { el.textContent = css.replace(/<\/style/gi, "<\\/style"); }));
        } else if (tag === "link") {
          if (includeAssets && src.relList.contains("stylesheet") && !src.disabled && src.href) {
            const style = document.createElement("style");
            if (src.media) style.media = src.media;
            el.replaceWith(style);
            work.push((async () => {
              let css;
              try { css = Array.from(src.sheet.cssRules, rule => rule.cssText).join("\n"); } catch (_) {}
              const loaded = css === undefined ? await snap.loadStyle(src.href) : { data: css, url: src.sheet?.href || src.href };
              if (loaded) style.textContent = (await snap.rewriteCss(loaded.data, loaded.url, [loaded.url])).replace(/<\/style/gi, "<\\/style");
            })());
          } else {
            removedNodes.add(el);
            el.remove();
          }
        } else if (tag === "canvas") {
          if (src.dataset?.mbImagePreview || src.dataset?.mbCachedPreview) {
            removedNodes.add(el);
            el.remove();
            continue;
          }
          if (includeAssets && src.width > 0 && src.height > 0) {
            try {
              const canvasDataUrl = C.exportCanvasForArchive(src, src.width, src.height);
              if (canvasDataUrl && snap.getImageBytes() + canvasDataUrl.length <= snap.IMAGE_BUDGET) {
                const replacement = document.createElement("img");
                for (const attrName of ["id", "class", "style", "width", "height"]) {
                  const val = el.getAttribute(attrName);
                  if (val) replacement.setAttribute(attrName, val);
                }
                const label = src.getAttribute("aria-label") || "";
                if (label) replacement.setAttribute("alt", label);
                const srcVal = snap.storeInlineOrSeparateDataUrl(`canvas:${i}`, canvasDataUrl, true);
                if (srcVal) replacement.setAttribute("src", srcVal);
                el.replaceWith(replacement);
                if (replacement.hasAttribute("style")) {
                  work.push(snap.rewriteCss(replacement.getAttribute("style"), document.baseURI).then(css => replacement.setAttribute("style", css)));
                }
              }
            } catch (_) {}
          } else if (el.hasAttribute("style")) {
            work.push(snap.rewriteCss(el.getAttribute("style"), document.baseURI).then(css => el.setAttribute("style", css)));
          }
        } else if (tag === "img" || tag === "image") {
          const attr = tag === "img" ? "src" : (el.hasAttribute("href") ? "href" : "xlink:href");
          const activeTranslation = tag === "img" ? C.currentImageTranslation(src) : null;
          const activeCached = tag === "img" ? C.currentCachedImage(src) : null;
          const activeDataUrl = (activeTranslation?.restore && activeTranslation?.dataUrl) ||
            (activeCached?.restore && activeCached?.dataUrl) || "";
          if (activeDataUrl && activeDataUrl.startsWith("data:")) {
            if (el.style?.display === "none") el.style.removeProperty("display");
            const picParent = el.parentElement;
            if (picParent?.localName === "picture" && picParent.style?.display === "none") {
              picParent.style.removeProperty("display");
            }
          }
          for (const cleanupAttr of [attr, "srcset", "loading", "decoding", "data-src", "data-lazy-src", "data-original", "data-srcset"]) {
            el.removeAttribute(cleanupAttr);
          }
          if (activeDataUrl && activeDataUrl.startsWith("data:")) {
            const key = `active:${i}:${src.dataset?.mbImgId || ""}`;
            const stored = snap.storeInlineOrSeparateDataUrl(key, activeDataUrl, tag === "img");
            if (stored) el.setAttribute(attr, stored);
            continue;
          }
          const value = tag === "img"
            ? (C.resolveImageCandidateUrl(src) || src.currentSrc || src.getAttribute("src") || src.getAttribute("data-src") || "")
            : src.getAttribute(attr);
          if (value) {
            work.push(snap.inlineImageElement(src, value, tag === "img").then(data => {
              if (data) el.setAttribute(attr, data);
            }));
          }
        } else if (tag === "source") {
          removedNodes.add(el);
          el.remove();
        } else if (tag === "video") {
          el.removeAttribute("src");
          const poster = src.poster;
          el.removeAttribute("poster");
          if (poster) {
            work.push(snap.inlineImageElement(src, poster, false).then(data => { if (data) el.setAttribute("poster", data); }));
          }
        } else if (tag === "audio") {
          el.removeAttribute("src");
        } else if (tag === "a" || tag === "area") {
          for (const linkAttr of ["href", "xlink:href"]) {
            if (!el.hasAttribute(linkAttr)) continue;
            const rawHref = el.getAttribute(linkAttr);
            if (!rawHref || rawHref.startsWith("#")) continue;
            let safeHref = "";
            try {
              const parsedHref = new URL(rawHref, document.baseURI);
              if (["http:", "https:", "mailto:", "tel:"].includes(parsedHref.protocol)) {
                safeHref = parsedHref.href;
              }
            } catch (_) {}
            if (safeHref) el.setAttribute(linkAttr, safeHref);
            else el.removeAttribute(linkAttr);
          }
          el.removeAttribute("target");
        } else if (el.hasAttribute("xlink:href") || el.hasAttribute("href")) {
          // Strip javascript:/vbscript:/data: links on SVG <use>, <a>, etc.
          for (const linkAttr of ["href", "xlink:href"]) {
            const raw = el.getAttribute(linkAttr);
            if (raw && /^\s*(?:javascript|vbscript|data):/i.test(raw)) {
              el.removeAttribute(linkAttr);
            }
          }
        }
      }
      let completed = 0;
      let lastUpdate = 0;
      const sendProgress = () => {
        if (operationId) C.postToApp({ type: "archiveProgress", operationId, completed, total: work.length });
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
    } finally {
      if (archiveToken) {
        browser.runtime.sendMessage({ type: "endArchiveSession", token: archiveToken }).catch(() => {});
      }
    }
    const head = clone.querySelector("head") || clone.insertBefore(document.createElement("head"), clone.firstChild);
    const policy = document.createElement("meta");
    policy.httpEquiv = "Content-Security-Policy";
    policy.content = C.offlinePolicy;
    const charset = document.createElement("meta");
    charset.setAttribute("charset", "utf-8");
    head.prepend(charset, policy);
    const formValues = [];
    if (includeAssets) {
      document.querySelectorAll("input, textarea, select").forEach((inp, idx) => {
        if (formValues.length >= 80) return;
        if (C.isSensitiveFormField(inp)) return;
        const val = inp.type === "checkbox" || inp.type === "radio" ? String(Boolean(inp.checked)) : String(inp.value || "");
        if (val) formValues.push({ idx, name: inp.name || inp.id || "", value: val.slice(0, 500) });
      });
    }
    return {
      url: location.href,
      title: document.title,
      htmlSnapshot: "<!doctype html>" + clone.outerHTML,
      excerpt: (document.body?.innerText || "").trim().slice(0, 20000),
      skippedResources: snap.getSkipped(),
      images: snap.extractedImages,
      pendingAssets: snap.pendingAssets,
      stateJson: JSON.stringify({
        scrollX: window.scrollX,
        scrollY: window.scrollY,
        formatVersion: 3,
        formAttributesEmbedded: true,
        formValues,
        canvasCount: document.querySelectorAll("canvas").length
      })
    };
  }

  function extractReaderArticle(maxChars = Infinity) {
    const root = document.querySelector("article, main, [role='main']") || document.body;
    const rawBlocks = [];
    const seen = new Set();
    let length = 0;
    if (root) {
      const nodes = root.querySelectorAll("h1, h2, h3, h4, p, li, blockquote, pre");
      for (const el of nodes) {
        if (el.closest("nav, header, footer, aside, script, style, noscript, [aria-hidden='true']")) continue;
        const text = (el.innerText || "").trim();
        if (text.length < 10 || seen.has(text)) continue;
        seen.add(text);
        rawBlocks.push(text.slice(0, maxChars - length));
        length += rawBlocks[rawBlocks.length - 1].length + 2;
        if (length >= maxChars || rawBlocks.length >= 200) break;
      }
      if (length < maxChars && rawBlocks.length < 2) {
        const split = (root.innerText || "")
          .split(/\n{2,}/)
          .map((s) => s.trim())
          .filter((s) => s.length >= 16 && !seen.has(s));
        for (const p of split.slice(0, 200)) {
          rawBlocks.push(p.slice(0, maxChars - length));
          length += rawBlocks[rawBlocks.length - 1].length + 2;
          if (length >= maxChars) break;
        }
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
    const heavyDom = document.querySelectorAll("img").length > 25 || document.getElementsByTagName("*").length > 2500;
    if (!heavyDom) {
      const snap = await captureFullSnapshot(false, null, false);
      const html = (snap?.htmlSnapshot || "").trim();
      if (html.length > 0 && html.length <= 260_000) {
        return { url: location.href, htmlSnapshot: html };
      }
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

  Object.assign(C, {
    captureFullSnapshot,
    extractReaderArticle,
    captureCacheSnapshot
  });
})();
