"use strict";

(() => {
  const BG = globalThis.__mbBg;

  function parseUrlSafe(urlStr) {
    try {
      return new URL(urlStr);
    } catch (_) {
      return null;
    }
  }

  function unbracketHost(host) {
    return String(host || "").toLowerCase().trim().replace(/^\[|\]$/g, "");
  }

  function canonicalizeIpOrHost(host) {
    const clean = unbracketHost(host).replace(/\.+$/, "");
    if (!clean) return "";
    if (clean.includes(":")) {
      try {
        const normalized = new URL(`http://[${clean}]/`).hostname;
        return normalized.toLowerCase().replace(/^\[|\]$/g, "");
      } catch (_) {
        return clean;
      }
    }
    return clean;
  }

  function getHostname(urlStr) {
    const u = parseUrlSafe(urlStr);
    return u ? canonicalizeIpOrHost(u.hostname) : "";
  }

  function isIpv4Octet(part) {
    if (!/^\d{1,3}$/.test(part)) return false;
    const n = Number(part);
    return n >= 0 && n <= 255;
  }

  function isLoopbackHost(host) {
    const clean = canonicalizeIpOrHost(host);
    if (!clean) return false;
    if (clean === "localhost" || clean.endsWith(".localhost")) return true;
    if (clean === "0.0.0.0" || clean === "::" || clean === "::1") return true;
    const v4 = clean.split(".");
    if (v4.length === 4 && v4.every(isIpv4Octet)) {
      return Number(v4[0]) === 127;
    }
    if (clean.startsWith("::ffff:")) {
      const tail = clean.slice(7);
      const mappedV4 = tail.split(".");
      if (mappedV4.length === 4 && mappedV4.every(isIpv4Octet)) {
        return Number(mappedV4[0]) === 127 || mappedV4.every(o => Number(o) === 0);
      }
      const hexMatch = /^([0-9a-f]{1,4}):([0-9a-f]{1,4})$/.exec(tail);
      if (hexMatch) {
        const hi = Number.parseInt(hexMatch[1], 16);
        const lo = Number.parseInt(hexMatch[2], 16);
        return (hi >> 8) === 0x7f || (hi === 0 && lo === 0);
      }
    }
    return false;
  }

  function getInitiatorUrls(details) {
    const urls = [];
    if (details?.documentUrl) urls.push(details.documentUrl);
    if (details?.originUrl) urls.push(details.originUrl);
    if (Array.isArray(details?.frameAncestors)) {
      for (const anc of details.frameAncestors) {
        if (anc?.url) urls.push(anc.url);
      }
    }
    return urls;
  }

  function isRemoteToLoopback(details) {
    for (const raw of getInitiatorUrls(details)) {
      const u = parseUrlSafe(raw);
      if (!u || !/^(https?|wss?|ftp):$/i.test(u.protocol)) continue;
      const h = canonicalizeIpOrHost(u.hostname);
      if (h && !isLoopbackHost(h)) return true;
    }
    return false;
  }

  function isOwnLoopbackRequest(details, parsed) {
    if (!parsed) return false;
    if (parsed.pathname.startsWith("/mb-offline/")) return true;
    const initiators = getInitiatorUrls(details);
    if (!initiators.length) return true;
    return !isRemoteToLoopback(details);
  }

  function normalizedDomain(pattern) {
    return String(pattern || "").toLowerCase().trim().replace(/^\*\./, "").replace(/\.+$/, "");
  }

  function hostMatchesDomain(host, domain) {
    const h = canonicalizeIpOrHost(host);
    const d = normalizedDomain(domain);
    if (!h || !d) return false;
    return h === d || h.endsWith("." + d);
  }

  function isCachedImageHost(host) {
    const clean = canonicalizeIpOrHost(host);
    if (!clean) return false;
    const list = Array.isArray(BG.state.cachedImageHosts) ? BG.state.cachedImageHosts : [];
    const optedOut = list.some(pattern => pattern.startsWith("!") && hostMatchesDomain(clean, pattern.slice(1)));
    if (optedOut) return false;
    const optedIn = list.some(pattern => !pattern.startsWith("!") && hostMatchesDomain(clean, pattern));
    if (optedIn) return true;
    return Boolean(BG.state.cachedImagesDefault);
  }

  function getRegistrableDomain(host) {
    const clean = canonicalizeIpOrHost(host);
    if (!clean) return "";
    if (clean.includes(":") || /^\d{1,3}(?:\.\d{1,3}){3}$/.test(clean)) return clean;
    const parts = clean.split(".").filter(Boolean);
    if (parts.length < 2) return clean;
    const last2 = parts.slice(-2).join(".");
    if (BG.MULTI_LABEL_PUBLIC_SUFFIXES.has(last2)) {
      return parts.length >= 3 ? parts.slice(-3).join(".") : "";
    }
    return last2;
  }

  function isSameSiteHost(a, b) {
    if (!a || !b) return false;
    const ea = getRegistrableDomain(a);
    const eb = getRegistrableDomain(b);
    return Boolean(ea && eb && ea === eb);
  }

  function normalizeProxyConfig(rawProxy) {
    const base = rawProxy && typeof rawProxy === "object" ? rawProxy : {};
    return {
      globalProxy: base.globalProxy || null,
      incognitoDefaultProxy: base.incognitoDefaultProxy || null,
      killSwitch: typeof base.killSwitch === "boolean" ? base.killSwitch : true,
      hasAnyIncognitoTabs: Boolean(base.hasAnyIncognitoTabs),
      hasIncognitoTabs: typeof base.hasIncognitoTabs === "boolean" ? base.hasIncognitoTabs : false,
      incognitoActiveProxyEnabled: typeof base.incognitoActiveProxyEnabled === "boolean"
        ? base.incognitoActiveProxyEnabled
        : true,
      networkEpoch: Number(base.networkEpoch) || 1,
      siteRules: Array.isArray(base.siteRules) ? base.siteRules : [],
      incognitoTabPolicies: base.incognitoTabPolicies && typeof base.incognitoTabPolicies === "object"
        ? base.incognitoTabPolicies
        : {}
    };
  }

  function stableProxyIsolationKey(proxyCfg) {
    if (typeof proxyCfg.id === "string" && proxyCfg.id.trim()) {
      return proxyCfg.id.trim();
    }
    const proto = String(proxyCfg.protocol || "");
    const host = canonicalizeIpOrHost(proxyCfg.host);
    const port = Number(proxyCfg.port) || 0;
    const user = String(proxyCfg.username || "");
    const raw = `${proto}|${host}|${port}|${user}`;
    let h = 2166136261;
    for (let i = 0; i < raw.length; i += 1) {
      h ^= raw.charCodeAt(i);
      h = Math.imul(h, 16777619);
    }
    return "p" + (h >>> 0).toString(16);
  }

  function toGeckoProxyInfo(proxyCfg, isolationKey, epoch = Number(BG.state.proxy?.networkEpoch) || 1) {
    const host = canonicalizeIpOrHost(proxyCfg.host);
    if (proxyCfg.protocol === "socks" || proxyCfg.protocol === "socks5") {
      const info = {
        type: "socks",
        host,
        port: Number(proxyCfg.port),
        proxyDNS: true,
        connectionIsolationKey: "mb-socks-" + epoch + "-" + isolationKey
      };
      if (proxyCfg.username) info.username = proxyCfg.username;
      if (proxyCfg.password) info.password = proxyCfg.password;
      return info;
    }
    const info = {
      type: "http",
      host,
      port: Number(proxyCfg.port),
      connectionIsolationKey: "mb-http-" + epoch + "-" + isolationKey
    };
    if (proxyCfg.username || proxyCfg.password) {
      const credentials = new TextEncoder().encode((proxyCfg.username || "") + ":" + (proxyCfg.password || ""));
      info.proxyAuthorizationHeader = "Basic " + btoa(String.fromCharCode(...credentials));
    }
    return info;
  }

  function recordTabTopHost(details) {
    if (!details || details.type !== "main_frame" || typeof details.tabId !== "number" || details.tabId < 0) return;
    const host = getHostname(details.url);
    if (!host) return;
    if (BG.tabTopHosts.size >= BG.MAX_TAB_TOP_HOSTS && !BG.tabTopHosts.has(details.tabId)) {
      BG.tabTopHosts.delete(BG.tabTopHosts.keys().next().value);
    }
    BG.tabTopHosts.set(details.tabId, { host, incognito: Boolean(details.incognito) });
  }

  function getTopLevelHost(details) {
    if (details.type === "main_frame") return getHostname(details.url);
    const ancestors = details.frameAncestors;
    if (Array.isArray(ancestors) && ancestors.length) {
      for (let i = ancestors.length - 1; i >= 0; i -= 1) {
        const parsed = parseUrlSafe(ancestors[i]?.url || "");
        if (parsed && /^https?:$/i.test(parsed.protocol)) {
          const h = canonicalizeIpOrHost(parsed.hostname);
          if (h) return h;
        }
      }
    }
    const docParsed = parseUrlSafe(details.documentUrl || "");
    if (docParsed && /^https?:$/i.test(docParsed.protocol)) {
      const h = canonicalizeIpOrHost(docParsed.hostname);
      if (h) return h;
    }
    const originParsed = parseUrlSafe(details.originUrl || "");
    if (originParsed && /^https?:$/i.test(originParsed.protocol)) {
      const h = canonicalizeIpOrHost(originParsed.hostname);
      if (h) return h;
    }
    if (details.tabId >= 0) {
      BG.pruneArchiveSessions();
      const archiveEntry = BG.archiveTabHosts.get(details.tabId);
      if (archiveEntry && archiveEntry.expiresAt > Date.now() &&
          archiveEntry.incognito === Boolean(details.incognito) && archiveEntry.docHost) {
        return archiveEntry.docHost;
      }
      const cachedTab = BG.tabTopHosts.get(details.tabId);
      if (cachedTab && cachedTab.incognito === Boolean(details.incognito) && cachedTab.host) {
        return cachedTab.host;
      }
    }
    return "";
  }

  function selectProxy(details, reqHost = getHostname(details.url)) {
    const topLevel = details.type === "main_frame";
    const docHost = topLevel ? "" : getTopLevelHost(details);
    if (isLoopbackHost(reqHost)) {
      if (isRemoteToLoopback(details)) {
        const parentSiteProxied = docHost && BG.siteRoutes.some(
          r => r.allResources && r.route !== BG.directRoute && hostMatchesDomain(docHost, r.domain)
        );
        const activeProxied = BG.globalRoute !== BG.directRoute ||
          (details.incognito && BG.privateRoute !== BG.directRoute) ||
          parentSiteProxied ||
          Boolean(BG.state.proxy.killSwitch && BG.hasProxyRoutes);
        if (activeProxied) return BG.blockedRoute;
      }
      return BG.directRoute;
    }
    if (BG.siteRoutes.length) {
      const parent = docHost && BG.siteRoutes.find(r => r.allResources && hostMatchesDomain(docHost, r.domain));
      if (BG.state.proxy.killSwitch && parent && parent.route !== BG.directRoute) return parent.route;
      const target = BG.siteRoutes.find(r => (topLevel || r.allResources) && hostMatchesDomain(reqHost, r.domain));
      if (target || parent) return (target || parent).route;
    }
    if (details.incognito) {
      const policies = BG.state.proxy.incognitoTabPolicies;
      const binding = BG.privateTabIds.get(details.tabId);
      const policy = binding ? policies?.[binding.policyId] : undefined;
      if (typeof policy === "boolean") {
        return policy === false ? BG.directRoute : BG.privateRoute;
      }
      // Fail closed for unmapped incognito tabs and tabId === -1 traffic: never fall open to directRoute.
      return BG.privateRoute;
    }
    return BG.globalRoute;
  }

  function guardedRoute(details, host) {
    if (!BG.nativeConfigApplied) return BG.blockedRoute;
    const parsedHost = host || getHostname(details.url);
    if (isLoopbackHost(parsedHost) && isRemoteToLoopback(details)) {
      return selectProxy(details, parsedHost);
    }
    if (!BG.hasProxyRoutes && !(details.incognito && BG.privateRoute !== BG.directRoute)) return BG.directRoute;
    const route = selectProxy(details, parsedHost);
    if (BG.state.proxy.killSwitch && route !== BG.directRoute && !BG.nativeConnected) return BG.blockedRoute;
    return route;
  }

  function proxyChoice(details) {
    const route = guardedRoute(details);
    // A terminating null excludes Gecko's default proxy from the fallback chain.
    return route.blocked || (BG.state.proxy.killSwitch && route !== BG.directRoute)
      ? [route.info, null] : route.info;
  }

  function handleProxyRequest(details) {
    recordTabTopHost(details);
    if (BG.nativeConfigApplied) return proxyChoice(details);
    const parsed = parseUrlSafe(details.url);
    const host = parsed ? canonicalizeIpOrHost(parsed.hostname) : "";
    if (isLoopbackHost(host) && isOwnLoopbackRequest(details, parsed)) {
      return BG.directRoute.info;
    }
    // Never bypass configReadyPromise on cold start using stale storage flags.
    return BG.configReadyPromise.then(() => proxyChoice(details));
  }

  function handleAuthRequired(details) {
    if (!details.isProxy) return {};
    const proxy = guardedRoute(details).raw;
    if (proxy?.protocol !== "http" || (!proxy.username && !proxy.password) ||
        canonicalizeIpOrHost(proxy.host) !== canonicalizeIpOrHost(details.challenger?.host) ||
        Number(proxy.port) !== Number(details.challenger.port)) return {};
    if (BG.proxyAuthAttempts.has(details.requestId)) return { cancel: true };
    BG.proxyAuthAttempts.add(details.requestId);
    return { authCredentials: { username: proxy.username || "", password: proxy.password || "" } };
  }

  function handleAuthCleanup(details) {
    BG.proxyAuthAttempts.delete(details.requestId);
  }

  function routeNeedsHttpAuth(route) {
    return Boolean(route?.raw && route.raw.protocol === "http" && (route.raw.username || route.raw.password));
  }

  Object.assign(BG, {
    parseUrlSafe,
    unbracketHost,
    canonicalizeIpOrHost,
    getHostname,
    isIpv4Octet,
    isLoopbackHost,
    getInitiatorUrls,
    isRemoteToLoopback,
    isOwnLoopbackRequest,
    normalizedDomain,
    hostMatchesDomain,
    isCachedImageHost,
    getRegistrableDomain,
    isSameSiteHost,
    normalizeProxyConfig,
    stableProxyIsolationKey,
    toGeckoProxyInfo,
    recordTabTopHost,
    getTopLevelHost,
    selectProxy,
    guardedRoute,
    proxyChoice,
    handleProxyRequest,
    handleAuthRequired,
    handleAuthCleanup,
    routeNeedsHttpAuth
  });
})();
