"use strict";

(() => {
  const BG = globalThis.__mbBg;

  function addRuleEntryInto(domain, entry, targetMap) {
    if (!domain) return;
    let arr = targetMap.get(domain);
    if (!arr) {
      arr = [];
      targetMap.set(domain, arr);
    }
    arr.push(entry);
  }

  function normalizeResourceType(type) {
    switch (String(type || "").toLowerCase()) {
      case "sub_frame":
        return "subdocument";
      case "imageset":
        return "image";
      case "beacon":
        return "ping";
      case "main_frame":
        return "document";
      default:
        return String(type || "other").toLowerCase();
    }
  }

  function parseRuleItemInto(item, engine, targetBlocked, targetExceptions) {
    if (!item) return;
    if (typeof item === "string") {
      const d = BG.normalizedDomain(item);
      if (d) {
        addRuleEntryInto(d, {
          domain: d, pathPrefix: "", thirdParty: false, firstPartyOnly: false, isException: false, important: false,
          types: [], excludedTypes: [], domains: [], excludedDomains: [], engine, rawRule: "||" + d + "^"
        }, targetBlocked);
      }
      return;
    }
    const d = BG.normalizedDomain(item.domain);
    if (!d) return;
    const isException = Boolean(item.isException);
    const entry = {
      domain: d,
      pathPrefix: item.pathPrefix || "",
      thirdParty: Boolean(item.thirdParty),
      firstPartyOnly: Boolean(item.firstPartyOnly),
      isException,
      important: Boolean(item.important),
      types: Array.isArray(item.types) ? item.types : [],
      excludedTypes: Array.isArray(item.excludedTypes) ? item.excludedTypes : [],
      domains: Array.isArray(item.domains) ? item.domains : [],
      excludedDomains: Array.isArray(item.excludedDomains) ? item.excludedDomains : [],
      engine,
      rawRule: item.raw || ("||" + d + "^")
    };
    addRuleEntryInto(d, entry, isException ? targetExceptions : targetBlocked);
  }

  function buildFiltersForState(targetState) {
    const epoch = Number(targetState.proxy?.networkEpoch) || 1;
    const nextDirect = { raw: null, info: { type: "direct", connectionIsolationKey: "mb-direct-" + epoch } };
    const route = (raw) => {
      if (!raw || raw.protocol === "direct") return nextDirect;
      const port = Number(raw.port);
      if (!["http", "socks", "socks5"].includes(raw.protocol) ||
          typeof raw.host !== "string" || !raw.host || /[\s/@?#]/.test(raw.host) ||
          !Number.isInteger(port) || port < 1 || port > 65535) {
        return targetState.proxy.killSwitch ? BG.blockedRoute : nextDirect;
      }
      return { raw, info: BG.toGeckoProxyInfo(raw, BG.stableProxyIsolationKey(raw), epoch) };
    };
    const nextGlobal = route(targetState.proxy.globalProxy);
    const nextPrivate = route(targetState.proxy.incognitoDefaultProxy);
    const nextSiteRoutes = (targetState.proxy.siteRules || [])
      .filter(rule => rule && rule.enabled)
      .map(rule => ({
        domain: BG.normalizedDomain(rule.domainPattern),
        allResources: Boolean(rule.proxyAllSubresources),
        route: route(rule.proxy)
      }));
    const nextHasProxyRoutes = nextGlobal !== nextDirect ||
      (nextPrivate !== nextDirect && targetState.proxy.hasIncognitoTabs !== false) ||
      nextSiteRoutes.some(r => r.route !== nextDirect);

    const nextBlocked = new Map();
    const nextExceptions = new Map();
    if (targetState.adblock.adGuardEnabled) {
      const structured = targetState.adblock.adGuardRules;
      if (Array.isArray(structured) && structured.length) {
        for (const item of structured) parseRuleItemInto(item, "AdGuard", nextBlocked, nextExceptions);
      } else {
        for (const pattern of targetState.adblock.adGuardDomains || []) {
          parseRuleItemInto(pattern, "AdGuard", nextBlocked, nextExceptions);
        }
      }
    }
    if (targetState.adblock.uBlockEnabled) {
      const structured = targetState.adblock.uBlockRules;
      if (Array.isArray(structured) && structured.length) {
        for (const item of structured) parseRuleItemInto(item, "uBlock Origin", nextBlocked, nextExceptions);
      } else {
        for (const pattern of targetState.adblock.uBlockDomains || []) {
          parseRuleItemInto(pattern, "uBlock Origin", nextBlocked, nextExceptions);
        }
      }
    }
    if (!nextBlocked.size && Array.isArray(targetState.adblock.blockedDomains)) {
      for (const pattern of targetState.adblock.blockedDomains) {
        const domain = BG.normalizedDomain(pattern);
        const isUBlock = /analytics|facebook|hotjar/.test(domain);
        const enabled = isUBlock ? targetState.adblock.uBlockEnabled : targetState.adblock.adGuardEnabled;
        if (domain && enabled) {
          parseRuleItemInto(domain, isUBlock ? "uBlock Origin" : "AdGuard", nextBlocked, nextExceptions);
        }
      }
    }

    const fp = targetState.fingerprint || {};
    const nextOverrides = new Map();
    // Apply customHeaders FIRST so privacy stripping and policy headers always win.
    if (fp.customHeaders && typeof fp.customHeaders === "object") {
      for (const [k, v] of Object.entries(fp.customHeaders)) {
        const cleanKey = String(k || "").trim();
        const cleanVal = String(v || "").trim();
        const lowerKey = cleanKey.toLowerCase();
        if (
          BG.RFC9110_TCHAR_RE.test(cleanKey) &&
          cleanVal &&
          cleanVal.length <= 2048 &&
          !BG.UNSAFE_HEADER_VALUE_RE.test(cleanVal) &&
          !BG.BLOCKED_CUSTOM_HEADERS.has(lowerKey) &&
          (fp.sendClientHints || !BG.isClientHintHeader(lowerKey)) &&
          (fp.sendDnt || lowerKey !== "dnt") &&
          (fp.sendGpc || lowerKey !== "sec-gpc")
        ) {
          nextOverrides.set(lowerKey, { name: cleanKey, value: cleanVal });
        }
      }
    }
    if (!fp.desktopMode && fp.customUserAgent) {
      nextOverrides.set("user-agent", { name: "User-Agent", value: String(fp.customUserAgent) });
    }
    if (fp.acceptLanguage) {
      nextOverrides.set("accept-language", { name: "Accept-Language", value: String(fp.acceptLanguage) });
    }
    if (fp.sendDnt) {
      nextOverrides.set("dnt", { name: "DNT", value: "1" });
    }
    if (fp.sendGpc) {
      nextOverrides.set("sec-gpc", { name: "Sec-GPC", value: "1" });
    }

    return {
      directRoute: nextDirect,
      globalRoute: nextGlobal,
      privateRoute: nextPrivate,
      siteRoutes: nextSiteRoutes,
      hasProxyRoutes: nextHasProxyRoutes,
      blockedDomainRules: nextBlocked,
      exceptionDomainRules: nextExceptions,
      requestHeaderOverrides: nextOverrides
    };
  }

  function commitFilters(compiled, nextPolicies) {
    BG.directRoute = compiled.directRoute;
    BG.globalRoute = compiled.globalRoute;
    BG.privateRoute = compiled.privateRoute;
    BG.siteRoutes = compiled.siteRoutes;
    BG.hasProxyRoutes = compiled.hasProxyRoutes;
    BG.blockedDomainRules = compiled.blockedDomainRules;
    BG.exceptionDomainRules = compiled.exceptionDomainRules;
    BG.requestHeaderOverrides = compiled.requestHeaderOverrides;
    BG.adblockNativeCache.clear();
    // Old replies may finish their original requests, never enter the new cache.
    BG.inFlightAdblockChecks.clear();
    // Track which tab bindings were seen in policies; never drop a pending early bind before its policy arrives.
    for (const [id, binding] of BG.privateTabIds) {
      const known = typeof nextPolicies?.[binding.policyId] === "boolean";
      if (known) {
        binding.seenInPolicies = true;
      } else if (binding.seenInPolicies) {
        BG.privateTabIds.delete(id);
      }
    }
  }

  function prepareRequestFilters() {
    const compiled = buildFiltersForState(BG.state);
    commitFilters(compiled, BG.state.proxy?.incognitoTabPolicies);
  }

  function clearPendingAdblockChecks() {
    for (const pending of BG.pendingAdblockChecks.values()) {
      clearTimeout(pending.timer);
      pending.resolve(null);
    }
    BG.pendingAdblockChecks.clear();
    BG.inFlightAdblockChecks.clear();
  }

  function resolvePendingAdblockCheck(msg) {
    const pending = BG.pendingAdblockChecks.get(msg.requestId);
    if (!pending) return;
    BG.pendingAdblockChecks.delete(msg.requestId);
    clearTimeout(pending.timer);
    if (msg.error || msg.transient) {
      pending.resolve(null);
      return;
    }
    pending.resolve({
      blocked: Boolean(msg.blocked),
      engine: String(msg.engine || "AdGuard"),
      rule: String(msg.rule || "")
    });
  }

  function scheduleBlockedElementCollapse(details) {
    if (!details || details.tabId < 0 || !BG.COLLAPSIBLE_BLOCK_TYPES.has(details.type)) return;
    const targetFrameId = details.type === "sub_frame"
      ? (typeof details.parentFrameId === "number" && details.parentFrameId >= 0 ? details.parentFrameId : 0)
      : (typeof details.frameId === "number" && details.frameId >= 0 ? details.frameId : 0);
    const key = `${details.tabId}:${targetFrameId}`;
    let batch = BG.pendingCollapseBatches.get(key);
    if (!batch) {
      batch = { tabId: details.tabId, frameId: targetFrameId, items: new Map(), timer: null };
      BG.pendingCollapseBatches.set(key, batch);
    }
    if (batch.items.size < 60) {
      batch.items.set(details.url, details.type);
    }
    if (!batch.timer) {
      batch.timer = setTimeout(() => {
        BG.pendingCollapseBatches.delete(key);
        const items = Array.from(batch.items.entries(), ([url, type]) => ({ url, type }));
        if (!items.length) return;
        try {
          browser.tabs.sendMessage(
            batch.tabId,
            { type: "collapseBlockedElements", items },
            { frameId: batch.frameId }
          ).catch(() => {});
        } catch (_) {}
      }, 50);
    }
  }

  function recordBlocked(details, domain, rule, engine) {
    if (details?.incognito) return;
    BG.pendingBlockedCount++;
    if (BG.blockedSample.length === 80) BG.blockedSample.shift();
    BG.blockedSample.push({ url: details.url, domain, rule, engine, timestampMs: Date.now() });
    if (BG.pendingBlockedCount === 1) {
      setTimeout(() => {
        BG.postToNative({ type: "adBlockedBatch", count: BG.pendingBlockedCount, events: BG.blockedSample.reverse() });
        BG.blockedSample = [];
        BG.pendingBlockedCount = 0;
      }, 250);
    }
  }

  function hostMatchesDomainList(host, patterns) {
    if (!host) return false;
    for (const raw of patterns) {
      const p = BG.normalizedDomain(raw);
      if (p && (host === p || host.endsWith("." + p))) return true;
    }
    return false;
  }

  function ruleMatchesRequest(r, parsed, isMainFrame, isThirdParty, reqType, topHost) {
    if (r.thirdParty && (!isThirdParty || isMainFrame)) return false;
    if (r.firstPartyOnly && isThirdParty) return false;
    if (r.pathPrefix && !(parsed.pathname + parsed.search).startsWith(r.pathPrefix)) return false;
    if (r.types.length && !r.types.includes(reqType)) return false;
    if (r.excludedTypes.length && r.excludedTypes.includes(reqType)) return false;
    if (r.domains.length && !hostMatchesDomainList(topHost, r.domains)) return false;
    if (r.excludedDomains.length && hostMatchesDomainList(topHost, r.excludedDomains)) return false;
    return true;
  }

  function findMatchingRuleInMap(map, host, parsed, isMainFrame, isThirdParty, reqType, topHost, requireImportant = false) {
    for (let candidate = host; candidate;) {
      const rules = map.get(candidate);
      if (rules) {
        for (const r of rules) {
          if (requireImportant && !r.important) continue;
          if (ruleMatchesRequest(r, parsed, isMainFrame, isThirdParty, reqType, topHost)) return r;
        }
      }
      const dot = candidate.indexOf(".");
      candidate = dot >= 0 ? candidate.slice(dot + 1) : "";
    }
    return null;
  }

  function findDocumentExceptionRule(topHost, parsed) {
    if (!topHost || !BG.exceptionDomainRules.size) return null;
    for (let candidate = topHost; candidate;) {
      const rules = BG.exceptionDomainRules.get(candidate);
      if (rules) {
        for (const r of rules) {
          if (r.types.includes("document") && ruleMatchesRequest(r, parsed, true, false, "document", topHost)) {
            return r;
          }
        }
      }
      const dot = candidate.indexOf(".");
      candidate = dot >= 0 ? candidate.slice(dot + 1) : "";
    }
    return null;
  }

  function evalLocalAdblock(details, parsed, host) {
    if (!BG.blockedDomainRules.size && !BG.exceptionDomainRules.size) return null;
    const isMainFrame = details.type === "main_frame";
    const topHost = isMainFrame ? host : BG.getTopLevelHost(details);
    const isThirdParty = !isMainFrame && !BG.isSameSiteHost(host, topHost);
    const reqType = normalizeResourceType(details.type);

    const importantBlock = findMatchingRuleInMap(BG.blockedDomainRules, host, parsed, isMainFrame, isThirdParty, reqType, topHost, true);
    if (importantBlock) {
      recordBlocked(details, host, importantBlock.rawRule, importantBlock.engine);
      scheduleBlockedElementCollapse(details);
      return true;
    }
    const docException = !isMainFrame ? findDocumentExceptionRule(topHost, parsed) : null;
    if (docException) return false;
    const exceptionMatch = findMatchingRuleInMap(BG.exceptionDomainRules, host, parsed, isMainFrame, isThirdParty, reqType, topHost, false);
    if (exceptionMatch) return false;

    const blockMatch = findMatchingRuleInMap(BG.blockedDomainRules, host, parsed, isMainFrame, isThirdParty, reqType, topHost, false);
    if (blockMatch) {
      recordBlocked(details, host, blockMatch.rawRule, blockMatch.engine);
      scheduleBlockedElementCollapse(details);
      return true;
    }
    return null;
  }

  function queryNativeAdblock(details, host, localException = false) {
    const reqType = normalizeResourceType(details.type);
    const sourceUrl = details.documentUrl || details.originUrl || details.url;
    const cacheKey = `${Boolean(details.incognito)}|${Boolean(localException)}|${reqType}|${BG.getHostname(sourceUrl)}|${details.url}`;
    const cached = BG.adblockNativeCache.get(cacheKey);
    if (cached) return applyAdblockDecision(details, host, cached);
    let check = BG.inFlightAdblockChecks.get(cacheKey);
    if (!check) {
      if (!BG.nativePort || BG.pendingAdblockChecks.size >= BG.MAX_PENDING_ADBLOCK_CHECKS) {
        return Promise.resolve({});
      }
      const requestId = `ab-${++BG.adblockCheckSeq}`;
      check = new Promise((resolve) => {
        const timer = setTimeout(() => {
          BG.pendingAdblockChecks.delete(requestId);
          resolve(null);
        }, 120);
        BG.pendingAdblockChecks.set(requestId, { resolve, timer });
      }).then((decision) => {
        if (BG.inFlightAdblockChecks.get(cacheKey) !== check) return decision;
        BG.inFlightAdblockChecks.delete(cacheKey);
        if (decision) {
          if (BG.adblockNativeCache.size >= 2048) {
            BG.adblockNativeCache.delete(BG.adblockNativeCache.keys().next().value);
          }
          BG.adblockNativeCache.set(cacheKey, decision);
        }
        return decision;
      });
      if (BG.inFlightAdblockChecks.size >= BG.MAX_PENDING_ADBLOCK_CHECKS) {
        BG.inFlightAdblockChecks.delete(BG.inFlightAdblockChecks.keys().next().value);
      }
      BG.inFlightAdblockChecks.set(cacheKey, check);
      if (!BG.postToNative({
        type: "checkAdblock",
        requestId,
        url: details.url,
        sourceUrl,
        resourceType: reqType,
        incognito: Boolean(details.incognito),
        localException: Boolean(localException)
      }, { allowOneShot: false })) {
        const entry = BG.pendingAdblockChecks.get(requestId);
        if (entry) {
          clearTimeout(entry.timer);
          BG.pendingAdblockChecks.delete(requestId);
          entry.resolve(null);
        }
      }
    }
    return check.then(decision => applyAdblockDecision(details, host, decision));
  }

  function applyAdblockDecision(details, host, decision) {
    if (!decision?.blocked) return {};
    recordBlocked(details, host, decision.rule, decision.engine);
    scheduleBlockedElementCollapse(details);
    return { cancel: true };
  }

  Object.assign(BG, {
    addRuleEntryInto,
    normalizeResourceType,
    parseRuleItemInto,
    buildFiltersForState,
    commitFilters,
    prepareRequestFilters,
    clearPendingAdblockChecks,
    resolvePendingAdblockCheck,
    scheduleBlockedElementCollapse,
    recordBlocked,
    hostMatchesDomainList,
    ruleMatchesRequest,
    findMatchingRuleInMap,
    findDocumentExceptionRule,
    evalLocalAdblock,
    queryNativeAdblock,
    applyAdblockDecision
  });
})();
