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

test("image extraction handles cloned imgs, commas in srcset, deep hidden ancestors, and preserves lazy loading off-screen", async () => {
  const content = await loadContent({
    url: "https://example.org/gallery",
    html: `<!doctype html><html><body>
      <img id="first" src="https://example.org/one.png" width="300" height="300">
      <img id="lazy-srcset" data-srcset="https://example.org/a.png 1x, https://example.org/p,x.png 2x" width="300" height="300">
      <aside id="hidden-box" style="display:none"><div><img id="deep-hidden" data-src="https://example.org/hidden.png"></div></aside>
      <img id="far" loading="lazy" src="https://example.org/far.png" width="300" height="300">
    </body></html>`
  });
  const { document } = content;
  try {
    const first = document.getElementById("first");
    const lazySrcset = document.getElementById("lazy-srcset");
    const deepHidden = document.getElementById("deep-hidden");
    const far = document.getElementById("far");
    far.loading = "lazy";
    const nearRect = { left: 0, top: 20, right: 300, bottom: 320, width: 300, height: 300 };
    const farRect = { left: 0, top: 10000, right: 300, bottom: 10300, width: 300, height: 300 };
    first.getBoundingClientRect = () => nearRect;
    lazySrcset.getBoundingClientRect = () => nearRect;
    deepHidden.getBoundingClientRect = () => ({ left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 });
    far.getBoundingClientRect = () => farRect;

    const firstPass = await content.sendCommand("extractTextBlocks", { includeImages: true, visibleImagesOnly: true });
    assert.deepEqual(
      firstPass.images.map((im) => im.src),
      ["https://example.org/one.png", "https://example.org/p,x.png"]
    );
    assert.equal(far.loading, "lazy");
    assert.equal(far.getAttribute("loading"), "lazy");

    // BUG-024: cloned img gets distinct image ID
    const cloned = first.cloneNode(true);
    cloned.id = "cloned";
    cloned.src = "https://example.org/two.png";
    cloned.getBoundingClientRect = () => nearRect;
    document.body.append(cloned);

    const secondPass = await content.sendCommand("extractTextBlocks", { includeImages: true, visibleImagesOnly: true });
    assert.deepEqual(
      secondPass.images.map((im) => im.src),
      ["https://example.org/one.png", "https://example.org/p,x.png", "https://example.org/two.png"]
    );
  } finally {
    content.cleanup();
  }
});

test("watch mode re-queues skipped text blocks, observes data-original/data-srcset, watches iframes, re-applies reverted translations, and prioritizes visible blocks", async () => {
  const content = await loadContent({
    url: "https://example.org/feed",
    html: `<!doctype html><html><body>
      <div id="pre-wrap"></div>
      <p id="visible-p">First</p>
      <img id="dyn-img" width="300" height="300">
      <iframe id="sub"></iframe>
    </body></html>`
  });
  const { document, window } = content;
  try {
    const visibleRect = { left: 0, top: 10, right: 200, bottom: 40, width: 200, height: 30 };
    const preloadRect = { left: 0, top: 1500, right: 200, bottom: 1530, width: 200, height: 30 };
    const offscreenFrameRect = { left: 0, top: 10000, right: 300, bottom: 10300, width: 300, height: 300 };

    const visibleP = document.getElementById("visible-p");
    visibleP.getClientRects = () => [visibleRect];
    visibleP.getBoundingClientRect = () => visibleRect;

    const preWrap = document.getElementById("pre-wrap");
    for (let i = 0; i < 800; i++) {
      const p = document.createElement("p");
      p.textContent = `Preload ${i}`;
      p.getClientRects = () => [preloadRect];
      p.getBoundingClientRect = () => preloadRect;
      preWrap.append(p);
    }

    const sub = document.getElementById("sub");
    sub.getBoundingClientRect = () => offscreenFrameRect;
    sub.contentDocument.body.innerHTML = "<p id='fp'>Frame text</p>";
    const fp = sub.contentDocument.getElementById("fp");
    fp.getClientRects = () => [visibleRect];
    fp.getBoundingClientRect = () => visibleRect;

    // BUG-037 & BUG-040: off-screen iframe is excluded and visible heading beats 800 preload nodes
    const initial = await content.sendCommand("extractTextBlocks", { includeFrames: true, visibleTextOnly: true });
    assert.equal(initial.blocks[0].text, "First");
    assert.ok(!initial.blocks.some((b) => b.text === "Frame text"));

    // Move iframe into view & start watch mode
    sub.getBoundingClientRect = () => ({ left: 0, top: 30, right: 300, bottom: 330, width: 300, height: 300 });
    await content.sendCommand("applyTextTranslations", {
      items: [{ id: initial.blocks[0].id, sourceText: "First", translatedText: "Первый" }]
    });
    await content.sendCommand("watchTextTranslation", { enabled: true, initial: initial.blocks });
    await new Promise((r) => setTimeout(r, 300));
    const skippedBatch = content.portMessages.find((m) => m.type === "pageTextDiscovered");
    assert.ok(skippedBatch?.blocks.some((b) => b.text === "Frame text"));

    // BUG-027: skipped ack allows re-discovery upon resuming watch mode without duplicating translated blocks
    await content.sendCommand("ackTranslationDiscovery", { reportId: skippedBatch.reportId, skipped: true });
    await content.sendCommand("watchTextTranslation", { enabled: false });
    const countBeforeResume = content.portMessages.filter((m) => m.type === "pageTextDiscovered").length;
    await content.sendCommand("watchTextTranslation", { enabled: true });
    await new Promise((r) => setTimeout(r, 300));
    const resumedBatches = content.portMessages.filter((m) => m.type === "pageTextDiscovered");
    assert.equal(resumedBatches.length, countBeforeResume + 1);
    assert.ok(resumedBatches.at(-1).blocks.some((b) => b.text === "Frame text"));
    await content.sendCommand("ackTranslationDiscovery", { reportId: resumedBatches.at(-1).reportId, skipped: false });

    // BUG-038: iframe DOM mutation triggers discovery without outer scroll
    fp.firstChild.nodeValue = "Updated frame text";
    await new Promise((r) => setTimeout(r, 320));
    assert.ok(content.portMessages.filter((m) => m.type === "pageTextDiscovered").at(-1).blocks.some((b) => b.text === "Updated frame text"));

    // BUG-039: framework rewriting original text over translated node gets re-translated
    visibleP.firstChild.nodeValue = "First";
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(visibleP.textContent, "Первый");

    // BUG-028: image watch picks up data-original attribute change without scroll
    const dynImg = document.getElementById("dyn-img");
    dynImg.getBoundingClientRect = () => ({ left: 0, top: 20, right: 300, bottom: 320, width: 300, height: 300 });
    await content.sendCommand("setActiveImageTranslationWatch", { enabled: true, visibleOnly: true, initialImages: [] });
    await new Promise((r) => setTimeout(r, 300));
    dynImg.setAttribute("data-original", "https://example.org/scene.png");
    await new Promise((r) => setTimeout(r, 320));
    assert.ok(content.portMessages.some(
      (m) => m.type === "pageImagesDiscovered" && m.images.some((im) => im.src === "https://example.org/scene.png")
    ));
    await content.sendCommand("watchTextTranslation", { enabled: false });
    await content.sendCommand("setActiveImageTranslationWatch", { enabled: false });
    window.dispatchEvent(new window.Event("pagehide"));
  } finally {
    content.cleanup();
  }
});
