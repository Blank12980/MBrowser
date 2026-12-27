import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";

test("document startup config uses the new document host and keeps private image caching disabled", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      fingerprint: { antiFingerprintJs: "normal", incognitoAntiFingerprintJs: "private" },
      adblock: { cosmeticCss: ".ad {display:none}" },
      cachedImageHosts: ["new.example"], cachedImagesDefault: false, uiLang: "ru",
      siteZoomLevels: { "new.example": 250, "previous.example": 80 }
    });
    const config = (incognito, url = "https://new.example/") => bg.sendRuntimeMessage(
      { type: "getDocumentConfig", url }, { frameId: 0, tab: { incognito, url: "https://previous.example/" } }
    );
    assert.deepEqual(await config(false), {
      js: "normal", css: ".ad {display:none}", enabled: true, uiLang: "ru", zoomPercent: 200
    });
    const privatePage = await config(true);
    assert.equal(privatePage.js, "private");
    assert.equal(privatePage.enabled, false);
    assert.equal((await config(false, "http://127.0.0.1/")).enabled, false);
  } finally {
    bg.cleanup();
  }
});

test("background.js hydrates from storage on cold start and relays runtime queries", async () => {
  const bg = await loadBackground({
    savedConfig: {
      adblock: { adGuardEnabled: true, uBlockEnabled: false, adGuardRules: [], uBlockRules: [], cosmeticCss: ".banner{display:none}" },
      proxy: { globalProxy: { host: "127.0.0.1", port: 8888, protocol: "http" }, siteRules: [] },
      fingerprint: { antiFingerprintJs: "window.__fp = 1;", incognitoAntiFingerprintJs: "window.__incog = 1;", sendClientHints: true },
      cachedImagesDefault: false,
      cachedImageHosts: ["img.example.org"]
    }
  });
  try {
    const fpNormal = await bg.sendRuntimeMessage({ type: "getFingerprintScript" }, { tab: { incognito: false } });
    assert.equal(fpNormal.js, "window.__fp = 1;");

    const fpIncog = await bg.sendRuntimeMessage({ type: "getFingerprintScript" }, { tab: { incognito: true } });
    assert.equal(fpIncog.js, "window.__incog = 1;");

    const css = await bg.sendRuntimeMessage({ type: "getCosmeticCss" });
    assert.equal(css.css, ".banner{display:none}");

    const cached = await bg.sendRuntimeMessage({ type: "getSiteCacheConfig", url: "https://img.example.org/a.png" }, { tab: { incognito: false } });
    assert.equal(cached.enabled, true);

    const loopbackCached = await bg.sendRuntimeMessage({ type: "getSiteCacheConfig", url: "http://127.0.0.1:8080/a.png" }, { tab: { incognito: false } });
    assert.equal(loopbackCached.enabled, false);

    const relay = await bg.sendRuntimeMessage({ type: "customEvent", detail: 42 }, { tab: { url: "https://news.example/story" } });
    assert.equal(relay.ok, true);
    assert.ok(bg.postedNativeMessages.some((m) => m.type === "customEvent" && m.tabUrl === "https://news.example/story"));
  } finally {
    bg.cleanup();
  }
});

test("background.js awaits configReadyPromise in handleProxyRequest until native config arrives", async () => {
  const bg = await loadBackground({ savedConfig: null });
  try {
    const onProxy = bg.browser.proxy.onRequest.listeners[0];
    let resolved = false;
    const pending = Promise.resolve(onProxy({ url: "https://target.example/page", tabId: 1 })).then((res) => {
      resolved = true;
      return res;
    });

    await Promise.resolve();
    assert.equal(resolved, false);

    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, adGuardRules: [], uBlockRules: [] },
      proxy: { globalProxy: { host: "proxy.example", port: 1080, protocol: "socks5" }, siteRules: [] },
      fingerprint: { sendClientHints: true, sendDnt: true, sendGpc: true }
    }, 3);

    const proxyResult = await pending;
    assert.equal(resolved, true);
    assert.ok(Array.isArray(proxyResult), "killSwitch defaults to true (terminating null tuple)");
    assert.equal(proxyResult[0].host, "proxy.example");
    assert.equal(proxyResult[0].type, "socks");
    assert.equal(proxyResult[1], null);
    assert.ok(bg.storageData.mbrowser_ext_config_v2);
  } finally {
    bg.cleanup();
  }
});

test("background.js handles native port connect failure backoff and reconnects on disconnect", async () => {
  const failedBg = await loadBackground({ failNativeConnect: true });
  try {
    assert.equal(failedBg.getPort(), null);
    failedBg.ctx.postToNative({ type: "pingBeforeConnect" });
    assert.equal(failedBg.oneShotNativeMessages.length, 1);
    failedBg.flushTimers();
    assert.equal(failedBg.getPort(), null);
  } finally {
    failedBg.cleanup();
  }

  const bg = await loadBackground();
  try {
    assert.equal(bg.evalInCtx("nativePort !== null"), true);
    bg.disconnectPort();
    assert.equal(bg.evalInCtx("nativePort"), null);
    bg.flushTimers();
    assert.equal(bg.evalInCtx("nativePort !== null"), true);

    // Inject active config with authenticated HTTP proxy
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, adGuardRules: [], uBlockRules: [] },
      proxy: {
        globalProxy: { host: "corp.proxy", port: 8080, protocol: "http", username: "alice", password: "secret" },
        siteRules: []
      },
      fingerprint: { sendClientHints: false, sendDnt: false, sendGpc: false, referrerPolicy: "strict-origin" }
    }, 9);

    const authListener = bg.browser.webRequest.onAuthRequired.listeners[0];
    const completeListener = bg.browser.webRequest.onCompleted.listeners.at(-1);
    assert.ok(authListener);

    assert.deepEqual(authListener({ isProxy: false }), {});
    const firstTry = authListener({
      isProxy: true,
      requestId: "req-auth-1",
      url: "https://site.test/",
      challenger: { host: "corp.proxy", port: 8080 }
    });
    assert.deepEqual(firstTry, { authCredentials: { username: "alice", password: "secret" } });

    const secondTry = authListener({
      isProxy: true,
      requestId: "req-auth-1",
      url: "https://site.test/",
      challenger: { host: "corp.proxy", port: 8080 }
    });
    assert.deepEqual(secondTry, { cancel: true });

    completeListener({ requestId: "req-auth-1" });
    assert.equal(bg.evalInCtx("proxyAuthAttempts.size"), 0);

    // Archive session tokens & referer computation
    const begin = await bg.sendRuntimeMessage({ type: "beginArchiveSession", documentUrl: "https://origin.test/post" }, { tab: { id: 7 } });
    assert.ok(begin.token);
    assert.equal(bg.ctx.computeArchiveReferer("https://origin.test/post", "https://origin.test/img.png", "same-origin"), "https://origin.test/post");
    assert.equal(bg.ctx.computeArchiveReferer("https://origin.test/post", "http://insecure.test/img.png", "same-origin"), null);
    assert.equal(bg.ctx.computeArchiveReferer("https://origin.test/post", "https://cdn.test/img.png", "origin"), "https://origin.test/");

    // Transient image failures from webRequest batching
    bg.ctx.handleImageErrorOccurred({ tabId: 7, frameId: 0, url: "https://cdn.test/a.jpg", error: "NS_ERROR_NET_RESET" });
    bg.ctx.handleImageErrorOccurred({ tabId: 7, frameId: 0, url: "https://cdn.test/abort.jpg", error: "NS_BINDING_ABORTED" });
    bg.ctx.handleImageCompleted({ tabId: 7, frameId: 0, url: "https://cdn.test/b.jpg", statusCode: 503 });
    bg.flushTimers();
    const imgMsg = bg.sentTabMessages.find((m) => m.msg?.type === "transientImageErrors");
    assert.ok(imgMsg);
    assert.equal(imgMsg.msg.items.length, 2);

    const end = await bg.sendRuntimeMessage({ type: "endArchiveSession", token: begin.token });
    assert.equal(end.ok, true);
  } finally {
    bg.cleanup();
  }
});
