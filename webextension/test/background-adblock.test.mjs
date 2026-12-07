import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";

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
