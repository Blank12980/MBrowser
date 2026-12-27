"use strict";

(() => {
  const C = globalThis.__mbContent;

  const SENSITIVE_FIELD_NAME_RE = /(?:pass(?:word|wd)?|pwd|otp|totp|2fa|mfa|cvv|cvc|ccv|csc|card|iban|ssn|token|secret|csrf|xsrf|api[_-]?key|private[_-]?key|recovery|mnemonic|seed|\bpin\b|e?mail|phone|tel)/i;
  const SENSITIVE_AUTOCOMPLETE_RE = /^(?:current-password|new-password|one-time-code|cc-|email|tel)/i;
  const SENSITIVE_VALUE_RE = /-----BEGIN\s+[A-Z0-9\s]+PRIVATE KEY-----|\b(?:\d[ -]*){13,19}\b/i;

  function sniffMimeFromBytes(u8, url) {
    if (!u8 || !u8.length) return "";
    if (u8.length >= 8 && u8[0] === 0x89 && u8[1] === 0x50 && u8[2] === 0x4E && u8[3] === 0x47 &&
        u8[4] === 0x0D && u8[5] === 0x0A && u8[6] === 0x1A && u8[7] === 0x0A) return "image/png";
    if (u8.length >= 3 && u8[0] === 0xFF && u8[1] === 0xD8 && u8[2] === 0xFF) return "image/jpeg";
    if (u8.length >= 6 && u8[0] === 0x47 && u8[1] === 0x49 && u8[2] === 0x46 && u8[3] === 0x38 &&
        (u8[4] === 0x37 || u8[4] === 0x39) && u8[5] === 0x61) return "image/gif";
    if (u8.length >= 12 && u8[0] === 0x52 && u8[1] === 0x49 && u8[2] === 0x46 && u8[3] === 0x46 &&
        u8[8] === 0x57 && u8[9] === 0x45 && u8[10] === 0x42 && u8[11] === 0x50) return "image/webp";
    if (u8.length >= 2 && u8[0] === 0x42 && u8[1] === 0x4D) return "image/bmp";
    if (u8.length >= 4 && u8[0] === 0x00 && u8[1] === 0x00 && u8[2] === 0x01 && u8[3] === 0x00) return "image/x-icon";
    if (u8.length >= 12 && u8[4] === 0x66 && u8[5] === 0x74 && u8[6] === 0x79 && u8[7] === 0x70) {
      const brand = String.fromCharCode(u8[8], u8[9], u8[10], u8[11]);
      if (brand === "avif" || brand === "avis") return "image/avif";
    }
    if (u8.length >= 4 && u8[0] === 0x77 && u8[1] === 0x4F && u8[2] === 0x46 && u8[3] === 0x32) return "font/woff2";
    if (u8.length >= 4 && u8[0] === 0x77 && u8[1] === 0x4F && u8[2] === 0x46 && u8[3] === 0x46) return "font/woff";
    if (u8.length >= 4 && u8[0] === 0x4F && u8[1] === 0x54 && u8[2] === 0x54 && u8[3] === 0x4F) return "font/otf";
    if (u8.length >= 4 && u8[0] === 0x00 && u8[1] === 0x01 && u8[2] === 0x00 && u8[3] === 0x00) return "font/ttf";
    let headText = "";
    try {
      headText = new TextDecoder("utf-8", { fatal: false }).decode(u8.subarray(0, 64)).trimStart().toLowerCase();
    } catch (_) {}
    if (headText.startsWith("<!doctype") || headText.startsWith("<html")) return "text/html";
    if (headText.startsWith("<svg") || (headText.startsWith("<?xml") && headText.includes("<svg"))) return "image/svg+xml";
    const cleanPath = String(url || "").split(/[?#]/, 1)[0].toLowerCase();
    if (cleanPath.endsWith(".svg")) return "image/svg+xml";
    if (cleanPath.endsWith(".webp")) return "image/webp";
    if (cleanPath.endsWith(".png")) return "image/png";
    if (cleanPath.endsWith(".jpg") || cleanPath.endsWith(".jpeg")) return "image/jpeg";
    if (cleanPath.endsWith(".gif")) return "image/gif";
    if (cleanPath.endsWith(".avif")) return "image/avif";
    if (cleanPath.endsWith(".woff2")) return "font/woff2";
    if (cleanPath.endsWith(".woff")) return "font/woff";
    if (cleanPath.endsWith(".ttf")) return "font/ttf";
    if (cleanPath.endsWith(".otf")) return "font/otf";
    return "";
  }

  async function resolveBlobMime(blob, url, expectedKind) {
    if (!blob || !blob.size) return "";
    let u8 = null;
    try {
      u8 = new Uint8Array(await blob.slice(0, 64).arrayBuffer());
    } catch (_) {}
    const sniffed = sniffMimeFromBytes(u8, url);
    if (sniffed === "text/html") return "";
    const declared = String(blob.type || "").split(";", 1)[0].trim().toLowerCase();
    if (declared === "text/html" || declared === "application/xhtml+xml") return "";
    const generic = !declared || declared === "application/octet-stream" ||
      declared === "binary/octet-stream" || declared === "text/plain";
    const resolved = !generic ? declared : (sniffed || "");
    if (!resolved) return "";
    if (expectedKind === "image") {
      return resolved.startsWith("image/") ? resolved : "";
    }
    if (/^(image\/|font\/|application\/(font|x-font|vnd\.ms-fontobject))/.test(resolved)) {
      return resolved;
    }
    return sniffed && /^(image\/|font\/)/.test(sniffed) ? sniffed : "";
  }

  function blobAsDataUrl(blob) {
    return new Promise(resolve => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result || ""));
      reader.onerror = () => resolve("");
      reader.readAsDataURL(blob);
    });
  }

  function blobAsTypedDataUrl(blob, mime) {
    const typed = mime && blob.type !== mime ? new Blob([blob], { type: mime }) : blob;
    return blobAsDataUrl(typed);
  }

  function exportCanvasForArchive(canvasOrImg, w, h) {
    if (!w || !h) return "";
    let scale = 1;
    const totalPx = w * h;
    if (totalPx > 16_000_000) {
      scale = Math.sqrt(16_000_000 / totalPx);
    }
    const outW = Math.max(1, Math.round(w * scale));
    const outH = Math.max(1, Math.round(h * scale));
    const canvas = document.createElement("canvas");
    canvas.width = outW;
    canvas.height = outH;
    canvas.getContext("2d").drawImage(canvasOrImg, 0, 0, outW, outH);
    const webp = canvas.toDataURL("image/webp", 0.92);
    if (webp && webp.startsWith("data:image/webp")) return webp;
    return canvas.toDataURL("image/png");
  }

  function captureLoadedImgViaCanvas(img) {
    if (!img || img.tagName !== "IMG" || !img.complete || !img.naturalWidth || !img.naturalHeight) return "";
    try {
      return exportCanvasForArchive(img, img.naturalWidth, img.naturalHeight);
    } catch (_) {
      return "";
    }
  }

  async function fetchArchiveViaPageCache(url, text, maxBytes) {
    let pageFetch = null;
    try {
      pageFetch = typeof content !== "undefined" && typeof content.fetch === "function" ? content.fetch : null;
    } catch (_) {}
    if (!pageFetch) return null;
    try {
      const response = await pageFetch(url, {
        cache: "force-cache",
        credentials: "include",
        signal: AbortSignal.timeout(8000)
      });
      if (!response.ok) return null;
      if (text) {
        const body = await response.text();
        if (body.length > maxBytes) return null;
        return { data: body, url: response.url || url };
      }
      const blob = await response.blob();
      if (!blob?.size || blob.size > maxBytes) return null;
      return { data: blob, url: response.url || url };
    } catch (_) {
      return null;
    }
  }

  function sendArchiveXhr(url, text, archiveToken, kind, maxBytes, withCredentials) {
    return new Promise((resolve) => {
      const request = new XMLHttpRequest();
      request.open("GET", url);
      request.responseType = text ? "text" : "blob";
      request.timeout = 12000;
      request.withCredentials = withCredentials;
      if (archiveToken) {
        try {
          request.setRequestHeader("X-MB-Archive-Token", archiveToken);
          request.setRequestHeader("X-MB-Archive-Referer", location.href);
        } catch (_) {}
      }
      if (kind === "image") {
        try {
          request.setRequestHeader("Accept", "image/avif,image/webp,image/png,image/svg+xml,image/*;q=0.8,*/*;q=0.5");
        } catch (_) {}
      }
      request.onprogress = (event) => {
        if (event.loaded > maxBytes) request.abort();
      };
      request.onload = () => {
        if (request.status >= 200 && request.status < 300 && request.response != null) {
          if (!text && request.response.size > maxBytes) {
            resolve(null);
            return;
          }
          resolve({ data: request.response, url: request.responseURL || url });
        } else {
          resolve(null);
        }
      };
      request.onerror = request.ontimeout = request.onabort = () => resolve(null);
      request.send();
    }).catch(() => null);
  }

  async function fetchArchiveResource(url, text, archiveToken = "", kind = "other", maxBytes = 12 * 1024 * 1024) {
    const cached = await fetchArchiveViaPageCache(url, text, maxBytes);
    if (cached) return cached;
    if (!/^https?:/i.test(url)) return null;
    // Firefox MV2 gives content-script XHR access to permitted cross-origin resources;
    // try with credentials + page Referer (via background.js), then without credentials on failure.
    const withCreds = await sendArchiveXhr(url, text, archiveToken, kind, maxBytes, true);
    if (withCreds) return withCreds;
    return sendArchiveXhr(url, text, archiveToken, kind, maxBytes, false);
  }

  function sanitizeSvgMarkup(svgText) {
    if (!svgText || typeof DOMParser !== "function" || typeof XMLSerializer !== "function") return "";
    try {
      const parser = new DOMParser();
      const doc = parser.parseFromString(String(svgText), "image/svg+xml");
      if (!doc || !doc.documentElement || doc.querySelector("parsererror")) return "";
      const root = doc.documentElement;
      if ((root.localName || "").toLowerCase() !== "svg") return "";
      root.querySelectorAll("script, foreignObject, iframe, frame, object, embed, portal, audio, video, meta, base").forEach(el => el.remove());
      for (const el of [root, ...Array.from(root.querySelectorAll("*"))]) {
        const tag = (el.localName || "").toLowerCase();
        if (tag === "style") {
          const css = el.textContent || "";
          if (/(@import|url\s*\(\s*["']?(?!#)|expression\s*\(|javascript:|vbscript:|image-set\s*\()/i.test(css)) {
            el.remove();
            continue;
          }
        }
        for (const attr of Array.from(el.attributes || [])) {
          const name = attr.name.toLowerCase();
          const val = String(attr.value || "").trim();
          if (/^on/.test(name)) {
            el.removeAttribute(attr.name);
            continue;
          }
          if (name === "style" && /(url\s*\(\s*["']?(?!#)|@import|expression\s*\(|javascript:|vbscript:|image-set\s*\()/i.test(val)) {
            el.removeAttribute(attr.name);
            continue;
          }
          if ((name === "href" || name === "xlink:href") && val && !val.startsWith("#")) {
            el.removeAttribute(attr.name);
          }
        }
      }
      return new XMLSerializer().serializeToString(root);
    } catch (_) {
      return "";
    }
  }

  function decodeCssEscapes(raw) {
    return String(raw || "").replace(/\\([0-9a-fA-F]{1,6}\s?|[\s\S])/g, (_, seq) => {
      if (/^[0-9a-fA-F]{1,6}\s?$/.test(seq)) {
        const cp = Number.parseInt(seq.trim(), 16);
        if (cp > 0 && cp <= 0x10ffff) {
          try { return String.fromCodePoint(cp); } catch (_) { return ""; }
        }
        return "";
      }
      return seq;
    });
  }

  function readCssIdent(str, start) {
    let i = start;
    while (i < str.length) {
      const ch = str[i];
      if (ch === "\\" && i + 1 < str.length) {
        i += 2;
        if (/[0-9a-fA-F]/.test(str[i - 1])) {
          let hexCount = 1;
          while (i < str.length && hexCount < 6 && /[0-9a-fA-F]/.test(str[i])) { i++; hexCount++; }
          if (i < str.length && /\s/.test(str[i])) i++;
        }
        continue;
      }
      if (/[a-zA-Z0-9_-]/.test(ch)) {
        i++;
        continue;
      }
      break;
    }
    return { raw: str.slice(start, i), decoded: decodeCssEscapes(str.slice(start, i)), end: i };
  }

  function skipCssWhitespace(str, start) {
    let i = start;
    while (i < str.length) {
      if (/\s/.test(str[i])) { i++; continue; }
      if (str[i] === "/" && str[i + 1] === "*") {
        const close = str.indexOf("*/", i + 2);
        i = close >= 0 ? close + 2 : str.length;
        continue;
      }
      break;
    }
    return i;
  }

  function readCssString(str, start) {
    const quote = str[start];
    let i = start + 1;
    while (i < str.length) {
      if (str[i] === "\\" && i + 1 < str.length) { i += 2; continue; }
      if (str[i] === quote) return { value: str.slice(start + 1, i), end: i + 1 };
      i++;
    }
    return { value: str.slice(start + 1), end: str.length };
  }

  function readBalancedParens(str, openIdx) {
    let depth = 1;
    let i = openIdx + 1;
    while (i < str.length && depth > 0) {
      const ch = str[i];
      if (ch === "/" && str[i + 1] === "*") {
        const close = str.indexOf("*/", i + 2);
        i = close >= 0 ? close + 2 : str.length;
        continue;
      }
      if (ch === '"' || ch === "'") {
        i = readCssString(str, i).end;
        continue;
      }
      if (ch === "\\" && i + 1 < str.length) { i += 2; continue; }
      if (ch === "(") depth++;
      else if (ch === ")") depth--;
      i++;
    }
    return { inner: str.slice(openIdx + 1, depth === 0 ? i - 1 : i), end: i };
  }

  function readUntilSemicolonOutsideStrings(str, start) {
    let i = start;
    let depth = 0;
    while (i < str.length) {
      const ch = str[i];
      if (ch === "/" && str[i + 1] === "*") {
        const close = str.indexOf("*/", i + 2);
        i = close >= 0 ? close + 2 : str.length;
        continue;
      }
      if (ch === '"' || ch === "'") {
        i = readCssString(str, i).end;
        continue;
      }
      if (ch === "(") depth++;
      else if (ch === ")" && depth > 0) depth--;
      else if (ch === ";" && depth === 0) return { text: str.slice(start, i), end: i + 1 };
      i++;
    }
    return { text: str.slice(start), end: str.length };
  }

  function isSensitiveFormField(el) {
    if (!el) return false;
    const tag = (el.localName || el.tagName || "").toLowerCase();
    const inpType = String(el.type || "").toLowerCase();
    if (tag === "input" && ["password", "hidden", "file", "button", "submit", "reset", "image", "email", "tel"].includes(inpType)) {
      return true;
    }
    if (C.revealedPasswordInputs.has(el)) return true;
    const acTokens = String(el.getAttribute?.("autocomplete") || "").toLowerCase().split(/\s+/).filter(Boolean);
    if (acTokens.some(tok => SENSITIVE_AUTOCOMPLETE_RE.test(tok))) return true;
    const meta = [
      el.getAttribute?.("name") || "",
      el.id || "",
      el.getAttribute?.("placeholder") || "",
      el.getAttribute?.("aria-label") || ""
    ].join(" ");
    if (SENSITIVE_FIELD_NAME_RE.test(meta)) return true;
    const val = String(el.value ?? "");
    if (val && (SENSITIVE_VALUE_RE.test(val) || C.redactAgentSecrets(val) !== val)) return true;
    return false;
  }

  function isPrivateOrLoopbackHost(rawHost) {
    const clean = String(rawHost || "").toLowerCase().trim().replace(/^\[|\]$/g, "").replace(/\.+$/, "");
    if (!clean) return true;
    if (clean === "localhost" || clean.endsWith(".localhost") || clean === "0.0.0.0" || clean === "::" || clean === "::1") return true;
    const v4 = clean.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (v4) {
      const [a, b] = [Number(v4[1]), Number(v4[2])];
      if (a === 0 || a === 10 || a === 127 || a >= 224) return true;
      if (a === 100 && b >= 64 && b <= 127) return true;
      if (a === 169 && b === 254) return true;
      if (a === 172 && b >= 16 && b <= 31) return true;
      if (a === 192 && b === 168) return true;
      return false;
    }
    if (clean.includes(":")) {
      const mapped = clean.match(/::ffff:(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})$/);
      if (mapped) return isPrivateOrLoopbackHost(mapped[1]);
      if (/^::ffff:[0-9a-f]{1,4}:[0-9a-f]{1,4}$/.test(clean)) return true;
      if (/^f[cd][0-9a-f]{2}:/.test(clean) || /^fe[89ab][0-9a-f]:/.test(clean) || /^ff[0-9a-f]{2}:/.test(clean)) return true;
    }
    return false;
  }

  function isSafeMediaResponseUrl(respUrl, allowBlob = false) {
    if (!respUrl) return true;
    try {
      const parsed = new URL(respUrl, location.href);
      if (allowBlob && parsed.protocol === "blob:") return true;
      if (!/^https?:$/i.test(parsed.protocol)) return false;
      if (!isPrivateOrLoopbackHost(location.hostname) && isPrivateOrLoopbackHost(parsed.hostname)) {
        return false;
      }
      return true;
    } catch (_) {
      return false;
    }
  }

  function sanitizeTemplateSubtree(fragment) {
    if (!fragment || typeof fragment.querySelectorAll !== "function") return;
    fragment.querySelectorAll("script, iframe, frame, object, embed, portal, base, meta[http-equiv]").forEach(n => n.remove());
    for (const el of fragment.querySelectorAll("*")) {
      for (const attr of Array.from(el.attributes || [])) {
        const name = attr.name.toLowerCase();
        const val = String(attr.value || "").trim();
        if (/^on/.test(name) || ["srcdoc", "ping", "autoplay", "formaction"].includes(name)) {
          el.removeAttribute(attr.name);
        } else if ((name === "href" || name === "xlink:href" || name === "src" || name === "action") &&
                   /^\s*(?:javascript|vbscript|data):/i.test(val)) {
          el.removeAttribute(attr.name);
        }
      }
      if (el.localName === "template" && el.content) {
        sanitizeTemplateSubtree(el.content);
      }
    }
  }

  Object.assign(C, {
    sniffMimeFromBytes,
    resolveBlobMime,
    blobAsDataUrl,
    blobAsTypedDataUrl,
    exportCanvasForArchive,
    captureLoadedImgViaCanvas,
    fetchArchiveViaPageCache,
    sendArchiveXhr,
    fetchArchiveResource,
    sanitizeSvgMarkup,
    decodeCssEscapes,
    readCssIdent,
    skipCssWhitespace,
    readCssString,
    readBalancedParens,
    readUntilSemicolonOutsideStrings,
    isSensitiveFormField,
    isPrivateOrLoopbackHost,
    isSafeMediaResponseUrl,
    sanitizeTemplateSubtree
  });
})();
