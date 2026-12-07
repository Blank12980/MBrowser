import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";

test("onBeforeSendHeaders enforces anti-fingerprint headers, incognito cookie strip, and archive referer", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, blockedDomains: [] },
      proxy: { hasIncognitoTabs: true, hasAnyIncognitoTabs: true, siteRules: [] },
      fingerprint: {
        customUserAgent: "MBrowser/1.1",
        desktopMode: false,
        acceptLanguage: "en-US,en;q=0.9",
        sendClientHints: false,
        referrerPolicy: "strict-origin",
        sendDnt: true,
        sendGpc: true,
        customHeaders: {
          "X-Custom-Header": "ok",
          "Host": "forbidden-override.example"
        }
      }
    });

    const onBeforeSendHeaders = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    assert.ok(onBeforeSendHeaders);

    const res = onBeforeSendHeaders({
      url: "https://target.org/page",
      incognito: true,
      requestHeaders: [
        { name: "User-Agent", value: "Gecko/161" },
        { name: "Cookie", value: "session=secret" },
        { name: "Sec-CH-UA-Platform", value: "\"Android\"" },
        { name: "Referer", value: "https://referrer.org/private/path?token=1" }
      ]
    });

    const map = new Map(res.requestHeaders.map(h => [h.name.toLowerCase(), h.value]));
    assert.equal(map.has("cookie"), false, "incognito cookies must be stripped");
    assert.equal(map.has("sec-ch-ua-platform"), false, "client hints must be stripped");
    assert.equal(map.get("referer"), "https://referrer.org/");
    assert.equal(map.get("user-agent"), "MBrowser/1.1");
    assert.equal(map.get("accept-language"), "en-US,en;q=0.9");
    assert.equal(map.get("dnt"), "1");
    assert.equal(map.get("sec-gpc"), "1");
    assert.equal(map.get("x-custom-header"), "ok");
    assert.equal(map.has("host"), false, "forbidden Host override must be ignored");

    // Loopback headers are left untouched
    assert.deepEqual(onBeforeSendHeaders({
      url: "http://127.0.0.1:8080/mb-offline/1",
      incognito: true,
      requestHeaders: [{ name: "Cookie", value: "a=b" }]
    }), {});
  } finally {
    bg.cleanup();
  }
});

test("onHeadersReceived strips Set-Cookie in incognito tabs only", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, blockedDomains: [] },
      proxy: { hasIncognitoTabs: true, hasAnyIncognitoTabs: true, siteRules: [] },
      fingerprint: {}
    });

    const onHeadersReceived = bg.browser.webRequest.onHeadersReceived.listeners[0];
    assert.ok(onHeadersReceived);

    const incog = onHeadersReceived({
      incognito: true,
      responseHeaders: [
        { name: "Content-Type", value: "text/html" },
        { name: "Set-Cookie", value: "id=123; HttpOnly" }
      ]
    });
    assert.deepEqual(incog.responseHeaders, [{ name: "Content-Type", value: "text/html" }]);

    const normal = onHeadersReceived({
      incognito: false,
      responseHeaders: [{ name: "Set-Cookie", value: "id=123" }]
    });
    assert.deepEqual(normal, {});
  } finally {
    bg.cleanup();
  }
});
