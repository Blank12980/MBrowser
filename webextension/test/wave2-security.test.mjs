import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";
import { loadContent } from "./helpers/loadContent.mjs";

test("B130-B134, B136-B140, B143: background proxy/header/adblock hardening", async () => {
  const bg = await loadBackground();
  try {
    // B133: tabs.onRemoved registered; early bindPrivateTab survives updateConfig before policy arrives
    assert.equal(bg.browser.tabs.onRemoved.listeners.length, 1);
    const earlyBind = await bg.sendRuntimeMessage(
      { type: "bindPrivateTab", policyId: "p-early" },
      { tab: { id: 42, incognito: true }, frameId: 0 }
    );
    assert.equal(earlyBind.ok, true);

    bg.sendNativeConfig({
      adblock: {
        adGuardEnabled: true,
        uBlockEnabled: false,
        hasRustSubscriptions: true,
        adGuardRules: [
          { domain: "ads.example.", pathPrefix: "/ad?id=1", isException: false, raw: "||ads.example/ad?id=1^" },
          { domain: "exc.example", pathPrefix: "", isException: true, important: false, raw: "@@||exc.example^" },
          { domain: "allowdoc.example", pathPrefix: "", isException: true, types: ["document"], raw: "@@||allowdoc.example^$document" },
          { domain: "tracker.net", pathPrefix: "", isException: false, raw: "||tracker.net^" }
        ],
        uBlockRules: []
      },
      proxy: {
        killSwitch: true,
        hasIncognitoTabs: true,
        hasAnyIncognitoTabs: true,
        incognitoDefaultProxy: { protocol: "socks5", host: "[2001:0db8:0000::0001]", port: 1080 },
        incognitoTabPolicies: { pFalse: false },
        siteRules: [
          { enabled: true, domainPattern: "evil.example", proxyAllSubresources: true, proxy: { protocol: "socks5", host: "10.0.0.5", port: 1080 } }
        ]
      },
      fingerprint: {
        sendClientHints: false,
        sendDnt: false,
        sendGpc: false,
        referrerPolicy: "origin",
        customHeaders: {
          "DNT": "1",
          "Sec-GPC": "1",
          "X-Valid": "ok",
          "Bad Header": "nope"
        }
      },
      cachedImagesDefault: false,
      cachedImageHosts: ["*.cache.example"],
      siteZoomLevels: { "example.com": 140 }
    }, 10);

    // B133: early bind survived updateConfig whose policies did not yet include p-early
    assert.equal(bg.evalInCtx('privateTabIds.get(42)?.policyId'), "p-early");
    bg.browser.tabs.onRemoved.dispatch(42);
    assert.equal(bg.evalInCtx('privateTabIds.has(42)'), false);

    // B130: unmapped incognito tab and tabId === -1 fail closed to privateRoute (never direct)
    const onProxy = bg.browser.proxy.onRequest.listeners[0];
    const unmapped = onProxy({ url: "https://ip.example/", incognito: true, tabId: 99, type: "main_frame" });
    assert.ok(Array.isArray(unmapped) && unmapped[0].type === "socks" && unmapped[0].host === "2001:db8::1");
    assert.equal(unmapped[1], null);
    const workerReq = onProxy({ url: "https://ip.example/", incognito: true, tabId: -1, type: "xmlhttprequest" });
    assert.ok(Array.isArray(workerReq) && workerReq[0].type === "socks");

    // B132: full loopback family matched, remote-to-loopback blocked under proxy/killSwitch & headers stripped
    for (const lb of ["127.0.0.2", "0.0.0.0", "[::]", "[::1]", "sub.localhost", "[::ffff:7f00:1]"]) {
      assert.equal(bg.evalInCtx(`isLoopbackHost(${JSON.stringify(lb)})`), true, `expected loopback: ${lb}`);
    }
    const r2lProxy = onProxy({
      url: "http://127.0.0.1:9999/internal",
      documentUrl: "https://evil.example/page",
      incognito: true,
      tabId: 1,
      type: "xmlhttprequest"
    });
    assert.ok(Array.isArray(r2lProxy) && r2lProxy[0].port === 1 && r2lProxy[1] === null);

    const onBeforeSend = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    const r2lHeaders = onBeforeSend({
      url: "http://127.0.0.1:9999/internal",
      documentUrl: "https://evil.example/page",
      incognito: true,
      tabId: 1,
      type: "xmlhttprequest",
      requestHeaders: [
        { name: "Cookie", value: "sid=secret" },
        { name: "X-MB-Archive-Token", value: "tok" },
        { name: "X-MB-Archive-Referer", value: "https://spoof.example/" }
      ]
    });
    assert.deepEqual(r2lHeaders, { cancel: true });

    // B136 & B137: opaque origin Referer stripped, Client Hints (incl. legacy) stripped, customHeaders cannot re-inject DNT/GPC
    const hdrRes = onBeforeSend({
      url: "https://dst.example/a",
      documentUrl: "file:///secret/doc.html",
      tabId: 2,
      incognito: false,
      requestHeaders: [
        { name: "Referer", value: "file:///secret/doc.html" },
        { name: "Sec-CH-Device-Memory", value: "8" },
        { name: "Device-Memory", value: "8" },
        { name: "Save-Data", value: "on" },
        { name: "DNT", value: "1" },
        { name: "Sec-GPC", value: "1" }
      ]
    });
    const hdrNames = new Set(hdrRes.requestHeaders.map(h => h.name.toLowerCase()));
    assert.equal(hdrNames.has("referer"), false);
    assert.equal(hdrNames.has("sec-ch-device-memory"), false);
    assert.equal(hdrNames.has("device-memory"), false);
    assert.equal(hdrNames.has("save-data"), false);
    assert.equal(hdrNames.has("dnt"), false);
    assert.equal(hdrNames.has("sec-gpc"), false);
    assert.equal(hdrNames.has("x-valid"), true);
    assert.equal(hdrNames.has("bad header"), false);

    // B136: wss treated as secure; "null" !== "null"
    assert.equal(bg.evalInCtx('computePolicyReferer("https://a.example/p", "wss://a.example/ws", "strict-origin")'), "https://a.example/");
    assert.equal(bg.evalInCtx('computePolicyReferer("file:///a", "file:///b", "same-origin")'), null);

    // B134 & B138: empty topHost is third-party; eTLD+1 isolates github.io and groups sibling subdomains
    assert.equal(bg.evalInCtx('getTopLevelHost({ url: "https://tracker.example/x", documentUrl: "about:blank", frameAncestors: [] })'), "");
    assert.equal(bg.evalInCtx('isSameSiteHost("tracker.example", "")'), false);
    assert.equal(bg.evalInCtx('isSameSiteHost("www.github.io", "evil.github.io")'), false);
    assert.equal(bg.evalInCtx('isSameSiteHost("app.example.com", "cdn.example.com")'), true);

    // B139: query string pathPrefix matches & local exception still queries Rust for $important
    const onBeforeReq = bg.browser.webRequest.onBeforeRequest.listeners[0];
    assert.deepEqual(onBeforeReq({
      url: "https://ads.example/ad?id=1",
      documentUrl: "https://news.example/",
      type: "script",
      tabId: 1
    }), { cancel: true });

    const beforeCount = bg.postedNativeMessages.filter(m => m.type === "checkAdblock").length;
    const excPromise = onBeforeReq({
      url: "https://exc.example/t.js",
      documentUrl: "https://news.example/",
      type: "script",
      tabId: 1
    });
    assert.equal(bg.postedNativeMessages.filter(m => m.type === "checkAdblock").length, beforeCount + 1);
    const excMsg = bg.postedNativeMessages.findLast(m => m.type === "checkAdblock");
    assert.equal(excMsg.localException, true);
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: excMsg.requestId, blocked: true, engine: "AdGuard", rule: "||exc.example^$important" });
    assert.deepEqual(await excPromise, { cancel: true });

    // B140: strict hostMatchesDomain + wildcard cachedImageHosts
    assert.equal(bg.evalInCtx('hostMatchesDomain("admin.example.com", "www.example.com")'), false);
    assert.equal(bg.evalInCtx('isCachedImageHost("sub.cache.example.")'), true);

    // B143: pageZoom Object.hasOwn & incognito isolation; proxyDNS check on socks
    assert.equal(bg.evalInCtx('pageZoom("constructor", { tab: { incognito: false } })'), 100);
    assert.equal(bg.evalInCtx('pageZoom("example.com", { tab: { incognito: true } })'), 100);
    assert.equal(bg.evalInCtx('pageZoom("example.com", { tab: { incognito: false } })'), 140);
    const badProxyDns = onBeforeSend({
      url: "https://ip.example/",
      incognito: true,
      tabId: 99,
      proxyInfo: { type: "socks", host: "2001:db8::1", port: 1080, proxyDNS: false },
      requestHeaders: []
    });
    assert.deepEqual(badProxyDns, { cancel: true });

    // B135: subframe cannot overwrite archiveTabHosts, x-mb-archive-referer header is ignored
    const topArch = await bg.sendRuntimeMessage(
      { type: "beginArchiveSession", documentUrl: "https://trusted.example/article" },
      { tab: { id: 77, incognito: false }, frameId: 0 }
    );
    assert.ok(topArch.token);
    await bg.sendRuntimeMessage(
      { type: "beginArchiveSession", documentUrl: "https://evil-frame.example/ad" },
      { tab: { id: 77, incognito: false }, frameId: 2 }
    );
    assert.equal(bg.evalInCtx('archiveTabHosts.get(77)?.docHost'), "trusted.example");
    const archHdrs = onBeforeSend({
      url: "https://trusted.example/img.png",
      tabId: 77,
      frameId: 0,
      incognito: false,
      requestHeaders: [
        { name: "X-MB-Archive-Token", value: topArch.token },
        { name: "X-MB-Archive-Referer", value: "https://spoofed.example/bad" }
      ]
    });
    const refHdr = archHdrs.requestHeaders.find(h => h.name.toLowerCase() === "referer");
    assert.equal(refHdr?.value, "https://trusted.example/");
  } finally {
    bg.cleanup();
  }
});

test("B112-B115, B118, B123-B124, B129, B261: content.js hardening regressions", async () => {
  const c = await loadContent({
    url: "https://secure.example.test/form",
    html: `<!doctype html><html><head>
      <style id="s0">/* @import url("https://evil.test/x.css"); */ p { color: black; }</style>
    </head><body>
      <form id="f1" action="https://secure.example.test/submit">
        <input type="text" name="email" value="alice@secret.test" />
        <input type="password" name="pwd" value="hunter2!" />
        <input type="text" name="cardNumber" autocomplete="cc-number" value="4111222233334444" />
        <input type="text" name="cvv" autocomplete="cc-csc" value="999" />
        <input type="text" name="revealedPwd" autocomplete="current-password" value="myVisiblePass" />
        <input type="text" name="api_token" value="tok_live_abc" />
        <textarea name="notes">Private secret note</textarea>
        <input type="submit" name="go" value="Submit" />
      </form>
      <a id="mail" href="mailto:hi@example.test">Mail</a>
      <a id="tel" href="tel:+123456">Tel</a>
      <video id="vid" src="https://cdn.example.test/v.mp4"></video>
      <audio id="aud" src="https://cdn.example.test/a.mp3"></audio>
      <svg id="svg1"><a id="svgLink" xlink:href="javascript:alert(1)"><rect/></a></svg>
      <img id="badData" src="data:text/html;base64,PHNjcmlwdD4=" />
      <p id="target"><span>Keep <b>me</b></span></p>
    </body></html>`
  });
  try {
    // B112: captureSnapshot excludes sensitive fields on both cache and full snapshots
    const light = await c.sendCommand("captureSnapshot", { includeAssets: false });
    const lightStr = JSON.stringify(light);
    for (const secret of ["alice@secret.test", "hunter2!", "4111222233334444", "999", "myVisiblePass", "tok_live_abc", "Private secret note", '"Submit"']) {
      assert.equal(lightStr.includes(secret), false, `light snapshot leaked ${secret}`);
    }

    // B113 + B123 + B124: rejects data:text/html;base64, preserves commented @import verbatim, preserves mailto/tel, strips video/audio/form action & svg javascript:
    const full = await c.sendCommand("captureSnapshot", { includeAssets: true, extractImagesSeparately: true });
    const parsed = new c.window.DOMParser().parseFromString(full.htmlSnapshot, "text/html");
    assert.equal(full.images.length, 0, "data:text/html;base64 must not be extracted as image");
    assert.equal(parsed.getElementById("s0").textContent.includes("/* @import url"), true);
    assert.equal(parsed.getElementById("s0").textContent.includes("mb_imp_"), false);
    assert.equal(parsed.getElementById("mail").getAttribute("href"), "mailto:hi@example.test");
    assert.equal(parsed.getElementById("tel").getAttribute("href"), "tel:+123456");
    assert.equal(parsed.getElementById("vid").getAttribute("src"), null);
    assert.equal(parsed.getElementById("aud").getAttribute("src"), null);
    assert.equal(parsed.getElementById("f1").getAttribute("action"), null);
    assert.equal(parsed.getElementById("svgLink").getAttribute("xlink:href"), null);
    assert.equal(JSON.stringify(full).includes("4111222233334444"), false);
    assert.equal(JSON.stringify(full).includes("tok_live_abc"), false);

    // B114: set_text blocks <style> & #mbrowser-agent-style, isolates invalid selector, restores child nodes cleanly
    await c.sendCommand("applyAgentPatch", {
      css: "p { font-size: 14px; }",
      domOpsJson: JSON.stringify([
        { action: "set_text", selector: "[[[bad", value: "ignored" },
        { action: "set_text", selector: "#s0", value: "@import url(https://evil.test/x.css);" },
        { action: "set_text", selector: "#mbrowser-agent-style", value: "body{display:none}" },
        { action: "set_text", selector: "#target", value: "Replaced" }
      ])
    });
    assert.equal(c.document.getElementById("s0").textContent, '/* @import url("https://evil.test/x.css"); */ p { color: black; }');
    assert.equal(c.document.getElementById("mbrowser-agent-style").textContent, "p { font-size: 14px; }");
    assert.equal(c.document.getElementById("target").textContent, "Replaced");
    await c.sendCommand("undoAgentPatch");
    assert.equal(c.document.getElementById("target").querySelector("b")?.textContent, "me");

    // B261 JS side: applyCosmeticResources rejects mismatched documentUrl
    const staleCosmetic = await c.sendCommand("applyCosmeticResources", {
      documentUrl: "https://other.example.test/page",
      css: ".x{display:none}",
      script: "window.__staleRan = true;"
    });
    assert.equal(staleCosmetic.error, "document_changed");
    assert.equal(c.window.__staleRan, undefined);
  } finally {
    c.cleanup();
  }

  // B115: autofill rejects http://, single-label hosts, and search-box fallback when form is null
  const insecure = await loadContent({
    url: "http://insecure.example/login",
    html: '<form><input type="text" name="q" /><input type="password" name="pass" /></form>'
  });
  try {
    const res = await insecure.sendCommand("autofill", { username: "alice", password: "pw", expectedHost: "insecure.example" });
    assert.equal(res.ok, false);
  } finally {
    insecure.cleanup();
  }

  const noForm = await loadContent({
    url: "https://single.example/login",
    html: '<input id="search" type="text" name="q" /><input id="pw" type="password" />'
  });
  try {
    const resSingle = await noForm.sendCommand("autofill", { username: "alice", password: "pw", expectedHost: "localhost" });
    assert.equal(resSingle.ok, false);
    const resNoForm = await noForm.sendCommand("autofill", { username: "alice", password: "pw", expectedHost: "single.example" });
    assert.equal(resNoForm.ok, true);
    assert.equal(noForm.document.getElementById("search").value, "", "must never type username into document search box");
    assert.equal(noForm.document.getElementById("pw").value, "pw");
  } finally {
    noForm.cleanup();
  }

  // B129: offline snapshot blocks applyCosmeticResources scriptlet
  const offline = await loadContent({ url: "http://127.0.0.1:45678/mb-offline/snap.html" });
  try {
    await offline.sendCommand("applyCosmeticResources", { script: "window.__offRan = true;" });
    assert.equal(offline.window.__offRan, undefined);
  } finally {
    offline.cleanup();
  }
});

test("B116, B118-B122, B125: media guards, overlay hidden state, decimation, and bfcache cleanup", async () => {
  const c = await loadContent({
    url: "https://media.example.test/watch",
    html: `<!doctype html><html><body>
      <form id="login" action="https://media.example.test/login">
        <input id="email" type="email" value="real@example.test" />
        <input id="otp" type="text" name="otp" value="123456" />
        <input id="pw" type="password" value="pw123" />
      </form>
      <img id="pic" src="https://media.example.test/a.png" width="300" height="200" />
    </body></html>`
  });
  try {
    // B116: fetchMediaBase64 rejects private/loopback URL from remote page & non-media Content-Type & uses same-origin creds
    const seenOpts = [];
    c.window.fetch = async (url, opts) => {
      seenOpts.push({ url, credentials: opts?.credentials, hasSignal: Boolean(opts?.signal) });
      if (String(url).includes("redir-priv")) {
        return { ok: true, status: 200, url: "http://127.0.0.1:8080/secret", headers: { get: () => "audio/mpeg" } };
      }
      return { ok: true, status: 200, url: String(url), headers: { get: k => k.toLowerCase() === "content-type" ? "text/html" : null } };
    };
    const privRes = await c.sendCommand("fetchMediaBase64", { url: "http://127.0.0.1:8080/a.mp3" });
    assert.equal(privRes.ok, false);
    const redirPriv = await c.sendCommand("fetchMediaBase64", { url: "https://media.example.test/redir-priv.mp3" });
    assert.equal(redirPriv.ok, false);
    assert.equal(seenOpts[0].credentials, "same-origin");
    assert.equal(seenOpts[0].hasSignal, true);
    const badMime = await c.sendCommand("fetchMediaBase64", { url: "https://media.example.test/page.mp3" });
    assert.equal(badMime.ok, false);

    // B118: untrusted submit rejected
    c.document.getElementById("login").dispatchEvent(new c.window.Event("submit", { bubbles: true }));
    await new Promise(r => setTimeout(r, 20));
    assert.equal(c.portMessages.filter(m => m.type === "credentialsSubmitted").length, 0);

    // B119: new overlays honor showingOriginalPage=true & missing imageId does not key under undefined
    const pic = c.document.getElementById("pic");
    Object.defineProperty(pic, "currentSrc", { configurable: true, value: "https://media.example.test/a.png" });
    await c.sendCommand("restoreOriginalText");
    await c.sendCommand("applyImageOverlays", {
      results: [{
        imageUrl: "https://media.example.test/a.png",
        blocks: [{ xPct: 0, yPct: 0, wPct: 50, hPct: 20, translatedText: "Hello" }]
      }]
    });
    assert.equal(c.document.querySelector("[data-mb-overlay='1']")?.hidden, true);
  } finally {
    c.cleanup();
  }
});
