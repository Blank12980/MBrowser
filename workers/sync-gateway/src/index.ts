import { authorizeRequest, isAllowedTransportUrl, isValidMbvkEnvelope, jsonResponse } from "./protocol.ts";
import { SyncSlotObject, handleKvDeleteSlot, handleKvGetSlot, handleKvPutSlot } from "./slot_handlers.ts";
import { SLOT_ID_REGEX, type SyncEnv } from "./types.ts";

export * from "./types.ts";
export { isValidMbvkEnvelope, SyncSlotObject };

const worker = {
  async fetch(request: Request, env: SyncEnv): Promise<Response> {
    let url: URL;
    try {
      url = new URL(request.url);
    } catch {
      return jsonResponse({ error: "Invalid request URL" }, 400);
    }
    const isHttps = url.protocol === "https:";
    try {
      if (!isAllowedTransportUrl(url)) {
        return jsonResponse({ error: "HTTPS is required" }, 426, {}, false);
      }

      if (url.pathname === "/v1/health" && request.method === "GET") {
        return jsonResponse({ ok: true, service: "mbrowser-sync-gateway", version: 1 }, 200, {}, isHttps);
      }

      if (!url.pathname.startsWith("/v1/sync/")) {
        return jsonResponse({ error: "Not found" }, 404, {}, isHttps);
      }

      const authError = await authorizeRequest(request, env, isHttps);
      if (authError) return authError;

      const slotId = url.pathname.slice("/v1/sync/".length);
      if (!SLOT_ID_REGEX.test(slotId)) {
        return jsonResponse(
          { error: "Invalid slotId (expected 3..64 chars of [a-zA-Z0-9_-])" },
          400,
          {},
          isHttps,
        );
      }

      if (!["GET", "PUT", "DELETE"].includes(request.method)) {
        return jsonResponse({ error: "Method not allowed" }, 405, { Allow: "GET, PUT, DELETE" }, isHttps);
      }

      if (env.SYNC_SLOT_DO) {
        const doId = env.SYNC_SLOT_DO.idFromName(slotId);
        const stub = env.SYNC_SLOT_DO.get(doId);
        return await stub.fetch(request);
      }

      if (!env.SYNC_VAULT) {
        return jsonResponse({ error: "Storage backend is not configured" }, 503, {}, isHttps);
      }

      const key = `slot:${slotId}`;
      if (request.method === "GET") {
        return await handleKvGetSlot(request, env.SYNC_VAULT, key, isHttps);
      }
      if (request.method === "PUT") {
        return await handleKvPutSlot(request, env, env.SYNC_VAULT, slotId, key, isHttps);
      }
      return await handleKvDeleteSlot(request, env.SYNC_VAULT, key, isHttps);
    } catch (_err) {
      return jsonResponse({ error: "Internal server error" }, 500, {}, isHttps);
    }
  },
};

export default worker;
