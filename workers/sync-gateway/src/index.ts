export interface SlotMetadata {
  revision: string;
  updatedAt: string;
  sizeBytes: number;
}

export interface KVGetWithMetadataResult<TMetadata, TValue = ArrayBuffer> {
  value: TValue | null;
  metadata: TMetadata | null;
}

export interface KVNamespaceLike {
  getWithMetadata<TMetadata = unknown>(
    key: string,
    options: { type: "arrayBuffer" },
  ): Promise<KVGetWithMetadataResult<TMetadata, ArrayBuffer>>;
  getWithMetadata<TMetadata = unknown>(
    key: string,
    options: { type: "stream" },
  ): Promise<KVGetWithMetadataResult<TMetadata, ReadableStream<Uint8Array>>>;
  put(
    key: string,
    value: ArrayBuffer | ArrayBufferView,
    options?: { metadata?: Record<string, unknown> },
  ): Promise<void>;
  delete(key: string): Promise<void>;
}

export interface SyncEnv {
  SYNC_VAULT: KVNamespaceLike;
  SYNC_BEARER_TOKEN: string;
  MAX_PAYLOAD_BYTES?: string;
}

const DEFAULT_MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;
const MAX_ALLOWED_PAYLOAD_BYTES = 10 * 1024 * 1024;
const SLOT_ID_REGEX = /^[a-zA-Z0-9_-]{3,64}$/;
const MBVK_MAGIC = new Uint8Array([0x4d, 0x42, 0x56, 0x4b]);
const encoder = new TextEncoder();

interface SubtleWithTimingSafeEqual {
  digest(algorithm: string, data: BufferSource): Promise<ArrayBuffer>;
  timingSafeEqual?: (a: BufferSource, b: BufferSource) => boolean;
}

function jsonResponse(
  body: unknown,
  status = 200,
  extraHeaders: Record<string, string> = {},
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders,
    },
  });
}

function resolveMaxPayloadBytes(env: SyncEnv): number {
  const parsed = Number.parseInt(env.MAX_PAYLOAD_BYTES ?? "", 10);
  if (Number.isFinite(parsed) && parsed >= 1024) {
    return Math.min(parsed, MAX_ALLOWED_PAYLOAD_BYTES);
  }
  return DEFAULT_MAX_PAYLOAD_BYTES;
}

async function readRequestBodyBounded(request: Request, maxBytes: number): Promise<Uint8Array | null> {
  if (!request.body) return new Uint8Array(0);
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value && value.byteLength > 0) {
        total += value.byteLength;
        if (total > maxBytes) {
          await reader.cancel().catch(() => undefined);
          return null;
        }
        chunks.push(value);
      }
    }
  } finally {
    reader.releaseLock();
  }
  const combined = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return combined;
}

async function timingSafeTokenEqual(provided: string, expected: string): Promise<boolean> {
  if (!provided || !expected) return false;
  const subtle = crypto.subtle as SubtleWithTimingSafeEqual;
  const [digestA, digestB] = await Promise.all([
    subtle.digest("SHA-256", encoder.encode(provided)),
    subtle.digest("SHA-256", encoder.encode(expected)),
  ]);
  if (typeof subtle.timingSafeEqual === "function") {
    return subtle.timingSafeEqual(digestA, digestB);
  }
  const bytesA = new Uint8Array(digestA);
  const bytesB = new Uint8Array(digestB);
  let diff = 0;
  for (let i = 0; i < bytesA.length; i += 1) {
    diff |= bytesA[i] ^ bytesB[i];
  }
  return diff === 0;
}

async function authorizeRequest(request: Request, env: SyncEnv): Promise<Response | null> {
  if (!env.SYNC_BEARER_TOKEN) {
    return jsonResponse({ error: "Server bearer token is not configured" }, 503);
  }
  const auth = request.headers.get("Authorization") ?? "";
  const bearerMatch = /^bearer\s+(.+)$/i.exec(auth.trim());
  if (!bearerMatch) {
    return jsonResponse({ error: "Unauthorized" }, 401);
  }
  const token = bearerMatch[1].trim();
  const ok = await timingSafeTokenEqual(token, env.SYNC_BEARER_TOKEN);
  if (!ok) {
    return jsonResponse({ error: "Unauthorized" }, 401);
  }
  return null;
}

function splitEtagList(raw: string): string[] {
  const tags: string[] = [];
  let current = "";
  let inQuotes = false;
  let escaped = false;
  for (let i = 0; i < raw.length; i += 1) {
    const ch = raw[i];
    if (escaped) {
      current += ch;
      escaped = false;
      continue;
    }
    if (ch === "\\" && inQuotes) {
      current += ch;
      escaped = true;
      continue;
    }
    if (ch === '"') {
      inQuotes = !inQuotes;
      current += ch;
      continue;
    }
    if (ch === "," && !inQuotes) {
      const trimmed = current.trim();
      if (trimmed) tags.push(trimmed);
      current = "";
      continue;
    }
    current += ch;
  }
  const tail = current.trim();
  if (tail) tags.push(tail);
  return tags;
}

function unquoteStrongTag(tag: string): string | null {
  if (/^W\//i.test(tag)) return null;
  const unquoted = tag.replace(/^"+|"+$/g, "");
  return unquoted.length > 0 ? unquoted : null;
}

function unquoteWeakTag(tag: string): string | null {
  const withoutWeak = tag.replace(/^W\//i, "");
  const unquoted = withoutWeak.replace(/^"+|"+$/g, "");
  return unquoted.length > 0 ? unquoted : null;
}

function matchesIfMatch(raw: string, currentRev: string): boolean {
  const tags = splitEtagList(raw);
  if (tags.length === 0 || !currentRev) return false;
  for (const tag of tags) {
    if (tag === "*") return true;
    const strong = unquoteStrongTag(tag);
    if (strong !== null && strong === currentRev) return true;
  }
  return false;
}

function matchesIfNoneMatch(raw: string, currentRev: string): boolean {
  const tags = splitEtagList(raw);
  if (tags.length === 0 || !currentRev) return false;
  for (const tag of tags) {
    if (tag === "*") return true;
    const weak = unquoteWeakTag(tag);
    if (weak !== null && weak === currentRev) return true;
  }
  return false;
}

async function readSlotRevision(env: SyncEnv, key: string): Promise<string> {
  const existing = await env.SYNC_VAULT.getWithMetadata<SlotMetadata>(key, { type: "stream" });
  if (existing.value && typeof existing.value.cancel === "function") {
    await existing.value.cancel().catch(() => undefined);
  }
  return existing.metadata?.revision ?? "";
}

function hasMbvkMagic(bytes: Uint8Array): boolean {
  if (bytes.byteLength <= MBVK_MAGIC.byteLength) return false;
  for (let i = 0; i < MBVK_MAGIC.byteLength; i += 1) {
    if (bytes[i] !== MBVK_MAGIC[i]) return false;
  }
  return true;
}

async function handleGetSlot(request: Request, env: SyncEnv, key: string): Promise<Response> {
  const stored = await env.SYNC_VAULT.getWithMetadata<SlotMetadata>(key, { type: "arrayBuffer" });
  if (!stored.value) {
    return jsonResponse({ error: "Slot not found" }, 404);
  }
  const revision = stored.metadata?.revision ?? "";
  const updatedAt = stored.metadata?.updatedAt ?? "";
  const rawIfNoneMatch = request.headers.get("If-None-Match");
  if (revision && rawIfNoneMatch !== null && matchesIfNoneMatch(rawIfNoneMatch, revision)) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: `"${revision}"`,
        "x-sync-revision": revision,
        "x-sync-updated-at": updatedAt,
        "Cache-Control": "no-store",
      },
    });
  }
  return new Response(stored.value, {
    status: 200,
    headers: {
      "Content-Type": "application/octet-stream",
      ETag: `"${revision}"`,
      "x-sync-revision": revision,
      "x-sync-updated-at": updatedAt,
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

async function handlePutSlot(
  request: Request,
  env: SyncEnv,
  slotId: string,
  key: string,
): Promise<Response> {
  const rawIfMatch = request.headers.get("If-Match");
  const rawIfNoneMatch = request.headers.get("If-None-Match");
  if (rawIfMatch !== null || rawIfNoneMatch !== null) {
    const currentRev = await readSlotRevision(env, key);
    if (rawIfMatch !== null && !matchesIfMatch(rawIfMatch, currentRev)) {
      return jsonResponse(
        { error: "Revision conflict", currentRevision: currentRev },
        412,
        currentRev ? { "x-sync-revision": currentRev, ETag: `"${currentRev}"` } : {},
      );
    }
    if (rawIfNoneMatch !== null && currentRev && matchesIfNoneMatch(rawIfNoneMatch, currentRev)) {
      return jsonResponse(
        { error: "Revision conflict", currentRevision: currentRev },
        412,
        { "x-sync-revision": currentRev, ETag: `"${currentRev}"` },
      );
    }
  }

  const maxBytes = resolveMaxPayloadBytes(env);
  const contentLengthHeader = request.headers.get("Content-Length");
  if (contentLengthHeader) {
    const declared = Number.parseInt(contentLengthHeader, 10);
    if (Number.isFinite(declared) && declared > maxBytes) {
      return jsonResponse({ error: `Payload exceeds ${maxBytes} bytes` }, 413);
    }
  }
  const bytes = await readRequestBodyBounded(request, maxBytes);
  if (bytes === null || bytes.byteLength > maxBytes) {
    return jsonResponse({ error: `Payload exceeds ${maxBytes} bytes` }, 413);
  }
  if (!hasMbvkMagic(bytes)) {
    return jsonResponse(
      { error: "Ciphertext must use MBrowser E2EE MBVK envelope" },
      400,
    );
  }

  const revision = crypto.randomUUID();
  const updatedAt = new Date().toISOString();
  const metadata: SlotMetadata = {
    revision,
    updatedAt,
    sizeBytes: bytes.byteLength,
  };
  await env.SYNC_VAULT.put(key, bytes, {
    metadata: { ...metadata },
  });

  return jsonResponse(
    { slotId, ...metadata },
    200,
    {
      ETag: `"${revision}"`,
      "x-sync-revision": revision,
      "x-sync-updated-at": updatedAt,
    },
  );
}

async function handleDeleteSlot(request: Request, env: SyncEnv, key: string): Promise<Response> {
  const rawIfMatch = request.headers.get("If-Match");
  if (rawIfMatch !== null) {
    const currentRev = await readSlotRevision(env, key);
    if (!matchesIfMatch(rawIfMatch, currentRev)) {
      return jsonResponse(
        { error: "Revision conflict", currentRevision: currentRev },
        412,
        currentRev ? { "x-sync-revision": currentRev, ETag: `"${currentRev}"` } : {},
      );
    }
  }
  await env.SYNC_VAULT.delete(key);
  return new Response(null, {
    status: 204,
    headers: { "Cache-Control": "no-store" },
  });
}

const worker = {
  async fetch(request: Request, env: SyncEnv): Promise<Response> {
    const url = new URL(request.url);
    if (url.pathname === "/v1/health" && request.method === "GET") {
      return jsonResponse({ ok: true, service: "mbrowser-sync-gateway", version: 1 });
    }

    if (!url.pathname.startsWith("/v1/sync/")) {
      return jsonResponse({ error: "Not found" }, 404);
    }

    const authError = await authorizeRequest(request, env);
    if (authError) return authError;

    const slotId = url.pathname.slice("/v1/sync/".length);
    if (!SLOT_ID_REGEX.test(slotId)) {
      return jsonResponse({ error: "Invalid slotId (expected 3..64 chars of [a-zA-Z0-9_-])" }, 400);
    }
    const key = `slot:${slotId}`;

    if (request.method === "GET") {
      return handleGetSlot(request, env, key);
    }
    if (request.method === "PUT") {
      return handlePutSlot(request, env, slotId, key);
    }
    if (request.method === "DELETE") {
      return handleDeleteSlot(request, env, key);
    }
    return jsonResponse({ error: "Method not allowed" }, 405, { Allow: "GET, PUT, DELETE" });
  },
};

export default worker;
