import test from "node:test";
import assert from "node:assert/strict";
import { loadContent } from "./helpers/loadContent.mjs";

const TINY_PNG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ZkAAAAASUVORK5CYII=";

test("swapImageSrc handles background, img decode success, fallback canvas, and restore toggle", async () => {
  const ctx = await loadContent({
    url: "https://manga.example/ch1",
    html: `<!doctype html><html><body>
      <picture><source srcset="https://manga.example/p1.webp" /><img id="p1" src="https://manga.example/p1.png" width="200" height="300" /></picture>
      <div id="bg" style="background-image: url('https://manga.example/bg.png'); width: 200px; height: 200px;"></div>
    </body></html>`
  });
  try {
    const img = ctx.document.getElementById("p1");
    const bg = ctx.document.getElementById("bg");
    Object.defineProperty(img, "complete", { value: true, configurable: true });
    Object.defineProperty(img, "naturalWidth", { value: 200, configurable: true });
    Object.defineProperty(img, "naturalHeight", { value: 300, configurable: true });
    img.getBoundingClientRect = () => ({ left: 0, top: 0, right: 200, bottom: 300, width: 200, height: 300 });
    bg.getBoundingClientRect = () => ({ left: 0, top: 0, right: 200, bottom: 200, width: 200, height: 200 });
    ctx.window.HTMLCanvasElement.prototype.getContext = () => ({ drawImage() {}, clearRect() {} });
    ctx.window.HTMLCanvasElement.prototype.toDataURL = () => TINY_PNG;
    ctx.window.Image = class FakeImg {
      constructor() {
        this.naturalWidth = 200;
        this.naturalHeight = 300;
      }
      set src(_v) {
        Promise.resolve().then(() => this.onload?.());
      }
    };

    // Discover images through extractTextBlocks so ensureImageId registers ownership.
    const extracted = await ctx.sendCommand("extractTextBlocks", { includeImages: true });
    const imgEntry = extracted.images.find((e) => e.src.includes("p1.png"));
    assert.ok(imgEntry && imgEntry.id);

    // Successful img swap via decode()
    img.decode = async () => {};
    const okSwap = await ctx.sendCommand("swapImageSrc", {
      imageId: imgEntry.id,
      imageUrl: "https://manga.example/p1.png",
      dataUrl: TINY_PNG,
      showTranslated: true
    });
    assert.equal(okSwap.ok, true);
    assert.equal(img.getAttribute("src"), TINY_PNG);

    // Update translation badges & apply image overlay to exercise badge/reposition layer.
    const badgeRes = await ctx.sendCommand("updateImageTranslationBadges", {
      updates: [{ imageId: imgEntry.id, imageUrl: "https://manga.example/p1.png", mode: "loading" }]
    });
    assert.equal(badgeRes.ok, true);
    const doneBadge = await ctx.sendCommand("updateImageTranslationBadges", {
      updates: [{ imageId: imgEntry.id, imageUrl: "https://manga.example/p1.png", mode: "done" }]
    });
    assert.equal(doneBadge.ok, true);

    const overlayRes = await ctx.sendCommand("applyImageOverlays", {
      results: [{
        imageId: imgEntry.id,
        imageUrl: "https://manga.example/p1.png",
        blocks: [{ x: 0.1, y: 0.1, width: 0.4, height: 0.2, original: "Hi", translated: "Привет" }]
      }]
    });
    assert.equal(overlayRes.ok, true);

    // Repeating same dataUrl while already showing translated returns true without restoring.
    const sameSwap = await ctx.sendCommand("swapImageSrc", {
      imageId: imgEntry.id,
      imageUrl: TINY_PNG,
      dataUrl: TINY_PNG,
      showTranslated: true
    });
    assert.equal(sameSwap.ok, true);

    // Toggling off restores original src & picture srcset.
    const restored = await ctx.sendCommand("swapImageSrc", {
      imageId: imgEntry.id,
      imageUrl: TINY_PNG,
      dataUrl: TINY_PNG,
      showTranslated: false
    });
    assert.equal(restored.ok, true);
    assert.equal(img.getAttribute("src"), "https://manga.example/p1.png");

    // Failed decode triggers restore + canvas fallback.
    img.decode = async () => { throw new Error("CSP blocked data:"); };
    const fallbackSwap = await ctx.sendCommand("swapImageSrc", {
      imageId: imgEntry.id,
      imageUrl: "https://manga.example/p1.png",
      dataUrl: TINY_PNG,
      showTranslated: true
    });
    assert.equal(typeof fallbackSwap.ok, "boolean");

    // Version mismatch is rejected cleanly.
    const mismatch = await ctx.sendCommand("swapImageSrc", {
      imageId: imgEntry.id,
      imageUrl: "https://manga.example/p1.png",
      dataUrl: TINY_PNG,
      showTranslated: true,
      imageVersion: 999
    });
    assert.equal(mismatch.ok, false);

    // Clear all badges + restore/show translated text commands.
    assert.equal((await ctx.sendCommand("updateImageTranslationBadges", { updates: [], clearAll: true })).ok, true);
    assert.equal((await ctx.sendCommand("restoreOriginalText", { clearBadges: true })).ok, true);
    assert.equal((await ctx.sendCommand("showTranslatedText")).ok, true);
  } finally {
    ctx.cleanup();
  }
});

test("fetchImageBase64 supports discovered img, cache hit, offline failure, and watch commands", async () => {
  const ctx = await loadContent({
    url: "https://art.example/gallery",
    html: `<!doctype html><html><body>
      <canvas id="cv" width="64" height="64"></canvas>
      <svg id="sv" width="80" height="80"><script>bad()</script><rect width="80" height="80" /></svg>
      <img id="im" src="https://art.example/pic.png" width="100" height="100" />
      <p>Sample paragraph text for translation watching.</p>
    </body></html>`
  });
  try {
    const cv = ctx.document.getElementById("cv");
    const sv = ctx.document.getElementById("sv");
    const im = ctx.document.getElementById("im");
    cv.getBoundingClientRect = () => ({ left: 0, top: 0, right: 64, bottom: 64, width: 64, height: 64 });
    sv.getBoundingClientRect = () => ({ left: 0, top: 0, right: 80, bottom: 80, width: 80, height: 80 });
    im.getBoundingClientRect = () => ({ left: 0, top: 0, right: 100, bottom: 100, width: 100, height: 100 });
    Object.defineProperty(im, "complete", { value: true, configurable: true });
    Object.defineProperty(im, "naturalWidth", { value: 100, configurable: true });
    Object.defineProperty(im, "naturalHeight", { value: 100, configurable: true });

    ctx.window.HTMLCanvasElement.prototype.getContext = () => ({ drawImage() {} });
    ctx.window.HTMLCanvasElement.prototype.toDataURL = () => TINY_PNG;
    ctx.window.createImageBitmap = async () => ({ width: 80, height: 80, close() {} });
    ctx.window.AbortSignal.timeout = () => undefined;

    const pngBytes = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    ctx.window.content = {
      fetch: async () => ({
        ok: true,
        blob: async () => new ctx.window.Blob([pngBytes], { type: "image/png" })
      })
    };
    ctx.window.fetch = async () => ({
      ok: true,
      blob: async () => new ctx.window.Blob([pngBytes], { type: "image/png" })
    });

    const extracted = await ctx.sendCommand("extractTextBlocks", { includeImages: true });
    assert.ok(extracted.images.length >= 1);
    const imEntry = extracted.images.find((e) => e.src.includes("pic.png"));
    assert.ok(imEntry);

    const imRes = await ctx.sendCommand("fetchImageBase64", { imageId: imEntry.id, imageUrl: "https://art.example/pic.png" });
    assert.ok(imRes.dataUrl.startsWith("data:image/png;base64,"));

    // Subsequent non-bypass fetch hits originalImageBytes cache.
    const imCached = await ctx.sendCommand("fetchImageBase64", { imageId: imEntry.id, imageUrl: "https://art.example/pic.png" });
    assert.equal(imCached.dataUrl, imRes.dataUrl);

    // Offline-only with failing cache returns without throwing.
    ctx.window.content.fetch = async () => ({ ok: false });
    ctx.window.fetch = async () => ({ ok: false });
    const imOffline = await ctx.sendCommand("fetchImageBase64", {
      imageId: imEntry.id,
      imageUrl: "https://art.example/pic.png",
      bypassCache: true,
      offlineOnly: true
    });
    assert.equal(imOffline.dataUrl, undefined);

    // Watch/ack discovery lifecycle for text and images.
    assert.equal((await ctx.sendCommand("watchTextTranslation", { enabled: true, initial: extracted.blocks })).ok, true);
    assert.equal((await ctx.sendCommand("setActiveImageTranslationWatch", { enabled: true, visibleOnly: false, initialImages: extracted.images })).ok, true);
    assert.equal((await ctx.sendCommand("ackTranslationDiscovery", { reportId: "r-1", failedImageIds: [imEntry.id], failedBlockIds: ["b1"], skipped: false })).ok, true);
    assert.equal((await ctx.sendCommand("watchTextTranslation", { enabled: false })).ok, true);
    assert.equal((await ctx.sendCommand("setActiveImageTranslationWatch", { enabled: false })).ok, true);
  } finally {
    ctx.cleanup();
  }
});

test("setSiteCachedImagesMode triggers image observer, load/error events, and cleanup", async () => {
  const ctx = await loadContent({
    url: "https://reader.example/chapter",
    html: `<!doctype html><html><body><img id="pic" src="https://reader.example/1.png" width="120" height="120" /></body></html>`
  });
  try {
    const img = ctx.document.getElementById("pic");
    Object.defineProperty(img, "complete", { value: true, configurable: true });
    Object.defineProperty(img, "naturalWidth", { value: 120, configurable: true });
    Object.defineProperty(img, "naturalHeight", { value: 120, configurable: true });

    const onRes = await ctx.sendCommand("setSiteCachedImagesMode", { enabled: true });
    assert.equal(onRes.ok, true);

    img.dispatchEvent(new ctx.window.Event("load", { bubbles: false }));
    Object.defineProperty(img, "naturalWidth", { value: 0, configurable: true });
    img.dispatchEvent(new ctx.window.Event("error", { bubbles: false }));

    const offRes = await ctx.sendCommand("setSiteCachedImagesMode", { enabled: false });
    assert.equal(offRes.ok, true);
  } finally {
    ctx.cleanup();
  }
});
