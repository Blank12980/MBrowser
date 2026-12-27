import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";
import { loadContent } from "./helpers/loadContent.mjs";

test("background relays pluginBeforeRequest and pluginResponseHeaders safely", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, hasRustSubscriptions: false },
      proxy: { globalProxy: null, incognitoDefaultProxy: null, siteRules: [], killSwitch: true, hasIncognitoTabs: true, hasAnyIncognitoTabs: true },
      fingerprint: { sendClientHints: true, sendDnt: true, sendGpc: true, referrerPolicy: "default" },
      plugins: { hasNetworkIntercept: true, hasResponseHeaders: true }
    });

    const beforeReq = bg.browser.webRequest.onBeforeRequest.listeners[0];
    assert.ok(beforeReq);

    const pendingBlock = beforeReq({
      requestId: "r-block",
      url: "https://blocked.test/a.js",
      documentUrl: "https://site.test/",
      type: "script",
      tabId: 1
    });
    const blockQuery = bg.postedNativeMessages.find(m => m.type === "pluginBeforeRequest" && m.url.includes("blocked.test"));
    assert.ok(blockQuery);
    bg.sendNativeMessage({
      type: "pluginBeforeRequestResult",
      requestId: blockQuery.requestId,
      decision: { action: "block", reason: "test" }
    });
    assert.deepEqual(await pendingBlock, { cancel: true });

    const pendingRedir = beforeReq({
      requestId: "r-redir",
      url: "https://old.test/page",
      documentUrl: "https://site.test/",
      type: "main_frame",
      tabId: 1
    });
    const redirQuery = bg.postedNativeMessages.find(m => m.type === "pluginBeforeRequest" && m.url.includes("old.test"));
    bg.sendNativeMessage({
      type: "pluginBeforeRequestResult",
      requestId: redirQuery.requestId,
      decision: { action: "redirect", redirectUrl: "https://new.test/page" }
    });
    assert.deepEqual(await pendingRedir, { redirectUrl: "https://new.test/page" });

    // Request header patch stored and applied cleanly in onBeforeSendHeaders
    const pendingHdr = beforeReq({
      requestId: "r-req-hdr",
      url: "https://hdr.test/api",
      documentUrl: "https://site.test/",
      type: "xmlhttprequest",
      tabId: 1
    });
    const hdrQuery = bg.postedNativeMessages.find(m => m.type === "pluginBeforeRequest" && m.url.includes("hdr.test"));
    bg.sendNativeMessage({
      type: "pluginBeforeRequestResult",
      requestId: hdrQuery.requestId,
      decision: { action: "allow", addHeaders: { "X-Plugin-Req": "yes" }, removeHeaders: ["X-Remove"] }
    });
    assert.deepEqual(await pendingHdr, {});
    const sendOut = bg.browser.webRequest.onBeforeSendHeaders.listeners[0]({
      requestId: "r-req-hdr",
      url: "https://hdr.test/api",
      incognito: false,
      requestHeaders: [{ name: "X-Remove", value: "bye" }]
    });
    assert.equal(sendOut.requestHeaders.some(h => h.name === "X-Remove"), false);
    assert.equal(sendOut.requestHeaders.some(h => h.name === "X-Plugin-Req" && h.value === "yes"), true);

    // Response header hook preserves incognito Set-Cookie stripping
    const pendingResp = bg.browser.webRequest.onHeadersReceived.listeners[0]({
      requestId: "r-resp",
      url: "https://site.test/",
      statusCode: 200,
      type: "main_frame",
      incognito: true,
      responseHeaders: [
        { name: "Set-Cookie", value: "sid=secret" },
        { name: "Server", value: "hidden" },
        { name: "Content-Type", value: "text/html" }
      ]
    });
    const respQuery = bg.postedNativeMessages.find(m => m.type === "pluginResponseHeaders");
    assert.ok(respQuery);
    bg.sendNativeMessage({
      type: "pluginResponseHeadersResult",
      requestId: respQuery.requestId,
      decision: { removeHeaders: ["server"], addHeaders: { "X-Plugin": "ok", "Set-Cookie": "evil=1" } }
    });
    const respOut = await pendingResp;
    assert.equal(respOut.responseHeaders.some(h => h.name.toLowerCase() === "set-cookie"), false);
    assert.equal(respOut.responseHeaders.some(h => h.name.toLowerCase() === "server"), false);
    assert.equal(respOut.responseHeaders.some(h => h.name === "X-Plugin" && h.value === "ok"), true);
  } finally {
    bg.cleanup();
  }
});

test("content applies declarative plugin patches, undoes them, and gates JS strictly", async () => {
  const content = await loadContent();
  const { window, document } = content;
  try {
    window.__pluginRan = false;
    await content.sendCommand("applyPluginPatch", {
      css: "main { max-width: 700px; }",
      banner: "Plugin active",
      domOpsJson: JSON.stringify([{ action: "hide", selector: "main" }]),
      js: "window.__pluginRan = true;",
      allowJs: false
    });
    assert.equal(document.getElementById("mbrowser-agent-style")?.textContent, "main { max-width: 700px; }");
    assert.equal(document.querySelector("main").style.display, "none");
    assert.equal(window.__pluginRan, false);

    await content.sendCommand("undoPluginPatch", {});
    assert.equal(document.getElementById("mbrowser-agent-style"), null);
    assert.equal(document.querySelector("main").style.display, "");
  } finally {
    content.cleanup();
  }
});

test("background enforces plugin redirect SSRF checks, header hardening, adblock chaining, and cleanup", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: true, uBlockEnabled: false, hasRustSubscriptions: true, adGuardDomains: ["localblock.test"], adGuardRules: [{ raw: "||localblock.test^", host: "localblock.test", important: false, thirdParty: false, firstPartyOnly: false, pathPrefix: "", types: [], excludedTypes: [], domains: [], excludedDomains: [], engine: "AdGuard" }] },
      proxy: { globalProxy: null, incognitoDefaultProxy: null, siteRules: [], killSwitch: true, hasIncognitoTabs: true, hasAnyIncognitoTabs: true },
      fingerprint: { sendClientHints: false, sendDnt: false, sendGpc: false, referrerPolicy: "no-referrer" },
      plugins: { hasNetworkIntercept: true, hasResponseHeaders: true, hasAdblockOverride: true }
    });

    const beforeReq = bg.browser.webRequest.onBeforeRequest.listeners[0];
    const beforeSend = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    const headersRecv = bg.browser.webRequest.onHeadersReceived.listeners[0];
    const onErrListeners = bg.browser.webRequest.onErrorOccurred.listeners;
    assert.ok(beforeReq && beforeSend && headersRecv && onErrListeners.length >= 2);

    // B32: unsafe redirects to loopback / link-local / IPv6 loopback are blocked
    for (const badTarget of [
      "http://127.0.0.1:12345/mb-offline/x",
      "http://[::1]:8080/",
      "http://169.254.169.254/latest/meta-data/"
    ]) {
      const url = `https://ext-${badTarget.length}.test/a`;
      const pending = beforeReq({ requestId: `r-ssrf-${badTarget}`, url, type: "main_frame", tabId: 1 });
      const ab = bg.postedNativeMessages.findLast(m => m.type === "checkAdblock" && m.url === url);
      assert.ok(ab, `Expected checkAdblock for ${url}`);
      bg.sendNativeMessage({ type: "checkAdblockResult", requestId: ab.requestId, blocked: false, engine: "none" });
      await new Promise(r => setImmediate(r));
      const plg = bg.postedNativeMessages.findLast(m => m.type === "pluginBeforeRequest" && m.url === url);
      assert.ok(plg, `Expected pluginBeforeRequest for ${url}`);
      bg.sendNativeMessage({ type: "pluginBeforeRequestResult", requestId: plg.requestId, decision: { action: "redirect", redirectUrl: badTarget } });
      assert.deepEqual(await pending, {}, `Expected redirect blocked for ${badTarget}`);
    }

    // B30: checkAdblock allow chains into pluginBeforeRequest, even when local domain matches with hasAdblockOverride
    const pendingChain = beforeReq({ requestId: "r-chain", url: "https://localblock.test/ok", type: "script", tabId: 1 });
    const abChain = bg.postedNativeMessages.findLast(m => m.type === "checkAdblock" && m.url === "https://localblock.test/ok");
    assert.ok(abChain);
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: abChain.requestId, blocked: false, engine: "PluginAllow" });
    await new Promise(r => setImmediate(r));
    const plgChain = bg.postedNativeMessages.findLast(m => m.type === "pluginBeforeRequest" && m.url === "https://localblock.test/ok");
    assert.ok(plgChain);
    bg.sendNativeMessage({ type: "pluginBeforeRequestResult", requestId: plgChain.requestId, decision: { action: "block" } });
    assert.deepEqual(await pendingChain, { cancel: true });

    // B23 & B49: CSP & control chars rejected; existing header replaced (not duplicated); stripped privacy headers cannot be re-added
    const pendingResp = headersRecv({
      requestId: "r-hdr-sec",
      url: "https://sec.test/",
      statusCode: 200,
      type: "main_frame",
      incognito: false,
      responseHeaders: [{ name: "X-Custom", value: "old" }]
    });
    const respMsg = bg.postedNativeMessages.findLast(m => m.type === "pluginResponseHeaders" && m.url === "https://sec.test/");
    bg.sendNativeMessage({
      type: "pluginResponseHeadersResult",
      requestId: respMsg.requestId,
      decision: {
        addHeaders: {
          "Content-Security-Policy": "default-src *",
          "X\x07Bad": "1",
          "X-Custom": "new",
          "X-Bad-Val": "ok\x07val"
        }
      }
    });
    const respOut = await pendingResp;
    assert.equal(respOut.responseHeaders.some(h => h.name.toLowerCase() === "content-security-policy"), false);
    assert.equal(respOut.responseHeaders.some(h => h.name.includes("\x07")), false);
    assert.equal(respOut.responseHeaders.some(h => h.name === "X-Bad-Val"), false);
    assert.deepEqual(respOut.responseHeaders.filter(h => h.name.toLowerCase() === "x-custom"), [{ name: "X-Custom", value: "new" }]);

    // Privacy headers cannot be re-added on outbound requests
    const pendingOut = beforeReq({ requestId: "r-priv", url: "https://priv.test/", type: "main_frame", tabId: 1 });
    const abPriv = bg.postedNativeMessages.findLast(m => m.type === "checkAdblock" && m.url === "https://priv.test/");
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: abPriv.requestId, blocked: false, engine: "none" });
    await new Promise(r => setImmediate(r));
    const plgPriv = bg.postedNativeMessages.findLast(m => m.type === "pluginBeforeRequest" && m.url === "https://priv.test/");
    bg.sendNativeMessage({
      type: "pluginBeforeRequestResult",
      requestId: plgPriv.requestId,
      decision: { action: "allow", addHeaders: { "DNT": "1", "Sec-GPC": "1", "Sec-CH-UA": "fake", "X-Safe": "ok" } }
    });
    assert.deepEqual(await pendingOut, {});
    const sendOut = beforeSend({ requestId: "r-priv", url: "https://priv.test/", incognito: false, requestHeaders: [] });
    assert.equal(sendOut.requestHeaders.some(h => h.name.toLowerCase() === "dnt"), false);
    assert.equal(sendOut.requestHeaders.some(h => h.name.toLowerCase() === "sec-gpc"), false);
    assert.equal(sendOut.requestHeaders.some(h => h.name.toLowerCase() === "sec-ch-ua"), false);
    assert.equal(sendOut.requestHeaders.some(h => h.name === "X-Safe" && h.value === "ok"), true);

    // B31: onErrorOccurred clears pending plugin request headers
    const pendingDrop = beforeReq({ requestId: "r-drop", url: "https://drop.test/", type: "main_frame", tabId: 1 });
    const abDrop = bg.postedNativeMessages.findLast(m => m.type === "checkAdblock" && m.url === "https://drop.test/");
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: abDrop.requestId, blocked: false, engine: "none" });
    await new Promise(r => setImmediate(r));
    const plgDrop = bg.postedNativeMessages.findLast(m => m.type === "pluginBeforeRequest" && m.url === "https://drop.test/");
    bg.sendNativeMessage({
      type: "pluginBeforeRequestResult",
      requestId: plgDrop.requestId,
      decision: { action: "allow", addHeaders: { "X-Leaked": "yes" } }
    });
    await pendingDrop;
    for (const listener of onErrListeners) {
      listener({ requestId: "r-drop", error: "NS_ERROR_ABORT" });
    }
    const afterDrop = beforeSend({ requestId: "r-drop", url: "https://drop.test/", incognito: false, requestHeaders: [] });
    assert.equal((afterDrop.requestHeaders || []).some(h => h.name === "X-Leaked"), false);
  } finally {
    bg.cleanup();
  }
});

test("content blocks applyPluginPatch JS evaluation on offline snapshot pages (B46)", async () => {
  const content = await loadContent({ url: "http://127.0.0.1:45678/mb-offline/snap.html" });
  const { window } = content;
  try {
    let evalCalled = false;
    window.wrappedJSObject = { eval: () => { evalCalled = true; } };
    await content.sendCommand("applyPluginPatch", {
      css: "",
      banner: "",
      domOpsJson: "",
      js: "globalThis.__pwned = true;",
      allowJs: true
    });
    assert.equal(evalCalled, false);
  } finally {
    content.cleanup();
  }
});
