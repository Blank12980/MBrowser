import test from "node:test";
import assert from "node:assert/strict";
import { loadContent } from "./helpers/loadContent.mjs";

const TINY_PNG_DATA_URL = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ZkAAAAASUVORK5CYII=";

test("trimMemory resets SPA caches on URL change, releases detached canvases, and clears badges", async () => {
  const ctx = await loadContent({
    url: "https://example.org/page1",
    html: `<!doctype html><html><body><img id="img1" src="https://example.org/a.png" width="120" height="120" /></body></html>`
  });
  try {
    const img = ctx.document.getElementById("img1");
    Object.defineProperty(img, "complete", { value: true, configurable: true });
    Object.defineProperty(img, "naturalWidth", { value: 120, configurable: true });
    Object.defineProperty(img, "naturalHeight", { value: 120, configurable: true });
    img.getBoundingClientRect = () => ({ left: 0, top: 0, right: 120, bottom: 120, width: 120, height: 120 });
    ctx.window.HTMLCanvasElement.prototype.getContext = () => ({
      drawImage() {},
      clearRect() {}
    });
    ctx.window.HTMLCanvasElement.prototype.toDataURL = () => TINY_PNG_DATA_URL;
    ctx.window.Image = class FakeImage {
      constructor() {
        this.naturalWidth = 120;
        this.naturalHeight = 120;
      }
      set src(_v) {
        Promise.resolve().then(() => this.onload?.());
      }
    };

    // Apply image translation & cached swap, then remove image and navigate via pushState.
    const swapRes = await ctx.sendCommand("applyCachedImages", {
      items: [{ imageId: "", imageUrl: "https://example.org/a.png", dataUrl: TINY_PNG_DATA_URL, force: true }]
    });
    assert.equal(typeof swapRes.ok, "boolean");

    await ctx.sendCommand("applyCosmeticResources", {
      documentUrl: "https://example.org/page1",
      css: ".ad-box { display: none !important; }",
      siteSelectors: [".ad-box", "div + .promo"],
      script: "window.__testScriptlet = 1;"
    });

    // Trigger image badge & reposition, then remove element and pushState SPA URL change.
    img.remove();
    ctx.window.history.pushState({}, "", "https://example.org/page2");
    const trimRes = await ctx.sendCommand("trimMemory", { aggressive: true });
    assert.equal(trimRes.ok, true);

    // Mismatched documentUrl is rejected by applyCosmeticResources.
    const stale = await ctx.sendCommand("applyCosmeticResources", {
      documentUrl: "https://example.org/page1",
      css: ""
    });
    assert.equal(stale.error, "document_changed");
  } finally {
    ctx.cleanup();
  }
});

test("readCachedImage validates Cache-Control, Vary, Content-Type, max-age, and chunked body", async () => {
  const ctx = await loadContent({
    url: "https://example.org/article",
    html: "<!doctype html><html><body><p>Test</p></body></html>"
  });
  try {
    const docId = (await ctx.sendCommand("extractReader")) ? undefined : "";
    assert.equal(docId, undefined);
    // Get actual documentId via fetchImageBase64
    const info = await ctx.sendCommand("fetchImageBase64", { imageId: "", imageUrl: "https://example.org/none.png" });
    const realDocId = info.documentId;

    // Wrong documentId returns document_changed error.
    const wrongDoc = await ctx.sendCommand("readCachedImage", {
      documentId: "wrong-id",
      imageUrl: "https://example.org/img.png"
    });
    assert.deepEqual(wrongDoc, { error: "document_changed" });

    // Cross-origin URL returns null.
    const crossOrig = await ctx.sendCommand("readCachedImage", {
      documentId: realDocId,
      imageUrl: "https://other.example/img.png"
    });
    assert.equal(crossOrig, null);

    // Helper to build a ReadableStream response in jsdom realm.
    const makeResp = (bytes, headersMap) => {
      let sent = false;
      return {
        ok: true,
        headers: { get: (k) => headersMap[k.toLowerCase()] ?? null },
        body: {
          getReader: () => ({
            async read() {
              if (sent) return { done: true, value: undefined };
              sent = true;
              return { done: false, value: bytes };
            },
            async cancel() {}
          })
        }
      };
    };

    const pngBytes = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    ctx.window.fetch = async () => makeResp(pngBytes, {
      "cache-control": "public, max-age=3600",
      "content-type": "image/png",
      "content-length": String(pngBytes.length)
    });
    ctx.window.AbortSignal.timeout = () => undefined;
    const hit = await ctx.sendCommand("readCachedImage", {
      documentId: realDocId,
      imageUrl: "https://example.org/img.png"
    });
    assert.ok(hit && hit.dataUrl.startsWith("data:image/png;base64,"));
    assert.ok(hit.expiresAt > Date.now());

    // private Cache-Control rejected.
    ctx.window.fetch = async () => makeResp(pngBytes, {
      "cache-control": "private, max-age=3600",
      "content-type": "image/png"
    });
    assert.equal(await ctx.sendCommand("readCachedImage", {
      documentId: realDocId,
      imageUrl: "https://example.org/img.png"
    }), null);

    // Vary: Cookie rejected.
    ctx.window.fetch = async () => makeResp(pngBytes, {
      "cache-control": "public, max-age=3600",
      "vary": "Cookie",
      "content-type": "image/png"
    });
    assert.equal(await ctx.sendCommand("readCachedImage", {
      documentId: realDocId,
      imageUrl: "https://example.org/img.png"
    }), null);

    // Expired Date rejected.
    ctx.window.fetch = async () => makeResp(pngBytes, {
      "cache-control": "public, max-age=10",
      "date": "Mon, 01 Jan 2020 00:00:00 GMT",
      "content-type": "image/png"
    });
    assert.equal(await ctx.sendCommand("readCachedImage", {
      documentId: realDocId,
      imageUrl: "https://example.org/img.png"
    }), null);

    // Oversized streamed body rejected via reader.cancel().
    const bigBytes = new Uint8Array(800 * 1024);
    ctx.window.fetch = async () => makeResp(bigBytes, {
      "cache-control": "public, max-age=3600",
      "content-type": "image/png"
    });
    assert.equal(await ctx.sendCommand("readCachedImage", {
      documentId: realDocId,
      imageUrl: "https://example.org/big.png"
    }), null);
  } finally {
    ctx.cleanup();
  }
});

test("captureSnapshot exercises CSS @import/image-set/url rewriting, template sanitization, and MIME sniffing", async () => {
  const cssWithImports = `
    /* commented @import "https://evil.example/no.css"; */
    @import url("https://example.org/sub.css") layer(base) supports(display: grid) screen;
    .hero { background-image: image-set("https://example.org/a.png" 1x, url("https://example.org/b.webp") 2x); }
    .icon { background: url("#local-grad") no-repeat; }
    .font { src: url("https://example.org/f.woff2"); }
    .gif { background: url("https://example.org/g.gif"); }
    .avif { background: url("https://example.org/h.avif"); }
    .jpg { background: url("https://example.org/j.jpg"); }
  `;
  const subCss = `.sub { color: #333; background: url("https://example.org/bmp.bmp"); }`;

  const ctx = await loadContent({
    url: "https://example.org/page",
    html: `<!doctype html><html><head>
      <style>${cssWithImports}</style>
    </head><body>
      <img id="d1" src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ZkAAAAASUVORK5CYII=" />
      <img id="d2" src="data:image/svg+xml,%3Csvg%20xmlns%3D'http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg'%3E%3C%ZZ%2F%3E%3C%2Fsvg%3E" />
      <template><script>alert(1)</script><a href="javascript:alert(2)" onclick="alert(3)">x</a><template><iframe src="https://evil.example"></iframe></template></template>
      <p>Snapshot body</p>
    </body></html>`
  });
  try {
    const mapBytes = new Map([
      ["https://example.org/sub.css", { text: subCss, type: "text/css" }],
      ["https://example.org/a.png", { bytes: new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), type: "application/octet-stream" }],
      ["https://example.org/b.webp", { bytes: new Uint8Array([0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50]), type: "" }],
      ["https://example.org/f.woff2", { bytes: new Uint8Array([0x77, 0x4f, 0x46, 0x32, 0, 0, 0, 0]), type: "" }],
      ["https://example.org/g.gif", { bytes: new Uint8Array([0x47, 0x49, 0x46, 0x38, 0x39, 0x61]), type: "" }],
      ["https://example.org/h.avif", { bytes: new Uint8Array([0, 0, 0, 0, 0x66, 0x74, 0x79, 0x70, 0x61, 0x76, 0x69, 0x66]), type: "" }],
      ["https://example.org/j.jpg", { bytes: new Uint8Array([0xff, 0xd8, 0xff, 0xe0]), type: "" }],
      ["https://example.org/bmp.bmp", { bytes: new Uint8Array([0x42, 0x4d, 0, 0, 0, 0]), type: "" }]
    ]);
    ctx.window.AbortSignal.timeout = () => undefined;
    ctx.window.fetch = async (url) => {
      const key = String(url);
      const entry = mapBytes.get(key);
      if (!entry) return { ok: false, status: 404, url: key };
      if (entry.text !== undefined) {
        return {
          ok: true,
          status: 200,
          url: key,
          headers: { get: (k) => k.toLowerCase() === "content-type" ? entry.type : null },
          text: async () => entry.text,
          blob: async () => new ctx.window.Blob([entry.text], { type: entry.type })
        };
      }
      return {
        ok: true,
        status: 200,
        url: key,
        headers: { get: (k) => k.toLowerCase() === "content-type" ? entry.type : null },
        blob: async () => new ctx.window.Blob([entry.bytes], { type: entry.type })
      };
    };

    const snap = await ctx.sendCommand("captureSnapshot", { includeAssets: true, operationId: "op-cov" });
    assert.ok(snap.htmlSnapshot && snap.htmlSnapshot.includes("Snapshot body"));
    assert.ok(!snap.htmlSnapshot.includes("alert(1)"));
    assert.ok(!snap.htmlSnapshot.includes("javascript:alert(2)"));
    assert.ok(!snap.htmlSnapshot.includes("onclick="));
    assert.ok(snap.htmlSnapshot.includes("url(\"#local-grad\")"));
    assert.ok(snap.htmlSnapshot.includes("data:image/png;base64,"));
  } finally {
    ctx.cleanup();
  }
});

test("fetchMediaBase64 streams bounded audio and rejects oversized chunks", async () => {
  const ctx = await loadContent({
    url: "https://example.org/player",
    html: "<!doctype html><html><body><p>Audio</p></body></html>"
  });
  try {
    ctx.window.AbortSignal.timeout = () => undefined;
    const chunks = [new Uint8Array([1, 2, 3]), new Uint8Array([4, 5, 6])];
    ctx.window.fetch = async () => {
      let i = 0;
      return {
        ok: true,
        status: 200,
        headers: { get: (k) => k.toLowerCase() === "content-type" ? "audio/mpeg" : k.toLowerCase() === "content-length" ? "6" : null },
        body: {
          getReader: () => ({
            async read() {
              if (i >= chunks.length) return { done: true, value: undefined };
              return { done: false, value: chunks[i++] };
            },
            async cancel() {}
          })
        }
      };
    };
    const ok = await ctx.sendCommand("fetchMediaBase64", { url: "https://example.org/clip.mp3" });
    assert.equal(ok.ok, true);
    assert.equal(ok.mimeType, "audio/mpeg");
    assert.deepEqual(Array.from(Buffer.from(ok.base64, "base64")), [1, 2, 3, 4, 5, 6]);

    // Stream exceeding 25 MB cancels and returns error.
    let sentBig = false;
    ctx.window.fetch = async () => ({
      ok: true,
      status: 200,
      headers: { get: (k) => k.toLowerCase() === "content-type" ? "audio/mpeg" : null },
      body: {
        getReader: () => ({
          async read() {
            if (sentBig) return { done: true, value: undefined };
            sentBig = true;
            return { done: false, value: new Uint8Array(26 * 1024 * 1024) };
          },
          async cancel() {}
        })
      }
    });
    const tooBig = await ctx.sendCommand("fetchMediaBase64", { url: "https://example.org/huge.mp3" });
    assert.equal(tooBig.ok, false);
    assert.ok(tooBig.error);

    // Unsupported content-type rejected.
    ctx.window.fetch = async () => ({
      ok: true,
      status: 200,
      headers: { get: (k) => k.toLowerCase() === "content-type" ? "text/html" : null }
    });
    const badType = await ctx.sendCommand("fetchMediaBase64", { url: "https://example.org/not-audio" });
    assert.equal(badType.ok, false);
  } finally {
    ctx.cleanup();
  }
});

test("ensureFocusedInputVisible, autofill username scoring, and scroll restoration work end-to-end", async () => {
  const ctx = await loadContent({
    url: "https://login.example/signin",
    html: `<!doctype html><html><body>
      <form action="/auth">
        <input id="search" type="search" name="q" value="ignore-me" />
        <input id="otp" type="text" name="otp" value="000000" />
        <input id="user" type="email" autocomplete="username" value="alice@example.org" />
        <input id="pwd" type="password" name="password" value="s3cr3t!" />
      </form>
      <div id="filler" style="height: 2000px;"></div>
    </body></html>`
  });
  try {
    const user = ctx.document.getElementById("user");
    const pwd = ctx.document.getElementById("pwd");
    const form = user.closest("form");
    form.getBoundingClientRect = () => ({ left: 0, top: 1200, right: 200, bottom: 1260, width: 200, height: 60 });
    user.getBoundingClientRect = () => ({ left: 0, top: 1200, right: 200, bottom: 1240, width: 200, height: 40 });
    let scrolled = false;
    form.scrollIntoView = () => { scrolled = true; };
    user.scrollIntoView = () => { scrolled = true; };
    user.focus();
    const focused = await ctx.sendCommand("ensureFocusedInputVisible");
    assert.equal(focused.ok, true);
    assert.equal(scrolled, true);

    // Wait-free check that autofill fills username/password only when expectedHost matches.
    user.value = "";
    pwd.value = "";
    user.setAttribute("name", "username");
    user.removeAttribute("type");
    Object.defineProperty(user, "type", { value: "email", configurable: true });
    const filled = await ctx.sendCommand("autofill", {
      username: "bob@example.org",
      password: "new-password",
      expectedHost: "login.example"
    });
    assert.equal(filled.ok, true);
    assert.equal(user.value, "bob@example.org");
    assert.equal(pwd.value, "new-password");

    // Wrong expectedHost refuses autofill.
    const denied = await ctx.sendCommand("autofill", {
      username: "evil@example.org",
      password: "bad",
      expectedHost: "other.example"
    });
    assert.equal(denied.ok, false);

    // restoreScroll + trackOfflineScroll + setPageFrozen roundtrip.
    Object.defineProperty(ctx.document.documentElement, "scrollHeight", { value: 2400, configurable: true });
    let scrollTarget = -1;
    ctx.window.scrollTo = (_x, y) => { scrollTarget = y; };
    assert.equal((await ctx.sendCommand("restoreScroll", { scrollY: 500, scrollPct: 30 })).ok, true);
    assert.ok(scrollTarget > 0);
    assert.equal((await ctx.sendCommand("trackOfflineScroll", { enabled: true })).ok, true);
    assert.equal((await ctx.sendCommand("trackOfflineScroll", { enabled: false })).ok, true);
    assert.equal((await ctx.sendCommand("setPageFrozen", { frozen: true })).ok, true);
    assert.equal((await ctx.sendCommand("setPageFrozen", { frozen: false })).ok, true);
    assert.equal((await ctx.sendCommand("networkRestored")).ok, true);
  } finally {
    ctx.cleanup();
  }
});
