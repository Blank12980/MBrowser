import {
  evaluateIfMatch,
  evaluateIfNoneMatch,
  isValidMbvkEnvelope,
  jsonResponse,
  readRequestBodyBounded,
  resolveMaxPayloadBytes,
  securityHeaders,
  slotRevisionHeaders,
} from "./protocol.ts";
import {
  DO_BLOB_KEY,
  DO_META_KEY,
  SLOT_ID_REGEX,
  type DurableObjectStateLike,
  type KVNamespaceLike,
  type SlotHeaderState,
  type SlotMetadata,
  type SyncEnv,
} from "./types.ts";

const slotLocks = new Map<string, Promise<void>>();

async function withSlotLock<T>(key: string, fn: () => Promise<T>): Promise<T> {
  const prev = slotLocks.get(key) ?? Promise.resolve();
  let release!: () => void;
  const next = new Promise<void>((resolve) => {
    release = resolve;
  });
  const tail = prev.then(() => next, () => next);
  slotLocks.set(key, tail);
  await prev.catch(() => undefined);
  try {
    return await fn();
  } finally {
    release();
    if (slotLocks.get(key) === tail) {
      slotLocks.delete(key);
    }
  }
}

async function readKvSlotState(kv: KVNamespaceLike, key: string): Promise<SlotHeaderState> {
  const existing = await kv.getWithMetadata<SlotMetadata>(key, { type: "stream" });
  const exists = existing.value !== null || existing.metadata !== null;
  if (existing.value && typeof existing.value.cancel === "function") {
    await existing.value.cancel().catch(() => undefined);
  }
  return {
    exists,
    revision: typeof existing.metadata?.revision === "string" ? existing.metadata.revision : "",
    updatedAt: typeof existing.metadata?.updatedAt === "string" ? existing.metadata.updatedAt : "",
  };
}

function conflictResponse(currentRev: string, isHttps: boolean): Response {
  return jsonResponse(
    { error: "Revision conflict", currentRevision: currentRev },
    412,
    slotRevisionHeaders(currentRev),
    isHttps,
  );
}

async function validateAndReadPutPayload(
  request: Request,
  env: SyncEnv,
  isHttps: boolean,
): Promise<Uint8Array | Response> {
  const maxBytes = resolveMaxPayloadBytes(env);
  const bodyResult = await readRequestBodyBounded(request, maxBytes);
  if (!bodyResult.ok) {
    if (bodyResult.reason === "invalid_length") {
      return jsonResponse({ error: "Invalid Content-Length header" }, 400, {}, isHttps);
    }
    return jsonResponse({ error: `Payload exceeds ${maxBytes} bytes` }, 413, {}, isHttps);
  }
  if (!isValidMbvkEnvelope(bodyResult.bytes)) {
    return jsonResponse(
      { error: "Ciphertext must use a valid MBrowser E2EE MBVK v1/v2 envelope" },
      400,
      {},
      isHttps,
    );
  }
  return bodyResult.bytes;
}

function checkWritePreconditions(
  request: Request,
  slotState: SlotHeaderState,
  isHttps: boolean,
): Response | null {
  const rawIfMatch = request.headers.get("If-Match");
  const rawIfNoneMatch = request.headers.get("If-None-Match");
  if (rawIfMatch !== null) {
    const matchState = evaluateIfMatch(rawIfMatch, slotState.exists, slotState.revision);
    if (matchState !== "match") {
      return conflictResponse(slotState.revision, isHttps);
    }
  }
  if (rawIfNoneMatch !== null) {
    const noneState = evaluateIfNoneMatch(rawIfNoneMatch, slotState.exists, slotState.revision);
    if (noneState !== "no_match") {
      return conflictResponse(slotState.revision, isHttps);
    }
  }
  return null;
}

function buildGetResponse(
  request: Request,
  body: ReadableStream<Uint8Array> | Uint8Array,
  revision: string,
  updatedAt: string,
  isHttps: boolean,
  onCancelStream?: () => Promise<void>,
): Response {
  const revHeaders = slotRevisionHeaders(revision, updatedAt);
  const rawIfMatch = request.headers.get("If-Match");
  if (rawIfMatch !== null) {
    const matchState = evaluateIfMatch(rawIfMatch, true, revision);
    if (matchState !== "match") {
      if (onCancelStream) void onCancelStream();
      return conflictResponse(revision, isHttps);
    }
  }
  const rawIfNoneMatch = request.headers.get("If-None-Match");
  if (rawIfNoneMatch !== null) {
    const noneState = evaluateIfNoneMatch(rawIfNoneMatch, true, revision);
    if (noneState === "invalid") {
      if (onCancelStream) void onCancelStream();
      return jsonResponse({ error: "Invalid If-None-Match header" }, 400, {}, isHttps);
    }
    if (noneState === "match") {
      if (onCancelStream) void onCancelStream();
      return new Response(null, {
        status: 304,
        headers: {
          ...securityHeaders(isHttps),
          ...revHeaders,
        },
      });
    }
  }
  return new Response(body, {
    status: 200,
    headers: {
      "Content-Type": "application/octet-stream",
      ...securityHeaders(isHttps),
      ...revHeaders,
    },
  });
}

function makeMetadata(sizeBytes: number): SlotMetadata {
  return {
    revision: crypto.randomUUID(),
    updatedAt: new Date().toISOString(),
    sizeBytes,
  };
}

function putSuccessResponse(slotId: string, metadata: SlotMetadata, isHttps: boolean): Response {
  return jsonResponse(
    { slotId, ...metadata },
    200,
    slotRevisionHeaders(metadata.revision, metadata.updatedAt),
    isHttps,
  );
}

function deleteNoContentResponse(isHttps: boolean): Response {
  return new Response(null, {
    status: 204,
    headers: securityHeaders(isHttps),
  });
}

export async function handleKvGetSlot(
  request: Request,
  kv: KVNamespaceLike,
  key: string,
  isHttps: boolean,
): Promise<Response> {
  const stored = await kv.getWithMetadata<SlotMetadata>(key, { type: "stream" });
  if (!stored.value) {
    return jsonResponse({ error: "Slot not found" }, 404, {}, isHttps);
  }
  const revision = typeof stored.metadata?.revision === "string" ? stored.metadata.revision : "";
  const updatedAt = typeof stored.metadata?.updatedAt === "string" ? stored.metadata.updatedAt : "";
  const cancelStream = async () => {
    if (typeof stored.value?.cancel === "function") {
      await stored.value.cancel().catch(() => undefined);
    }
  };
  return buildGetResponse(request, stored.value, revision, updatedAt, isHttps, cancelStream);
}

export async function handleKvPutSlot(
  request: Request,
  env: SyncEnv,
  kv: KVNamespaceLike,
  slotId: string,
  key: string,
  isHttps: boolean,
): Promise<Response> {
  // Read and validate request body BEFORE acquiring the slot lock / reading preconditions.
  const payload = await validateAndReadPutPayload(request, env, isHttps);
  if (payload instanceof Response) return payload;

  return withSlotLock(key, async () => {
    const slotState = await readKvSlotState(kv, key);
    const preconditionError = checkWritePreconditions(request, slotState, isHttps);
    if (preconditionError) return preconditionError;

    const metadata = makeMetadata(payload.byteLength);
    await kv.put(key, payload, { metadata: { ...metadata } });
    return putSuccessResponse(slotId, metadata, isHttps);
  });
}

export async function handleKvDeleteSlot(
  request: Request,
  kv: KVNamespaceLike,
  key: string,
  isHttps: boolean,
): Promise<Response> {
  return withSlotLock(key, async () => {
    if (request.headers.get("If-Match") !== null) {
      const slotState = await readKvSlotState(kv, key);
      const preconditionError = checkWritePreconditions(request, slotState, isHttps);
      if (preconditionError) return preconditionError;
    }
    await kv.delete(key);
    return deleteNoContentResponse(isHttps);
  });
}

/**
 * Optional Cloudflare Durable Object for strictly atomic cross-PoP compare-and-swap.
 * Bind as `SYNC_SLOT_DO` in `wrangler.jsonc` to enable strong consistency instead of KV.
 */
export class SyncSlotObject {
  private readonly state: DurableObjectStateLike;
  private readonly env: SyncEnv;

  constructor(state: DurableObjectStateLike, env: SyncEnv) {
    this.state = state;
    this.env = env;
  }

  private async readSlotState(): Promise<{
    blob: Uint8Array | ArrayBuffer | undefined;
    slotState: SlotHeaderState;
  }> {
    const [blob, meta] = await Promise.all([
      this.state.storage.get<Uint8Array | ArrayBuffer>(DO_BLOB_KEY),
      this.state.storage.get<SlotMetadata>(DO_META_KEY),
    ]);
    return {
      blob,
      slotState: {
        exists: blob !== undefined || meta !== undefined,
        revision: typeof meta?.revision === "string" ? meta.revision : "",
        updatedAt: typeof meta?.updatedAt === "string" ? meta.updatedAt : "",
      },
    };
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const isHttps = url.protocol === "https:";
    const slotId = url.pathname.startsWith("/v1/sync/")
      ? url.pathname.slice("/v1/sync/".length)
      : "";
    if (!SLOT_ID_REGEX.test(slotId)) {
      return jsonResponse({ error: "Invalid slotId (expected 3..64 chars of [a-zA-Z0-9_-])" }, 400, {}, isHttps);
    }

    try {
      if (request.method === "GET") {
        return await this.state.blockConcurrencyWhile(async () => {
          const { blob, slotState } = await this.readSlotState();
          if (!blob) {
            return jsonResponse({ error: "Slot not found" }, 404, {}, isHttps);
          }
          const bytes = blob instanceof Uint8Array ? blob : new Uint8Array(blob);
          return buildGetResponse(request, bytes, slotState.revision, slotState.updatedAt, isHttps);
        });
      }

      if (request.method === "PUT") {
        const payload = await validateAndReadPutPayload(request, this.env, isHttps);
        if (payload instanceof Response) return payload;

        return await this.state.blockConcurrencyWhile(async () => {
          const { slotState } = await this.readSlotState();
          const preconditionError = checkWritePreconditions(request, slotState, isHttps);
          if (preconditionError) return preconditionError;

          const metadata = makeMetadata(payload.byteLength);
          await this.state.storage.put({
            [DO_BLOB_KEY]: payload,
            [DO_META_KEY]: metadata,
          });
          return putSuccessResponse(slotId, metadata, isHttps);
        });
      }

      if (request.method === "DELETE") {
        return await this.state.blockConcurrencyWhile(async () => {
          if (request.headers.get("If-Match") !== null) {
            const { slotState } = await this.readSlotState();
            const preconditionError = checkWritePreconditions(request, slotState, isHttps);
            if (preconditionError) return preconditionError;
          }
          await this.state.storage.delete([DO_BLOB_KEY, DO_META_KEY]);
          return deleteNoContentResponse(isHttps);
        });
      }

      return jsonResponse({ error: "Method not allowed" }, 405, { Allow: "GET, PUT, DELETE" }, isHttps);
    } catch (_err) {
      return jsonResponse({ error: "Internal server error" }, 500, {}, isHttps);
    }
  }
}
