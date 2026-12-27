import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";

const protectedRequest = { url: "https://secure.example/", type: "main_frame", tabId: 1, requestId: "page" };
const endpoint = { protocol: "socks5", host: "proxy.example", port: 1080 };
const rule = { enabled: true, domainPattern: "secure.example", proxy: endpoint, proxyAllSubresources: true };

test("disabling one private tab never turns another private tab into a direct connection", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({ proxy: {
      killSwitch: true, incognitoDefaultProxy: endpoint, incognitoActiveProxyEnabled: false,
      incognitoTabPolicies: { off: false, protected: true }, hasIncognitoTabs: true
    } });
    const request = (tabId) => bg.browser.proxy.onRequest.listeners[0]({ ...protectedRequest, incognito: true, tabId });
    await bg.sendRuntimeMessage({ type: "bindPrivateTab", policyId: "off" }, { tab: { id: 1, incognito: true }, frameId: 0 });
    await bg.sendRuntimeMessage({ type: "bindPrivateTab", policyId: "protected" }, { tab: { id: 2, incognito: true }, frameId: 0 });
    assert.equal(request(1).type, "direct");
    assert.equal(request(2)[0].host, endpoint.host);
    assert.equal(request(3)[0].host, endpoint.host);
    assert.equal(bg.browser.proxy.onRequest.listeners[0](protectedRequest).type, "direct");
  } finally {
    bg.cleanup();
  }
});

test("kill switch prevents browser failover and keeps subframes and sockets on the document route", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({ proxy: { killSwitch: true, siteRules: [
      { ...rule, domainPattern: "cdn.example", proxy: null }, rule
    ] } });
    const route = bg.browser.proxy.onRequest.listeners[0];
    const [proxy, end] = route(protectedRequest);
    assert.equal(end, null);
    assert.equal(proxy.proxyDNS, true);
    assert.equal(proxy.host, endpoint.host);
    const ws = { url: "wss://cdn.example/chat", type: "websocket", frameAncestors: [protectedRequest] };
    assert.deepEqual(route(ws), [proxy, null]);
    assert.equal(route({ ...protectedRequest, url: "https://unrelated.example/" }).type, "direct");
    assert.equal(route({ ...protectedRequest, url: "https://secure.example./" })[0].host, endpoint.host);
    const headers = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    assert.deepEqual(headers(ws), { cancel: true });
    assert.deepEqual(headers({ ...ws, proxyInfo: { ...proxy, port: 81 } }), { cancel: true });
    assert.ok(!headers({ ...ws, proxyInfo: proxy }).cancel);
  } finally {
    bg.cleanup();
  }
});

test("unconfirmed, invalid and disconnected routes cannot silently turn into direct requests", async () => {
  const bg = await loadBackground({ savedConfig: { proxy: { globalProxy: null } } });
  try {
    const before = (req) => bg.browser.webRequest.onBeforeRequest.listeners[0](req);
    const pending = before(protectedRequest);
    bg.flushTimers();
    assert.deepEqual(await pending, { cancel: true });
    for (const proxy of [{ protocol: "blocked" }, { ...endpoint, port: 70000 }, { ...endpoint, host: "" }]) {
      bg.sendNativeConfig({ proxy: { killSwitch: true, siteRules: [{ ...rule, proxy }] } });
      assert.deepEqual(before(protectedRequest), { cancel: true });
      assert.deepEqual(before({ ...protectedRequest, url: "https://public.example/" }), {});
    }
    bg.sendNativeConfig({ proxy: { killSwitch: true, siteRules: [rule] } });
    assert.deepEqual(before(protectedRequest), {});
    bg.disconnectPort();
    assert.deepEqual(before(protectedRequest), { cancel: true });
    assert.deepEqual(before({ ...protectedRequest, url: "https://public.example/" }), {});
    bg.flushTimers();
    bg.sendNativeConfig({ proxy: { killSwitch: true, siteRules: [rule] } });
    assert.deepEqual(before(protectedRequest), {});
    assert.equal(bg.browser.proxy.onRequest.listeners.length, 1);
  } finally {
    bg.cleanup();
  }
});

test("direct profiles skip the proxy guard and a settings change re-enables it immediately", async () => {
  const bg = await loadBackground();
  try {
    const before = bg.browser.webRequest.onBeforeRequest;
    const route = bg.browser.proxy.onRequest.listeners[0];
    const proxy = { killSwitch: true, incognitoDefaultProxy: endpoint, hasIncognitoTabs: false };
    bg.sendNativeConfig({ proxy, adblock: { adGuardEnabled: false, uBlockEnabled: false } });
    assert.equal(before.listeners.length, 0);
    assert.equal(route(protectedRequest).type, "direct");
    const invalid = { ...proxy, siteRules: [{ ...rule, proxy: { protocol: "blocked" } }] };
    bg.sendNativeConfig({ proxy: invalid });
    assert.equal(before.listeners.length, 1);
    assert.deepEqual(before.listeners[0](protectedRequest), { cancel: true });
    bg.sendNativeConfig({ proxy: { ...invalid, killSwitch: false } });
    assert.equal(before.listeners.length, 0);
    assert.equal(route(protectedRequest).type, "direct");
    assert.equal(bg.browser.proxy.onRequest.listeners.length, 1);
  } finally {
    bg.cleanup();
  }
});

test("HTTP credentials stay out of stored configuration and connection keys", async () => {
  const bg = await loadBackground();
  try {
    const proxy = { protocol: "http", host: "example.org", port: 3128, username: "user", password: "fixture" };
    bg.sendNativeConfig({ proxy: { killSwitch: true, globalProxy: proxy } });
    assert.equal(JSON.stringify(bg.storageData).includes("fixture"), false);
    const [info] = bg.browser.proxy.onRequest.listeners[0](protectedRequest);
    assert.ok(!info.connectionIsolationKey.includes(info.proxyAuthorizationHeader));
  } finally {
    bg.cleanup();
  }
});

test("incognito request never leaks direct when hasIncognitoTabs is false and IPv6 hosts unbracket", async () => {
  const bg = await loadBackground();
  try {
    const ipv6Proxy = { protocol: "http", host: "[2001:db8::1]", port: 8080, username: "u", password: "p" };
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false },
      proxy: { killSwitch: true, incognitoDefaultProxy: ipv6Proxy, hasIncognitoTabs: false },
    });
    const route = bg.browser.proxy.onRequest.listeners[0];
    assert.equal(route(protectedRequest).type, "direct");
    const [info, end] = route({ ...protectedRequest, incognito: true });
    assert.equal(end, null);
    assert.equal(info.host, "2001:db8::1");
    const headers = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    assert.ok(!headers({ ...protectedRequest, incognito: true, proxyInfo: { ...info, host: "[2001:db8::1]" } }).cancel);
    assert.deepEqual(headers({ ...protectedRequest, incognito: true }), { cancel: true });
    const auth = bg.browser.webRequest.onAuthRequired.listeners[0];
    const cred = auth({ isProxy: true, incognito: true, requestId: "r1", challenger: { host: "2001:db8::1", port: 8080 } });
    assert.deepEqual(cred, { authCredentials: { username: "u", password: "p" } });
  } finally {
    bg.cleanup();
  }
});

test("incognito request stays fail-closed on real Android empty incognitoTabPolicies payload", async () => {
  const bg = await loadBackground();
  try {
    const endpoint = { protocol: "socks5", host: "10.0.0.9", port: 1080 };
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false },
      proxy: {
        killSwitch: true,
        incognitoDefaultProxy: endpoint,
        incognitoTabPolicies: {},
        hasAnyIncognitoTabs: false,
        hasIncognitoTabs: false,
        incognitoActiveProxyEnabled: false,
      },
    });
    const route = bg.browser.proxy.onRequest.listeners[0];
    const [info, end] = route({ ...protectedRequest, incognito: true, tabId: 9 });
    assert.equal(end, null);
    assert.equal(info.type, "socks");
    assert.equal(info.host, "10.0.0.9");
  } finally {
    bg.cleanup();
  }
});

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

    // Per-site rule matches subdomain & subresources via frameAncestors (killSwitch defaults true)
    const [mainSiteRes, mainSiteEnd] = onProxyRequest({ url: "https://sub.example.org/page", type: "main_frame", incognito: false });
    assert.equal(mainSiteEnd, null);
    assert.equal(mainSiteRes.type, "http");
    assert.equal(mainSiteRes.host, "10.0.0.4");
    assert.equal(mainSiteRes.port, 8080);
    assert.ok(mainSiteRes.proxyAuthorizationHeader.startsWith("Basic "));

    const [subSiteRes, subSiteEnd] = onProxyRequest({
      url: "https://cdn.other.net/app.js",
      type: "script",
      frameAncestors: [{ url: "https://example.org/page" }]
    });
    assert.equal(subSiteEnd, null);
    assert.equal(subSiteRes.type, "http");
    assert.equal(subSiteRes.host, "10.0.0.4");

    // Incognito uses private socks proxy with proxyDNS = true
    const [incogRes, incogEnd] = onProxyRequest({ url: "https://news.ycombinator.com/", type: "main_frame", incognito: true });
    assert.equal(incogEnd, null);
    assert.equal(incogRes.type, "socks");
    assert.equal(incogRes.host, "10.0.0.3");
    assert.equal(incogRes.proxyDNS, true);
    assert.equal(incogRes.username, "u");

    // Regular tab falls back to global proxy
    const [globalRes, globalEnd] = onProxyRequest({ url: "https://news.ycombinator.com/", type: "main_frame", incognito: false });
    assert.equal(globalEnd, null);
    assert.equal(globalRes.type, "socks");
    assert.equal(globalRes.host, "10.0.0.2");

    // Explicitly binding an incognito tab policy to false routes only that tab direct
    bg.sendNativeConfig({
      adblock: { adGuardEnabled: false, uBlockEnabled: false, blockedDomains: [] },
      proxy: {
        networkEpoch: 8,
        globalProxy: socksGlobal,
        incognitoDefaultProxy: socksPrivate,
        hasIncognitoTabs: true,
        incognitoActiveProxyEnabled: false,
        incognitoTabPolicies: { off: false },
        siteRules: []
      }
    }, 43);
    await bg.sendRuntimeMessage({ type: "bindPrivateTab", policyId: "off" }, { tab: { id: 55, incognito: true }, frameId: 0 });
    const incogDirect = onProxyRequest({ url: "https://news.ycombinator.com/", type: "main_frame", incognito: true, tabId: 55 });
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

test("cold-start always awaits configReadyPromise even if saved storage had hasProxyRoutes=false (B131)", async () => {
  const noProxyBg = await loadBackground({
    savedConfig: { hasProxyRoutes: false, proxy: { killSwitch: true, globalProxy: null, siteRules: [] } }
  });
  try {
    const route = noProxyBg.browser.proxy.onRequest.listeners[0];
    const normalPending = route(protectedRequest);
    assert.ok(normalPending && typeof normalPending.then === "function");
    const incog = route({ ...protectedRequest, incognito: true });
    assert.ok(incog && typeof incog.then === "function");
  } finally {
    noProxyBg.cleanup();
  }

  const withProxyBg = await loadBackground({
    savedConfig: { hasProxyRoutes: true, proxy: { killSwitch: true, siteRules: [rule] } }
  });
  try {
    const route = withProxyBg.browser.proxy.onRequest.listeners[0];
    const pending = route(protectedRequest);
    assert.ok(pending && typeof pending.then === "function");
  } finally {
    withProxyBg.cleanup();
  }
});
