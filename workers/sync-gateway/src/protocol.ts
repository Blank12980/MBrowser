import {
  DEFAULT_MAX_PAYLOAD_BYTES,
  ETAGC_REGEX,
  HSTS_HEADER,
  MAX_ALLOWED_PAYLOAD_BYTES,
  MBVK_MAGIC,
  MBVK_MAX_ITERATIONS,
  MBVK_MIN_BYTES,
  MBVK_MIN_ITERATIONS,
  STRICT_UINT_REGEX,
  encoder,
  type BodyReadResult,
  type EtagMatchState,
  type SubtleWithTimingSafeEqual,
  type SyncEnv,
} from "./types.ts";

export function isLoopbackHost(hostname: string): boolean {
  const lower = hostname.toLowerCase();
  return lower === "localhost" || lower === "127.0.0.1" || lower === "::1" || lower === "[::1]";
}

export function isAllowedTransportUrl(url: URL): boolean {
  if (url.protocol === "https:") return true;
  return url.protocol === "http:" && isLoopbackHost(url.hostname);
}

export function securityHeaders(isHttps: boolean): Record<string, string> {
  const base: Record<string, string> = {
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
  };
  if (isHttps) {
    base["Strict-Transport-Security"] = HSTS_HEADER;
  }
  return base;
}

export function slotRevisionHeaders(revision: string, updatedAt = ""): Record<string, string> {
  const headers: Record<string, string> = {};
  if (revision) {
    headers.ETag = `"${revision}"`;
    headers["x-sync-revision"] = revision;
  }
  if (updatedAt) {
    headers["x-sync-updated-at"] = updatedAt;
  }
  return headers;
}

export function jsonResponse(
  body: unknown,
  status = 200,
  extraHeaders: Record<string, string> = {},
  isHttps = false,
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...securityHeaders(isHttps),
      ...extraHeaders,
    },
  });
}

export function resolveMaxPayloadBytes(env: SyncEnv): number {
  const raw = (env.MAX_PAYLOAD_BYTES ?? "").trim();
  if (!STRICT_UINT_REGEX.test(raw)) return DEFAULT_MAX_PAYLOAD_BYTES;
  const parsed = Number(raw);
  if (Number.isSafeInteger(parsed) && parsed >= 1024) {
    return Math.min(parsed, MAX_ALLOWED_PAYLOAD_BYTES);
  }
  return DEFAULT_MAX_PAYLOAD_BYTES;
}

export function parseContentLength(request: Request): number | null | "invalid" {
  const raw = request.headers.get("Content-Length");
  if (raw === null) return null;
  const trimmed = raw.trim();
  if (!STRICT_UINT_REGEX.test(trimmed)) return "invalid";
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) ? parsed : "invalid";
}

export async function readRequestBodyBounded(request: Request, maxBytes: number): Promise<BodyReadResult> {
  const declared = parseContentLength(request);
  if (declared === "invalid") {
    return { ok: false, reason: "invalid_length" };
  }
  if (declared !== null && declared > maxBytes) {
    return { ok: false, reason: "too_large" };
  }
  if (!request.body) {
    return { ok: true, bytes: new Uint8Array(0) };
  }

  const reader = request.body.getReader();
  let singleBuf: Uint8Array | null = declared !== null && declared > 0 ? new Uint8Array(declared) : null;
  let chunks: Uint8Array[] | null = singleBuf ? null : [];
  let total = 0;

  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      const nextTotal = total + value.byteLength;
      if (nextTotal > maxBytes) {
        await reader.cancel().catch(() => undefined);
        return { ok: false, reason: "too_large" };
      }
      if (singleBuf) {
        if (nextTotal <= singleBuf.byteLength) {
          singleBuf.set(value, total);
        } else {
          chunks = [];
          if (total > 0) chunks.push(singleBuf.subarray(0, total));
          chunks.push(value);
          singleBuf = null;
        }
      } else if (chunks) {
        chunks.push(value);
      }
      total = nextTotal;
    }
  } finally {
    reader.releaseLock();
  }

  if (singleBuf) {
    return { ok: true, bytes: total === singleBuf.byteLength ? singleBuf : singleBuf.subarray(0, total) };
  }
  if (!chunks || chunks.length === 0) {
    return { ok: true, bytes: new Uint8Array(0) };
  }
  if (chunks.length === 1) {
    return { ok: true, bytes: chunks[0] };
  }
  const combined = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { ok: true, bytes: combined };
}

export async function timingSafeTokenEqual(provided: string, expected: string): Promise<boolean> {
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

export async function authorizeRequest(
  request: Request,
  env: SyncEnv,
  isHttps: boolean,
): Promise<Response | null> {
  const configuredToken = typeof env.SYNC_BEARER_TOKEN === "string" ? env.SYNC_BEARER_TOKEN.trim() : "";
  if (!configuredToken) {
    return jsonResponse({ error: "Server bearer token is not configured" }, 503, {}, isHttps);
  }
  const auth = request.headers.get("Authorization") ?? "";
  const bearerMatch = /^bearer\s+(.+)$/i.exec(auth.trim());
  if (!bearerMatch) {
    return jsonResponse({ error: "Unauthorized" }, 401, {}, isHttps);
  }
  const token = bearerMatch[1].trim();
  const ok = await timingSafeTokenEqual(token, configuredToken);
  if (!ok) {
    return jsonResponse({ error: "Unauthorized" }, 401, {}, isHttps);
  }
  return null;
}

export function splitEtagListStrict(raw: string): string[] | null {
  const tags: string[] = [];
  let current = "";
  let inQuotes = false;
  for (let i = 0; i < raw.length; i += 1) {
    const ch = raw[i];
    if (ch === '"') {
      inQuotes = !inQuotes;
      current += ch;
      continue;
    }
    if (ch === "," && !inQuotes) {
      const trimmed = current.trim();
      if (!trimmed) return null;
      tags.push(trimmed);
      current = "";
      continue;
    }
    current += ch;
  }
  if (inQuotes) return null;
  const tail = current.trim();
  if (!tail) return null;
  tags.push(tail);
  return tags;
}

export function parseEntityTag(tag: string): { weak: boolean; value: string } | null {
  let weak = false;
  let rest = tag;
  if (tag.startsWith("W/")) {
    weak = true;
    rest = tag.slice(2);
  } else if (/^w\//i.test(tag)) {
    // RFC 9110 weak indicator is case-sensitive "W/".
    return null;
  }
  if (rest.length < 2 || rest[0] !== '"' || rest[rest.length - 1] !== '"') {
    return null;
  }
  const opaque = rest.slice(1, -1);
  if (!opaque || !ETAGC_REGEX.test(opaque)) {
    return null;
  }
  return { weak, value: opaque };
}

export function evaluateIfMatch(raw: string, exists: boolean, currentRev: string): EtagMatchState {
  const trimmed = raw.trim();
  if (!trimmed) return "invalid";
  if (trimmed === "*") return exists ? "match" : "no_match";
  const tags = splitEtagListStrict(trimmed);
  if (!tags || tags.length === 0) return "invalid";
  if (tags.includes("*")) return "invalid";
  let matched = false;
  for (const tag of tags) {
    const parsed = parseEntityTag(tag);
    if (!parsed) return "invalid";
    if (!parsed.weak && exists && currentRev && parsed.value === currentRev) {
      matched = true;
    }
  }
  return matched ? "match" : "no_match";
}

export function evaluateIfNoneMatch(raw: string, exists: boolean, currentRev: string): EtagMatchState {
  const trimmed = raw.trim();
  if (!trimmed) return "invalid";
  if (trimmed === "*") return exists ? "match" : "no_match";
  const tags = splitEtagListStrict(trimmed);
  if (!tags || tags.length === 0) return "invalid";
  if (tags.includes("*")) return "invalid";
  let matched = false;
  for (const tag of tags) {
    const parsed = parseEntityTag(tag);
    if (!parsed) return "invalid";
    if (exists && currentRev && parsed.value === currentRev) {
      matched = true;
    }
  }
  return matched ? "match" : "no_match";
}

export function isValidMbvkEnvelope(bytes: Uint8Array): boolean {
  if (bytes.byteLength < MBVK_MIN_BYTES) return false;
  for (let i = 0; i < MBVK_MAGIC.byteLength; i += 1) {
    if (bytes[i] !== MBVK_MAGIC[i]) return false;
  }
  const version = bytes[4];
  if (version !== 1 && version !== 2) return false;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const iterations = view.getUint32(5, false);
  return iterations >= MBVK_MIN_ITERATIONS && iterations <= MBVK_MAX_ITERATIONS;
}
