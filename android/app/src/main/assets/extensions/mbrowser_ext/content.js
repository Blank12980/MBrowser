// MBrowser Content Script: Anti-fingerprint injection, DOM block translation,
// Mode B coordinate image overlays, Mode C / Point-Translate image swapper,
// Audio ASR & Image long-press detection, Agent CSS/DOM patching, and Archive snapshotter.

(function () {
  "use strict";

  const originalBlockText = new Map();
  const translatedBlockText = new Map();
  const originalImageSrc = new Map();
  const translatedImageSrc = new Map();
  const imageOverlays = new Map();
  let lastLongPressedImageUrl = "";
  let lastLongPressedAudioUrl = "";

  // Inject anti-fingerprinting script at document_start
  browser.runtime.sendMessage({ type: "getFingerprintScript" }).then((resp) => {
    if (resp && resp.js) {
      const script = document.createElement("script");
      script.textContent = resp.js;
      (document.documentElement || document.head || document.body)?.prepend(script);
      script.remove();
    }
  }).catch(() => {});

  // Track long-press on images and audio elements for Point-Translate & ASR Transcript
  document.addEventListener("contextmenu", (ev) => {
    const target = ev.target;
    if (!target) return;
    const img = target.closest ? target.closest("img") : null;
    if (img && (img.currentSrc || img.src)) {
      lastLongPressedImageUrl = img.currentSrc || img.src;
      const id = ensureImageId(img);
      browser.runtime.sendMessage({
        type: "contextImage",
        imageId: id,
        imageUrl: lastLongPressedImageUrl,
        alt: img.alt || "",
        hasCachedTranslation: translatedImageSrc.has(id),
        showingTranslated: img.dataset.mbShowingTranslated === "1"
      }).catch(() => {});
      return;
    }
    const audio = target.closest ? target.closest("audio, video") : null;
    if (audio && (audio.currentSrc || audio.src)) {
      lastLongPressedAudioUrl = audio.currentSrc || audio.src;
      browser.runtime.sendMessage({
        type: "contextAudio",
        audioUrl: lastLongPressedAudioUrl,
        title: audio.title || document.title || "Audio"
      }).catch(() => {});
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
    const selector = "h1, h2, h3, h4, p, li, blockquote, td, th, figcaption";
    const nodes = document.querySelectorAll(selector);
    let idx = 0;
    for (const el of nodes) {
      if (el.closest("script, style, noscript, [data-mb-overlay]")) continue;
      const text = (el.innerText || "").trim();
      if (text.length < 4) continue;
      if (!el.dataset.mbBlockId) {
        el.dataset.mbBlockId = "blk-" + idx++;
      }
      const id = el.dataset.mbBlockId;
      if (!originalBlockText.has(id)) {
        originalBlockText.set(id, text);
      }
      blocks.push({ id, text });
    }
    return blocks;
  }

  function applyTextTranslations(items) {
    for (const item of items || []) {
      const el = document.querySelector(`[data-mb-block-id="${item.id}"]`);
      if (el && item.translatedText) {
        translatedBlockText.set(item.id, item.translatedText);
        el.innerText = item.translatedText;
      }
    }
  }

  function restoreOriginalText() {
    for (const [id, orig] of originalBlockText.entries()) {
      const el = document.querySelector(`[data-mb-block-id="${id}"]`);
      if (el) el.innerText = orig;
    }
  }

  function applyImageOverlays(results) {
    for (const item of results || []) {
      const img = document.querySelector(`[data-mb-img-id="${item.imageId}"]`);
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

  function swapImageSrc(imageId, dataUrl, showTranslated) {
    const img = document.querySelector(`[data-mb-img-id="${imageId}"]`);
    if (!img) return;
    if (!originalImageSrc.has(imageId)) {
      originalImageSrc.set(imageId, img.currentSrc || img.src);
    }
    if (dataUrl) {
      translatedImageSrc.set(imageId, dataUrl);
    }
    if (showTranslated && translatedImageSrc.has(imageId)) {
      img.src = translatedImageSrc.get(imageId);
      img.style.objectFit = "contain";
      img.dataset.mbShowingTranslated = "1";
    } else if (originalImageSrc.has(imageId)) {
      img.src = originalImageSrc.get(imageId);
      img.dataset.mbShowingTranslated = "0";
    }
  }

  function extractPageImages() {
    const imgs = [];
    document.querySelectorAll("img").forEach((img) => {
      const src = img.currentSrc || img.src;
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

  function captureFullSnapshot() {
    let inlineCss = "";
    try {
      for (const sheet of document.styleSheets) {
        try {
          for (const rule of sheet.cssRules) {
            inlineCss += rule.cssText + "\n";
          }
        } catch (_) {}
      }
    } catch (_) {}

    const formState = {};
    document.querySelectorAll("input, textarea, select").forEach((el, idx) => {
      const key = el.name || el.id || "field_" + idx;
      formState[key] = el.type === "password" ? "[REDACTED]" : el.value;
    });

    return {
      url: location.href,
      title: document.title,
      htmlSnapshot: document.documentElement.outerHTML,
      inlineCss,
      stateJson: JSON.stringify({
        scrollX: window.scrollX,
        scrollY: window.scrollY,
        formState
      }),
      images: extractPageImages()
    };
  }

  function extractReaderArticle() {
    const blocks = extractTextBlocks();
    return {
      title: document.title,
      url: location.href,
      text: blocks.map((b) => b.text).join("\n\n"),
      blocks: blocks.map((b) => b.text)
    };
  }

  let lastScrollY = window.scrollY || 0;
  let scrollAccum = 0;
  window.addEventListener("scroll", () => {
    const y = window.scrollY || 0;
    const delta = y - lastScrollY;
    lastScrollY = y;
    if (y <= 12) {
      scrollAccum = 0;
      browser.runtime.sendMessage({ type: "pageScroll", direction: "top", scrollY: y }).catch(() => {});
      return;
    }
    if (delta === 0) return;
    scrollAccum = Math.sign(delta) === Math.sign(scrollAccum) ? scrollAccum + delta : delta;
    if (scrollAccum >= 40) {
      scrollAccum = 0;
      browser.runtime.sendMessage({ type: "pageScroll", direction: "down", scrollY: y }).catch(() => {});
    } else if (scrollAccum <= -24) {
      scrollAccum = 0;
      browser.runtime.sendMessage({ type: "pageScroll", direction: "up", scrollY: y }).catch(() => {});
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

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg || msg.type !== "tabCommand") return;
    switch (msg.command) {
      case "extractTextBlocks":
        return Promise.resolve({ blocks: extractTextBlocks(), images: extractPageImages() });
      case "applyTextTranslations":
        applyTextTranslations(msg.items);
        return Promise.resolve({ ok: true });
      case "restoreOriginalText":
        restoreOriginalText();
        return Promise.resolve({ ok: true });
      case "applyImageOverlays":
        applyImageOverlays(msg.results);
        return Promise.resolve({ ok: true });
      case "swapImageSrc":
        swapImageSrc(msg.imageId, msg.dataUrl, msg.showTranslated);
        return Promise.resolve({ ok: true });
      case "captureSnapshot":
        return Promise.resolve(captureFullSnapshot());
      case "extractReader":
        return Promise.resolve(extractReaderArticle());
      case "applyAgentPatch":
        applyAgentPatch(msg.css || "", msg.banner || "");
        return Promise.resolve({ ok: true });
      case "autofill":
        return Promise.resolve({ ok: autofillCredentials(msg.username || "", msg.password || "") });
      case "getSelection":
        return Promise.resolve({ text: String(window.getSelection() || "").trim() });
    }
  });
})();
