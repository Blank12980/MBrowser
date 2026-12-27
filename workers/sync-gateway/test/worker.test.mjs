import test from "node:test";
import assert from "node:assert/strict";
import worker, { SyncSlotObject, isValidMbvkEnvelope } from "../src/index.ts";

function createMemoryKv() {
  const store = new Map();
  return {
    store,
    async getWithMetadata(key, options) {
      const entry = store.get(key);
      if (!entry) return { value: null, metadata: null };
      if (options?.type === "stream") {
        const copy = new Uint8Array(entry.value.slice(0));
        const stream = new ReadableStream({
          start(controller) {
            controller.enqueue(copy);
            controller.close();
          },
        });
        return { value: stream, metadata: entry.metadata };
      }
      return { value: entry.value.slice(0), metadata: entry.metadata };
    },
    async put(key, value, options) {
      const copy = value instanceof Uint8Array
        ? value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength)
        : value.slice(0);
      store.set(key, { value: copy, metadata: options?.metadata ?? null });
    },
    async delete(key) {
      store.delete(key);
    },
  };
}

function createMemoryDurableObjectNamespace(envRef) {
  const instances = new Map();
  function getOrCreate(name) {
    if (instances.has(name)) return instances.get(name);
    const storageMap = new Map();
    let queue = Promise.resolve();
    const state = {
      storage: {
        async get(key) {
          const val = storageMap.get(key);
          if (val instanceof Uint8Array) return val.slice();
          return val;
        },
        async put(keyOrEntries, value) {
          if (typeof keyOrEntries === "string") {
            storageMap.set(keyOrEntries, value instanceof Uint8Array ? value.slice() : value);
            return;
          }
          for (const [k, v] of Object.entries(keyOrEntries)) {
            storageMap.set(k, v instanceof Uint8Array ? v.slice() : v);
          }
        },
        async delete(keyOrKeys) {
          if (Array.isArray(keyOrKeys)) {
            let count = 0;
            for (const k of keyOrKeys) {
              if (storageMap.delete(k)) count += 1;
            }
            return count;
          }
          return storageMap.delete(keyOrKeys);
        },
      },
      blockConcurrencyWhile(fn) {
        const run = queue.then(fn, fn);
        queue = run.then(() => undefined, () => undefined);
        return run;
      },
    };
    const instance = new SyncSlotObject(state, envRef());
    const stub = {
      fetch(input, init) {
        const req = input instanceof Request ? input : new Request(input, init);
        return instance.fetch(req);
      },
    };
    instances.set(name, stub);
    return stub;
  }
  return {
    idFromName(name) { return name; },
    get(id) { return getOrCreate(String(id)); },
  };
}

function makeMbvkBytes(extraText = "encrypted-payload", { version = 2, iterations = 210_000 } = {}) {
  const payload = new TextEncoder().encode(extraText);
  const cipherLen = Math.max(16, payload.length);
  const out = new Uint8Array(37 + cipherLen);
  out.set([0x4d, 0x42, 0x56, 0x4b], 0);
  out[4] = version;
  const view = new DataView(out.buffer);
  view.setUint32(5, iterations, false);
  // 16-byte salt + 12-byte IV deterministic non-zero bytes
  for (let i = 9; i < 37; i += 1) out[i] = i;
  out.set(payload, 37);
  return out;
}

function makeEnv(overrides = {}) {
  return {
    SYNC_VAULT: createMemoryKv(),
    SYNC_BEARER_TOKEN: "secret-sync-token-12345",
    ...overrides,
  };
}

test("GET /v1/health responds without auth and includes HSTS on HTTPS", async () => {
  const env = makeEnv();
  const res = await worker.fetch(new Request("https://sync.example/v1/health"), env);
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Strict-Transport-Security"), "max-age=31536000; includeSubDomains");
  assert.equal(res.headers.get("X-Content-Type-Options"), "nosniff");
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.service, "mbrowser-sync-gateway");
});

test("rejects missing or invalid bearer token with 401", async () => {
  const env = makeEnv();
  const res1 = await worker.fetch(new Request("https://sync.example/v1/sync/main-slot"), env);
  assert.equal(res1.status, 401);

  const res2 = await worker.fetch(
    new Request("https://sync.example/v1/sync/main-slot", {
      headers: { Authorization: "Bearer wrong-token" },
    }),
    env,
  );
  assert.equal(res2.status, 401);
});

test("validates slotId and rejects plaintext or oversized payloads", async () => {
  const env = makeEnv({ MAX_PAYLOAD_BYTES: "2048" });
  const headers = { Authorization: `Bearer ${env.SYNC_BEARER_TOKEN}` };

  const badSlot = await worker.fetch(new Request("https://sync.example/v1/sync/bad/slot", { headers }), env);
  assert.equal(badSlot.status, 400);

  const plainPut = await worker.fetch(
    new Request("https://sync.example/v1/sync/profile-1", {
      method: "PUT",
      headers,
      body: JSON.stringify({ bookmarks: [] }),
    }),
    env,
  );
  assert.equal(plainPut.status, 400);

  const largeBytes = makeMbvkBytes("x".repeat(3000));
  const oversized = await worker.fetch(
    new Request("https://sync.example/v1/sync/profile-1", {
      method: "PUT",
      headers,
      body: largeBytes,
    }),
    env,
  );
  assert.equal(oversized.status, 413);
});

test("PUT -> GET -> 304 -> If-Match 412 -> DELETE roundtrip", async () => {
  const env = makeEnv();
  const headers = { Authorization: `Bearer ${env.SYNC_BEARER_TOKEN}` };
  const url = "https://sync.example/v1/sync/personal_vault";

  const initialGet = await worker.fetch(new Request(url, { headers }), env);
  assert.equal(initialGet.status, 404);

  const cipherV1 = makeMbvkBytes("ciphertext-v1");
  const put1 = await worker.fetch(
    new Request(url, { method: "PUT", headers, body: cipherV1 }),
    env,
  );
  assert.equal(put1.status, 200);
  const meta1 = await put1.json();
  assert.ok(meta1.revision);
  assert.equal(put1.headers.get("x-sync-revision"), meta1.revision);
  assert.equal(put1.headers.get("ETag"), `"${meta1.revision}"`);

  const get1 = await worker.fetch(new Request(url, { headers }), env);
  assert.equal(get1.status, 200);
  assert.equal(get1.headers.get("x-sync-revision"), meta1.revision);
  const fetchedBytes = new Uint8Array(await get1.arrayBuffer());
  assert.deepEqual(fetchedBytes, cipherV1);

  const notModified = await worker.fetch(
    new Request(url, { headers: { ...headers, "If-None-Match": `"${meta1.revision}"` } }),
    env,
  );
  assert.equal(notModified.status, 304);
  assert.equal(notModified.headers.get("X-Content-Type-Options"), "nosniff");

  const conflictPut = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": '"stale-revision"' },
      body: makeMbvkBytes("ciphertext-v2"),
    }),
    env,
  );
  assert.equal(conflictPut.status, 412);

  const put2 = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": `"${meta1.revision}"` },
      body: makeMbvkBytes("ciphertext-v2"),
    }),
    env,
  );
  assert.equal(put2.status, 200);

  const delRes = await worker.fetch(new Request(url, { method: "DELETE", headers }), env);
  assert.equal(delRes.status, 204);
  assert.equal(delRes.headers.get("X-Content-Type-Options"), "nosniff");

  const afterDel = await worker.fetch(new Request(url, { headers }), env);
  assert.equal(afterDel.status, 404);
});

test("enforces configured token, method allowlist, body size, and delete precondition", async () => {
  const kv = createMemoryKv();
  const env = {
    SYNC_VAULT: kv,
    SYNC_BEARER_TOKEN: "top-secret-sync-token",
    MAX_PAYLOAD_BYTES: "1024",
  };
  const headers = { Authorization: "Bearer top-secret-sync-token" };
  const url = "https://sync.example/v1/sync/slot_security";

  const misconfigured = await worker.fetch(
    new Request(url, { method: "GET", headers }),
    { SYNC_VAULT: kv, SYNC_BEARER_TOKEN: "" },
  );
  assert.equal(misconfigured.status, 503);

  const whitespaceToken = await worker.fetch(
    new Request(url, { method: "GET", headers }),
    { SYNC_VAULT: kv, SYNC_BEARER_TOKEN: "   \t  " },
  );
  assert.equal(whitespaceToken.status, 503);

  const badMethod = await worker.fetch(
    new Request(url, { method: "POST", headers, body: makeMbvkBytes("ignored") }),
    env,
  );
  assert.equal(badMethod.status, 405);
  assert.equal(badMethod.headers.get("Allow"), "GET, PUT, DELETE");

  const oversizedStream = new ReadableStream({
    start(controller) {
      controller.enqueue(makeMbvkBytes("x".repeat(1030)));
      controller.close();
    },
  });
  const tooLargePut = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers,
      body: oversizedStream,
      duplex: "half",
    }),
    env,
  );
  assert.equal(tooLargePut.status, 413);

  const tooShortPut = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers,
      body: new Uint8Array([0x4d, 0x42, 0x56, 0x4b]),
    }),
    env,
  );
  assert.equal(tooShortPut.status, 400);

  const put1 = await worker.fetch(
    new Request(url, { method: "PUT", headers, body: makeMbvkBytes("v1") }),
    env,
  );
  assert.equal(put1.status, 200);

  const staleDelete = await worker.fetch(
    new Request(url, {
      method: "DELETE",
      headers: { ...headers, "If-Match": '"stale-revision"' },
    }),
    env,
  );
  assert.equal(staleDelete.status, 412);

  const meta1 = await put1.json();
  const validDelete = await worker.fetch(
    new Request(url, {
      method: "DELETE",
      headers: { ...headers, "If-Match": `"${meta1.revision}"` },
    }),
    env,
  );
  assert.equal(validDelete.status, 204);
});

test("accepts case-insensitive Bearer auth scheme (RFC 7235)", async () => {
  const env = makeEnv();
  const res = await worker.fetch(
    new Request("https://sync.example/v1/sync/case-slot", {
      headers: { Authorization: `bearer ${env.SYNC_BEARER_TOKEN}` },
    }),
    env,
  );
  assert.equal(res.status, 404);
});

test("rejects empty If-Match header with 412 instead of bypassing precondition", async () => {
  const env = makeEnv();
  const headers = { Authorization: `Bearer ${env.SYNC_BEARER_TOKEN}` };
  const url = "https://sync.example/v1/sync/ifmatch-empty";

  const put1 = await worker.fetch(
    new Request(url, { method: "PUT", headers, body: makeMbvkBytes("v1") }),
    env,
  );
  assert.equal(put1.status, 200);

  const putEmptyIfMatch = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": '""' },
      body: makeMbvkBytes("v2"),
    }),
    env,
  );
  assert.equal(putEmptyIfMatch.status, 412);

  const delEmptyIfMatch = await worker.fetch(
    new Request(url, {
      method: "DELETE",
      headers: { ...headers, "If-Match": "" },
    }),
    env,
  );
  assert.equal(delEmptyIfMatch.status, 412);
});

test("enforces RFC 9110 weak ETag rejection in If-Match, wildcard preconditions, and multi-ETag If-None-Match", async () => {
  const env = makeEnv();
  const headers = { Authorization: `Bearer ${env.SYNC_BEARER_TOKEN}` };
  const url = "https://sync.example/v1/sync/rfc-etags";

  const missingWildcard = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": "*" },
      body: makeMbvkBytes("v1"),
    }),
    env,
  );
  assert.equal(missingWildcard.status, 412);

  const createOnly = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-None-Match": "*" },
      body: makeMbvkBytes("v1"),
    }),
    env,
  );
  assert.equal(createOnly.status, 200);
  const { revision } = await createOnly.json();

  const createAgain = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-None-Match": "*" },
      body: makeMbvkBytes("v2"),
    }),
    env,
  );
  assert.equal(createAgain.status, 412);

  const weakIfMatch = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": `W/"${revision}"` },
      body: makeMbvkBytes("v2"),
    }),
    env,
  );
  assert.equal(weakIfMatch.status, 412);

  const multiIfNoneMatch = await worker.fetch(
    new Request(url, {
      headers: { ...headers, "If-None-Match": `"other", W/"${revision}"` },
    }),
    env,
  );
  assert.equal(multiIfNoneMatch.status, 304);

  const existingWildcard = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": "*" },
      body: makeMbvkBytes("v3"),
    }),
    env,
  );
  assert.equal(existingWildcard.status, 200);
});

test("B126: validates full MBVK framing, version 1/2, and iteration bounds", async () => {
  const env = makeEnv();
  const headers = { Authorization: `Bearer ${env.SYNC_BEARER_TOKEN}` };
  const url = "https://sync.example/v1/sync/mbvk-check";

  const badCases = [
    new TextEncoder().encode("MBVKx"),
    new Uint8Array(52).fill(0x4d),
    makeMbvkBytes("ok", { version: 3 }),
    makeMbvkBytes("ok", { version: 0 }),
    makeMbvkBytes("ok", { iterations: 9_999 }),
    makeMbvkBytes("ok", { iterations: 1_000_001 }),
  ];
  for (const body of badCases) {
    assert.equal(isValidMbvkEnvelope(body), false);
    const res = await worker.fetch(new Request(url, { method: "PUT", headers, body }), env);
    assert.equal(res.status, 400);
  }

  for (const valid of [
    makeMbvkBytes("v1", { version: 1, iterations: 10_000 }),
    makeMbvkBytes("v2", { version: 2, iterations: 1_000_000 }),
  ]) {
    assert.equal(isValidMbvkEnvelope(valid), true);
    const res = await worker.fetch(new Request(url, { method: "PUT", headers, body: valid }), env);
    assert.equal(res.status, 200);
  }
});

test("B127: strict RFC 9110 ETag checks, GET If-Match, empty metadata ETag omission, and body-before-precondition", async () => {
  const env = makeEnv();
  const headers = { Authorization: `Bearer ${env.SYNC_BEARER_TOKEN}` };
  const url = "https://sync.example/v1/sync/strict-etag";

  const put1 = await worker.fetch(
    new Request(url, { method: "PUT", headers, body: makeMbvkBytes("v1") }),
    env,
  );
  const { revision } = await put1.json();

  // Case-sensitive W/
  const lowerWeak = await worker.fetch(
    new Request(url, { headers: { ...headers, "If-None-Match": `w/"${revision}"` } }),
    env,
  );
  assert.equal(lowerWeak.status, 400);

  // Unquoted / mismatched quote rejected
  const unquoted = await worker.fetch(
    new Request(url, { method: "PUT", headers: { ...headers, "If-Match": revision }, body: makeMbvkBytes("v2") }),
    env,
  );
  assert.equal(unquoted.status, 412);

  const mismatched = await worker.fetch(
    new Request(url, { method: "PUT", headers: { ...headers, "If-Match": `"${revision}` }, body: makeMbvkBytes("v2") }),
    env,
  );
  assert.equal(mismatched.status, 412);

  // Wildcard mixed in list rejected
  const listStar = await worker.fetch(
    new Request(url, { method: "PUT", headers: { ...headers, "If-Match": '"stale", *' }, body: makeMbvkBytes("v2") }),
    env,
  );
  assert.equal(listStar.status, 412);

  const getListStar = await worker.fetch(
    new Request(url, { headers: { ...headers, "If-None-Match": '"other", *' } }),
    env,
  );
  assert.equal(getListStar.status, 400);

  // GET If-Match enforced
  const getIfMatchFail = await worker.fetch(
    new Request(url, { headers: { ...headers, "If-Match": '"wrong-rev"' } }),
    env,
  );
  assert.equal(getIfMatchFail.status, 412);

  const getIfMatchOk = await worker.fetch(
    new Request(url, { headers: { ...headers, "If-Match": `"${revision}"` } }),
    env,
  );
  assert.equal(getIfMatchOk.status, 200);

  // Body validated BEFORE preconditions (malformed body with stale If-Match returns 400, not 412)
  const badBodyPrecond = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": '"stale"' },
      body: new TextEncoder().encode("not-mbvk"),
    }),
    env,
  );
  assert.equal(badBodyPrecond.status, 400);

  // Missing revision metadata omits ETag header
  env.SYNC_VAULT.store.set("slot:no-meta", {
    value: makeMbvkBytes("raw").buffer,
    metadata: null,
  });
  const noMetaGet = await worker.fetch(
    new Request("https://sync.example/v1/sync/no-meta", { headers }),
    env,
  );
  assert.equal(noMetaGet.status, 200);
  assert.equal(noMetaGet.headers.get("ETag"), null);
  assert.equal(noMetaGet.headers.get("x-sync-revision"), null);
});

test("B128: catches KV exceptions as JSON 500, rejects remote HTTP, and validates numeric headers/env", async () => {
  const auth = { Authorization: "Bearer secret-tok" };
  const boomEnv = {
    SYNC_VAULT: {
      async getWithMetadata() { throw new Error("KV boom"); },
      async put() { throw new Error("KV boom"); },
      async delete() { throw new Error("KV boom"); },
    },
    SYNC_BEARER_TOKEN: "secret-tok",
  };
  const errRes = await worker.fetch(new Request("https://sync.example/v1/sync/slot1", { headers: auth }), boomEnv);
  assert.equal(errRes.status, 500);
  assert.equal(errRes.headers.get("Content-Type"), "application/json; charset=utf-8");
  assert.deepEqual(await errRes.json(), { error: "Internal server error" });

  // Remote plain HTTP rejected; loopback HTTP allowed
  const env = makeEnv({ SYNC_BEARER_TOKEN: "secret-tok" });
  const httpRemote = await worker.fetch(new Request("http://sync.example/v1/health"), env);
  assert.equal(httpRemote.status, 426);
  const httpLocal = await worker.fetch(new Request("http://127.0.0.1:8787/v1/health"), env);
  assert.equal(httpLocal.status, 200);

  // Invalid Content-Length rejected with 400
  const badLen = await worker.fetch(
    new Request("https://sync.example/v1/sync/len-slot", {
      method: "PUT",
      headers: { ...auth, "Content-Length": "123abc" },
      body: makeMbvkBytes("ok"),
    }),
    env,
  );
  assert.equal(badLen.status, 400);

  // Non-integer MAX_PAYLOAD_BYTES falls back to default (4 MiB) instead of truncating at parseInt prefix
  const envBadMax = makeEnv({ SYNC_BEARER_TOKEN: "secret-tok", MAX_PAYLOAD_BYTES: "1024junk" });
  const res = await worker.fetch(
    new Request("https://sync.example/v1/sync/max-slot", {
      method: "PUT",
      headers: auth,
      body: makeMbvkBytes("x".repeat(2048)),
    }),
    envBadMax,
  );
  assert.equal(res.status, 200);
});

test("B117: concurrent PUT If-None-Match:* is atomic under both SyncSlotObject DO and KV fallback mutex", async () => {
  // 1. Durable Object mode
  let doEnv;
  doEnv = {
    SYNC_BEARER_TOKEN: "tok",
    SYNC_SLOT_DO: createMemoryDurableObjectNamespace(() => doEnv),
  };
  const auth = { Authorization: "Bearer tok", "If-None-Match": "*" };
  const url = "https://sync.example/v1/sync/atomic-do";
  const bodyA = makeMbvkBytes("A".repeat(32));
  const bodyB = makeMbvkBytes("B".repeat(32));

  const [doA, doB] = await Promise.all([
    worker.fetch(new Request(url, { method: "PUT", headers: auth, body: bodyA }), doEnv),
    worker.fetch(new Request(url, { method: "PUT", headers: auth, body: bodyB }), doEnv),
  ]);
  assert.deepEqual([doA.status, doB.status].sort((a, b) => a - b), [200, 412]);
  const winnerDo = doA.status === 200 ? await doA.json() : await doB.json();
  const getDo = await worker.fetch(new Request(url, { headers: { Authorization: "Bearer tok" } }), doEnv);
  assert.equal(getDo.status, 200);
  assert.equal(getDo.headers.get("x-sync-revision"), winnerDo.revision);
  assert.deepEqual(new Uint8Array(await getDo.arrayBuffer()), doA.status === 200 ? bodyA : bodyB);

  // Concurrent DELETE with stale If-Match never deletes newer DO revision
  const [delOk, delStale] = await Promise.all([
    worker.fetch(new Request(url, { method: "DELETE", headers: { Authorization: "Bearer tok", "If-Match": `"${winnerDo.revision}"` } }), doEnv),
    worker.fetch(new Request(url, { method: "DELETE", headers: { Authorization: "Bearer tok", "If-Match": `"${winnerDo.revision}"` } }), doEnv),
  ]);
  assert.deepEqual([delOk.status, delStale.status].sort((a, b) => a - b), [204, 412]);

  // 2. Hardened KV fallback mutex mode (single isolate serialization)
  const kvEnv = makeEnv({ SYNC_BEARER_TOKEN: "tok" });
  const kvUrl = "https://sync.example/v1/sync/atomic-kv";
  const [kvA, kvB] = await Promise.all([
    worker.fetch(new Request(kvUrl, { method: "PUT", headers: auth, body: bodyA }), kvEnv),
    worker.fetch(new Request(kvUrl, { method: "PUT", headers: auth, body: bodyB }), kvEnv),
  ]);
  assert.deepEqual([kvA.status, kvB.status].sort((a, b) => a - b), [200, 412]);
  const winnerKv = kvA.status === 200 ? await kvA.json() : await kvB.json();
  const getKv = await worker.fetch(new Request(kvUrl, { headers: { Authorization: "Bearer tok" } }), kvEnv);
  assert.equal(getKv.headers.get("x-sync-revision"), winnerKv.revision);
});

test("covers payload bounds, Content-Length validation, and streaming edge cases", async () => {
  const auth = { Authorization: "Bearer tok" };
  const baseUrl = "https://sync.example/v1/sync/stream-edge";

  // MAX_PAYLOAD_BYTES below 1024 falls back to 4 MiB default; above 10 MiB clamps to 10 MiB.
  const lowEnv = makeEnv({ SYNC_BEARER_TOKEN: "tok", MAX_PAYLOAD_BYTES: "512" });
  const okAfterLowFallback = await worker.fetch(
    new Request(baseUrl, { method: "PUT", headers: auth, body: makeMbvkBytes("x".repeat(1200)) }),
    lowEnv,
  );
  assert.equal(okAfterLowFallback.status, 200);

  const highEnv = makeEnv({ SYNC_BEARER_TOKEN: "tok", MAX_PAYLOAD_BYTES: "20000000" });
  const declaredTooBig = await worker.fetch(
    new Request(baseUrl, {
      method: "PUT",
      headers: { ...auth, "Content-Length": String(10 * 1024 * 1024 + 1) },
      body: new Uint8Array(0),
    }),
    highEnv,
  );
  assert.equal(declaredTooBig.status, 413);

  // Non-safe integer Content-Length rejected with 400.
  const hugeLen = await worker.fetch(
    new Request(baseUrl, {
      method: "PUT",
      headers: { ...auth, "Content-Length": "999999999999999999999" },
      body: makeMbvkBytes("ok"),
    }),
    lowEnv,
  );
  assert.equal(hugeLen.status, 400);

  // PUT with null body returns 400.
  const nullBody = await worker.fetch(
    new Request(baseUrl, { method: "PUT", headers: auth }),
    lowEnv,
  );
  assert.equal(nullBody.status, 400);

  // Multi-chunk stream without Content-Length containing an empty chunk.
  const payload = makeMbvkBytes("multi-chunk-stream-data-payload");
  const multiStream = new ReadableStream({
    start(controller) {
      controller.enqueue(new Uint8Array(0));
      controller.enqueue(payload.subarray(0, 20));
      controller.enqueue(payload.subarray(20));
      controller.close();
    },
  });
  const multiPut = await worker.fetch(
    new Request(baseUrl, { method: "PUT", headers: auth, body: multiStream, duplex: "half" }),
    lowEnv,
  );
  assert.equal(multiPut.status, 200);
  const multiGet = await worker.fetch(new Request(baseUrl, { headers: auth }), lowEnv);
  assert.deepEqual(new Uint8Array(await multiGet.arrayBuffer()), payload);

  // Stream whose actual bytes exceed declared Content-Length falls back from singleBuf to chunks.
  const overflowDeclared = new ReadableStream({
    start(controller) {
      controller.enqueue(payload.subarray(0, 10));
      controller.enqueue(payload.subarray(10));
      controller.close();
    },
  });
  const overflowPut = await worker.fetch(
    new Request(baseUrl, {
      method: "PUT",
      headers: { ...auth, "Content-Length": "12" },
      body: overflowDeclared,
      duplex: "half",
    }),
    lowEnv,
  );
  assert.equal(overflowPut.status, 200);
  const overflowGet = await worker.fetch(new Request(baseUrl, { headers: auth }), lowEnv);
  assert.deepEqual(new Uint8Array(await overflowGet.arrayBuffer()), payload);

  // Stream shorter than declared Content-Length returns exact received bytes.
  const shorterStream = new ReadableStream({
    start(controller) {
      controller.enqueue(payload);
      controller.close();
    },
  });
  const shorterPut = await worker.fetch(
    new Request(baseUrl, {
      method: "PUT",
      headers: { ...auth, "Content-Length": String(payload.byteLength + 100) },
      body: shorterStream,
      duplex: "half",
    }),
    lowEnv,
  );
  assert.equal(shorterPut.status, 200);
  const shorterGet = await worker.fetch(new Request(baseUrl, { headers: auth }), lowEnv);
  assert.deepEqual(new Uint8Array(await shorterGet.arrayBuffer()), payload);

  // Single-chunk stream with exact Content-Length matches singleBuf fast path.
  const exactStream = new ReadableStream({
    start(controller) {
      controller.enqueue(payload);
      controller.close();
    },
  });
  const exactPut = await worker.fetch(
    new Request(baseUrl, {
      method: "PUT",
      headers: { ...auth, "Content-Length": String(payload.byteLength) },
      body: exactStream,
      duplex: "half",
    }),
    lowEnv,
  );
  assert.equal(exactPut.status, 200);

  // Stream yielding only empty chunks results in 0 bytes -> 400 invalid MBVK.
  const emptyStream = new ReadableStream({
    start(controller) {
      controller.enqueue(new Uint8Array(0));
      controller.close();
    },
  });
  const emptyPut = await worker.fetch(
    new Request(baseUrl, { method: "PUT", headers: auth, body: emptyStream, duplex: "half" }),
    lowEnv,
  );
  assert.equal(emptyPut.status, 400);
});

test("covers timingSafeTokenEqual fallback, worker routing errors, and SyncSlotObject direct paths", async () => {
  const auth = { Authorization: "Bearer secret-tok" };

  // Constant-time fallback when crypto.subtle.timingSafeEqual is unavailable.
  const origTimingSafeEqual = crypto.subtle.timingSafeEqual;
  Object.defineProperty(crypto.subtle, "timingSafeEqual", {
    value: undefined,
    configurable: true,
    writable: true,
  });
  try {
    const env = makeEnv({ SYNC_BEARER_TOKEN: "secret-tok" });
    const badAuth = await worker.fetch(
      new Request("https://sync.example/v1/sync/fallback-slot", {
        headers: { Authorization: "Bearer wrong-tok" },
      }),
      env,
    );
    assert.equal(badAuth.status, 401);
    const okAuth = await worker.fetch(
      new Request("https://sync.example/v1/sync/fallback-slot", { headers: auth }),
      env,
    );
    assert.equal(okAuth.status, 404);
  } finally {
    Object.defineProperty(crypto.subtle, "timingSafeEqual", {
      value: origTimingSafeEqual,
      configurable: true,
      writable: true,
    });
  }

  // Worker malformed URL, unknown route, and missing storage backend.
  const badUrlRes = await worker.fetch({ url: "not a valid url", method: "GET" }, makeEnv());
  assert.equal(badUrlRes.status, 400);

  const notFoundRes = await worker.fetch(new Request("https://sync.example/v1/unknown"), makeEnv());
  assert.equal(notFoundRes.status, 404);

  const noBackendRes = await worker.fetch(
    new Request("https://sync.example/v1/sync/valid-slot", { headers: auth }),
    { SYNC_BEARER_TOKEN: "secret-tok" },
  );
  assert.equal(noBackendRes.status, 503);

  // SyncSlotObject direct edge cases: invalid slotId, GET 404, PUT 400, DELETE no If-Match, POST 405, thrown storage 500.
  const doStore = new Map();
  let failStorage = false;
  const doState = {
    storage: {
      async get(key) {
        if (failStorage) throw new Error("DO storage boom");
        return doStore.get(key);
      },
      async put(entries) {
        if (failStorage) throw new Error("DO storage boom");
        for (const [k, v] of Object.entries(entries)) doStore.set(k, v);
      },
      async delete(keys) {
        if (failStorage) throw new Error("DO storage boom");
        for (const k of Array.isArray(keys) ? keys : [keys]) doStore.delete(k);
        return true;
      },
    },
    blockConcurrencyWhile(fn) {
      return fn();
    },
  };
  const slotDo = new SyncSlotObject(doState, { SYNC_BEARER_TOKEN: "secret-tok" });

  assert.equal((await slotDo.fetch(new Request("https://sync.example/v1/sync/a"))).status, 400);
  assert.equal((await slotDo.fetch(new Request("https://sync.example/other"))).status, 400);
  assert.equal((await slotDo.fetch(new Request("https://sync.example/v1/sync/valid-do"))).status, 404);
  assert.equal(
    (await slotDo.fetch(new Request("https://sync.example/v1/sync/valid-do", { method: "PUT", body: new Uint8Array([1, 2]) }))).status,
    400,
  );
  assert.equal(
    (await slotDo.fetch(new Request("https://sync.example/v1/sync/valid-do", { method: "POST" }))).status,
    405,
  );
  assert.equal(
    (await slotDo.fetch(new Request("https://sync.example/v1/sync/valid-do", { method: "DELETE" }))).status,
    204,
  );

  // Put ArrayBuffer-backed blob and read back to verify non-Uint8Array branch.
  const putOk = await slotDo.fetch(
    new Request("https://sync.example/v1/sync/valid-do", { method: "PUT", body: makeMbvkBytes("do-buf") }),
  );
  assert.equal(putOk.status, 200);
  const rawBlob = doStore.get("blob");
  doStore.set("blob", rawBlob.buffer.slice(rawBlob.byteOffset, rawBlob.byteOffset + rawBlob.byteLength));
  doStore.set("meta", null);
  const getBuf = await slotDo.fetch(new Request("https://sync.example/v1/sync/valid-do"));
  assert.equal(getBuf.status, 200);
  assert.equal(getBuf.headers.get("ETag"), null);

  failStorage = true;
  assert.equal((await slotDo.fetch(new Request("https://sync.example/v1/sync/valid-do"))).status, 500);
});
