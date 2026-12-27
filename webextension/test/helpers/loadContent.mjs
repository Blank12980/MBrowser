import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import vm from "node:vm";
import { JSDOM } from "jsdom";

const here = path.dirname(fileURLToPath(import.meta.url));
const EXT_DIR = path.resolve(here, "../../../android/app/src/main/assets/extensions/mbrowser_ext");
const MANIFEST = JSON.parse(fs.readFileSync(path.join(EXT_DIR, "manifest.json"), "utf8"));
const CONTENT_SCRIPTS = (MANIFEST.content_scripts?.[0]?.js || ["content.js"]).map((rel) => {
  const filePath = path.join(EXT_DIR, rel);
  const code = fs.readFileSync(filePath, "utf8");
  return new vm.Script(code, { filename: pathToFileURL(filePath).href });
});

export async function loadContent({
  url = "https://example.org/article",
  html = "<!doctype html><html><head><title>Test</title></head><body><main><p>Hello world</p></main></body></html>",
  fingerprintJs = "",
  cosmeticCss = "",
  pageZoomPercent = 100
} = {}) {
  const dom = new JSDOM(html, {
    url,
    runScripts: "outside-only",
    pretendToBeVisual: true
  });
  const win = dom.window;

  const activeTimeouts = new Set();
  const activeIntervals = new Set();
  const origSetTimeout = win.setTimeout.bind(win);
  const origClearTimeout = win.clearTimeout.bind(win);
  const origSetInterval = win.setInterval.bind(win);
  const origClearInterval = win.clearInterval.bind(win);

  win.setTimeout = (fn, ms, ...args) => {
    const id = origSetTimeout(() => {
      activeTimeouts.delete(id);
      fn(...args);
    }, ms);
    activeTimeouts.add(id);
    return id;
  };
  win.clearTimeout = (id) => {
    activeTimeouts.delete(id);
    origClearTimeout(id);
  };
  win.setInterval = (fn, ms, ...args) => {
    const id = origSetInterval(() => fn(...args), ms);
    activeIntervals.add(id);
    return id;
  };
  win.clearInterval = (id) => {
    activeIntervals.delete(id);
    origClearInterval(id);
  };

  if (!win.CSS) win.CSS = {};
  if (typeof win.CSS.escape !== "function") {
    win.CSS.escape = (val) => String(val).replace(/[^a-zA-Z0-9_-]/g, "\\$&");
  }

  const portMessages = [];
  const runtimeMessages = [];
  let portOnMessage = null;
  const runtimeMessageListeners = [];
  let requestSeq = 1;
  const pendingCommands = new Map();

  win.browser = {
    runtime: {
      connectNative() {
        return {
          onMessage: {
            addListener(fn) { portOnMessage = fn; }
          },
          onDisconnect: {
            addListener() {}
          },
          postMessage(msg) {
            const normalized = msg ? JSON.parse(JSON.stringify(msg)) : msg;
            portMessages.push(normalized);
            if (normalized?.type === "tabCommandResult" && normalized.requestId && pendingCommands.has(normalized.requestId)) {
              const resolve = pendingCommands.get(normalized.requestId);
              pendingCommands.delete(normalized.requestId);
              resolve(normalized.data);
            }
          },
          disconnect() {}
        };
      },
      async sendMessage(msg) {
        runtimeMessages.push(msg.type);
        if (msg?.type === "getDocumentConfig") {
          return { js: fingerprintJs, css: cosmeticCss, zoomPercent: pageZoomPercent, enabled: false };
        }
        if (msg?.type === "getFingerprintScript") return { js: fingerprintJs };
        if (msg?.type === "getCosmeticCss") return { css: cosmeticCss };
        if (msg?.type === "getPageZoom") return { zoomPercent: pageZoomPercent };
        if (msg?.type === "beginArchiveSession") return { token: "arch-tok-1" };
        if (msg?.type === "endArchiveSession") return { ok: true };
        return {};
      },
      onMessage: {
        addListener(fn) { runtimeMessageListeners.push(fn); }
      }
    }
  };

  if (!win.wrappedJSObject) {
    win.wrappedJSObject = {
      eval: (code) => vm.runInContext(String(code), dom.getInternalVMContext())
    };
  }

  const vmCtx = dom.getInternalVMContext();
  for (const script of CONTENT_SCRIPTS) {
    script.runInContext(vmCtx);
  }
  await Promise.resolve();
  await Promise.resolve();

  return {
    dom,
    window: win,
    document: win.document,
    portMessages,
    runtimeMessages,
    async sendCommand(command, payload = {}) {
      const requestId = `req-${requestSeq++}`;
      const resultPromise = new Promise((resolve) => {
        pendingCommands.set(requestId, resolve);
      });
      await portOnMessage({
        type: "tabCommand",
        requestId,
        command,
        ...payload
      });
      return await resultPromise;
    },
    emitRuntimeMessage(msg) {
      for (const fn of runtimeMessageListeners) fn(msg);
    },
    cleanup() {
      for (const id of activeTimeouts) origClearTimeout(id);
      for (const id of activeIntervals) origClearInterval(id);
      activeTimeouts.clear();
      activeIntervals.clear();
      dom.window.close();
    }
  };
}
