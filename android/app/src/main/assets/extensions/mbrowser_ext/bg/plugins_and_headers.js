"use strict";

(() => {
  const BG = globalThis.__mbBg;

  function resolvePendingPluginCheck(msg) {
    const entry = BG.pendingPluginChecks.get(msg.requestId);
    if (!entry) return;
    clearTimeout(entry.timer);
    BG.pendingPluginChecks.delete(msg.requestId);
    entry.resolve(msg.decision || null);
  }

  function clearPendingPluginChecks() {
    for (const [, entry] of BG.pendingPluginChecks) {
      clearTimeout(entry.timer);
      entry.resolve(null);
    }
    BG.pendingPluginChecks.clear();
    BG.pluginPendingReqHeaders.clear();
  }

  function queryNativePluginHook(msgType, payload) {
    if (!BG.nativePort || BG.pendingPluginChecks.size >= BG.MAX_PENDING_PLUGIN_CHECKS) return Promise.resolve(null);
    const requestId = `plg-${++BG.pluginCheckSeq}`;
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        BG.pendingPluginChecks.delete(requestId);
        resolve(null);
      }, 150);
      BG.pendingPluginChecks.set(requestId, { resolve, timer });
      if (!BG.postToNative({ ...payload, type: msgType, requestId }, { allowOneShot: false })) {
        clearTimeout(timer);
        BG.pendingPluginChecks.delete(requestId);
        resolve(null);
      }
    });
  }

  function isClientHintHeader(lowerName) {
    return lowerName.startsWith("sec-ch-") || BG.LEGACY_CLIENT_HINTS.has(lowerName);
  }

  function isSafePluginHeaderName(name) {
    const trimmed = String(name || "").trim();
    if (!BG.RFC9110_TCHAR_RE.test(trimmed)) return false;
    const lower = trimmed.toLowerCase();
    if (lower.startsWith("access-control-") || lower.startsWith("sec-")) return false;
    return !BG.FORBIDDEN_PLUGIN_HEADERS.has(lower);
  }

  function isDisallowedPluginIp(host) {
    const clean = BG.canonicalizeIpOrHost(host);
    const v4 = clean.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (v4) {
      const [a, b, c] = [Number(v4[1]), Number(v4[2]), Number(v4[3])];
      return (
        a === 0 || a === 10 || a === 127 || a >= 224 ||
        (a === 100 && b >= 64 && b <= 127) ||
        (a === 169 && b === 254) ||
        (a === 172 && b >= 16 && b <= 31) ||
        (a === 192 && (b === 168 || b === 0 || (b === 88 && c === 99))) ||
        (a === 198 && (b === 18 || b === 19 || (b === 51 && c === 100))) ||
        (a === 203 && b === 0 && c === 113)
      );
    }
    if (clean.includes(":")) {
      const mapped = clean.match(/::ffff:(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})$/);
      if (mapped) return isDisallowedPluginIp(mapped[1]);
      return (
        clean === "::" || clean === "::1" ||
        /^::ffff:[0-9a-f]{1,4}:[0-9a-f]{1,4}$/.test(clean) ||
        /^f[cd][0-9a-f]{2}:/.test(clean) ||
        /^fe[89ab][0-9a-f]:/.test(clean) ||
        /^ff[0-9a-f]{2}:/.test(clean) ||
        /^2002:/.test(clean) ||
        /^2001:0?db8:/.test(clean)
      );
    }
    return false;
  }

  function isSafePluginRedirectUrl(urlStr) {
    if (typeof urlStr !== "string") return false;
    const trimmed = urlStr.trim();
    if (!trimmed || BG.UNSAFE_HEADER_VALUE_RE.test(trimmed)) return false;
    const parsed = BG.parseUrlSafe(trimmed);
    if (!parsed || !/^https?:$/.test(parsed.protocol)) return false;
    if (parsed.username || parsed.password) return false;
    const host = BG.canonicalizeIpOrHost(parsed.hostname);
    if (!host || BG.isLoopbackHost(host) || isDisallowedPluginIp(host)) return false;
    if (
      (!host.includes(".") && !host.includes(":")) ||
      host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") ||
      host.endsWith(".home.arpa") || host.endsWith(".corp") || host.endsWith(".intranet") || host.endsWith(".lan")
    ) return false;
    if (BG.PLUGIN_REFLECTION_DOMAINS.some(d => host === d || host.endsWith("." + d))) return false;
    return true;
  }

  function applyPluginResponseHeaderPatch(headers, decision) {
    if (!decision || typeof decision !== "object") return { headers, changed: false };
    const removeList = Array.isArray(decision.removeHeaders)
      ? decision.removeHeaders.slice(0, BG.MAX_PLUGIN_HEADERS).map(h => String(h || "").toLowerCase()).filter(isSafePluginHeaderName)
      : [];
    const removeSet = new Set(removeList);
    const addMap = new Map();
    if (decision.addHeaders && typeof decision.addHeaders === "object") {
      for (const [k, v] of Object.entries(decision.addHeaders)) {
        if (addMap.size >= BG.MAX_PLUGIN_HEADERS) break;
        const val = String(v || "").trim();
        if (isSafePluginHeaderName(k) && val && val.length <= 2048 && !BG.UNSAFE_HEADER_VALUE_RE.test(val)) {
          addMap.set(k.trim().toLowerCase(), { name: k.trim(), value: val });
        }
      }
    }
    let changed = false;
    const next = [];
    for (const h of headers) {
      const lname = String(h?.name || "").toLowerCase();
      if (removeSet.has(lname) || addMap.has(lname)) {
        changed = true;
        continue;
      }
      next.push(h);
    }
    for (const hdr of addMap.values()) {
      next.push(hdr);
      changed = true;
    }
    return { headers: next, changed };
  }

  function releaseArchiveTabHost(entry) {
    if (!entry || entry.tabId < 0 || !entry.isTopFrame) return;
    const tabEntry = BG.archiveTabHosts.get(entry.tabId);
    if (!tabEntry) return;
    tabEntry.count -= 1;
    if (tabEntry.count <= 0) BG.archiveTabHosts.delete(entry.tabId);
  }

  function pruneArchiveSessions() {
    const now = Date.now();
    for (const [token, entry] of BG.archiveSessions) {
      if (!entry || entry.expiresAt <= now) {
        BG.archiveSessions.delete(token);
        releaseArchiveTabHost(entry);
      }
    }
    for (const [tabId, tabEntry] of BG.archiveTabHosts) {
      if (!tabEntry || tabEntry.expiresAt <= now || tabEntry.count <= 0) {
        BG.archiveTabHosts.delete(tabId);
      }
    }
  }

  function generateArchiveToken() {
    if (typeof crypto?.getRandomValues !== "function") {
      return "";
    }
    try {
      const bytes = new Uint8Array(16);
      crypto.getRandomValues(bytes);
      return Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
    } catch (_) {
      return "";
    }
  }

  function isSecureScheme(protocol) {
    return protocol === "https:" || protocol === "wss:";
  }

  function computePolicyReferer(rawReferer, reqUrl, policy, defaultMode = "unsafe-url") {
    if (!rawReferer) return null;
    const mode = policy && policy !== "default" ? policy : defaultMode;
    if (mode === "no-referrer") return null;
    const refParsed = BG.parseUrlSafe(rawReferer);
    const reqParsed = BG.parseUrlSafe(reqUrl);
    if (!refParsed || !reqParsed || !/^https?:$/i.test(refParsed.protocol)) return null;
    const refOrigin = refParsed.origin;
    const reqOrigin = reqParsed.origin;
    const hasRealRefOrigin = Boolean(refOrigin && refOrigin !== "null");
    const hasRealReqOrigin = Boolean(reqOrigin && reqOrigin !== "null");
    const sameOrigin = hasRealRefOrigin && hasRealReqOrigin && refOrigin === reqOrigin;
    const isDowngrade = refParsed.protocol === "https:" && !isSecureScheme(reqParsed.protocol);
    switch (mode) {
      case "no-referrer-when-downgrade":
        return isDowngrade ? null : refParsed.href;
      case "same-origin":
        return sameOrigin ? refParsed.href : null;
      case "origin":
        return hasRealRefOrigin ? refOrigin + "/" : null;
      case "strict-origin":
        return (isDowngrade || !hasRealRefOrigin) ? null : refOrigin + "/";
      case "origin-when-cross-origin":
        if (sameOrigin) return refParsed.href;
        return hasRealRefOrigin ? refOrigin + "/" : null;
      case "strict-origin-when-cross-origin":
        if (isDowngrade) return null;
        if (sameOrigin) return refParsed.href;
        return hasRealRefOrigin ? refOrigin + "/" : null;
      case "unsafe-url":
        return refParsed.href;
      default:
        if (isDowngrade) return null;
        if (sameOrigin) return refParsed.href;
        return hasRealRefOrigin ? refOrigin + "/" : null;
    }
  }

  function computeArchiveReferer(rawReferer, reqUrl, policy) {
    return computePolicyReferer(rawReferer, reqUrl, policy, "strict-origin-when-cross-origin");
  }

  function runPluginBeforeRequest(details) {
    if (!BG.state.plugins?.hasNetworkIntercept || !BG.nativePort) return Promise.resolve({});
    return queryNativePluginHook("pluginBeforeRequest", {
      url: details.url,
      sourceUrl: details.documentUrl || details.originUrl || details.url,
      method: details.method || "GET",
      resourceType: BG.normalizeResourceType(details.type),
      tabId: String(details.tabId ?? ""),
      incognito: Boolean(details.incognito)
    }).then((dec) => {
      if (!dec) return {};
      if (dec.action === "block") return { cancel: true };
      if (dec.action === "redirect" && isSafePluginRedirectUrl(dec.redirectUrl)) {
        return { redirectUrl: dec.redirectUrl };
      }
      const hasAdd = dec.addHeaders && typeof dec.addHeaders === "object" && Object.keys(dec.addHeaders).length > 0;
      const hasRem = Array.isArray(dec.removeHeaders) && dec.removeHeaders.length > 0;
      if ((hasAdd || hasRem) && details.requestId) {
        if (BG.pluginPendingReqHeaders.size >= 512) {
          BG.pluginPendingReqHeaders.delete(BG.pluginPendingReqHeaders.keys().next().value);
        }
        BG.pluginPendingReqHeaders.set(details.requestId, { addHeaders: dec.addHeaders || {}, removeHeaders: dec.removeHeaders || [] });
      }
      return {};
    });
  }

  function handleBeforeRequest(details) {
    const parsed = BG.parseUrlSafe(details.url);
    if (!parsed) return {};
    BG.recordTabTopHost(details);
    const host = BG.canonicalizeIpOrHost(parsed.hostname);
    if (!host || !/^(https?|wss?):$/.test(parsed.protocol)) return {};
    if (BG.isLoopbackHost(host)) {
      if (BG.isRemoteToLoopback(details) && BG.nativeConfigApplied && BG.guardedRoute(details, host).blocked) {
        return { cancel: true };
      }
      return {};
    }
    const adDecision = BG.evalLocalAdblock(details, parsed, host);
    if (adDecision === true && !BG.state.plugins?.hasAdblockOverride) return { cancel: true };
    if (!BG.nativeConfigApplied) {
      return BG.configReadyPromise.then(() => BG.nativeConfigApplied ? handleBeforeRequest(details) : { cancel: true });
    }
    if (BG.state.proxy.killSwitch && BG.guardedRoute(details, host).blocked) return { cancel: true };
    const needsNativeAdblock = Boolean(BG.nativePort) && (
      ((adDecision === null || adDecision === false) && Boolean(BG.state.adblock?.hasRustSubscriptions)) ||
      Boolean(BG.state.plugins?.hasAdblockOverride)
    );
    if (needsNativeAdblock) {
      const abResult = BG.queryNativeAdblock(details, host, adDecision === false);
      if (!BG.state.plugins?.hasNetworkIntercept) return abResult;
      return Promise.resolve(abResult).then((res) => {
        if (res?.cancel) return res;
        return runPluginBeforeRequest(details);
      });
    }
    if (BG.state.plugins?.hasNetworkIntercept && BG.nativePort) {
      return runPluginBeforeRequest(details);
    }
    return {};
  }

  function handleBeforeSendHeaders(details) {
    BG.recordTabTopHost(details);
    const parsed = BG.parseUrlSafe(details.url);
    const host = parsed ? BG.canonicalizeIpOrHost(parsed.hostname) : "";
    const isLoopback = BG.isLoopbackHost(host);
    const remoteToLoopback = isLoopback && BG.isRemoteToLoopback(details);
    const previous = details.requestHeaders || [];
    let archiveToken = "";
    let hasArchiveHeader = false;
    for (const header of previous) {
      const name = header.name.toLowerCase();
      if (name === "x-mb-archive-token") {
        archiveToken = String(header.value || "");
        hasArchiveHeader = true;
      } else if (name === "x-mb-archive-referer") {
        hasArchiveHeader = true;
      }
    }
    // Own loopback documents (e.g. /mb-offline/) keep cookies untouched unless carrying archive tokens.
    if (isLoopback && !remoteToLoopback && !hasArchiveHeader) {
      return {};
    }
    const checkRoute = BG.hasProxyRoutes || (details.incognito && BG.privateRoute !== BG.directRoute) || remoteToLoopback;
    if (checkRoute && BG.state.proxy.killSwitch && /^(https?|wss?):/i.test(details.url)) {
      const expected = BG.guardedRoute(details, host);
      const actual = details.proxyInfo;
      if (expected.blocked || (expected !== BG.directRoute && (
        !actual ||
        actual.type !== expected.info.type ||
        actual.port !== expected.info.port ||
        BG.canonicalizeIpOrHost(actual.host) !== BG.canonicalizeIpOrHost(expected.info.host) ||
        (expected.info.type === "socks" && actual.proxyDNS !== true)
      ))) return { cancel: true };
    }
    const fp = BG.state.fingerprint || {};
    const next = [];
    const seenOverrides = new Set();
    let archiveSession = null;
    if (archiveToken) {
      pruneArchiveSessions();
      const candidate = BG.archiveSessions.get(archiveToken);
      const reqTabId = typeof details.tabId === "number" ? details.tabId : -1;
      const reqFrameId = typeof details.frameId === "number" ? details.frameId : 0;
      if (
        candidate &&
        candidate.expiresAt > Date.now() &&
        candidate.tabId === reqTabId &&
        candidate.frameId === reqFrameId &&
        candidate.incognito === Boolean(details.incognito)
      ) {
        archiveSession = candidate;
      }
    }
    // Always derive archive referer from the trusted session docUrl, never from request headers.
    const computedArchiveReferer = archiveSession
      ? computeArchiveReferer(archiveSession.docUrl, details.url, fp.referrerPolicy)
      : null;
    let changed = hasArchiveHeader;
    for (const header of previous) {
      const name = header.name.toLowerCase();
      if (name === "x-mb-archive-token" || name === "x-mb-archive-referer") {
        changed = true;
        continue;
      }
      if (archiveSession && name === "origin" && String(header.value || "").startsWith("moz-extension://")) {
        changed = true;
        continue;
      }
      if (archiveSession && name === "referer") {
        changed = true;
        continue;
      }
      if (details.incognito && name === "cookie") {
        changed = true;
        continue;
      }
      if (!fp.sendClientHints && isClientHintHeader(name)) {
        changed = true;
        continue;
      }
      if (!fp.sendDnt && name === "dnt") {
        changed = true;
        continue;
      }
      if (!fp.sendGpc && name === "sec-gpc") {
        changed = true;
        continue;
      }
      if (name === "referer" && header.value && fp.referrerPolicy && fp.referrerPolicy !== "default" && fp.referrerPolicy !== "unsafe-url") {
        const sanitizedRef = computePolicyReferer(header.value, details.url, fp.referrerPolicy, "unsafe-url");
        if (!sanitizedRef) {
          changed = true;
          continue;
        }
        if (header.value !== sanitizedRef) {
          next.push({ name: header.name, value: sanitizedRef });
          changed = true;
          continue;
        }
      }
      const override = BG.requestHeaderOverrides.get(name);
      if (override) {
        seenOverrides.add(name);
        if (header.value !== override.value) {
          next.push(override);
          changed = true;
          continue;
        }
      }
      next.push(header);
    }
    if (archiveSession && computedArchiveReferer) {
      next.push({ name: "Referer", value: computedArchiveReferer });
      changed = true;
    }
    for (const [name, header] of BG.requestHeaderOverrides) {
      if (!seenOverrides.has(name)) {
        if (details.incognito && name === "cookie") continue;
        if (name === "referer" && (archiveSession || (fp.referrerPolicy && fp.referrerPolicy !== "default"))) continue;
        if (!fp.sendClientHints && isClientHintHeader(name)) continue;
        next.push(header);
        changed = true;
      }
    }
    const pluginPatch = details.requestId ? BG.pluginPendingReqHeaders.get(details.requestId) : null;
    if (pluginPatch) {
      BG.pluginPendingReqHeaders.delete(details.requestId);
      const sanitizedRemove = Array.isArray(pluginPatch.removeHeaders)
        ? pluginPatch.removeHeaders.filter(h => {
            const l = String(h || "").toLowerCase();
            return l !== "dnt" && l !== "sec-gpc" && !isClientHintHeader(l);
          })
        : [];
      const sanitizedAdd = {};
      if (pluginPatch.addHeaders && typeof pluginPatch.addHeaders === "object") {
        for (const [k, v] of Object.entries(pluginPatch.addHeaders)) {
          const l = k.trim().toLowerCase();
          if (details.incognito && l === "cookie") continue;
          if (!fp.sendClientHints && isClientHintHeader(l)) continue;
          if (!fp.sendDnt && l === "dnt") continue;
          if (!fp.sendGpc && l === "sec-gpc") continue;
          if (l === "referer") continue;
          sanitizedAdd[k] = v;
        }
      }
      const patched = applyPluginResponseHeaderPatch(next, { addHeaders: sanitizedAdd, removeHeaders: sanitizedRemove });
      if (patched.changed) return { requestHeaders: patched.headers };
    }
    return changed ? { requestHeaders: next } : {};
  }

  function handleHeadersReceived(details) {
    if (!Array.isArray(details.responseHeaders)) return {};
    let changed = false;
    const filtered = details.incognito
      ? details.responseHeaders.filter(h => {
          if (h.name && h.name.toLowerCase() === "set-cookie") {
            changed = true;
            return false;
          }
          return true;
        })
      : details.responseHeaders;
    if (BG.state.plugins?.hasResponseHeaders && BG.nativePort && /^(https?):/i.test(details.url || "")) {
      const hdrMap = {};
      for (const h of filtered) {
        if (h?.name && typeof h.value === "string") hdrMap[h.name.toLowerCase()] = h.value;
      }
      return queryNativePluginHook("pluginResponseHeaders", {
        url: details.url,
        statusCode: Number(details.statusCode) || 200,
        resourceType: BG.normalizeResourceType(details.type),
        incognito: Boolean(details.incognito),
        headers: hdrMap
      }).then((dec) => {
        const patched = applyPluginResponseHeaderPatch(filtered, dec);
        return (changed || patched.changed) ? { responseHeaders: patched.headers } : {};
      });
    }
    return changed ? { responseHeaders: filtered } : {};
  }

  function handlePluginReqCleanup(details) {
    if (details?.requestId) BG.pluginPendingReqHeaders.delete(details.requestId);
  }

  Object.assign(BG, {
    resolvePendingPluginCheck,
    clearPendingPluginChecks,
    queryNativePluginHook,
    isClientHintHeader,
    isSafePluginHeaderName,
    isDisallowedPluginIp,
    isSafePluginRedirectUrl,
    applyPluginResponseHeaderPatch,
    releaseArchiveTabHost,
    pruneArchiveSessions,
    generateArchiveToken,
    isSecureScheme,
    computePolicyReferer,
    computeArchiveReferer,
    runPluginBeforeRequest,
    handleBeforeRequest,
    handleBeforeSendHeaders,
    handleHeadersReceived,
    handlePluginReqCleanup
  });
})();
