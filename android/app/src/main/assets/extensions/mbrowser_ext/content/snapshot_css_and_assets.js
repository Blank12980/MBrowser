"use strict";

(() => {
  const C = globalThis.__mbContent;

  function encodeBytesToBase64(bytes) {
    let binary = "";
    for (let i = 0; i < bytes.length; i += 0x8000) {
      binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    }
    return btoa(binary);
  }

  function utf8BytesFromString(str) {
    const encoded = encodeURIComponent(str);
    const out = [];
    for (let i = 0; i < encoded.length; i++) {
      if (encoded[i] === "%" && i + 2 < encoded.length) {
        out.push(Number.parseInt(encoded.slice(i + 1, i + 3), 16));
        i += 2;
      } else {
        out.push(encoded.charCodeAt(i));
      }
    }
    return new Uint8Array(out);
  }

  function decodePercentBytes(payload) {
    try {
      return utf8BytesFromString(decodeURIComponent(payload));
    } catch (_) {
      const out = [];
      for (let i = 0; i < payload.length; i++) {
        if (payload[i] === "%" && i + 2 < payload.length) {
          const hex = payload.slice(i + 1, i + 3);
          if (/^[0-9a-fA-F]{2}$/.test(hex)) {
            out.push(Number.parseInt(hex, 16));
            i += 2;
            continue;
          }
        }
        for (const b of utf8BytesFromString(payload[i])) out.push(b);
      }
      return new Uint8Array(out);
    }
  }

  function dataUrlToBase64(dataUrl) {
    if (!dataUrl || !dataUrl.startsWith("data:")) return "";
    const comma = dataUrl.indexOf(",");
    if (comma <= 0) return "";
    const meta = dataUrl.slice(5, comma);
    const mime = meta.split(";", 1)[0].trim().toLowerCase();
    // Validate image/* MIME BEFORE checking ;base64 so data:text/html;base64,... is rejected.
    if (!/^image\//i.test(mime)) return "";
    const payload = dataUrl.slice(comma + 1);
    const isBase64 = /;base64$/i.test(meta);
    if (mime === "image/svg+xml") {
      let svgText = "";
      try {
        if (isBase64) {
          const bin = atob(payload.trim());
          if (typeof TextDecoder === "function") {
            const u8 = new Uint8Array(bin.length);
            for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
            svgText = new TextDecoder("utf-8", { fatal: false }).decode(u8);
          } else {
            svgText = decodeURIComponent(escape(bin));
          }
        } else {
          try {
            svgText = decodeURIComponent(payload);
          } catch (_) {
            svgText = payload;
          }
        }
      } catch (_) {
        return "";
      }
      const safeSvg = C.sanitizeSvgMarkup(svgText);
      if (!safeSvg) return "";
      const rawBytes = utf8BytesFromString(safeSvg);
      return rawBytes.length ? encodeBytesToBase64(rawBytes) : "";
    }
    if (isBase64) return payload.trim();
    const bytes = decodePercentBytes(payload);
    return bytes.length ? encodeBytesToBase64(bytes) : "";
  }

  function estimateBase64Bytes(b64) {
    if (!b64) return 0;
    const len = b64.length;
    const pad = b64.endsWith("==") ? 2 : (b64.endsWith("=") ? 1 : 0);
    return Math.max(0, Math.floor((len * 3) / 4) - pad);
  }

  async function blobToRawBase64(blob) {
    const dataUrl = await C.blobAsDataUrl(blob);
    const comma = dataUrl.indexOf(",");
    return comma >= 0 ? dataUrl.slice(comma + 1) : "";
  }

  async function sanitizeBlobIfSvg(blob, mime) {
    if (mime !== "image/svg+xml" || !blob) return blob;
    try {
      const text = await blob.text();
      const safe = C.sanitizeSvgMarkup(text);
      if (!safe) return null;
      return new Blob([safe], { type: "image/svg+xml" });
    } catch (_) {
      return null;
    }
  }

  function resolveSnapshotResource(value, base) {
    try {
      const url = new URL(value, base);
      return ["http:", "https:", "data:", "blob:"].includes(url.protocol) ? url.href : "";
    } catch (_) {
      return "";
    }
  }

  function createSnapshotSession({ includeAssets, extractImagesSeparately, archiveToken, docReferrerPolicy }) {
    const IMAGE_MAX_SINGLE = 12 * 1024 * 1024;
    const IMAGE_BUDGET = extractImagesSeparately ? 64 * 1024 * 1024 : 44 * 1024 * 1024;
    const MAX_IMAGES = 350;
    const MAX_PENDING_ASSETS = 350;
    const CSS_ASSET_MAX_SINGLE = 6 * 1024 * 1024;
    const CSS_BUDGET = 12 * 1024 * 1024;
    const MAX_CSS_ASSETS = 150;

    const assets = new Map();
    const extractedImages = [];
    const extractedByUrl = new Map();
    const pendingAssets = [];
    const pendingByKey = new Map();
    const styles = new Map();
    const rewrittenStyles = new Map();
    const highQueue = [];
    const lowQueue = [];
    const deadline = Date.now() + 45000;
    let active = 0;
    let reservedImageSlots = 0;
    let reservedCssSlots = 0;
    let imageBytes = 0;
    let cssBytes = 0;
    let skipped = 0;

    function nextRequest() {
      while (active < 8 && (highQueue.length || lowQueue.length)) {
        const item = highQueue.length ? highQueue.shift() : lowQueue.shift();
        const { url, text, kind, maxBytes, resolve } = item;
        if (Date.now() >= deadline) {
          resolve(null);
          continue;
        }
        active++;
        C.fetchArchiveResource(url, text, archiveToken, kind, maxBytes).then(resolve).finally(() => {
          active--;
          nextRequest();
        });
      }
    }

    function loadResource(url, text, kind = "other", priority = "low", maxBytes = CSS_ASSET_MAX_SINGLE) {
      return new Promise(resolve => {
        const entry = { url, text, kind, maxBytes, resolve };
        if (priority === "high") highQueue.push(entry);
        else lowQueue.push(entry);
        nextRequest();
      });
    }

    function reserveImageSlot() {
      if (reservedImageSlots >= MAX_IMAGES) {
        skipped++;
        return false;
      }
      reservedImageSlots++;
      return true;
    }

    function registerPendingImage(url, referrerPolicy) {
      if (!/^https?:/i.test(url)) return "";
      const key = `${url}::${referrerPolicy || ""}`;
      if (pendingByKey.has(key)) return pendingByKey.get(key);
      if (pendingAssets.length >= MAX_PENDING_ASSETS) {
        skipped++;
        return "";
      }
      const token = `mb-pending-asset://img_${pendingAssets.length}/`;
      pendingByKey.set(key, token);
      pendingAssets.push({
        token,
        url,
        referrerPolicy: referrerPolicy || docReferrerPolicy || "",
        kind: "image"
      });
      return token;
    }

    function storeInlineOrSeparateDataUrl(key, dataUrl, asSeparateImage) {
      if (!dataUrl || !dataUrl.startsWith("data:")) return "";
      const b64 = dataUrlToBase64(dataUrl);
      if (!b64) return "";
      const estBytes = estimateBase64Bytes(b64);
      if (estBytes > IMAGE_MAX_SINGLE || imageBytes + estBytes > IMAGE_BUDGET) {
        skipped++;
        return "";
      }
      if (!asSeparateImage || !extractImagesSeparately) {
        imageBytes += estBytes;
        return dataUrl;
      }
      if (extractedByUrl.has(key)) return extractedByUrl.get(key);
      if (!reserveImageSlot()) return "";
      imageBytes += estBytes;
      const name = `img_${extractedImages.length}`;
      extractedImages.push({ filename: name, data: b64 });
      const path = `assets/${name}.asset`;
      extractedByUrl.set(key, Promise.resolve(path));
      return path;
    }

    async function inlineAsset(value, base, asSeparateImage = false, expectedKind = "other") {
      const url = resolveSnapshotResource(value, base);
      if (!url || !includeAssets) return "";
      if (asSeparateImage && extractImagesSeparately) {
        if (extractedByUrl.has(url)) return extractedByUrl.get(url);
        // Reserve the image slot atomically BEFORE any await to prevent MAX_IMAGES TOCTOU overflow.
        if (!reserveImageSlot()) return "";
        const promise = (async () => {
          let b64 = "";
          let byteCount = 0;
          if (url.startsWith("data:")) {
            b64 = dataUrlToBase64(url);
            byteCount = estimateBase64Bytes(b64);
            if (!b64 || byteCount > IMAGE_MAX_SINGLE || imageBytes + byteCount > IMAGE_BUDGET) {
              skipped++;
              return "";
            }
            imageBytes += byteCount;
          } else {
            const response = await loadResource(url, false, "image", "high", IMAGE_MAX_SINGLE);
            let blob = response?.data;
            const mime = await C.resolveBlobMime(blob, url, "image");
            if (!blob?.size || !mime) return "";
            blob = await sanitizeBlobIfSvg(blob, mime);
            if (!blob?.size || imageBytes + blob.size > IMAGE_BUDGET) {
              skipped++;
              return "";
            }
            imageBytes += blob.size;
            b64 = await blobToRawBase64(blob);
          }
          if (!b64) return "";
          const name = `img_${extractedImages.length}`;
          extractedImages.push({ filename: name, data: b64 });
          return `assets/${name}.asset`;
        })();
        extractedByUrl.set(url, promise);
        return promise;
      }
      const isImageKind = expectedKind === "image";
      if (url.startsWith("data:")) {
        if (isImageKind) {
          const b64 = dataUrlToBase64(url);
          const est = estimateBase64Bytes(b64);
          if (!b64 || est > IMAGE_MAX_SINGLE || imageBytes + est > IMAGE_BUDGET) {
            skipped++;
            return "";
          }
          imageBytes += est;
          const mime = url.slice(5, url.indexOf(",")).split(";", 1)[0].trim().toLowerCase();
          return `data:${mime};base64,${b64}`;
        }
        const est = url.length;
        if (est > CSS_ASSET_MAX_SINGLE || cssBytes + est > CSS_BUDGET) {
          skipped++;
          return "";
        }
        cssBytes += est;
        return url;
      }
      const cacheKey = `${isImageKind ? "img" : "res"}:${url}`;
      if (!assets.has(cacheKey)) {
        if (isImageKind) {
          if (!reserveImageSlot()) return "";
        } else {
          if (reservedCssSlots >= MAX_CSS_ASSETS) {
            skipped++;
            return "";
          }
          reservedCssSlots++;
        }
        assets.set(cacheKey, (async () => {
          const maxSingle = isImageKind ? IMAGE_MAX_SINGLE : CSS_ASSET_MAX_SINGLE;
          const response = await loadResource(url, false, isImageKind ? "image" : "other", isImageKind ? "high" : "low", maxSingle);
          let blob = response?.data;
          const mime = await C.resolveBlobMime(blob, url, isImageKind ? "image" : "other");
          if (!blob?.size || !mime) {
            if (!isImageKind) skipped++;
            return "";
          }
          blob = await sanitizeBlobIfSvg(blob, mime);
          if (!blob?.size) {
            if (!isImageKind) skipped++;
            return "";
          }
          if (isImageKind) {
            if (imageBytes + blob.size > IMAGE_BUDGET) return "";
            imageBytes += blob.size;
          } else {
            if (cssBytes + blob.size > CSS_BUDGET) {
              skipped++;
              return "";
            }
            cssBytes += blob.size;
          }
          return C.blobAsTypedDataUrl(blob, mime);
        })());
      }
      return assets.get(cacheKey);
    }

    async function inlineImageElement(srcEl, value, asSeparateImage) {
      const url = resolveSnapshotResource(value, document.baseURI);
      if (!url || !includeAssets) return "";
      const inlineResult = await inlineAsset(url, document.baseURI, asSeparateImage, "image");
      if (inlineResult) return inlineResult;
      const canvasDataUrl = C.captureLoadedImgViaCanvas(srcEl);
      if (canvasDataUrl) {
        return storeInlineOrSeparateDataUrl(`canvas-img:${url}`, canvasDataUrl, asSeparateImage);
      }
      const pendingToken = registerPendingImage(url, srcEl?.referrerPolicy || "");
      if (pendingToken) return pendingToken;
      if (!url.startsWith("data:")) skipped++;
      return "";
    }

    function loadStyle(url) {
      if (!styles.has(url)) {
        if (styles.size >= 60) return Promise.resolve(null);
        styles.set(url, loadResource(url, true, "other", "low", CSS_ASSET_MAX_SINGLE).then(response => {
          if (!response) skipped++;
          return response;
        }));
      }
      return styles.get(url);
    }

    async function parseImportConditions(rawConditions, base, ancestors) {
      let rest = String(rawConditions || "").trim();
      let layer;
      let supports;
      while (rest) {
        const ident = C.readCssIdent(rest, 0);
        const kw = ident.decoded.toLowerCase();
        if (kw === "layer") {
          const afterKw = C.skipCssWhitespace(rest, ident.end);
          if (rest[afterKw] === "(") {
            const grp = C.readBalancedParens(rest, afterKw);
            layer = grp.inner.trim();
            rest = rest.slice(grp.end).trim();
            continue;
          }
          layer = "";
          rest = rest.slice(afterKw).trim();
          continue;
        }
        if (kw === "supports") {
          const afterKw = C.skipCssWhitespace(rest, ident.end);
          if (rest[afterKw] === "(") {
            const grp = C.readBalancedParens(rest, afterKw);
            supports = await rewriteCss(grp.inner.trim(), base, ancestors);
            rest = rest.slice(grp.end).trim();
            continue;
          }
        }
        break;
      }
      const media = rest ? await rewriteCss(rest, base, ancestors) : "";
      return { layer, supports, media };
    }

    async function rewriteCss(css, base, ancestors = []) {
      const src = String(css || "");
      const parts = [];
      let i = 0;
      while (i < src.length) {
        const ch = src[i];
        // Preserve CSS comments verbatim so commented @import/url() cannot break out or fetch.
        if (ch === "/" && src[i + 1] === "*") {
          const close = src.indexOf("*/", i + 2);
          const end = close >= 0 ? close + 2 : src.length;
          parts.push({ type: "raw", value: src.slice(i, end) });
          i = end;
          continue;
        }
        if (ch === '"' || ch === "'") {
          const end = C.readCssString(src, i).end;
          parts.push({ type: "raw", value: src.slice(i, end) });
          i = end;
          continue;
        }
        if (ch === "@") {
          const ident = C.readCssIdent(src, i + 1);
          if (ident.decoded.toLowerCase() === "import") {
            let pos = C.skipCssWhitespace(src, ident.end);
            let rawUrl = "";
            if (src[pos] === '"' || src[pos] === "'") {
              const s = C.readCssString(src, pos);
              rawUrl = C.decodeCssEscapes(s.value);
              pos = s.end;
            } else {
              const fnIdent = C.readCssIdent(src, pos);
              if (fnIdent.decoded.toLowerCase() === "url") {
                const openIdx = C.skipCssWhitespace(src, fnIdent.end);
                if (src[openIdx] === "(") {
                  const grp = C.readBalancedParens(src, openIdx);
                  const inner = grp.inner.trim();
                  if ((inner.startsWith('"') && inner.endsWith('"')) || (inner.startsWith("'") && inner.endsWith("'"))) {
                    rawUrl = C.decodeCssEscapes(inner.slice(1, -1));
                  } else {
                    rawUrl = C.decodeCssEscapes(inner);
                  }
                  pos = grp.end;
                }
              }
            }
            const tail = C.readUntilSemicolonOutsideStrings(src, pos);
            parts.push({ type: "import", url: resolveSnapshotResource(rawUrl, base), conditions: tail.text });
            i = tail.end;
            continue;
          }
          parts.push({ type: "raw", value: src.slice(i, ident.end) });
          i = ident.end;
          continue;
        }
        if (/[a-zA-Z_\\-]/.test(ch)) {
          const ident = C.readCssIdent(src, i);
          const kw = ident.decoded.toLowerCase();
          if (kw === "url" && src[ident.end] === "(") {
            const grp = C.readBalancedParens(src, ident.end);
            const inner = grp.inner.trim();
            let value = inner;
            if ((inner.startsWith('"') && inner.endsWith('"')) || (inner.startsWith("'") && inner.endsWith("'"))) {
              value = inner.slice(1, -1);
            }
            value = C.decodeCssEscapes(value).trim();
            parts.push(value.startsWith("#") ? { type: "raw", value: src.slice(i, grp.end) } : { type: "url", value });
            i = grp.end;
            continue;
          }
          if ((kw === "image-set" || kw === "-webkit-image-set") && src[ident.end] === "(") {
            const grp = C.readBalancedParens(src, ident.end);
            parts.push({ type: "image-set", fn: ident.raw, inner: grp.inner });
            i = grp.end;
            continue;
          }
          parts.push({ type: "raw", value: ident.raw });
          i = ident.end;
          continue;
        }
        parts.push({ type: "raw", value: ch });
        i++;
      }

      const resolved = await Promise.all(parts.map(async (part) => {
        if (part.type === "raw") return part.value;
        if (part.type === "url") {
          const data = part.value ? await inlineAsset(part.value, base) : "";
          const safeData = data.replace(/\\/g, "\\\\").replace(/"/g, "%22").replace(/[\r\n]/g, "");
          return `url("${safeData}")`;
        }
        if (part.type === "image-set") {
          let innerOut = "";
          let p = 0;
          const s = part.inner;
          while (p < s.length) {
            if (s[p] === '"' || s[p] === "'") {
              const strTok = C.readCssString(s, p);
              const val = C.decodeCssEscapes(strTok.value).trim();
              const data = val && !val.startsWith("#") ? await inlineAsset(val, base) : val;
              const safeData = data.replace(/\\/g, "\\\\").replace(/"/g, "%22").replace(/[\r\n]/g, "");
              innerOut += `"${safeData}"`;
              p = strTok.end;
              continue;
            }
            if (/[a-zA-Z_\\-]/.test(s[p])) {
              const id = C.readCssIdent(s, p);
              if (id.decoded.toLowerCase() === "url" && s[id.end] === "(") {
                const grp = C.readBalancedParens(s, id.end);
                innerOut += await rewriteCss(s.slice(p, grp.end), base, ancestors);
                p = grp.end;
                continue;
              }
              innerOut += id.raw;
              p = id.end;
              continue;
            }
            innerOut += s[p++];
          }
          return `${part.fn}(${innerOut})`;
        }
        const { url, conditions } = part;
        if (!url || ancestors.length >= 5 || ancestors.includes(url)) return "";
        let rulePromise = rewrittenStyles.get(url);
        if (!rulePromise) {
          rulePromise = (async () => {
            const loaded = await loadStyle(url);
            if (!loaded) return "";
            return await rewriteCss(loaded.data, loaded.url, [...ancestors, url]);
          })();
          rewrittenStyles.set(url, rulePromise);
        }
        const rule = await rulePromise;
        if (!rule) return "";
        const { layer, supports, media } = await parseImportConditions(conditions, base, ancestors);
        let result = media ? `@media ${media} { ${rule} }` : rule;
        if (supports) result = `@supports (${supports}) { ${result} }`;
        if (layer !== undefined) result = `@layer ${layer} { ${result} }`;
        return result;
      }));
      return resolved.join("");
    }

    return {
      IMAGE_BUDGET,
      extractedImages,
      pendingAssets,
      getSkipped: () => skipped,
      getImageBytes: () => imageBytes,
      storeInlineOrSeparateDataUrl,
      inlineImageElement,
      loadStyle,
      rewriteCss
    };
  }

  Object.assign(C, { createSnapshotSession });
})();
