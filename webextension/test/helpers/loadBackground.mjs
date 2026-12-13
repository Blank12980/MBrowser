import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
export const EXT_DIR = path.resolve(here, "../../../android/app/src/main/assets/extensions/mbrowser_ext");
const BG_PATH = path.join(EXT_DIR, "background.js");

function normalizeRealmValue(value) {
  if (value && typeof value.then === "function") {
    return value.then(normalizeRealmValue);
  }
  return value === undefined ? undefined : JSON.parse(JSON.stringify(value));
}

function makeEventTarget() {
  const listeners = [];
  return {
    addListener(fn) {
      if (!listeners.some(l => l._raw === fn)) {
        const wrapped = (...args) => normalizeRealmValue(fn(...args));
        wrapped._raw = fn;
        listeners.push(wrapped);
      }
    },
    removeListener(fn) {
      const idx = listeners.findIndex(l => l._raw === fn);
      if (idx >= 0) listeners.splice(idx, 1);
    },
    hasListener(fn) {
      return listeners.some(l => l._raw === fn);
    },
    dispatch(...args) {
      return listeners.map(fn => fn(...args));
    },
    get listeners() {
      return listeners.slice();
    }
  };
}

export async function loadBackground({ savedConfig = null, failNativeConnect = false } = {}) {
  const storageData = {};
  if (savedConfig !== null) {
    storageData.mbrowser_ext_config_v2 = savedConfig;
  }

  const postedNativeMessages = [];
  const oneShotNativeMessages = [];
  const sentTabMessages = [];
  const timers = new Map();
  let nextTimerId = 1;

  let activePort = null;
  let portMessageListeners = [];
  let portDisconnectListeners = [];

  const browserMock = {
    storage: {
      local: {
        async get(key) {
          if (typeof key === "string") return { [key]: storageData[key] };
          return { ...storageData };
        },
        async set(obj) {
          Object.assign(storageData, obj);
        }
      }
    },
    runtime: {
      onMessage: makeEventTarget(),
      connectNative(name) {
        if (failNativeConnect) throw new Error("native connect failed");
        portMessageListeners = [];
        portDisconnectListeners = [];
        activePort = {
          name,
          onMessage: {
            addListener(fn) { portMessageListeners.push(fn); }
          },
          onDisconnect: {
            addListener(fn) { portDisconnectListeners.push(fn); }
          },
          postMessage(msg) {
            postedNativeMessages.push(normalizeRealmValue(msg));
          },
          disconnect() {
            for (const fn of portDisconnectListeners) fn();
          }
        };
        return activePort;
      },
      async sendNativeMessage(name, msg) {
        oneShotNativeMessages.push({ name, msg });
        return {};
      }
    },
    proxy: {
      onRequest: makeEventTarget()
    },
    webRequest: {
      onAuthRequired: makeEventTarget(),
      onCompleted: makeEventTarget(),
      onErrorOccurred: makeEventTarget(),
      onBeforeRequest: makeEventTarget(),
      onBeforeSendHeaders: makeEventTarget(),
      onHeadersReceived: makeEventTarget()
    },
    tabs: {
      async sendMessage(tabId, msg, opts) {
        sentTabMessages.push({ tabId, msg, opts });
      }
    }
  };

  const sandbox = {
    browser: browserMock,
    URL,
    TextEncoder,
    btoa: (str) => Buffer.from(str, "binary").toString("base64"),
    crypto: globalThis.crypto,
    Map,
    Set,
    Array,
    Object,
    String,
    Number,
    Boolean,
    Promise,
    Date,
    Math,
    RegExp,
    Uint8Array,
    setTimeout(fn, delay) {
      const id = nextTimerId++;
      timers.set(id, { fn, delay });
      return id;
    },
    clearTimeout(id) {
      timers.delete(id);
    },
    console
  };

  const ctx = vm.createContext(sandbox);
  const code = fs.readFileSync(BG_PATH, "utf8");
  vm.runInContext(code, ctx, { filename: pathToFileURL(BG_PATH).href });

  // Flush microtasks so storage.local.get(...) promise settles deterministically
  await Promise.resolve();
  await Promise.resolve();

  return {
    ctx,
    browser: browserMock,
    storageData,
    postedNativeMessages,
    oneShotNativeMessages,
    sentTabMessages,
    getPort: () => activePort,
    disconnectPort() {
      for (const fn of portDisconnectListeners) fn();
    },
    sendNativeConfig(config, revision = 1) {
      for (const fn of portMessageListeners) {
        fn({ type: "updateConfig", config, revision });
      }
    },
    sendNativeMessage(msg) {
      for (const fn of portMessageListeners) {
        fn(msg);
      }
    },
    async sendRuntimeMessage(msg, sender = {}) {
      const listener = browserMock.runtime.onMessage.listeners[0];
      return await listener(msg, sender);
    },
    flushTimers() {
      const pending = Array.from(timers.entries());
      timers.clear();
      for (const [, entry] of pending) entry.fn();
    },
    evalInCtx(expr) {
      return vm.runInContext(expr, ctx);
    },
    cleanup() {
      timers.clear();
    }
  };
}
