"use strict";

(() => {
  const C = globalThis.__mbContent;

  const EXCLUDED_USER_FIELD_RE = /(?:otp|totp|2fa|mfa|captcha|search|query|keyword|city|zip|postal|^q$)/i;

  function getDeepActiveElement() {
    let el = document.activeElement;
    while (el && el.shadowRoot && el.shadowRoot.activeElement) {
      el = el.shadowRoot.activeElement;
    }
    return el;
  }

  function isEditableInput(el) {
    if (!el || el.nodeType !== 1) return false;
    if (el.matches?.("input, textarea, select, [contenteditable], [role='textbox'], [role='searchbox']")) {
      return el.tagName !== "INPUT" || !/^(hidden|checkbox|radio|button|submit|reset|file|range|color)$/i.test(el.type || "");
    }
    return Boolean(el.isContentEditable);
  }

  function ensureFocusedInputVisible() {
    const el = getDeepActiveElement();
    if (!isEditableInput(el)) return false;
    const wrapper = el.closest?.("[role='search'], form, .search, .search-bar, .search-box");
    const target = wrapper && wrapper.getBoundingClientRect().height <= 92 ? wrapper : el;
    const rect = target.getBoundingClientRect();
    if (!rect.width && !rect.height) return false;
    const vv = window.visualViewport;
    const vh = vv ? vv.height : window.innerHeight;
    const vTop = vv ? vv.offsetTop : 0;
    const topSafe = vTop + 16;
    const bottomSafe = vTop + vh - 28;
    if (rect.bottom > bottomSafe || rect.top < topSafe) {
      try {
        target.scrollIntoView({ behavior: "smooth", block: "center", inline: "nearest" });
      } catch (_) {
        target.scrollIntoView(false);
      }
      clearTimeout(C.inputSettleTimer);
      C.inputSettleTimer = setTimeout(() => {
        const after = target.getBoundingClientRect();
        const vvNow = window.visualViewport;
        const vhNow = vvNow ? vvNow.height : window.innerHeight;
        const vTopNow = vvNow ? vvNow.offsetTop : 0;
        const bottomNow = vTopNow + vhNow - 28;
        const topNow = vTopNow + 16;
        if (after.bottom > bottomNow) {
          window.scrollBy(0, after.bottom - bottomNow + 16);
        } else if (after.top < topNow) {
          window.scrollBy(0, after.top - topNow - 16);
        }
      }, 180);
    }
    return true;
  }

  function scheduleEnsureFocusedInputVisible(delayMs) {
    clearTimeout(C.inputFocusTimer);
    C.inputFocusTimer = setTimeout(ensureFocusedInputVisible, delayMs);
  }

  function emitOfflineScroll() {
    if (!C.offlineScrollActive || !C.topFrame) return;
    C.offlineScrollDirty = false;
    const doc = document.documentElement;
    const maxScroll = Math.max(1, (doc?.scrollHeight || document.body?.scrollHeight || 1) - window.innerHeight);
    const scrollY = Math.max(0, Math.round(window.scrollY || 0));
    const scrollPct = Math.max(0, Math.min(100, Math.round((scrollY / maxScroll) * 100)));
    C.postToApp({ type: "offlineScroll", scrollPct, scrollY });
  }

  function flushPendingOfflineScroll() {
    if (C.offlineScrollTimer) {
      clearTimeout(C.offlineScrollTimer);
      C.offlineScrollTimer = null;
    }
    if (C.offlineScrollDirty && C.offlineScrollActive && C.topFrame && C.nativePort) {
      emitOfflineScroll();
    }
  }

  function isSameOriginHttpsFormAction(form) {
    if (!form) return false;
    const rawAction = form.getAttribute?.("action");
    if (!rawAction || !rawAction.trim()) return true;
    try {
      const actionUrl = new URL(rawAction, location.href);
      return actionUrl.protocol === "https:" && actionUrl.origin === location.origin;
    } catch (_) {
      return false;
    }
  }

  function scoreUsernameCandidate(inp) {
    if (inp.disabled || inp.readOnly || inp.type === "hidden" || inp.type === "search") return -1;
    if (inp.getAttribute?.("role") === "searchbox" || inp.closest?.("[role='search']")) return -1;
    const ac = String(inp.getAttribute?.("autocomplete") || "").toLowerCase();
    const meta = [inp.name || "", inp.id || "", inp.placeholder || "", ac].join(" ");
    if (EXCLUDED_USER_FIELD_RE.test(meta) && !ac.includes("username")) return -1;
    let score = 0;
    if (ac.includes("username")) score += 100;
    if (String(inp.type || "").toLowerCase() === "email") score += 80;
    if (/(?:user|login|mail|account)/i.test(meta)) score += 60;
    if (/(?:phone|tel)/i.test(meta) || String(inp.type || "").toLowerCase() === "tel") score += 40;
    if (String(inp.type || "").toLowerCase() === "text") score += 10;
    return score;
  }

  function findUsernameForPassword(pwdInput) {
    const scope = pwdInput.form;
    if (!scope) return "";
    const candidates = Array.from(scope.querySelectorAll(
      'input[type="email"], input[autocomplete*="username"], input[name*="user" i], input[name*="login" i], input[name*="mail" i], input[name*="phone" i], input[type="text"], input[type="tel"]'
    ));
    let best = "";
    let bestScore = -1;
    for (const inp of candidates) {
      if (inp === pwdInput) continue;
      const v = String(inp.value || "").trim();
      if (!v) continue;
      const score = scoreUsernameCandidate(inp);
      if (score > bestScore) {
        bestScore = score;
        best = v;
      }
    }
    return best;
  }

  function quickNonPlaintextSig(host, username, password) {
    const input = `${host}\0${username}\0${password}`;
    let h1 = 0x811c9dc5;
    let h2 = 0x01000193;
    for (let i = 0; i < input.length; i++) {
      const c = input.charCodeAt(i);
      h1 ^= c;
      h1 = Math.imul(h1, 0x01000193);
      h2 ^= (c + i);
      h2 = Math.imul(h2, 0x85ebca6b);
    }
    return `${(h1 >>> 0).toString(16)}-${(h2 >>> 0).toString(16)}-${password.length}`;
  }

  async function hashCredentialSig(host, username, password) {
    try {
      if (typeof crypto?.subtle?.digest === "function" && typeof TextEncoder === "function") {
        const bytes = new TextEncoder().encode(`${host}\0${username}\0${password}`);
        const digest = await crypto.subtle.digest("SHA-256", bytes);
        return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, "0")).join("");
      }
    } catch (_) {}
    return quickNonPlaintextSig(host, username, password);
  }

  function tryEmitCapturedCredentials(pwdInput) {
    if (!C.topFrame || !pwdInput || !/^https:$/i.test(location.protocol) || C.isOfflineSnapshotLocation()) return;
    if (pwdInput.form && !isSameOriginHttpsFormAction(pwdInput.form)) return;
    const password = String(pwdInput.value || "");
    if (!password) return;
    const username = findUsernameForPassword(pwdInput);
    const host = (location.hostname || "").toLowerCase();
    if (!host) return;
    const fastKey = quickNonPlaintextSig(host, username, password);
    if (fastKey === C.inFlightCredSig) return;
    C.inFlightCredSig = fastKey;
    hashCredentialSig(host, username, password).then((sig) => {
      if (C.inFlightCredSig === fastKey) C.inFlightCredSig = "";
      if (sig === C.lastCapturedCredSig) return;
      C.lastCapturedCredSig = sig;
      C.postToApp({ type: "credentialsSubmitted", host, username, password });
    }).catch(() => {
      if (C.inFlightCredSig === fastKey) C.inFlightCredSig = "";
    });
  }

  function setNativeInputValue(el, value) {
    const proto = el.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
    if (setter) setter.call(el, value);
    else el.value = value;
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }

  function autofillCredentials(username, password, expectedHost) {
    if (location.protocol !== "https:" || C.isOfflineSnapshotLocation()) return false;
    const currentHost = (location.hostname || "").toLowerCase().replace(/\.$/, "");
    const targetHost = String(expectedHost || "").trim().toLowerCase().replace(/\.$/, "");
    if (!currentHost || !targetHost || !targetHost.includes(".")) return false;
    if (currentHost !== targetHost && !currentHost.endsWith("." + targetHost)) return false;
    const pwdInput = Array.from(document.querySelectorAll('input[type="password"]')).find(inp =>
      !inp.disabled && !inp.readOnly && !C.isVisuallyHiddenElement(inp)
    );
    if (!pwdInput) return false;
    if (pwdInput.form && !isSameOriginHttpsFormAction(pwdInput.form)) return false;
    if (pwdInput.form && username) {
      const userInput = Array.from(pwdInput.form.querySelectorAll(
        'input[type="email"], input[autocomplete*="username"], input[name*="user" i], input[name*="login" i], input[name*="mail" i], input[type="text"]'
      )).filter(inp => inp !== pwdInput && scoreUsernameCandidate(inp) >= 0)
        .sort((a, b) => scoreUsernameCandidate(b) - scoreUsernameCandidate(a))[0];
      if (userInput) {
        setNativeInputValue(userInput, username);
      }
    }
    setNativeInputValue(pwdInput, password);
    return true;
  }

  Object.assign(C, {
    getDeepActiveElement,
    isEditableInput,
    ensureFocusedInputVisible,
    scheduleEnsureFocusedInputVisible,
    emitOfflineScroll,
    flushPendingOfflineScroll,
    isSameOriginHttpsFormAction,
    scoreUsernameCandidate,
    findUsernameForPassword,
    quickNonPlaintextSig,
    hashCredentialSig,
    tryEmitCapturedCredentials,
    setNativeInputValue,
    autofillCredentials
  });
})();
