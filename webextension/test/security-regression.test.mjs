import assert from "node:assert/strict";
import test from "node:test";
import { loadBackground } from "./helpers/loadBackground.mjs";
import { loadContent } from "./helpers/loadContent.mjs";

test("background rejects spoofed privileged relay messages from content scripts", async () => {
  const bg = await loadBackground();
  try {
    const beforeCount = bg.postedNativeMessages.length;
    for (const type of ["configApplied", "adBlockedBatch", "checkAdblock", "tabCommandResult", "credentialsSubmitted"]) {
      const resp = await bg.sendRuntimeMessage({ type, tabId: "t1", count: 99 }, { tab: { id: 1 } });
      assert.deepEqual(resp, { ok: false });
    }
    assert.equal(bg.postedNativeMessages.length, beforeCount);
  } finally {
    bg.cleanup();
  }
});

test("content ignores change events on password inputs and captures on form submit or submit button click", async () => {
  const content = await loadContent({
    url: "https://login.example.com/auth",
    html: `<!doctype html><html><body>
      <form id="loginForm" action="/login" method="post">
        <input id="userInput" type="text" name="user" value="alice" />
        <input id="passInput" type="password" name="pass" value="s3cr3t!" />
        <button id="submitBtn" type="submit">Log in</button>
        <button id="nonSubmitBtn" type="button">Show</button>
      </form>
    </body></html>`,
  });
  try {
    const { Event } = content.window;
    const passInput = content.document.getElementById("passInput");
    const nonSubmitBtn = content.document.getElementById("nonSubmitBtn");
    const submitBtn = content.document.getElementById("submitBtn");
    const form = content.document.getElementById("loginForm");

    passInput.dispatchEvent(new Event("change", { bubbles: true }));
    nonSubmitBtn.dispatchEvent(new Event("click", { bubbles: true }));
    await new Promise((r) => setTimeout(r, 20));
    const afterChange = content.portMessages.filter((m) => m.type === "credentialsSubmitted");
    assert.equal(afterChange.length, 0);

    submitBtn.dispatchEvent(new Event("click", { bubbles: true }));
    form.dispatchEvent(new Event("submit", { bubbles: true, cancelable: true }));
    await new Promise((r) => setTimeout(r, 20));
    const afterSubmit = content.portMessages.filter((m) => m.type === "credentialsSubmitted");
    assert.ok(afterSubmit.length >= 1);
    assert.equal(afterSubmit[0].username, "alice");
    assert.equal(afterSubmit[0].password, "s3cr3t!");
  } finally {
    content.cleanup();
  }
});

test("background getUiLang defaults to en and tracks native updateConfig", async () => {
  const bg = await loadBackground();
  try {
    const initial = await bg.sendRuntimeMessage({ type: "getUiLang" }, {});
    assert.deepEqual(initial, { uiLang: "en" });

    bg.sendNativeConfig({ uiLang: "ru" }, 2);
    const ruResp = await bg.sendRuntimeMessage({ type: "getUiLang" }, {});
    assert.deepEqual(ruResp, { uiLang: "ru" });

    bg.sendNativeConfig({ uiLang: "en" }, 3);
    const enResp = await bg.sendRuntimeMessage({ type: "getUiLang" }, {});
    assert.deepEqual(enResp, { uiLang: "en" });
  } finally {
    bg.cleanup();
  }
});

test("content applyAgentPatch strips unsafe CSS and rejects spoofed documentId", async () => {
  const content = await loadContent({
    url: "https://example.org/post",
    html: `<div id="ad">Promo</div><p id="text">Body</p>`,
  });
  try {
    const spoofed = await content.sendCommand("applyAgentPatch", {
      documentId: "spoofed-document-id",
      css: "#ad { display: none; }",
    });
    assert.deepEqual(spoofed, { error: "document_changed" });
    assert.equal(content.document.getElementById("mbrowser-agent-style"), null);

    await content.sendCommand("applyAgentPatch", {
      css: "@import url('https://evil.test/steal.css');",
    });
    assert.equal(content.document.getElementById("mbrowser-agent-style"), null);

    await content.sendCommand("applyAgentPatch", {
      css: "body { background: url(https://evil.test/track.png); }",
      domOpsJson: JSON.stringify([{ action: "hide", selector: "#ad" }]),
    });
    assert.equal(content.document.getElementById("mbrowser-agent-style"), null);
    assert.equal(content.document.getElementById("ad").style.display, "none");

    await content.sendCommand("applyAgentPatch", {
      css: "#text { color: red; }",
      banner: "Updated",
    });
    assert.equal(content.document.getElementById("mbrowser-agent-style")?.textContent, "#text { color: red; }");
    assert.equal(content.document.getElementById("mbrowser-agent-banner")?.textContent, "Updated");
  } finally {
    content.cleanup();
  }
});

test("background strict-origin strips Referer on HTTPS to HTTP downgrade", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      fingerprint: {
        referrerPolicy: "strict-origin",
        sendClientHints: true,
        sendDnt: true,
        sendGpc: true,
      },
    });
    const listener = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    assert.ok(listener);
    const res = listener({
      url: "http://insecure.example/page",
      requestHeaders: [
        { name: "Referer", value: "https://secret.example/private/path" },
        { name: "Accept", value: "text/html" },
      ],
    });
    assert.ok(res && Array.isArray(res.requestHeaders));
    assert.equal(res.requestHeaders.some((h) => h.name.toLowerCase() === "referer"), false);
  } finally {
    bg.cleanup();
  }
});

test("background strips Cookie on incognito tab even when incognito proxy is disabled", async () => {
  const bg = await loadBackground();
  try {
    bg.sendNativeConfig({
      proxy: { hasIncognitoTabs: false, hasAnyIncognitoTabs: true },
      fingerprint: {
        referrerPolicy: "unsafe-url",
        sendClientHints: true,
        sendDnt: true,
        sendGpc: true,
      },
    });
    const listener = bg.browser.webRequest.onBeforeSendHeaders.listeners[0];
    assert.ok(listener);
    const res = listener({
      url: "https://example.org/app",
      incognito: true,
      requestHeaders: [
        { name: "Cookie", value: "sid=abc123" },
        { name: "Accept", value: "text/html" },
      ],
    });
    assert.ok(res && Array.isArray(res.requestHeaders));
    assert.equal(res.requestHeaders.some((h) => h.name.toLowerCase() === "cookie"), false);
  } finally {
    bg.cleanup();
  }
});

test("background bindPrivateTab returns ok:false when policyId or tabId is missing", async () => {
  const bg = await loadBackground();
  try {
    const resp = await bg.sendRuntimeMessage({ type: "bindPrivateTab" }, {});
    assert.deepEqual(resp, { ok: false });
  } finally {
    bg.cleanup();
  }
});
