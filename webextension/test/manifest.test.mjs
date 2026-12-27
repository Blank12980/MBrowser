import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { EXT_DIR } from "./helpers/loadBackground.mjs";

test("manifest.json declares valid MV2 GeckoView WebExtension structure", () => {
  const manifestPath = path.join(EXT_DIR, "manifest.json");
  const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));

  assert.equal(manifest.manifest_version, 2);
  assert.equal(manifest.browser_specific_settings?.gecko?.id, "mbrowser-core@mbrowser.app");
  assert.equal(manifest.applications, undefined);
  assert.equal(manifest.incognito, "spanning");
  assert.equal(manifest.content_security_policy, "script-src 'self'; object-src 'none'; base-uri 'none';");

  for (const perm of [
    "geckoViewAddons",
    "nativeMessaging",
    "nativeMessagingFromContent",
    "proxy",
    "webRequest",
    "webRequestBlocking",
    "storage",
    "<all_urls>"
  ]) {
    assert.ok(manifest.permissions.includes(perm), `missing permission: ${perm}`);
  }
  assert.equal(manifest.permissions.includes("tabs"), false, "unused tabs permission should be omitted");
  assert.equal(manifest.permissions.includes("file:///*"), false, "redundant file:///* permission should be omitted");

  for (const script of manifest.background?.scripts || []) {
    assert.ok(fs.existsSync(path.join(EXT_DIR, script)), `missing background script: ${script}`);
  }
  assert.equal(manifest.content_scripts?.[0]?.run_at, "document_start");
  assert.equal(manifest.content_scripts?.[0]?.all_frames, true);
  assert.deepEqual(manifest.content_scripts?.[0]?.matches, ["<all_urls>"]);
  for (const script of manifest.content_scripts?.[0]?.js || []) {
    assert.ok(fs.existsSync(path.join(EXT_DIR, script)), `missing content script: ${script}`);
  }
});
