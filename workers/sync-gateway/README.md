# MBrowser Self-Hostable E2EE Sync Gateway

Zero-knowledge Cloudflare Workers template for syncing encrypted MBrowser profiles across devices without storing readable user data or keys on the server. Supports either strictly atomic Durable Objects (`SyncSlotObject`, recommended) or backward-compatible Workers KV (`SYNC_VAULT`).

## Security model

* **End-to-End Encryption (E2EE):** MBrowser encrypts sync snapshots locally on Android with `BackupVaultCrypto` (`PBKDF2-HMAC-SHA256`, `210 000` iterations, `AES-256-GCM`, `MBVK` binary envelope) before sending bytes over HTTPS or the browser's per-site proxy.
* **Server-side enforcement:**
  * HTTPS enforcement (with `Strict-Transport-Security` on HTTPS responses and `X-Content-Type-Options: nosniff` on all responses including `204`/`304`); plain `http://` is allowed only on loopback (`localhost`, `127.0.0.1`, `[::1]`) for local development.
  * Constant-time bearer authentication (`SYNC_BEARER_TOKEN`); blank/whitespace-only configuration fails closed with `503`.
  * Strict `MBVK` envelope validation on `PUT /v1/sync/:slotId`: minimum `53` bytes (`37`-byte header + `16`-byte GCM tag), version `1` or `2`, and PBKDF2 iteration count in `10_000..1_000_000`.
  * Payload cap enforcement (`MAX_PAYLOAD_BYTES`, default `4 MiB`, strict unsigned integer parsing) and strict RFC 9110 `ETag` / `If-Match` / `If-None-Match` checks (case-sensitive `W/`, enclosing quotes required, no `*` inside comma-separated lists, `If-Match` enforced on `GET`/`PUT`/`DELETE`).
  * Streaming `GET` responses and body-before-precondition validation on `PUT`.

## Consistency modes

* **Durable Object (`SYNC_SLOT_DO`, recommended for multi-device sync):** Uncomment `durable_objects` and `migrations` in `wrangler.jsonc`. Requests to `/v1/sync/:slotId` route to `SyncSlotObject`, which serializes `GET`/`PUT`/`DELETE` with `state.blockConcurrencyWhile` for strictly atomic cross-PoP compare-and-swap.
* **Workers KV fallback (`SYNC_VAULT`):** Remains supported when `SYNC_SLOT_DO` is not bound. The worker validates the request body before reading the current revision and serializes per-slot operations within the isolate via an in-memory mutex map, reducing races within a single isolate (note that KV remains eventually consistent across PoPs).

## Endpoints

* `GET /v1/health` — unauthenticated status check (`{ ok: true, service: "mbrowser-sync-gateway", version: 1 }`).
* `GET /v1/sync/:slotId` — streams opaque `MBVK` ciphertext (`ETag`, `If-Match`, and `If-None-Match` supported).
* `PUT /v1/sync/:slotId` — uploads opaque `MBVK` ciphertext (`If-Match` / `If-None-Match` supported for optimistic concurrency).
* `DELETE /v1/sync/:slotId` — deletes stored ciphertext for a slot (`If-Match` supported, returns `204 No Content`).

## Deployment

```bash
cd workers/sync-gateway
npm install wrangler
npx wrangler kv namespace create SYNC_VAULT
# Copy the returned namespace id into wrangler.jsonc -> kv_namespaces[0].id
# Optionally uncomment durable_objects + migrations to enable SyncSlotObject.
npx wrangler secret put SYNC_BEARER_TOKEN
npx wrangler deploy
```

Configure the deployed Worker URL, `slotId`, `SYNC_BEARER_TOKEN`, and local E2EE passphrase in MBrowser under **Настройки → Резервная копия и перенос → Облачная E2EE-синхронизация**.

## Local tests

```bash
node --test test/worker.test.mjs
```
