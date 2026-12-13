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
