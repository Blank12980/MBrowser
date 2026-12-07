import assert from "node:assert/strict";
import test from "node:test";
import { loadContent } from "./helpers/loadContent.mjs";

function installMediaStubs(content, imgUrl) {
  const win = content.window;
  Object.defineProperty(win.HTMLElement.prototype, "innerText", {
    configurable: true,
    get() { return this.textContent; }
  });
  const samplePng = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

  win.XMLHttpRequest = class {
    open(_m, url) { this.url = url; this.status = 200; }
    send() {
      setTimeout(() => {
        this.response = new win.Blob([samplePng], { type: "image/png" });
        this.onload?.();
      }, 0);
    }
  };
  win.fetch = async (url) => ({
    ok: !String(url).includes("err"),
    status: String(url).includes("err") ? 404 : 200,
    async blob() {
      if (String(url).includes("huge")) return { size: 30 * 1024 * 1024, type: "audio/mpeg" };
      return new win.Blob([samplePng], { type: "audio/mpeg" });
    }
  });
  win.HTMLImageElement.prototype.decode = async () => {};
  win.createImageBitmap = async () => ({ width: 320, height: 240, close() {} });
  const origSrcDesc = Object.getOwnPropertyDescriptor(win.HTMLImageElement.prototype, "src");
  if (origSrcDesc?.set) {
    Object.defineProperty(win.HTMLImageElement.prototype, "src", {
      configurable: true,
      get() { return origSrcDesc.get.call(this); },
      set(v) {
        origSrcDesc.set.call(this, v);
        setTimeout(() => this.onload?.(), 0);
      }
    });
  }
  win.HTMLCanvasElement.prototype.getContext = () => ({ drawImage() {} });
  win.HTMLCanvasElement.prototype.toDataURL = () => `data:image/png;base64,${Buffer.from(samplePng).toString("base64")}`;

  for (const img of content.document.querySelectorAll("img")) {
    img.getBoundingClientRect = () => ({ left: 0, top: 0, right: 320, bottom: 240, width: 320, height: 240 });
    Object.defineProperty(img, "complete", { configurable: true, value: true });
    Object.defineProperty(img, "naturalWidth", { configurable: true, value: 320 });
    Object.defineProperty(img, "naturalHeight", { configurable: true, value: 240 });
    if (imgUrl) Object.defineProperty(img, "currentSrc", { configurable: true, value: imgUrl });
  }
}

test("content.js manages image discovery, badges, overlays, src swaps, and cached image mode", async () => {
  const imgUrl = "https://comic.example.org/ch1/page1.png";
  const content = await loadContent({
    url: "https://comic.example.org/ch1",
    html: `<!doctype html><html><body>
      <picture><img id="comic-img" src="${imgUrl}" width="320" height="240" /></picture>
      <p id="cap">Hello hero</p>
    </body></html>`
  });
  try {
    installMediaStubs(content, imgUrl);
    for (const p of content.document.querySelectorAll("p")) {
      p.getClientRects = () => [{ left: 0, top: 0, width: 200, height: 24 }];
      p.getBoundingClientRect = () => ({ left: 0, top: 250, right: 200, bottom: 274, width: 200, height: 24 });
    }

    const extracted = await content.sendCommand("extractTextBlocks", { includeImages: true, includeFrames: false });
    assert.equal(extracted.images.length, 1);
    const imageId = extracted.images[0].id;

    // Badges lifecycle
    await content.sendCommand("updateImageTranslationBadges", {
      clearAll: true,
      updates: [{ imageId, imageUrl: imgUrl, stage: "ocr" }]
    });
    assert.equal(content.document.querySelectorAll("[data-mb-img-badge='loading']").length, 1);

    await content.sendCommand("updateImageTranslationBadges", {
      updates: [{ imageId, imageUrl: imgUrl, stage: "done" }]
    });
    assert.equal(content.document.querySelectorAll("[data-mb-img-badge='done']").length, 1);

    // Image overlays
    const ov = await content.sendCommand("applyImageOverlays", {
      results: [{
        imageId,
        imageUrl: imgUrl,
        blocks: [{ xPct: 10, yPct: 10, wPct: 40, hPct: 12, translatedText: "Привет герой" }]
      }]
    });
    assert.equal(ov.appliedCount, 1);
    assert.equal(content.document.querySelectorAll("[data-mb-overlay='1']").length, 1);

    // Swap src + cached swaps + restore
    const dataUrl = "data:image/png;base64,iVBORw0KGgo=";
    const swapped = await content.sendCommand("swapImageSrc", {
      imageId, imageUrl: imgUrl, dataUrl, showTranslated: true, imageVersion: 0
    });
    assert.equal(swapped.ok, true);

    const cachedRes = await content.sendCommand("applyCachedImages", {
      items: [{ imageId, imageUrl: imgUrl, dataUrl, force: true }]
    });
    assert.equal(cachedRes.ok, true);

    await content.sendCommand("restoreOriginalText", { clearBadges: true });
    assert.equal(content.document.querySelector("[data-mb-overlay='1']").hidden, true);
    await content.sendCommand("showTranslatedText");
    assert.equal(content.document.querySelector("[data-mb-overlay='1']").hidden, false);

    // Watch toggles & ack
    await content.sendCommand("watchTextTranslation", { enabled: true, initial: [] });
    await content.sendCommand("setActiveImageTranslationWatch", { enabled: true, visibleOnly: false, initialImages: [] });
    await content.sendCommand("ackTranslationDiscovery", { failedImageIds: [imageId], skipped: false });
    await content.sendCommand("watchTextTranslation", { enabled: false });
    await content.sendCommand("setActiveImageTranslationWatch", { enabled: false });

    await content.sendCommand("setSiteCachedImagesMode", { enabled: true });
    await content.sendCommand("setSiteCachedImagesMode", { enabled: false });

    // Also test canvas replacement fallback when decode throws & background div swap + contextmenu
    const bgDiv = content.document.createElement("div");
    bgDiv.id = "bg-panel";
    bgDiv.style.backgroundImage = `url("${imgUrl}")`;
    bgDiv.getBoundingClientRect = () => ({ left: 0, top: 0, right: 200, bottom: 200, width: 200, height: 200 });
    content.document.body.appendChild(bgDiv);

    const canvas = content.document.createElement("canvas");
    canvas.width = 240;
    canvas.height = 300;
    canvas.getBoundingClientRect = () => ({ left: 0, top: 0, right: 240, bottom: 300, width: 240, height: 300 });
    content.document.body.appendChild(canvas);

    const ext2 = await content.sendCommand("extractTextBlocks", { includeImages: true, includeFrames: false });
    const canvasEntry = ext2.images.find(i => i.src.startsWith("canvas://"));
    if (canvasEntry) {
      const canvasSwap = await content.sendCommand("swapImageSrc", {
        imageId: canvasEntry.id,
        imageUrl: canvasEntry.src,
        dataUrl,
        showTranslated: true,
        imageVersion: 0
      });
      assert.equal(canvasSwap.ok, true);
    }

    // Exercise readCachedImage streaming path
    const origFetch = content.window.fetch;
    content.window.fetch = async (u, opts) => {
      if (opts?.cache === "only-if-cached") {
        const bytes = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
        let doneOnce = false;
        return {
          ok: true,
          status: 200,
          headers: new Headers({
            "Cache-Control": "public, max-age=3600",
            "Vary": "Accept-Encoding",
            "Content-Type": "image/png",
            "Content-Length": String(bytes.byteLength)
          }),
          body: {
            getReader() {
              return {
                async read() {
                  if (doneOnce) return { done: true, value: undefined };
                  doneOnce = true;
                  return { done: false, value: bytes };
                },
                async cancel() {}
              };
            }
          }
        };
      }
      return origFetch(u, opts);
    };
    const helloMsg = content.portMessages.find(m => m.type === "contentReady" || m.documentId) || {};
    const docId = helloMsg.documentId;
    if (docId) {
      const cachedRead = await content.sendCommand("readCachedImage", { documentId: docId, imageUrl: imgUrl });
      assert.equal(cachedRead.sourceUrl, imgUrl);
      assert.ok(cachedRead.dataUrl.startsWith("data:image/png;base64,"));
    }

    // Contextmenu on image and link + input focus visibility + online/pagehide/pageshow
    const comicImg = content.document.getElementById("comic-img");
    comicImg.dispatchEvent(new content.window.MouseEvent("contextmenu", { bubbles: true }));
    const link = content.document.createElement("a");
    link.href = "https://comic.example.org/next";
    link.textContent = "Next chapter";
    content.document.body.appendChild(link);
    link.dispatchEvent(new content.window.MouseEvent("contextmenu", { bubbles: true }));

    const input = content.document.createElement("input");
    input.type = "text";
    input.getBoundingClientRect = () => ({ left: 10, top: 1500, right: 210, bottom: 1540, width: 200, height: 40 });
    input.scrollIntoView = () => {};
    content.document.body.appendChild(input);
    input.focus();
    input.dispatchEvent(new content.window.FocusEvent("focusin", { bubbles: true }));
    content.window.scrollBy = () => {};
    await new Promise(r => setTimeout(r, 20));
  } finally {
    content.cleanup();
  }
});

test("content.js fetches image/media base64, trims memory, recovers transient images, and handles unknown commands", async () => {
  const imgUrl = "https://cdn.example.org/art.png";
  const brokenUrl = "https://cdn.example.org/broken.png";
  const content = await loadContent({
    url: "https://cdn.example.org/gallery",
    html: `<!doctype html><html><body>
      <img id="art" src="${imgUrl}" width="320" height="240" />
      <img id="broken" src="${brokenUrl}" width="320" height="240" />
      <audio id="clip" src="https://cdn.example.org/clip.mp3" title="Track 1"></audio>
      <iframe id="ad-frame" src="https://ads.example.org/banner.html"></iframe>
    </body></html>`
  });
  try {
    installMediaStubs(content, imgUrl);
    const brokenImg = content.document.getElementById("broken");
    Object.defineProperty(brokenImg, "complete", { configurable: true, value: true });
    Object.defineProperty(brokenImg, "naturalWidth", { configurable: true, value: 0 });
    Object.defineProperty(brokenImg, "naturalHeight", { configurable: true, value: 0 });

    const imgData = await content.sendCommand("fetchImageBase64", { imageId: "i1", imageUrl: imgUrl, bypassCache: false });
    assert.ok(imgData.base64 || imgData.dataUrl || imgData.mimeType || imgData.error === undefined);

    const mediaOk = await content.sendCommand("fetchMediaBase64", { url: "https://cdn.example.org/clip.mp3" });
    assert.equal(mediaOk.ok, true);
    assert.equal(mediaOk.mimeType, "audio/mpeg");

    const mediaErr = await content.sendCommand("fetchMediaBase64", { url: "https://cdn.example.org/err.mp3" });
    assert.equal(mediaErr.ok, false);

    const mediaHuge = await content.sendCommand("fetchMediaBase64", { url: "https://cdn.example.org/huge.mp3" });
    assert.equal(mediaHuge.ok, false);

    content.emitRuntimeMessage({
      type: "collapseBlockedElements",
      items: [{ url: "https://ads.example.org/banner.html", type: "sub_frame" }]
    });
    content.emitRuntimeMessage({
      type: "transientImageErrors",
      items: [{ url: brokenUrl, reason: "HTTP_503", statusCode: 503 }]
    });
    brokenImg.dispatchEvent(new content.window.Event("error"));
    brokenImg.dispatchEvent(new content.window.Event("load"));
    content.window.dispatchEvent(new content.window.Event("online"));
    const rec = await content.sendCommand("networkRestored");
    assert.equal(rec.ok, true);

    content.document.getElementById("clip").dispatchEvent(new content.window.MouseEvent("contextmenu", { bubbles: true }));
    assert.ok(content.portMessages.some(m => m.type === "contextAudio" && m.title === "Track 1"));

    await content.sendCommand("setActiveImageTranslationWatch", { enabled: true, visibleOnly: false, initialImages: [] });
    await new Promise(r => setTimeout(r, 300));
    const discMsg = content.portMessages.find(m => m.type === "pageImagesDiscovered");
    if (discMsg) {
      await content.sendCommand("ackTranslationDiscovery", {
        reportId: discMsg.reportId,
        failedImageIds: discMsg.images.map(i => i.id),
        skipped: false
      });
    }
    await content.sendCommand("setActiveImageTranslationWatch", { enabled: false });

    content.window.dispatchEvent(new content.window.Event("pagehide"));
    content.window.dispatchEvent(new content.window.Event("pageshow"));
    await new Promise(r => setTimeout(r, 50));

    const trim = await content.sendCommand("trimMemory", { aggressive: true });
    assert.equal(trim.ok, true);

    const unknown = await content.sendCommand("nonExistentCommand");
    assert.equal(unknown.ok, false);
  } finally {
    content.cleanup();
  }
});
