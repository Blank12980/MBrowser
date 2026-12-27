import assert from "node:assert/strict";
import test from "node:test";
import { loadContent } from "./helpers/loadContent.mjs";

function installDomRuntimeStubs(content, { imgSrc = "https://cdn.example.org/pic.png" } = {}) {
  const win = content.window;
  Object.defineProperty(win.HTMLElement.prototype, "innerText", {
    configurable: true,
    get() { return this.textContent; },
    set(v) { this.textContent = v; }
  });
  win.requestIdleCallback = (cb) => { cb(); return 1; };
  win.scrollTo = (_x, y) => {
    Object.defineProperty(win, "scrollY", { configurable: true, value: Number(y) || 0 });
  };
  win.scrollBy = (_opts) => {
    Object.defineProperty(win, "scrollY", { configurable: true, value: (Number(win.scrollY) || 0) + 100 });
  };
  win.CSS = { escape: (s) => String(s).replace(/([^a-zA-Z0-9_-])/g, "\\$1") };

  const samplePng = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const sampleCss = "body { background: url('bg.png'); } @import 'extra.css';";

  class FakeXhr {
    constructor() {
      this.headers = {};
      this.responseType = "";
      this.status = 200;
      this.response = null;
      this.responseText = "";
    }
    open(method, url) { this.url = url; this.method = method; }
    setRequestHeader(k, v) { this.headers[k] = v; }
    getResponseHeader(name) {
      if (name.toLowerCase() === "content-type") {
        return String(this.url).endsWith(".css") ? "text/css" : "image/png";
      }
      return null;
    }
    send() {
      setTimeout(() => {
        if (String(this.url).includes("fail")) {
          this.status = 404;
          this.onload?.();
          return;
        }
        if (this.responseType === "blob") {
          const mime = String(this.url).endsWith(".css") ? "text/css" : "image/png";
          const bytes = String(this.url).endsWith(".css") ? new TextEncoder().encode("p{color:black}") : samplePng;
          this.response = new win.Blob([bytes], { type: mime });
        } else {
          this.responseText = String(this.url).endsWith("extra.css") ? "p{color:black}" : sampleCss;
        }
        this.onload?.();
      }, 0);
    }
  }

  win.XMLHttpRequest = FakeXhr;
  win.content = {
    fetch: async (url) => ({
      ok: !String(url).includes("bad"),
      url: String(url),
      async text() { return sampleCss; },
      async blob() {
        const mime = String(url).includes(".jpg") ? "application/octet-stream" : "image/png";
        const data = String(url).includes(".jpg") ? new Uint8Array([0xff, 0xd8, 0xff, 0xe0]) : samplePng;
        return new win.Blob([data], { type: mime });
      }
    })
  };
  win.fetch = async (url) => ({
    ok: !String(url).includes("bad"),
    status: String(url).includes("bad") ? 500 : 200,
    async blob() {
      return new win.Blob([samplePng], { type: "image/png" });
    }
  });
  win.HTMLCanvasElement.prototype.getContext = () => ({
    drawImage() {},
    getImageData: () => ({ data: new Uint8ClampedArray([10, 20, 30, 255]) }),
    putImageData() {}
  });
  win.HTMLCanvasElement.prototype.toDataURL = () => `data:image/png;base64,${Buffer.from(samplePng).toString("base64")}`;

  for (const el of content.document.querySelectorAll("p, h1, a, li, blockquote")) {
    el.getBoundingClientRect = () => ({ left: 10, top: 20, right: 220, bottom: 50, width: 210, height: 30 });
    el.getClientRects = () => [{ left: 10, top: 20, width: 210, height: 30 }];
  }
  const img = content.document.querySelector("img");
  if (img) {
    Object.defineProperty(img, "complete", { configurable: true, value: true });
    Object.defineProperty(img, "naturalWidth", { configurable: true, value: 120 });
    Object.defineProperty(img, "naturalHeight", { configurable: true, value: 80 });
    Object.defineProperty(img, "currentSrc", { configurable: true, value: imgSrc });
  }
}

test("content.js extracts reader article, agent context, DOM summary, and offline agent snapshots", async () => {
  const content = await loadContent({
    url: "https://docs.example.org/guide",
    html: `<!doctype html><html lang="ru"><head><title>Руководство</title></head><body>
      <main>
        <h1>Заголовок руководства по архитектуре</h1>
        <p id="lead">Подробный разбор модуля браузера с токеном Bearer secret123 внутри текста.</p>
        <blockquote>Цитата из технической спецификации проекта.</blockquote>
        <a id="next-link" href="https://docs.example.org/next">Следующий раздел</a>
      </main>
    </body></html>`
  });
  try {
    installDomRuntimeStubs(content);
    const reader = await content.sendCommand("extractReader");
    assert.equal(reader.title, "Руководство");
    assert.ok(reader.blocks.length >= 2);

    const ctx = await content.sendCommand("extractAgentContext", { includeDom: true });
    assert.ok(ctx.domSummary.includes("bodyStyle:"));
    assert.ok(ctx.text.includes("Заголовок руководства"));

    const summaryOnly = await content.sendCommand("extractDomSummary");
    assert.equal(summaryOnly.url, "https://docs.example.org/guide");

    const snap = await content.sendCommand("offlineAgentSnapshot");
    assert.equal(snap.revision, 1);
    assert.ok(snap.text.includes("[REDACTED]"));
    assert.ok(!snap.text.includes("secret123"));
    assert.equal(snap.links[0].label, "Следующий раздел");

    const resolved = await content.sendCommand("offlineAgentDomAction", { revision: 1, action: "resolve_link", elementId: 1 });
    assert.equal(resolved.href, "https://docs.example.org/next");

    const stale = await content.sendCommand("offlineAgentDomAction", { revision: 99, action: "scroll_down" });
    assert.equal(stale.error, "stale_snapshot");

    const badAction = await content.sendCommand("offlineAgentDomAction", { revision: 1, action: "delete_all" });
    assert.equal(badAction.error, "unsupported_action");
  } finally {
    content.cleanup();
  }
});

test("content.js captures full and cache snapshots with styles and extracted images", async () => {
  const content = await loadContent({
    url: "https://blog.example.org/post",
    html: `<!doctype html><html><head>
      <title>Статья</title>
      <style>body { color: #111; background-image: url("hero.png"); }</style>
      <link rel="stylesheet" href="https://blog.example.org/styles.css" />
    </head><body>
      <article>
        <p id="body-p">Основной текст статьи для архивации.</p>
        <img id="hero" src="https://blog.example.org/pic.png" />
        <img id="jpg" src="https://blog.example.org/photo.jpg" />
        <canvas id="chart" width="120" height="80"></canvas>
      </article>
    </body></html>`
  });
  try {
    installDomRuntimeStubs(content, { imgSrc: "https://blog.example.org/pic.png" });

    const light = await content.sendCommand("captureSnapshot", { includeAssets: false });
    assert.ok(light.htmlSnapshot.includes("Основной текст статьи"));

    const full = await content.sendCommand("captureSnapshot", {
      includeAssets: true,
      operationId: "op-1",
      extractImagesSeparately: true
    });
    assert.ok(full.htmlSnapshot.length > 0);
    assert.ok(Array.isArray(full.images));
    assert.ok(full.images.length >= 2);

    const cached = await content.sendCommand("captureCacheSnapshot");
    assert.ok(cached.htmlSnapshot.includes("Основной текст"));
  } finally {
    content.cleanup();
  }
});

test("content.js handles agent patches, undo, freeze, cosmetic css, autofill, selection replace, and form capture", async () => {
  const content = await loadContent({
    url: "https://app.example.org/login",
    html: `<!doctype html><html><body>
      <div id="ad-box" style="color:red">Старый текст</div>
      <form id="login-form">
        <input id="user" name="username" type="text" value="" />
        <input id="pwd" type="password" value="" />
        <button id="submit-btn" type="submit">Войти</button>
      </form>
      <p id="sel-target">Select me please</p>
    </body></html>`
  });
  try {
    installDomRuntimeStubs(content);

    await content.sendCommand("applyCosmeticCss", { css: "#ad-box { opacity: 0.5; }" });
    assert.ok(content.document.getElementById("mbrowser-adblock-site-cosmetic"));

    await content.sendCommand("applyAgentPatch", {
      css: "body{margin:0}",
      banner: "Патч применён",
      domOpsJson: JSON.stringify([
        { selector: "#ad-box", action: "set_text", value: "Новый текст" },
        { selector: "#ad-box", action: "set_style", value: "font-weight:bold" },
        { selector: "#ad-box", action: "insert_html", position: "beforeend", value: "<b>note</b>" }
      ])
    });
    assert.equal(content.document.getElementById("mbrowser-agent-banner").textContent, "Патч применён");
    assert.equal(content.document.querySelector("[data-mbrowser-agent-node='1']").textContent, "note");

    await content.sendCommand("undoAgentPatch");
    assert.equal(content.document.getElementById("mbrowser-agent-banner"), null);
    assert.equal(content.document.getElementById("ad-box").textContent, "Старый текст");

    await content.sendCommand("setPageFrozen", { frozen: true });
    assert.ok(content.document.getElementById("mbrowser-freeze-style"));
    await content.sendCommand("setPageFrozen", { frozen: false });
    assert.equal(content.document.getElementById("mbrowser-freeze-style"), null);

    assert.equal((await content.sendCommand("autofill", { username: "bob@example.org", password: "pw!" })).ok, false);
    assert.equal((await content.sendCommand("autofill", { username: "bob@example.org", password: "pw!", expectedHost: "evil.example.org" })).ok, false);
    const fillRes = await content.sendCommand("autofill", { username: "bob@example.org", password: "pw!", expectedHost: "app.example.org" });
    assert.equal(fillRes.ok, true);
    assert.equal(content.document.getElementById("user").value, "bob@example.org");
    assert.equal(content.document.getElementById("pwd").value, "pw!");

    // B118: script-dispatched (untrusted) submit events must not exfiltrate autofilled passwords.
    content.document.getElementById("login-form").dispatchEvent(new content.window.Event("submit", { bubbles: true }));
    assert.equal(content.portMessages.some((m) => m.type === "credentialsSubmitted"), false);

    await content.sendCommand("trackOfflineScroll", { enabled: true });
    await content.sendCommand("restoreScroll", { scrollY: 120 });

    const pNode = content.document.getElementById("sel-target").firstChild;
    const range = content.document.createRange();
    range.setStart(pNode, 0);
    range.setEnd(pNode, 6);
    const sel = content.window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
    const gotSel = await content.sendCommand("getSelection");
    assert.equal(gotSel.text, "Select");

    const rep = await content.sendCommand("replaceSelectedText", { id: "pt1", translatedText: "Выбери" });
    assert.equal(rep.ok, true);
    assert.ok(content.document.getElementById("sel-target").textContent.includes("Выбери"));

    const rest = await content.sendCommand("restoreSelectedText", { id: "pt1" });
    assert.equal(rest.ok, true);
    assert.equal(content.document.getElementById("sel-target").textContent, "Select me please");
  } finally {
    content.cleanup();
  }
});

test("selection translation preserves nested links/formatting on restore and supports re-apply without active selection", async () => {
  const content = await loadContent({
    html: `<!doctype html><html><body>
      <p id="rich">Begin <strong>part one</strong> <a href="/book">read it</a> end</p>
    </body></html>`
  });
  const { document, window } = content;
  try {
    const rich = document.getElementById("rich");
    const range = document.createRange();
    range.selectNodeContents(rich);
    const sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);

    assert.equal((await content.sendCommand("replaceSelectedText", { id: "rich1", translatedText: "Перевод" })).ok, true);
    assert.equal(rich.textContent, "Перевод");

    assert.equal((await content.sendCommand("restoreSelectedText", { id: "rich1" })).ok, true);
    assert.equal(rich.querySelector("strong")?.textContent, "part one");
    assert.equal(rich.querySelector("a")?.getAttribute("href"), "/book");

    assert.equal((await content.sendCommand("replaceSelectedText", { id: "rich1", translatedText: "Перевод 2" })).ok, true);
    assert.equal(rich.textContent, "Перевод 2");
  } finally {
    content.cleanup();
  }
});

test("captureSnapshot preserves URL-encoded SVGs separately, form states, and prefix-free pending tokens", async () => {
  const svgXml = '<svg xmlns="http://www.w3.org/2000/svg" width="120" height="80"><rect width="100%" height="100%" fill="blue"/></svg>';
  const encodedSvg = "data:image/svg+xml," + encodeURIComponent(svgXml);
  const failedImgs = Array.from({ length: 12 }, (_, i) => `<img src="https://cdn.example.org/img${i}.jpg">`).join("");
  const content = await loadContent({
    html: `<!doctype html><html><body>
      <img id="plain-svg" src="${encodedSvg}">
      <input id="chk" type="checkbox">
      <select id="sel"><option>Small</option><option>Big</option></select>
      <textarea id="ta">old</textarea>
      ${failedImgs}
    </body></html>`
  });
  try {
    content.window.XMLHttpRequest = class {
      open() {}
      setRequestHeader() {}
      send() { this.onerror(); }
    };
    content.document.getElementById("chk").checked = true;
    content.document.getElementById("sel").selectedIndex = 1;
    content.document.getElementById("ta").value = "edited note";

    const snap = await content.sendCommand("captureSnapshot", { includeAssets: true, extractImagesSeparately: true });
    assert.equal(snap.skippedResources, 0);
    assert.equal(snap.images.length, 1);
    assert.equal(snap.pendingAssets.length, 12);
    assert.ok(snap.pendingAssets.every((p) => p.token.endsWith("/")));

    const parsed = new content.window.DOMParser().parseFromString(snap.htmlSnapshot, "text/html");
    assert.ok(parsed.getElementById("plain-svg").getAttribute("src").startsWith("assets/img_0"));
    assert.equal(parsed.getElementById("chk").checked, true);
    assert.equal(parsed.getElementById("sel").value, "Big");
    assert.equal(parsed.getElementById("ta").value, "edited note");
  } finally {
    content.cleanup();
  }
});

test("offlineScroll flushes on pagehide and restoreScroll adapts proportionally without spurious 100% completion", async () => {
  const content = await loadContent();
  try {
    const w = content.window;
    Object.defineProperty(content.document.documentElement, "scrollHeight", { configurable: true, value: 1000 + w.innerHeight });
    await content.sendCommand("trackOfflineScroll", { enabled: true });
    w.scrollY = 750;
    w.dispatchEvent(new w.Event("scroll"));
    await new Promise((r) => setTimeout(r, 40));
    w.dispatchEvent(new w.PageTransitionEvent("pagehide", { persisted: false }));
    const savedOnHide = content.portMessages.filter((m) => m.type === "offlineScroll");
    assert.equal(savedOnHide.length, 1);
    assert.deepEqual(savedOnHide[0], { type: "offlineScroll", scrollPct: 75, scrollY: 750 });
  } finally {
    content.cleanup();
  }

  const shorter = await loadContent();
  try {
    const w = shorter.window;
    Object.defineProperty(shorter.document.documentElement, "scrollHeight", { configurable: true, value: 1000 + w.innerHeight });
    w.scrollTo = (_x, y) => {
      w.scrollY = Math.max(0, Math.min(y, 1000));
      w.dispatchEvent(new w.Event("scroll"));
    };
    await shorter.sendCommand("trackOfflineScroll", { enabled: true });
    await shorter.sendCommand("restoreScroll", { scrollY: 1200, scrollPct: 60 });
    await new Promise((r) => setTimeout(r, 650));
    assert.equal(w.scrollY, 600);
    assert.equal(shorter.portMessages.filter((m) => m.type === "offlineScroll").length, 0);
  } finally {
    shorter.cleanup();
  }
});
