import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.ts";

function createMemoryKv() {
  const store = new Map();
  return {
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

function makeMbvkBytes(extraText = "encrypted-payload") {
  const payload = new TextEncoder().encode(extraText);
  const out = new Uint8Array(4 + payload.length);
  out.set([0x4d, 0x42, 0x56, 0x4b], 0);
  out.set(payload, 4);
  return out;
}

function makeEnv(overrides = {}) {
  return {
    SYNC_VAULT: createMemoryKv(),
    SYNC_BEARER_TOKEN: "secret-sync-token-12345",
    ...overrides,
  };
}

test("GET /v1/health responds without auth", async () => {
  const env = makeEnv();
  const res = await worker.fetch(new Request("https://sync.example/v1/health"), env);
  assert.equal(res.status, 200);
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

  const conflictPut = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": "stale-revision" },
      body: makeMbvkBytes("ciphertext-v2"),
    }),
    env,
  );
  assert.equal(conflictPut.status, 412);

  const put2 = await worker.fetch(
    new Request(url, {
      method: "PUT",
      headers: { ...headers, "If-Match": meta1.revision },
      body: makeMbvkBytes("ciphertext-v2"),
    }),
    env,
  );
  assert.equal(put2.status, 200);

  const delRes = await worker.fetch(new Request(url, { method: "DELETE", headers }), env);
  assert.equal(delRes.status, 204);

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
      headers: { ...headers, "If-Match": "stale-revision" },
    }),
    env,
  );
  assert.equal(staleDelete.status, 412);

  const meta1 = await put1.json();
  const validDelete = await worker.fetch(
    new Request(url, {
      method: "DELETE",
      headers: { ...headers, "If-Match": meta1.revision },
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
