import assert from "node:assert/strict";
import test from "node:test";
import { loadContent } from "./helpers/loadContent.mjs";

test("content.js enforces document_changed guard, extracts and translates DOM text, and restores originals", async () => {
  const content = await loadContent({
    url: "https://example.org/news#top",
    html: `<!doctype html><html lang="en"><body>
      <main>
        <p id="p1">  First paragraph  </p>
        <p id="p2" translate="no">Do not translate</p>
        <code>const x = 1;</code>
      </main>
    </body></html>`
  });
  try {
    // Give elements positive layout metrics in jsdom
    for (const el of content.document.querySelectorAll("p")) {
      el.getClientRects = () => [{ left: 0, top: 0, width: 200, height: 24 }];
      el.getBoundingClientRect = () => ({ left: 0, top: 10, right: 200, bottom: 34, width: 200, height: 24 });
    }

    // Wrong documentUrl returns document_changed
    const stale = await content.sendCommand("extractTextBlocks", {
      documentUrl: "https://other.example.com/page"
    });
    assert.deepEqual(stale, { error: "document_changed" });

    // Same document ignoring hash succeeds
    const extracted = await content.sendCommand("extractTextBlocks", {
      documentUrl: "https://example.org/news#bottom"
    });
    assert.equal(extracted.blocks.length, 1);
    assert.equal(extracted.blocks[0].text, "First paragraph");
    assert.equal(extracted.blocks[0].language, "en");

    const blkId = extracted.blocks[0].id;
    const applied = await content.sendCommand("applyTextTranslations", {
      items: [{ id: blkId, sourceText: "First paragraph", translatedText: "Первый абзац" }]
    });
    assert.equal(applied.appliedCount, 1);
    assert.equal(content.document.getElementById("p1").textContent, "  Первый абзац  ");

    const restored = await content.sendCommand("restoreOriginalText");
    assert.equal(restored.restoredCount, 1);
    assert.equal(content.document.getElementById("p1").textContent, "  First paragraph  ");

    const reapplied = await content.sendCommand("showTranslatedText");
    assert.equal(reapplied.appliedCount, 1);
    assert.equal(content.document.getElementById("p1").textContent, "  Первый абзац  ");
  } finally {
    content.cleanup();
  }
});

test("content.js collapses blocked ad frames and empty wrappers while preserving main content", async () => {
  const content = await loadContent({
    url: "https://publisher.org/story",
    html: `<!doctype html><html><body>
      <main id="main"><p>Article content</p></main>
      <div id="ad-box"><iframe id="ad-frame" src="https://ads.example.net/slot"></iframe></div>
    </body></html>`
  });
  try {
    content.emitRuntimeMessage({
      type: "collapseBlockedElements",
      items: [{ url: "https://ads.example.net/slot", type: "sub_frame" }]
    });

    const frame = content.document.getElementById("ad-frame");
    const box = content.document.getElementById("ad-box");
    const main = content.document.getElementById("main");

    assert.equal(frame.dataset.mbAdCollapsed, "1");
    assert.equal(frame.style.display, "none");
    assert.equal(box.dataset.mbAdCollapsed, "1");
    assert.equal(box.style.display, "none");
    assert.notEqual(main.style.display, "none");
  } finally {
    content.cleanup();
  }
});

test("content.js applies and undoes agent DOM/CSS patches cleanly", async () => {
  const content = await loadContent({
    url: "https://example.org/app",
    html: `<!doctype html><html><body><div id="banner">Popup</div><p id="title">Old Title</p></body></html>`
  });
  try {
    const ops = JSON.stringify([
      { selector: "#banner", action: "hide" },
      { selector: "#title", action: "set_text", value: "New Title" }
    ]);
    const res = await content.sendCommand("applyAgentPatch", {
      css: "#title { color: red; }",
      banner: "Edited by Agent",
      domOpsJson: ops
    });
    assert.deepEqual(res, { ok: true });
    assert.equal(content.document.getElementById("banner").style.display, "none");
    assert.equal(content.document.getElementById("title").textContent, "New Title");
    assert.ok(content.document.getElementById("mbrowser-agent-style"));
    assert.ok(content.document.getElementById("mbrowser-agent-banner"));

    await content.sendCommand("undoAgentPatch");
    assert.notEqual(content.document.getElementById("banner").style.display, "none");
    assert.equal(content.document.getElementById("title").textContent, "Old Title");
    assert.equal(content.document.getElementById("mbrowser-agent-style"), null);
    assert.equal(content.document.getElementById("mbrowser-agent-banner"), null);
  } finally {
    content.cleanup();
  }
});

test("content.js injects cosmetic CSS on http(s) top frame and skips fingerprint injection on loopback offline snapshots", async () => {
  const offline = await loadContent({
    url: "http://127.0.0.1:9001/mb-offline/snap-1/index.html",
    fingerprintJs: "window.__fpRan = true;",
    cosmeticCss: ".ad { display: none; }"
  });
  try {
    assert.equal(offline.window.__fpRan, undefined);
    assert.equal(offline.document.getElementById("mbrowser-adblock-cosmetic"), null);
  } finally {
    offline.cleanup();
  }

  const online = await loadContent({
    url: "https://news.example.org/",
    cosmeticCss: ".ad { display: none; }",
    pageZoomPercent: 120
  });
  try {
    const style = online.document.getElementById("mbrowser-adblock-cosmetic");
    assert.ok(style);
    assert.equal(style.textContent, ".ad { display: none; }");
    assert.equal(online.document.documentElement.style.zoom, "120%");

    await online.sendCommand("applyCosmeticResources", {
      css: ".promo { display: none; }",
      script: "window.__scriptletRan = 42;"
    });
    assert.equal(online.document.getElementById("mbrowser-adblock-site-cosmetic").textContent, ".promo { display: none; }");
    assert.equal(online.window.__scriptletRan, 42);

    await online.sendCommand("setPageZoom", { zoomPercent: 100 });
    assert.equal(online.document.documentElement.style.zoom, "");
  } finally {
    online.cleanup();
  }
});

test("content.js emits pageContentVisible via MutationObserver when visible DOM content appears", async () => {
  const content = await loadContent({
    url: "https://dynamic.example.org/",
    html: `<!doctype html><html><body><div id="root"></div></body></html>`
  });
  try {
    assert.equal(content.portMessages.some((m) => m.type === "pageContentVisible"), false);

    Object.defineProperty(content.document.body, "innerText", {
      configurable: true,
      get() { return content.document.body.textContent; }
    });
    const root = content.document.getElementById("root");
    const article = content.document.createElement("p");
    article.textContent = "A ".repeat(20) + "Rendered article text beyond threshold.";
    root.appendChild(article);

    // Debounced MutationObserver fires at ~150 ms without 350 ms interval polling
    await new Promise((resolve) => setTimeout(resolve, 260));
    const evt = content.portMessages.find((m) => m.type === "pageContentVisible");
    assert.ok(evt);
    assert.equal(evt.documentUrl, "https://dynamic.example.org/");
  } finally {
    content.cleanup();
  }
});

test("content.js collapses deep ad wrappers and cosmetic ad slots while preserving manga panels and lazy images", async () => {
  const content = await loadContent({
    url: "https://manga.example.org/read/ch-12",
    cosmeticCss: ".adsbygoogle, .site-ad-slot { display: none !important; }",
    html: `<!doctype html><html><body>
      <main id="manga-reader">
        <div id="chapter-heading"><p>Глава 12</p></div>
        <div id="manga-page-wrap">
          <img id="manga-page-1" data-src="https://cdn.manga.example.org/p1.webp" />
        </div>
        <div id="bg-panel" style="background-image: url('https://cdn.manga.example.org/p2.webp')"></div>
        <div id="deep-l1"><div id="deep-l2"><div id="deep-l3"><div id="deep-l4"><div id="deep-l5">
          <iframe id="blocked-ad-frame" src="https://ads.example.net/slot1"></iframe>
        </div></div></div></div></div>
        <div id="cosmetic-outer">
          <div id="cosmetic-label-wrap">
            <span>Реклама</span>
            <ins class="adsbygoogle" id="cosmetic-ins" style="display: none;"></ins>
          </div>
        </div>
        <div id="site-ad-outer">
          <div class="site-ad-slot" id="site-ad-slot" style="display: none;"></div>
        </div>
      </main>
    </body></html>`
  });
  try {
    content.emitRuntimeMessage({
      type: "collapseBlockedElements",
      items: [{ url: "https://ads.example.net/slot1", type: "sub_frame" }]
    });

    await content.sendCommand("applyCosmeticResources", {
      css: ".site-ad-slot { display: none !important; }",
      siteSelectors: [".site-ad-slot"],
      script: "window.__mangaTestScriptlet = (window.__mangaTestScriptlet || 0) + 1;"
    });
    // Re-delivering identical scriptlet does not execute it twice
    await content.sendCommand("applyCosmeticResources", {
      css: ".site-ad-slot { display: none !important; }",
      siteSelectors: [".site-ad-slot"],
      script: "window.__mangaTestScriptlet = (window.__mangaTestScriptlet || 0) + 1;"
    });
    assert.equal(content.window.__mangaTestScriptlet, 1);

    // 5-level blocked ad wrapper collapses cleanly without touching <main>
    for (const id of ["blocked-ad-frame", "deep-l5", "deep-l4", "deep-l3", "deep-l2", "deep-l1"]) {
      assert.equal(content.document.getElementById(id).dataset.mbAdCollapsed, "1");
      assert.equal(content.document.getElementById(id).style.display, "none");
    }
    assert.notEqual(content.document.getElementById("manga-reader").style.display, "none");

    // Cosmetic ad slots + label-only wrapper collapse
    assert.equal(content.document.getElementById("cosmetic-ins").dataset.mbAdCollapsed, "1");
    assert.equal(content.document.getElementById("cosmetic-label-wrap").dataset.mbAdCollapsed, "1");
    assert.equal(content.document.getElementById("cosmetic-outer").dataset.mbAdCollapsed, "1");
    assert.equal(content.document.getElementById("site-ad-slot").dataset.mbAdCollapsed, "1");
    assert.equal(content.document.getElementById("site-ad-outer").dataset.mbAdCollapsed, "1");

    // Manga content, lazy data-src images, and background-image panels stay intact
    assert.notEqual(content.document.getElementById("chapter-heading").style.display, "none");
    assert.notEqual(content.document.getElementById("manga-page-wrap").style.display, "none");
    assert.notEqual(content.document.getElementById("bg-panel").style.display, "none");

    // Dynamically appended ad slot collapses via MutationObserver
    const dynWrap = content.document.createElement("div");
    dynWrap.id = "dyn-ad-wrap";
    const dynAd = content.document.createElement("div");
    dynAd.className = "ad-banner";
    dynAd.style.display = "none";
    dynWrap.appendChild(dynAd);
    content.document.getElementById("manga-reader").appendChild(dynWrap);

    await new Promise((resolve) => setTimeout(resolve, 320));
    assert.equal(dynAd.dataset.mbAdCollapsed, "1");
    assert.equal(dynWrap.dataset.mbAdCollapsed, "1");
    assert.equal(dynWrap.style.display, "none");
  } finally {
    content.cleanup();
  }
});
