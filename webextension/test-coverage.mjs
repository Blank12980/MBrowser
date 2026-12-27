import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { Session } from "node:inspector/promises";
import { run } from "node:test";

const here = path.dirname(fileURLToPath(import.meta.url));
const extDir = path.resolve(here, "../android/app/src/main/assets/extensions/mbrowser_ext");
const manifest = JSON.parse(fs.readFileSync(path.join(extDir, "manifest.json"), "utf8"));
const TARGETS = [
  {
    name: "background",
    files: (manifest.background?.scripts || ["background.js"]).map((rel) => ({
      rel,
      filePath: path.join(extDir, rel)
    })),
    minPct: 94
  },
  {
    name: "content",
    files: (manifest.content_scripts?.[0]?.js || ["content.js"]).map((rel) => ({
      rel,
      filePath: path.join(extDir, rel)
    })),
    minPct: 79
  }
];

function computeLinesIndex(source) {
  const lines = source.split(/\r?\n/);
  const lineRanges = [];
  let offset = 0;
  for (let i = 0; i < lines.length; i++) {
    const raw = lines[i];
    const trimmed = raw.trim();
    const isCommentOrBraceOnly =
      trimmed.length === 0 ||
      trimmed.startsWith("//") ||
      trimmed.startsWith("/*") ||
      trimmed.startsWith("*") ||
      trimmed === "*/" ||
      trimmed === "{" ||
      trimmed === "}" ||
      trimmed === "});" ||
      trimmed === "};" ||
      trimmed === ");";
    const firstNonWs = offset + raw.search(/\S|$/);
    lineRanges.push({
      lineNo: i + 1,
      executable: !isCommentOrBraceOnly,
      sampleOffset: firstNonWs
    });
    offset += raw.length + (source[offset + raw.length] === "\r" ? 2 : 1);
  }
  return lineRanges;
}

function lineCoveredInScripts(scriptEntries, offset) {
  let seen = false;
  for (const scriptCov of scriptEntries) {
    let best = null;
    let bestLen = Infinity;
    for (const fn of scriptCov.functions || []) {
      for (const r of fn.ranges || []) {
        if (offset >= r.startOffset && offset < r.endOffset) {
          const len = r.endOffset - r.startOffset;
          if (len <= bestLen) {
            bestLen = len;
            best = r;
          }
        }
      }
    }
    if (best !== null) {
      seen = true;
      if (best.count > 0) return { seen: true, covered: true };
    }
  }
  return { seen, covered: false };
}

async function main() {
  const testDir = path.join(here, "test");
  const testFiles = fs
    .readdirSync(testDir)
    .filter((f) => f.endsWith(".test.mjs"))
    .sort()
    .map((f) => path.join(testDir, f));

  const session = new Session();
  session.connect();
  await session.post("Profiler.enable");
  await session.post("Profiler.startPreciseCoverage", { callCount: true, detailed: true });

  let failures = 0;
  let totalTests = 0;
  try {
    const stream = run({ files: testFiles, isolation: "none" });
    for await (const event of stream) {
      if (event.type === "test:pass" && event.data.details?.type !== "suite") totalTests++;
      if (event.type === "test:fail" && event.data.details?.type !== "suite") {
        failures++;
        console.error(`FAIL: ${event.data.name}`, event.data.details?.error ?? "");
      }
    }
  } finally {
    const { result } = await session.post("Profiler.takePreciseCoverage");
    await session.post("Profiler.stopPreciseCoverage");
    await session.post("Profiler.disable");
    session.disconnect();

    const byUrl = new Map();
    for (const entry of result) {
      if (!entry.url) continue;
      const list = byUrl.get(entry.url) ?? [];
      list.push(entry);
      byUrl.set(entry.url, list);
    }

    let thresholdFailed = false;
    console.log(`\nWebExtension tests: ${totalTests} passed/run, ${failures} failed`);
    console.log("V8 Precise Line Coverage:");
    for (const target of TARGETS) {
      let groupExecutable = 0;
      let groupCovered = 0;
      for (const file of target.files) {
        const targetUrl = pathToFileURL(file.filePath).href;
        const entries = byUrl.get(targetUrl) ?? [];
        const source = fs.readFileSync(file.filePath, "utf8");
        const lines = computeLinesIndex(source);
        let executableCount = 0;
        let coveredCount = 0;
        for (const line of lines) {
          if (!line.executable) continue;
          const status = lineCoveredInScripts(entries, line.sampleOffset);
          if (!status.seen) continue;
          executableCount++;
          if (status.covered) coveredCount++;
        }
        groupExecutable += executableCount;
        groupCovered += coveredCount;
        const filePct = executableCount > 0 ? (100 * coveredCount) / executableCount : 0;
        console.log(`    ${file.rel}: ${coveredCount}/${executableCount} (${filePct.toFixed(2)}%)`);
      }
      const pct = groupExecutable > 0 ? (100 * groupCovered) / groupExecutable : 0;
      const ok = pct >= target.minPct;
      if (!ok) thresholdFailed = true;
      console.log(
        `  ${target.name}: ${groupCovered}/${groupExecutable} lines (${pct.toFixed(2)}%, min ${target.minPct}%) -> ${ok ? "PASS" : "FAIL"}`
      );
    }

    if (failures > 0 || thresholdFailed) {
      process.exitCode = 1;
    }
  }
}

await main();
