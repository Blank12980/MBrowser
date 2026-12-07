import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";

test("proxy gating resolves loopback bypass, per-site isolation, incognito toggle, and global fallback", async () => {
  const bg = await loadBackground();
  try {
    const socksGlobal = { protocol: "socks5", host: "10.0.0.2", port: 1080 };
    const socksPrivate = { protocol: "socks5", host: "10.0.0.3", port: 1081, username: "u", password: "p" };
    const httpSite = { protocol: "http", host: "10.0.0.4", port: 8080, username: "alice", password: "secret" };

    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, blockedDomains: [] },
      proxy: {
        networkEpoch: 7,
        globalProxy: socksGlobal,
        incognitoDefaultProxy: socksPrivate,
        hasAnyIncognitoTabs: true,
        hasIncognitoTabs: true,
        incognitoActiveProxyEnabled: true,
        siteRules: [
          {
            enabled: true,
            domainPattern: "*.example.org",
            proxyAllSubresources: true,
            proxy: httpSite
          }
        ]
      }
    }, 42);

    assert.deepEqual(bg.postedNativeMessages.at(-1), { type: "configApplied", revision: 42 });
    assert.equal(bg.browser.proxy.onRequest.listeners.length, 1);

    const onProxyRequest = bg.browser.proxy.onRequest.listeners[0];

    // Loopback always bypasses proxy
    const loopbackRes = onProxyRequest({ url: "http://127.0.0.1:4444/mb-offline/snap", type: "main_frame" });
    assert.equal(loopbackRes.type, "direct");
    assert.equal(loopbackRes.connectionIsolationKey, "mb-direct-7");

    // Per-site rule matches subdomain & subresources via frameAncestors
    const mainSiteRes = onProxyRequest({ url: "https://sub.example.org/page", type: "main_frame", incognito: false });
    assert.equal(mainSiteRes.type, "http");
    assert.equal(mainSiteRes.host, "10.0.0.4");
    assert.equal(mainSiteRes.port, 8080);
    assert.ok(mainSiteRes.proxyAuthorizationHeader.startsWith("Basic "));

    const subSiteRes = onProxyRequest({
      url: "https://cdn.other.net/app.js",
      type: "script",
      frameAncestors: [{ url: "https://example.org/page" }]
    });
    assert.equal(subSiteRes.type, "http");
    assert.equal(subSiteRes.host, "10.0.0.4");

    // Incognito uses private socks proxy with proxyDNS = true
    const incogRes = onProxyRequest({ url: "https://news.ycombinator.com/", type: "main_frame", incognito: true });
    assert.equal(incogRes.type, "socks");
    assert.equal(incogRes.host, "10.0.0.3");
    assert.equal(incogRes.proxyDNS, true);
    assert.equal(incogRes.username, "u");

    // Regular tab falls back to global proxy
    const globalRes = onProxyRequest({ url: "https://news.ycombinator.com/", type: "main_frame", incognito: false });
    assert.equal(globalRes.type, "socks");
    assert.equal(globalRes.host, "10.0.0.2");

    // Turning off incognito proxy routes incognito direct (unless site rule matches)
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, blockedDomains: [] },
      proxy: {
        networkEpoch: 8,
        globalProxy: socksGlobal,
        incognitoDefaultProxy: socksPrivate,
        hasIncognitoTabs: true,
        incognitoActiveProxyEnabled: false,
        siteRules: []
      }
    }, 43);
    const incogDirect = onProxyRequest({ url: "https://news.ycombinator.com/", type: "main_frame", incognito: true });
    assert.equal(incogDirect.type, "direct");
    assert.equal(incogDirect.connectionIsolationKey, "mb-direct-8");
  } finally {
    bg.cleanup();
  }
});

test("HTTP proxy auth provides credentials once per requestId and cancels repeated challenge", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, blockedDomains: [] },
      proxy: {
        networkEpoch: 1,
        globalProxy: { protocol: "http", host: "proxy.local", port: 3128, username: "u1", password: "p1" },
        siteRules: []
      }
    });

    const onAuthRequired = bg.browser.webRequest.onAuthRequired.listeners[0];
    assert.ok(onAuthRequired);

    const details = {
      requestId: "req-auth-1",
      isProxy: true,
      url: "https://example.org",
      type: "main_frame",
      challenger: { host: "proxy.local", port: 3128 }
    };

    assert.deepEqual(onAuthRequired(details), { authCredentials: { username: "u1", password: "p1" } });
    // Second challenge on same requestId cancels to avoid infinite prompt loop
    assert.deepEqual(onAuthRequired(details), { cancel: true });

    // Cleanup via all onCompleted listeners allows subsequent requestId / cleared state
    bg.browser.webRequest.onCompleted.dispatch(details);
    assert.deepEqual(onAuthRequired(details), { authCredentials: { username: "u1", password: "p1" } });
  } finally {
    bg.cleanup();
  }
});

test("computeArchiveReferer enforces strict-origin, same-origin, and https downgrade protection", async () => {
  const bg = await loadBackground();
  try {
    const compute = bg.ctx.computeArchiveReferer;
    assert.equal(compute("https://site.org/a/b", "http://site.org/img.png", "strict-origin"), null);
    assert.equal(compute("https://site.org/a/b", "https://cdn.other/img.png", "strict-origin"), "https://site.org/");
    assert.equal(compute("https://site.org/a/b", "https://cdn.other/img.png", "same-origin"), null);
    assert.equal(compute("https://site.org/a/b", "https://site.org/img.png", "same-origin"), "https://site.org/a/b");
    assert.equal(compute("https://site.org/a/b", "https://site.org/img.png", "no-referrer"), null);
  } finally {
    bg.cleanup();
  }
});
