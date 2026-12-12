import assert from "node:assert/strict";
import test from "node:test";
import { loadContent } from "./helpers/loadContent.mjs";

async function setup() {
  const c = await loadContent({ html: '<html><body><video src="/original.mp4"></video></body></html>' });
  const player = c.document.querySelector("video");
  const starts = [];
  const stops = [];
  c.window.AudioContext = class {
    state = "running";
    currentTime = 0;
    async resume() { this.state = "running"; }
    async close() { this.state = "closed"; }
    createGain() { return { gain: {}, connect() {} }; }
    createBuffer(_ch, n, rate) {
      return { duration: n / rate, getChannelData: () => new Float32Array(n) };
    }
    createBufferSource() {
      return { connect() {}, disconnect() {}, playbackRate: {}, start: (...args) => starts.push(args), stop: () => stops.push(1) };
    }
  };
  let paused = false;
  Object.defineProperties(player, {
    paused: { get: () => paused },
    readyState: { value: 4 }
  });
  player.pause = () => {
    paused = true;
    player.dispatchEvent(new c.window.Event("pause"));
  };
  player.play = async () => {
    paused = false;
    player.dispatchEvent(new c.window.Event("playing"));
  };
  player.volume = 0.7;
  player.dispatchEvent(new c.window.MouseEvent("contextmenu", { bubbles: true }));
  const target = c.portMessages.find(m => m.type === "contextAudio");
  assert.ok(target.documentId);
  const send = (action, extra) => c.sendCommand("dubbing", {
    session: "abc", documentId: target.documentId, action, ...extra
  });
  return { c, player, starts, stops, send };
}

test("dubbing buffers the selected media, follows pause and seek and restores volume", async () => {
  const { c, player, starts, stops, send } = await setup();
  try {
    assert.equal((await send("start", { url: "https://other.example/file" })).error, "no_media");
    assert.equal((await send("start", { url: player.src })).time, 0);
    assert.equal(player.paused, true);
    assert.equal((await send("state", { session: "stale" })).error, "expired");
    await send("push", { until: 1500, clips: [{ at: 0, data: Buffer.alloc(32000).toString("base64") }] });
    assert.equal(player.paused, false);
    assert.ok(player.volume < 0.12);
    assert.deepEqual(starts, [[0, 0]]);
    player.pause();
    assert.equal(stops.length, 1);
    assert.equal(player.volume, 0.7);
    player.currentTime = 0.4;
    await player.play();
    assert.deepEqual(starts[1], [0, 0.4]);
    player.currentTime = 20;
    player.dispatchEvent(new c.window.Event("seeking"));
    assert.equal(player.paused, true);
    const afterSeek = await send("reset");
    assert.equal(afterSeek.time, 20);
    assert.equal(afterSeek.since, 20);
    await send("push", { until: 21000, clips: [] });
    assert.equal(player.paused, false);
    await send("stop");
    assert.equal(player.volume, 0.7);
    assert.equal((await send("state")).error, "expired");
  } finally { c.cleanup(); }
});

test("dubbing preserves a volume change made during the translation", async () => {
  const { c, player, send } = await setup();
  try {
    await send("start");
    await send("push", { until: 2000, clips: [{ at: 0, data: Buffer.alloc(32000).toString("base64") }] });
    player.volume = 0.4;
    player.dispatchEvent(new c.window.Event("volumechange"));
    assert.ok(player.volume < 0.07);
    await send("stop");
    assert.equal(player.volume, 0.4);
  } finally { c.cleanup(); }
});

test("media range reads validate bounds, origin binding and server framing", async () => {
  const { c, player, send } = await setup();
  try {
    await send("start");
    let range = "bytes 2-4/10";
    const seen = [];
    c.window.fetch = async (url, options) => {
      seen.push([url, options.headers.Range]);
      let first = true;
      return {
        status: 206, headers: { get: key => key === "Content-Range" ? range : null },
        body: { getReader: () => ({ async read() {
          if (!first) return { done: true };
          first = false;
          return { value: new Uint8Array([1, 2, 3]) };
        } }) }
      };
    };
    const read = { offset: 2, size: 3, url: "https://other.example/file" };
    assert.equal((await send("read", { ...read, size: 999999 })).error, "range");
    assert.deepEqual(await send("read", read), { total: 10, data: "AQID" });
    assert.deepEqual(seen, [[player.src, "bytes=2-4"]]);
    range = "bytes 1-3/10";
    assert.equal((await send("read", read)).error, "unseekable");
    player.src = "/changed";
    assert.equal((await send("read", read)).error, "expired");
    c.window.dispatchEvent(new c.window.Event("pagehide"));
    assert.equal(player.volume, 0.7);
  } finally { c.cleanup(); }
});

test("blob media without Content-Length falls back cleanly and rejects past-EOF reads", async () => {
  const { c, player, send } = await setup();
  try {
    player.src = "blob:https://example.test/media-1";
    await send("start", { url: player.src });
    c.window.fetch = async () => ({
      status: 200,
      headers: { get: () => null },
      async blob() {
        return new c.window.Blob([new Uint8Array([10, 20, 30, 40])]);
      }
    });
    assert.deepEqual(await send("read", { offset: 0, size: 2 }), { total: 4, data: "ChQ=" });
    assert.deepEqual(await send("read", { offset: 2, size: 2 }), { total: 4, data: "Hig=" });
    assert.equal((await send("read", { offset: 4, size: 2 })).error, "range");
  } finally { c.cleanup(); }
});
