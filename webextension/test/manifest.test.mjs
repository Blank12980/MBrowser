import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { EXT_DIR } from "./helpers/loadBackground.mjs";

test("manifest.json declares valid MV2 GeckoView WebExtension structure", () => {
  const manifestPath = path.join(EXT_DIR, "manifest.json");
  const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));

  assert.equal(manifest.manifest_version, 2);
  assert.equal(manifest.applications?.gecko?.id, "mbrowser-core@mbrowser.app");
  assert.equal(manifest.incognito, "spanning");

  for (const perm of [
    "geckoViewAddons",
    "nativeMessaging",
    "nativeMessagingFromContent",
    "proxy",
    "webRequest",
    "webRequestBlocking",
    "tabs",
    "storage",
    "<all_urls>"
  ]) {
    assert.ok(manifest.permissions.includes(perm), `missing permission: ${perm}`);
  }

  for (const script of manifest.background?.scripts || []) {
    assert.ok(fs.existsSync(path.join(EXT_DIR, script)), `missing background script: ${script}`);
  }
  assert.equal(manifest.content_scripts?.[0]?.run_at, "document_start");
  assert.equal(manifest.content_scripts?.[0]?.all_frames, true);
  for (const script of manifest.content_scripts?.[0]?.js || []) {
    assert.ok(fs.existsSync(path.join(EXT_DIR, script)), `missing content script: ${script}`);
  }
});
