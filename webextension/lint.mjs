import { spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, "..");
const eslintBin = path.join(here, "node_modules", "eslint", "bin", "eslint.js");

const result = spawnSync(
  process.execPath,
  [
    eslintBin,
    "-c",
    "webextension/eslint.config.mjs",
    "android/app/src/main/assets/extensions/mbrowser_ext/background.js",
    "android/app/src/main/assets/extensions/mbrowser_ext/content.js",
    "webextension/lint.mjs",
    "webextension/test"
  ],
  { cwd: repoRoot, stdio: "inherit" }
);

process.exit(result.status ?? 1);
