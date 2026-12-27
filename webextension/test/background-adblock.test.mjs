import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";

test("identical in-flight checks share native work and apply blocking to each tab", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({ adblock: { adGuardEnabled: true, hasRustSubscriptions: true } });
    const request = bg.browser.webRequest.onBeforeRequest.listeners[0];
    const details = { type: "image", url: "https://cdn.example/x.png", documentUrl: "https://reader.example/" };
    const a = request({ ...details, tabId: 1, frameId: 0 });
    const b = request({ ...details, tabId: 2, frameId: 0 });
    const checks = bg.postedNativeMessages.filter(m => m.type === "checkAdblock");
    assert.equal(checks.length, 1);
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: checks[0].requestId, blocked: true });
    assert.deepEqual(await Promise.all([a, b]), [{ cancel: true }, { cancel: true }]);
    bg.flushTimers();
    assert.deepEqual(bg.sentTabMessages.map(m => m.tabId).sort(), [1, 2]);
    const privateRequest = request({ ...details, tabId: 3, incognito: true });
    const otherOrigin = request({ ...details, tabId: 4, documentUrl: "https://other.example/" });
    assert.equal(bg.postedNativeMessages.filter(m => m.type === "checkAdblock").length, 3);
    bg.disconnectPort();
    assert.deepEqual(await Promise.all([privateRequest, otherOrigin]), [{}, {}]);
    assert.equal(bg.evalInCtx("inFlightAdblockChecks.size"), 0);
  } finally {
    bg.cleanup();
  }
});

test("timeouts and replies from a previous filter configuration never populate the decision cache", async () => {
  const bg = await loadBackground();
  try {
    const config = { adblock: { adGuardEnabled: true, hasRustSubscriptions: true } };
    bg.sendNativeConfig(config);
    const request = bg.browser.webRequest.onBeforeRequest.listeners[0];
    const details = { type: "script", url: "https://cdn.example/a.js", documentUrl: "https://reader.example/" };
    const checks = () => bg.postedNativeMessages.filter(m => m.type === "checkAdblock");
    const first = request(details);
    bg.flushTimers();
    assert.deepEqual(await first, {});
    const second = request(details);
    assert.equal(checks().length, 2);
    bg.sendNativeConfig(config, 2);
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: checks()[1].requestId, blocked: true });
    await second;
    const third = request(details);
    assert.equal(checks().length, 3);
    bg.sendNativeMessage({ type: "checkAdblockResult", requestId: checks()[2].requestId, blocked: false });
    assert.deepEqual(await third, {});
    assert.deepEqual(request(details), {});
    assert.equal(checks().length, 3);
  } finally {
    bg.cleanup();
  }
});

test("adblock filters block matching domains, respect pathPrefix and thirdParty, and schedule element collapse", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: {
        adGuardEnabled: true,
        uBlockEnabled: true,
        adGuardRules: [
          { domain: "ads.example.com", pathPrefix: "/banner", thirdParty: true, raw: "||ads.example.com/banner$third-party" }
        ],
        uBlockRules: [
          { domain: "tracker.net", pathPrefix: "", thirdParty: false, raw: "||tracker.net^" }
        ],
        cosmeticCss: ".ad-slot { display: none !important; }"
      },
      proxy: { siteRules: [] }
    });

    const onBeforeRequest = bg.browser.webRequest.onBeforeRequest.listeners[0];
    assert.ok(onBeforeRequest);

    // Loopback is never blocked
    assert.deepEqual(onBeforeRequest({ url: "http://127.0.0.1:8080/tracker.net", type: "script" }), {});

    // First-party request to ads.example.com/banner is NOT blocked due to thirdParty=true
    assert.deepEqual(onBeforeRequest({
      url: "https://ads.example.com/banner.js",
      type: "script",
      documentUrl: "https://ads.example.com/home"
    }), {});

    // Third-party request with matching pathPrefix IS blocked
    const blocked = onBeforeRequest({
      url: "https://sub.ads.example.com/banner/slot1.png",
      type: "image",
      tabId: 5,
      frameId: 0,
      documentUrl: "https://publisher.org/article"
    });
    assert.deepEqual(blocked, { cancel: true });

    // Non-matching pathPrefix is allowed
    assert.deepEqual(onBeforeRequest({
      url: "https://ads.example.com/api/health",
      type: "xmlhttprequest",
      documentUrl: "https://publisher.org/article"
    }), {});

    // uBlock rule blocks sub_frame across subdomains
    const blockedFrame = onBeforeRequest({
      url: "https://pixel.tracker.net/frame.html",
      type: "sub_frame",
      tabId: 5,
      parentFrameId: 0,
      documentUrl: "https://publisher.org/article"
    });
    assert.deepEqual(blockedFrame, { cancel: true });

    // Flush collapse + telemetry batch timers
    bg.flushTimers();
    assert.equal(bg.sentTabMessages.length, 1);
    assert.equal(bg.sentTabMessages[0].msg.type, "collapseBlockedElements");
    assert.equal(bg.sentTabMessages[0].msg.items.length, 2);

    const batchMsg = bg.postedNativeMessages.find(m => m.type === "adBlockedBatch");
    assert.ok(batchMsg);
    assert.equal(batchMsg.count, 2);
    assert.equal(batchMsg.events.length, 2);

    const cosmetic = await bg.sendRuntimeMessage({ type: "getCosmeticCss" });
    assert.equal(cosmetic.css, ".ad-slot { display: none !important; }");
  } finally {
    bg.cleanup();
  }
});

test("hydrates saved storage config on cold boot before native port updates", async () => {
  const bg = await loadBackground({
    savedConfig: {
      adblock: { adGuardEnabled: true, uBlockEnabled: false, adGuardDomains: ["doubleclick.net"] },
      proxy: { networkEpoch: 3, siteRules: [] },
      fingerprint: { sendDnt: true, sendGpc: true, sendClientHints: false }
    }
  });
  try {
    const onBeforeRequest = bg.browser.webRequest.onBeforeRequest.listeners[0];
    assert.ok(onBeforeRequest);
    assert.deepEqual(onBeforeRequest({ url: "https://ad.doubleclick.net/a.js", type: "script" }), { cancel: true });
  } finally {
    bg.cleanup();
  }
});

test("adblock supports @@ exceptions, $important, $script/$domain, native fallback + cache, and getPageZoom", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: {
        adGuardEnabled: true,
        uBlockEnabled: true,
        hasRustSubscriptions: true,
        adGuardRules: [
          {
            domain: "ads.example.com",
            pathPrefix: "",
            thirdParty: false,
            firstPartyOnly: false,
            isException: false,
            important: false,
            types: ["script"],
            excludedTypes: [],
            domains: ["news.org"],
            excludedDomains: ["vip.news.org"],
            raw: "||ads.example.com^$script,domain=news.org|~vip.news.org"
          },
          {
            domain: "ads.example.com",
            pathPrefix: "",
            thirdParty: false,
            firstPartyOnly: false,
            isException: true,
            important: false,
            types: ["script"],
            excludedTypes: [],
            domains: ["free.news.org"],
            excludedDomains: [],
            raw: "@@||ads.example.com^$script,domain=free.news.org"
          },
          {
            domain: "mustblock.example.net",
            pathPrefix: "",
            thirdParty: false,
            firstPartyOnly: true,
            isException: false,
            important: true,
            types: [],
            excludedTypes: [],
            domains: [],
            excludedDomains: [],
            raw: "||mustblock.example.net^$1p,important"
          },
          {
            domain: "mustblock.example.net",
            pathPrefix: "",
            thirdParty: false,
            firstPartyOnly: false,
            isException: true,
            important: false,
            types: [],
            excludedTypes: [],
            domains: [],
            excludedDomains: [],
            raw: "@@||mustblock.example.net^"
          }
        ],
        uBlockRules: []
      },
      proxy: { siteRules: [] },
      siteZoomLevels: { "news.org": 130, "tiny.org": 10 }
    });

    const onBeforeRequest = bg.browser.webRequest.onBeforeRequest.listeners[0];
    assert.deepEqual(onBeforeRequest({
      url: "https://ads.example.com/ad.js",
      type: "script",
      documentUrl: "https://sub.news.org/story"
    }), { cancel: true });

    // Excluded domain allows (even with native check timeout)
    const excludedReq = onBeforeRequest({
      url: "https://ads.example.com/ad.js",
      type: "script",
      documentUrl: "https://vip.news.org/story"
    });
    bg.flushTimers();
    assert.deepEqual(await excludedReq, {});

    // @@ exception overrides normal block on free.news.org (still checks Rust for $important rules)
    const excReq = onBeforeRequest({
      url: "https://ads.example.com/ad.js",
      type: "script",
      documentUrl: "https://free.news.org/story"
    });
    bg.flushTimers();
    assert.deepEqual(await excReq, {});

    // $important beats @@ exception on first-party
    assert.deepEqual(onBeforeRequest({
      url: "https://mustblock.example.net/banner.js",
      type: "script",
      documentUrl: "https://mustblock.example.net/home"
    }), { cancel: true });

    // Native checkAdblock fallback + LRU cache
    const pendingPromise = onBeforeRequest({
      url: "https://unknown-ad.example/track.js",
      type: "script",
      tabId: 7,
      documentUrl: "https://news.org/page"
    });
    const reqMsg = bg.postedNativeMessages.filter(m => m.type === "checkAdblock").at(-1);
    assert.ok(reqMsg);
    bg.sendNativeMessage({
      type: "checkAdblockResult",
      requestId: reqMsg.requestId,
      blocked: true,
      engine: "AdGuard",
      rule: "||unknown-ad.example^"
    });
    assert.deepEqual(await pendingPromise, { cancel: true });

    // Second request hits LRU cache synchronously without another native roundtrip
    const countBefore = bg.postedNativeMessages.filter(m => m.type === "checkAdblock").length;
    assert.deepEqual(onBeforeRequest({
      url: "https://unknown-ad.example/track.js",
      type: "script",
      tabId: 7,
      documentUrl: "https://news.org/page"
    }), { cancel: true });
    assert.equal(bg.postedNativeMessages.filter(m => m.type === "checkAdblock").length, countBefore);

    // Timeout on unmatched native check fails open
    const timedOut = onBeforeRequest({
      url: "https://slow-site.example/lib.js",
      type: "script",
      documentUrl: "https://news.org/page"
    });
    bg.flushTimers();
    assert.deepEqual(await timedOut, {});

    // Per-site zoom query & clamp
    const zoomNews = await bg.sendRuntimeMessage({ type: "getPageZoom" }, { tab: { url: "https://news.org/article" } });
    assert.equal(zoomNews.zoomPercent, 130);
    const zoomTiny = await bg.sendRuntimeMessage({ type: "getPageZoom" }, { tab: { url: "https://tiny.org/" } });
    assert.equal(zoomTiny.zoomPercent, 50);
    const zoomDefault = await bg.sendRuntimeMessage({ type: "getPageZoom" }, { tab: { url: "https://other.org/" } });
    assert.equal(zoomDefault.zoomPercent, 100);
  } finally {
    bg.cleanup();
  }
});
