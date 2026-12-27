import test from "node:test";
import assert from "node:assert/strict";
import { loadBackground } from "./helpers/loadBackground.mjs";

test("disallowed plugin IP detection covers private IPv4 and IPv6 ranges", async () => {
  const bg = await loadBackground();
  try {
    const check = (host) => bg.evalInCtx(`isDisallowedPluginIp(${JSON.stringify(host)})`);
    assert.equal(check("172.16.0.1"), true);
    assert.equal(check("172.31.255.254"), true);
    assert.equal(check("172.32.0.1"), false);
    assert.equal(check("10.0.0.5"), true);
    assert.equal(check("192.168.1.1"), true);
    assert.equal(check("192.88.99.1"), true);
    assert.equal(check("198.18.0.1"), true);
    assert.equal(check("203.0.113.5"), true);
    assert.equal(check("100.64.0.1"), true);
    assert.equal(check("169.254.10.1"), true);
    assert.equal(check("::ffff:127.0.0.1"), true);
    assert.equal(check("::ffff:192.168.1.5"), true);
    assert.equal(check("::ffff:8.8.8.8"), true);
    assert.equal(check("::ffff:7f00:0001"), true);
    assert.equal(check("fc00::1"), true);
    assert.equal(check("fd12::1"), true);
    assert.equal(check("fe80::1"), true);
    assert.equal(check("ff02::1"), true);
    assert.equal(check("2002:c0a8::1"), true);
    assert.equal(check("2001:db8::1"), true);
    assert.equal(check("93.184.216.34"), false);
    assert.equal(check("example.com"), false);
  } finally {
    bg.cleanup();
  }
});

test("dynamic anti-fingerprint contentScript registration and unregistration lifecycle", async () => {
  const bg = await loadBackground();
  try {
    const calls = [];
    let seq = 0;
    const handles = [];
    bg.browser.contentScripts = {
      async register(spec) {
        const id = ++seq;
        const h = {
          id,
          unregistered: false,
          async unregister() {
            h.unregistered = true;
          }
        };
        handles.push(h);
        calls.push(spec);
        return h;
      }
    };

    bg.sendNativeConfig({
      fingerprint: { antiFingerprintJs: "window.__a=1;", incognitoAntiFingerprintJs: "window.__b=1;" }
    }, 1);
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(calls.length, 1);
    assert.ok(calls[0].js[0].code.includes("window.__a=1;"));

    // Same config key does not re-register.
    bg.sendNativeConfig({
      fingerprint: { antiFingerprintJs: "window.__a=1;", incognitoAntiFingerprintJs: "window.__b=1;" }
    }, 2);
    await Promise.resolve();
    assert.equal(calls.length, 1);

    // Updating scripts replaces and unregisters the old handle.
    bg.sendNativeConfig({
      fingerprint: { antiFingerprintJs: "window.__c=2;", incognitoAntiFingerprintJs: "" }
    }, 3);
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(calls.length, 2);
    assert.equal(handles[0].unregistered, true);

    // Clearing both scripts unregisters and clears active handle.
    bg.sendNativeConfig({
      fingerprint: { antiFingerprintJs: "", incognitoAntiFingerprintJs: "" }
    }, 4);
    await Promise.resolve();
    assert.equal(handles[1].unregistered, true);

    // Registration failure resets lastFpScriptKey so next attempt retries.
    bg.browser.contentScripts.register = async () => {
      throw new Error("register failed");
    };
    bg.sendNativeConfig({
      fingerprint: { antiFingerprintJs: "window.__d=3;", incognitoAntiFingerprintJs: "" }
    }, 5);
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(bg.evalInCtx("lastFpScriptKey"), "");
  } finally {
    bg.cleanup();
  }
});

test("plugin hook timeout, private tab binding cleanup, and listener toggling", async () => {
  const bg = await loadBackground();
  try {
    // Bind private tab before policy arrives, then mark seen and remove when dropped.
    const bindRes = await bg.sendRuntimeMessage(
      { type: "bindPrivateTab", policyId: "pol-1" },
      { tab: { id: 77, incognito: true }, frameId: 0 }
    );
    assert.equal(bindRes.ok, true);

    bg.sendNativeConfig({
      proxy: { incognitoTabPolicies: { "pol-1": true }, killSwitch: false },
      plugins: { hasNetworkIntercept: true, hasResponseHeaders: true, hasAdblockOverride: true }
    }, 1);
    assert.equal(bg.evalInCtx("privateTabIds.get(77)?.seenInPolicies"), true);
    assert.equal(bg.evalInCtx("pluginCleanupListenerActive"), true);

    // Removing policy deletes previously-seen tab binding.
    bg.sendNativeConfig({
      proxy: { incognitoTabPolicies: {}, killSwitch: false },
      plugins: { hasNetworkIntercept: false, hasResponseHeaders: false, hasAdblockOverride: false }
    }, 2);
    assert.equal(bg.evalInCtx("privateTabIds.get(77)"), undefined);
    assert.equal(bg.evalInCtx("pluginCleanupListenerActive"), false);

    // queryNativePluginHook resolves null on timeout and cleans up pendingPluginChecks.
    const promise = bg.evalInCtx(`queryNativePluginHook("pluginBeforeRequest", { url: "https://example.com" })`);
    assert.equal(bg.evalInCtx("pendingPluginChecks.size"), 1);
    bg.flushTimers();
    assert.equal(await promise, null);
    assert.equal(bg.evalInCtx("pendingPluginChecks.size"), 0);

    // queryNativePluginHook clears map immediately if port disconnects mid-flight.
    const p2 = bg.evalInCtx(`queryNativePluginHook("pluginBeforeRequest", { url: "https://example.org" })`);
    bg.evalInCtx("clearPendingPluginChecks()");
    assert.equal(await p2, null);
    assert.equal(bg.evalInCtx("pendingPluginChecks.size"), 0);

    // handlePluginReqCleanup removes pending request header patches.
    bg.evalInCtx(`pluginPendingReqHeaders.set("req-99", { removeHeaders: ["x-test"] })`);
    bg.evalInCtx(`handlePluginReqCleanup({ requestId: "req-99" })`);
    assert.equal(bg.evalInCtx(`pluginPendingReqHeaders.has("req-99")`), false);
  } finally {
    bg.cleanup();
  }
});

test("own loopback, resource normalization, referer policies, and adblock edge cases", async () => {
  const bg = await loadBackground();
  try {
    // isOwnLoopbackRequest
    assert.equal(bg.evalInCtx(`isOwnLoopbackRequest({}, new URL("http://127.0.0.1:8080/mb-offline/page"))`), true);
    assert.equal(bg.evalInCtx(`isOwnLoopbackRequest({}, new URL("http://127.0.0.1:8080/local"))`), true);
    assert.equal(
      bg.evalInCtx(`isOwnLoopbackRequest({ documentUrl: "https://evil.example/page" }, new URL("http://127.0.0.1:8080/api"))`),
      false
    );
    assert.equal(
      bg.evalInCtx(`isOwnLoopbackRequest({ frameAncestors: [{ url: "https://frame.example/x" }] }, new URL("http://127.0.0.1:8080/api"))`),
      false
    );

    // normalizeResourceType
    assert.equal(bg.evalInCtx(`normalizeResourceType("imageset")`), "image");
    assert.equal(bg.evalInCtx(`normalizeResourceType("beacon")`), "ping");
    assert.equal(bg.evalInCtx(`normalizeResourceType("sub_frame")`), "subdocument");
    assert.equal(bg.evalInCtx(`normalizeResourceType("main_frame")`), "document");
    assert.equal(bg.evalInCtx(`normalizeResourceType("")`), "other");

    // computePolicyReferer branches
    assert.equal(
      bg.evalInCtx(`computePolicyReferer("https://a.example/p", "http://b.example/q", "no-referrer-when-downgrade")`),
      null
    );
    assert.equal(
      bg.evalInCtx(`computePolicyReferer("https://a.example/p", "https://b.example/q", "no-referrer-when-downgrade")`),
      "https://a.example/p"
    );
    assert.equal(
      bg.evalInCtx(`computePolicyReferer("https://a.example/p", "https://a.example/q", "origin-when-cross-origin")`),
      "https://a.example/p"
    );
    assert.equal(
      bg.evalInCtx(`computePolicyReferer("https://a.example/p", "https://b.example/q", "origin-when-cross-origin")`),
      "https://a.example/"
    );
    assert.equal(
      bg.evalInCtx(`computePolicyReferer("https://a.example/p", "http://b.example/q", "unsafe-url")`),
      "https://a.example/p"
    );
    assert.equal(
      bg.evalInCtx(`computePolicyReferer("https://a.example/p", "https://b.example/q", "unknown-policy")`),
      "https://a.example/"
    );

    // AdBlock rules: string rule, object rule, $important, and pending native timeout/failure.
    bg.sendNativeConfig({
      adblock: {
        adGuardEnabled: true,
        uBlockEnabled: true,
        hasRustSubscriptions: true,
        adGuardRules: [
          { domain: "imp.example", important: true, raw: "||imp.example^$important" },
          { domain: "imp.example", isException: true, raw: "@@||imp.example^" }
        ],
        uBlockRules: [{ domain: "ub-block.example", raw: "||ub-block.example^" }],
        uBlockDomains: ["ub-legacy.example"]
      }
    }, 1);
    const impBlocked = bg.evalInCtx(
      `evalLocalAdblock({ type: "script", tabId: 1, url: "https://imp.example/a.js", documentUrl: "https://news.example/" }, new URL("https://imp.example/a.js"), "imp.example")`
    );
    assert.equal(impBlocked, true);

    // Native adblock check timeout and port-null guard.
    const abPromise = bg.evalInCtx(
      `queryNativeAdblock({ type: "xmlhttprequest", tabId: 2, url: "https://check.example/x", documentUrl: "https://news.example/" }, "check.example", false)`
    );
    assert.equal(bg.evalInCtx("pendingAdblockChecks.size"), 1);
    bg.flushTimers();
    assert.deepEqual(JSON.parse(JSON.stringify(await abPromise)), {});
    assert.equal(bg.evalInCtx("pendingAdblockChecks.size"), 0);

    // Disconnecting port resolves pending native adblock checks cleanly.
    const ab2 = bg.evalInCtx(
      `queryNativeAdblock({ type: "xmlhttprequest", tabId: 2, url: "https://check2.example/x", documentUrl: "https://news.example/" }, "check2.example", false)`
    );
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: bg.evalInCtx(`Array.from(pendingAdblockChecks.keys())[0]`), transient: true });
    assert.deepEqual(JSON.parse(JSON.stringify(await ab2)), {});

    // stableProxyIsolationKey without explicit id hashes deterministically.
    const k1 = bg.evalInCtx(`stableProxyIsolationKey({ protocol: "http", host: "10.0.0.2", port: 8080, username: "u" })`);
    const k2 = bg.evalInCtx(`stableProxyIsolationKey({ protocol: "http", host: "10.0.0.2", port: 8080, username: "u" })`);
    assert.match(k1, /^p[0-9a-f]+$/);
    assert.equal(k1, k2);
  } finally {
    bg.cleanup();
  }
});

test("archive sessions evict LRU, rewrite Referer headers, and clean up on tab removal", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      fingerprint: { referrerPolicy: "origin-when-cross-origin", sendDnt: false, sendGpc: false, sendClientHints: false }
    }, 1);

    // Create archive session for tab 10, verify Referer rewrite & archive header stripping.
    const { token } = await bg.sendRuntimeMessage(
      { type: "beginArchiveSession", documentUrl: "https://site.example/article/path" },
      { tab: { id: 10, incognito: false, url: "https://site.example/article/path" }, frameId: 0 }
    );
    assert.ok(token.length >= 16);

    const patched = bg.evalInCtx(`handleBeforeSendHeaders({
      tabId: 10,
      frameId: 0,
      incognito: false,
      url: "https://cdn.example/img.png",
      requestHeaders: [
        { name: "X-MB-Archive-Token", value: ${JSON.stringify(token)} },
        { name: "Origin", value: "moz-extension://abc" },
        { name: "Referer", value: "https://spoofed.example/" },
        { name: "Sec-CH-UA", value: "Fake" },
        { name: "DNT", value: "1" },
        { name: "Sec-GPC", value: "1" }
      ]
    })`);
    const hdrMap = Object.fromEntries(patched.requestHeaders.map(h => [h.name.toLowerCase(), h.value]));
    assert.equal(hdrMap["x-mb-archive-token"], undefined);
    assert.equal(hdrMap["origin"], undefined);
    assert.equal(hdrMap["sec-ch-ua"], undefined);
    assert.equal(hdrMap["dnt"], undefined);
    assert.equal(hdrMap["sec-gpc"], undefined);
    assert.equal(hdrMap["referer"], "https://site.example/");

    // Filling past MAX_ARCHIVE_SESSIONS evicts oldest entry.
    const maxSessions = bg.evalInCtx("MAX_ARCHIVE_SESSIONS");
    let lastToken = "";
    for (let i = 0; i < maxSessions + 2; i += 1) {
      const r = await bg.sendRuntimeMessage(
        { type: "beginArchiveSession", documentUrl: `https://s${i}.example/p` },
        { tab: { id: 100 + i, incognito: false }, frameId: 0 }
      );
      lastToken = r.token;
    }
    assert.equal(bg.evalInCtx(`archiveSessions.has(${JSON.stringify(token)})`), false);
    assert.equal(bg.evalInCtx(`archiveSessions.has(${JSON.stringify(lastToken)})`), true);

    // Queue pending collapse & transient image error batches for tab 100, then remove tab 100.
    bg.evalInCtx(`pendingCollapseBatches.set("100:0", { timer: setTimeout(() => {}, 5000), urls: [] })`);
    bg.evalInCtx(`pendingTransientImageErrors.set("100:0", { timer: setTimeout(() => {}, 5000), items: new Map() })`);
    bg.evalInCtx(`handleTabRemoved(100)`);
    assert.equal(bg.evalInCtx(`archiveTabHosts.has(100)`), false);
    assert.equal(bg.evalInCtx(`pendingCollapseBatches.has("100:0")`), false);
    assert.equal(bg.evalInCtx(`pendingTransientImageErrors.has("100:0")`), false);

    // endArchiveSession drops explicit session and releases archiveTabHost.
    const endRes = await bg.sendRuntimeMessage(
      { type: "endArchiveSession", token: lastToken },
      { tab: { id: 100 + maxSessions + 1, incognito: false }, frameId: 0 }
    );
    assert.equal(endRes.ok, true);
    assert.equal(bg.evalInCtx(`archiveSessions.has(${JSON.stringify(lastToken)})`), false);

    // getPageZoom resolves site-specific zoom and clamps bounds.
    bg.sendNativeConfig({ siteZoomLevels: { "zoom.example": 250 } }, 2);
    const z = await bg.sendRuntimeMessage(
      { type: "getPageZoom", url: "https://zoom.example/doc" },
      { tab: { id: 1, incognito: false } }
    );
    assert.equal(z.zoomPercent, 200);
  } finally {
    bg.cleanup();
  }
});
