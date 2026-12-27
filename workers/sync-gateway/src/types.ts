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

export interface DurableObjectStorageLike {
  get<T = unknown>(key: string): Promise<T | undefined>;
  put(entries: Record<string, unknown>): Promise<void>;
  put<T = unknown>(key: string, value: T): Promise<void>;
  delete(keys: string | string[]): Promise<boolean | number>;
}

export interface DurableObjectStateLike {
  storage: DurableObjectStorageLike;
  blockConcurrencyWhile<T>(callback: () => Promise<T>): Promise<T>;
}

export interface DurableObjectStubLike {
  fetch(input: Request | string, init?: RequestInit): Promise<Response>;
}

export interface DurableObjectNamespaceLike {
  idFromName(name: string): unknown;
  get(id: unknown): DurableObjectStubLike;
}

export interface SyncEnv {
  SYNC_VAULT?: KVNamespaceLike;
  SYNC_SLOT_DO?: DurableObjectNamespaceLike;
  SYNC_BEARER_TOKEN: string;
  MAX_PAYLOAD_BYTES?: string;
}

export interface SubtleWithTimingSafeEqual {
  digest(algorithm: string, data: BufferSource): Promise<ArrayBuffer>;
  timingSafeEqual?: (a: BufferSource, b: BufferSource) => boolean;
}

export interface SlotHeaderState {
  exists: boolean;
  revision: string;
  updatedAt: string;
}

export type BodyReadResult =
  | { ok: true; bytes: Uint8Array }
  | { ok: false; reason: "invalid_length" | "too_large" };

export type EtagMatchState = "match" | "no_match" | "invalid";

export const DEFAULT_MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;
export const MAX_ALLOWED_PAYLOAD_BYTES = 10 * 1024 * 1024;
export const SLOT_ID_REGEX = /^[a-zA-Z0-9_-]{3,64}$/;
export const STRICT_UINT_REGEX = /^\d+$/;
export const ETAGC_REGEX = /^[\x21\x23-\x7e\x80-\xff]+$/;
export const MBVK_MAGIC = new Uint8Array([0x4d, 0x42, 0x56, 0x4b]);
export const MBVK_HEADER_BYTES = 37; // 4 magic + 1 version + 4 iterations + 16 salt + 12 iv
export const MBVK_TAG_BYTES = 16; // AES-256-GCM 128-bit auth tag
export const MBVK_MIN_BYTES = MBVK_HEADER_BYTES + MBVK_TAG_BYTES; // 53 bytes
export const MBVK_MIN_ITERATIONS = 10_000;
export const MBVK_MAX_ITERATIONS = 1_000_000;
export const HSTS_HEADER = "max-age=31536000; includeSubDomains";
export const DO_BLOB_KEY = "blob";
export const DO_META_KEY = "meta";
export const encoder = new TextEncoder();
