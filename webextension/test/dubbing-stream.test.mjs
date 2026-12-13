import assert from "node:assert/strict";
import test from "node:test";
import { loadContent } from "./helpers/loadContent.mjs";

async function setupWithVideo(src = "/video.mp4", extraVideoProps = {}) {
  const c = await loadContent({ html: `<html><body><video src="${src}"></video></body></html>` });
  const player = c.document.querySelector("video");
  const starts = [];
  let onAudioCb = null;
  c.window.AudioContext = class {
    state = "running";
    currentTime = 0;
    sampleRate = 48000;
    async resume() { this.state = "running"; }
    async close() { this.state = "closed"; }
    createGain() { return { gain: {}, connect() {} }; }
    createMediaStreamSource(_stream) { return { connect() {}, disconnect() {} }; }
    createScriptProcessor() {
      const node = {
        connect() {},
        disconnect() {},
        set onaudioprocess(fn) { onAudioCb = fn; },
        get onaudioprocess() { return onAudioCb; }
      };
      return node;
    }
    createBuffer(_ch, n, rate) {
      const ch = new Float32Array(n);
      return { duration: n / rate, getChannelData: () => ch, _ch: ch };
    }
    createBufferSource() {
      return { connect() {}, disconnect() {}, playbackRate: {}, start: (...args) => starts.push(args), stop() {} };
    }
  };
  let paused = false;
  Object.defineProperties(player, {
    paused: { get: () => paused },
    readyState: { value: 4 },
    ...extraVideoProps
  });
  player.pause = () => { paused = true; };
  player.play = async () => { paused = false; };
  player.volume = 0.8;
  player.dispatchEvent(new c.window.MouseEvent("contextmenu", { bubbles: true }));
  const target = c.portMessages.find(m => m.type === "contextAudio");
  const send = (action, extra) => c.sendCommand("dubbing", {
    session: "s-loopback", documentId: target.documentId, action, ...extra
  });
  return { c, player, starts, send, triggerAudio: arr => onAudioCb?.({ inputBuffer: { getChannelData: () => arr } }) };
}

test("binary loopback range upload, cue fetch, and live subtitle overlay work end-to-end", async () => {
  const { c, starts, send } = await setupWithVideo();
  const requests = [];
  const sampleCue = new Int16Array([0, 16384, -16384, 8192]);
  c.window.fetch = async (url, options = {}) => {
    requests.push({ url, method: options.method || "GET", headers: options.headers, body: options.body });
    if (url.includes("/upload")) return { ok: true, status: 200 };
    if (url.includes("/cue")) return { ok: true, status: 200, arrayBuffer: async () => sampleCue.buffer };
    let sent = false;
    return {
      status: 206,
      headers: { get: k => (k === "Content-Range" ? "bytes 0-3/8" : null) },
      body: { getReader: () => ({ async read() { if (sent) return { done: true }; sent = true; return { value: new Uint8Array([9, 8, 7, 6]) }; } }) }
    };
  };
  try {
    const startRes = await send("start", { loopbackUrl: "http://127.0.0.1:45555", token: "tok123" });
    assert.equal(startRes.streamMode, "range");
    const readRes = await send("read", { offset: 0, size: 4, req: "r1" });
    assert.deepEqual(readRes, { total: 8, uploaded: true, size: 4 });
    const uploadReq = requests.find(r => r.url.includes("/upload"));
    assert.equal(uploadReq.headers["X-MBrowser-Token"], "tok123");
    assert.deepEqual(Array.from(uploadReq.body), [9, 8, 7, 6]);

    await send("push", { until: 2000, clips: [{ at: 0, cueId: "cue-9" }] });
    assert.equal(starts.length, 1);
    const cueReq = requests.find(r => r.url.includes("/cue"));
    assert.equal(cueReq.headers["X-MBrowser-Token"], "tok123");

    await send("subtitle", { text: "Живые субтитры" });
    const bar = c.document.getElementById("__mbrowser_live_subtitle");
    assert.ok(bar);
    assert.equal(bar.textContent, "Живые субтитры");

    await send("stop");
    assert.equal(c.document.getElementById("__mbrowser_live_subtitle"), null);
  } finally {
    c.cleanup();
  }
});

test("HLS m3u8 media enables live capture and posts downsampled 16kHz Int16 PCM", async () => {
  const { c, player, send, triggerAudio } = await setupWithVideo("https://cdn.example/live/master.m3u8");
  player.captureStream = () => ({ active: true });
  const livePosts = [];
  c.window.fetch = async (url, options = {}) => {
    if (url.includes("/live-pcm")) livePosts.push({ url, headers: options.headers, bytes: options.body.byteLength });
    return { ok: true, status: 200 };
  };
  try {
    const startRes = await send("start", { loopbackUrl: "http://127.0.0.1:45556", token: "tok-live", transcribeOnly: true });
    assert.equal(startRes.streamMode, "live_capture");
    // Feed 3 * 24000 samples at 48kHz -> 24000 16kHz samples (flushes >= 24000 threshold).
    triggerAudio(new Float32Array(75000).fill(0.25));
    await new Promise(r => setTimeout(r, 10));
    assert.equal(livePosts.length, 1);
    assert.equal(livePosts[0].headers["X-MBrowser-Token"], "tok-live");
    assert.ok(livePosts[0].bytes >= 48000);
    await send("stop");
  } finally {
    c.cleanup();
  }
});
