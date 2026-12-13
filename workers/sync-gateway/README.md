# MBrowser Self-Hostable E2EE Sync Gateway

Zero-knowledge Cloudflare Workers + KV template for syncing encrypted MBrowser profiles across devices without storing readable user data or keys on the server.

## Security model

* **End-to-End Encryption (E2EE):** MBrowser encrypts sync snapshots locally on Android with `BackupVaultCrypto` (`PBKDF2-HMAC-SHA256`, `210 000` iterations, `AES-256-GCM`, `MBVK` binary envelope) before sending bytes over HTTPS or the browser's per-site proxy.
* **Server-side enforcement:** `PUT /v1/sync/:slotId` validates constant-time bearer authentication (`SYNC_BEARER_TOKEN`), checks the `MBVK` 4-byte envelope header (rejecting plaintext uploads), enforces payload caps (`MAX_PAYLOAD_BYTES`, default `4 MiB`), and prevents blind overwrites via `If-Match` / `ETag` revision headers (`412 Precondition Failed`).

## Endpoints

* `GET /v1/health` — unauthenticated status check (`{ ok: true, service: "mbrowser-sync-gateway", version: 1 }`).
* `GET /v1/sync/:slotId` — downloads opaque `MBVK` ciphertext (`ETag` / `If-None-Match` supported).
* `PUT /v1/sync/:slotId` — uploads opaque `MBVK` ciphertext (`If-Match` supported for optimistic concurrency).
* `DELETE /v1/sync/:slotId` — deletes stored ciphertext for a slot (`204 No Content`).

## Deployment

```bash
cd workers/sync-gateway
npm install wrangler
npx wrangler kv namespace create SYNC_VAULT
# Copy the returned namespace id into wrangler.jsonc -> kv_namespaces[0].id
npx wrangler secret put SYNC_BEARER_TOKEN
npx wrangler deploy
```

Configure the deployed Worker URL, `slotId`, `SYNC_BEARER_TOKEN`, and local E2EE passphrase in MBrowser under **Настройки → Резервная копия и перенос → Облачная E2EE-синхронизация**.

## Local tests

```bash
node --test test/worker.test.mjs
```
