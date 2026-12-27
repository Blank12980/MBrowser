"use strict";

(() => {
  const C = globalThis.__mbContent;

  function mediaSource(el) {
    return el.currentSrc || el.src || el.querySelector("source")?.src || "";
  }

  function stopDubVoice(session) {
    if (session.voice) {
      session.voice.stop();
      session.voice.disconnect();
      session.voice = null;
    }
  }

  function applyDubVolume(s, speaking) {
    const level = s.volume * (speaking ? 0.15849 : 1);
    s.applied = level;
    if (s.media.volume !== level) s.media.volume = level;
    s.applied = s.media.volume;
  }

  function removeSubtitleOverlay(s) {
    if (s.subtitleEl && s.subtitleEl.parentNode) s.subtitleEl.parentNode.removeChild(s.subtitleEl);
    s.subtitleEl = null;
  }

  function renderSubtitleOverlay(s, text) {
    if (!text) return;
    let el = s.subtitleEl;
    if (!el || !el.isConnected) {
      el = document.createElement("div");
      el.id = "__mbrowser_live_subtitle";
      Object.assign(el.style, {
        position: "fixed", left: "6%", right: "6%", bottom: "11%", zIndex: "2147483647",
        padding: "8px 14px", borderRadius: "10px", background: "rgba(15, 23, 42, 0.84)",
        color: "#F8FAFC", fontSize: "15px", lineHeight: "1.35", textAlign: "center",
        fontFamily: "system-ui, sans-serif", pointerEvents: "none", boxShadow: "0 4px 16px rgba(0,0,0,0.35)"
      });
      (document.body || document.documentElement).appendChild(el);
      s.subtitleEl = el;
    }
    el.textContent = text;
  }

  function hasCaptureStream(el) {
    return typeof el.mozCaptureStream === "function" || typeof el.captureStream === "function";
  }

  function isHlsOrLiveUrl(url) {
    return /\.m3u8(?:[?#]|$)/i.test(url);
  }

  function stopLiveCapture(s) {
    if (s.liveProcessor) {
      s.liveProcessor.onaudioprocess = null;
      s.liveProcessor.disconnect();
      s.liveProcessor = null;
    }
    if (s.liveSource) {
      s.liveSource.disconnect();
      s.liveSource = null;
    }
  }

  function downsampleMonoToInt16(input, inRate, outRate, phaseState = null) {
    if (!input || input.length === 0 || !Number.isFinite(inRate) || inRate <= 0 || !Number.isFinite(outRate) || outRate <= 0) {
      return new Int16Array(0);
    }
    if (inRate === outRate) {
      const exact = new Int16Array(input.length);
      for (let i = 0; i < input.length; i++) {
        exact[i] = Math.max(-32768, Math.min(32767, Math.round(input[i] * 32768)));
      }
      if (phaseState) phaseState.phase = 0;
      return exact;
    }
    const step = inRate / outRate;
    let pos = phaseState ? (Number(phaseState.phase) || 0) : 0;
    const outList = [];
    while (pos < input.length) {
      const start = Math.max(0, Math.floor(pos));
      const end = Math.min(input.length, Math.max(start + 1, Math.floor(pos + step)));
      let sum = 0;
      let count = 0;
      for (let j = start; j < end; j++) {
        sum += input[j];
        count++;
      }
      const sample = count > 0 ? sum / count : input[Math.min(input.length - 1, start)];
      outList.push(Math.max(-32768, Math.min(32767, Math.round(sample * 32768))));
      pos += step;
    }
    if (phaseState) phaseState.phase = pos - input.length;
    return Int16Array.from(outList);
  }

  function flushLivePcm(s) {
    if (!s.liveSamples || !s.liveSamples.length || !s.loopbackUrl) return;
    const total = s.liveSamples.reduce((acc, a) => acc + a.length, 0);
    if (!total) return;
    const merged = new Int16Array(total);
    let offset = 0;
    for (const part of s.liveSamples) {
      merged.set(part, offset);
      offset += part.length;
    }
    const atMs = s.liveStartMs != null ? s.liveStartMs : Math.round((s.media.currentTime || 0) * 1000);
    s.liveSamples = [];
    s.liveStartMs = null;
    const url = s.loopbackUrl + "/live-pcm?session=" + encodeURIComponent(s.id) + "&at=" + atMs + "&rate=16000";
    fetch(url, {
      method: "POST",
      headers: { "X-MBrowser-Token": s.token, "Content-Type": "application/octet-stream" },
      body: merged.buffer
    }).catch(() => {});
  }

  function startLiveAudioCapture(s) {
    if (s.liveSource || !s.loopbackUrl || !hasCaptureStream(s.media)) return false;
    try {
      const stream = s.media.mozCaptureStream ? s.media.mozCaptureStream() : s.media.captureStream();
      s.liveSource = s.context.createMediaStreamSource(stream);
      s.liveProcessor = s.context.createScriptProcessor(4096, 1, 1);
      s.liveSamples = [];
      s.liveStartMs = null;
      s.liveResampleState = { phase: 0 };
      s.liveProcessor.onaudioprocess = ev => {
        if (C.dubbing !== s || s.media.paused) return;
        const ch = ev.inputBuffer.getChannelData(0);
        const int16 = downsampleMonoToInt16(ch, s.context.sampleRate || 48000, 16000, s.liveResampleState);
        if (!int16.length) return;
        if (s.liveStartMs == null) s.liveStartMs = Math.round((s.media.currentTime || 0) * 1000);
        s.liveSamples.push(int16);
        const collected = s.liveSamples.reduce((acc, a) => acc + a.length, 0);
        if (collected >= 24000) flushLivePcm(s);
      };
      s.liveSource.connect(s.liveProcessor);
      s.liveProcessor.connect(s.context.destination);
      s.streamMode = "live_capture";
      return true;
    } catch (_e) {
      stopLiveCapture(s);
      return false;
    }
  }

  function stopDubbing() {
    const s = C.dubbing;
    if (!s) return;
    flushLivePcm(s);
    C.dubbing = null;
    clearInterval(s.tick);
    s.pending?.abort();
    stopLiveCapture(s);
    removeSubtitleOverlay(s);
    stopDubVoice(s);
    if (s.media.volume === s.applied) applyDubVolume(s, false);
    for (const name of s.events) s.media.removeEventListener(name, s.sync);
    if (s.onSeeked) s.media.removeEventListener("seeked", s.onSeeked);
    document.removeEventListener("click", s.unlock, true);
    document.removeEventListener("keydown", s.unlock, true);
    document.removeEventListener("touchstart", s.unlock, true);
    s.context.close().catch(() => { s.failed = true; });
    if (s.resume && s.media.isConnected && mediaSource(s.media) === s.url) {
      s.media.play().catch(() => { s.resume = false; });
    }
  }

  function syncDubbing(s) {
    if (C.dubbing !== s) return;
    const el = s.media;
    if (!el.isConnected || mediaSource(el) !== s.url || Date.now() > s.expires) {
      stopDubbing();
      return;
    }
    if (el.volume !== s.applied) {
      s.volume = el.volume;
      s.gain.gain.value = s.volume;
      applyDubVolume(s, !!s.voice);
    }
    const now = el.currentTime;
    if (s.streamMode !== "live_capture" && !s.eof && now >= s.until && !el.paused && !el.ended) {
      s.resume = true;
      el.pause();
    }
    const clip = s.clips.find(c => now >= c.at && now < c.end);
    const silent = el.paused || el.ended || el.muted || el.seeking || el.readyState < 3 || !clip;
    if (silent) {
      stopDubVoice(s);
      applyDubVolume(s, false);
      return;
    }
    const rate = el.playbackRate;
    const drift = s.voice ? Math.abs(s.anchor + (s.context.currentTime - s.started) * s.rate - now) : Infinity;
    if (s.voice && s.voice.buffer === clip.audio && s.rate === rate && drift < 0.12) return;
    stopDubVoice(s);
    if (s.context.state !== "running") {
      applyDubVolume(s, false);
      return;
    }
    s.voice = s.context.createBufferSource();
    s.voice.buffer = clip.audio;
    s.voice.playbackRate.value = rate;
    s.voice.connect(s.gain);
    s.rate = rate;
    s.started = s.context.currentTime;
    s.anchor = now;
    s.voice.start(0, now - clip.at);
    applyDubVolume(s, true);
  }

  function startDubbing(msg) {
    const all = Array.from(document.querySelectorAll("audio,video"));
    const el = msg.url ? (C.selectedMedia?.isConnected && mediaSource(C.selectedMedia) === msg.url
      ? C.selectedMedia : all.find(m => mediaSource(m) === msg.url)) : all.find(m => !m.paused) || all[0];
    if (!el || el.mediaKeys || !/^(https?:|blob:)/i.test(mediaSource(el))) return { error: "no_media" };
    stopDubbing();
    const context = new AudioContext();
    const gain = context.createGain();
    gain.gain.value = el.volume;
    gain.connect(context.destination);
    const srcUrl = mediaSource(el);
    const s = {
      id: msg.session, url: srcUrl, media: el, context, gain, volume: el.volume,
      loopbackUrl: msg.loopbackUrl || "", token: msg.token || "", streamMode: "range",
      clips: [], since: el.currentTime, until: el.currentTime, expires: Date.now() + 15000, resume: !el.paused,
      applied: el.volume, events: ["pause", "playing", "ratechange", "volumechange", "seeking", "seeked", "waiting", "ended"]
    };
    C.dubbing = s;
    // Gecko can defer AudioContext activation until a trusted gesture inside this document.
    s.unlock = () => {
      if (s.context.state !== "running") s.context.resume().then(() => syncDubbing(s)).catch(() => { s.failed = true; });
    };
    document.addEventListener("click", s.unlock, true);
    document.addEventListener("keydown", s.unlock, true);
    document.addEventListener("touchstart", s.unlock, true);
    s.sync = () => syncDubbing(s);
    s.onSeeked = () => {
      if (C.dubbing !== s) return;
      s.liveStartMs = null;
      if (s.liveResampleState) s.liveResampleState.phase = 0;
    };
    for (const name of s.events) el.addEventListener(name, s.sync);
    el.addEventListener("seeked", s.onSeeked);
    const useLiveCapture = !!(s.loopbackUrl && hasCaptureStream(el) && (isHlsOrLiveUrl(srcUrl) || msg.liveCapture));
    if (useLiveCapture && startLiveAudioCapture(s)) {
      if (el.paused) el.play().catch(() => {});
    } else if (!msg.transcribeOnly) {
      el.pause();
    }
    s.tick = setInterval(s.sync, 60);
    s.unlock();
    return { documentId: C.documentId, time: el.currentTime, title: el.title || document.title, streamMode: s.streamMode };
  }

  async function deliverMediaBytes(s, bytesOrBlob, total, reqId) {
    if (s.loopbackUrl && reqId) {
      const body = bytesOrBlob instanceof Uint8Array ? bytesOrBlob : new Uint8Array(await bytesOrBlob.arrayBuffer());
      const url = s.loopbackUrl + "/upload?session=" + encodeURIComponent(s.id) + "&req=" + encodeURIComponent(reqId);
      const resp = await fetch(url, {
        method: "POST",
        headers: { "X-MBrowser-Token": s.token, "Content-Type": "application/octet-stream" },
        body
      });
      if (!resp.ok) return { error: "upload" };
      return { total, uploaded: true, size: body.length };
    }
    const blob = bytesOrBlob instanceof Blob ? bytesOrBlob : new Blob([bytesOrBlob]);
    return { total, data: (await C.blobAsDataUrl(blob)).split(",")[1] };
  }

  async function readBoundedResponseBytes(response, maxBytes) {
    if (response.body && typeof response.body.getReader === "function") {
      const reader = response.body.getReader();
      const chunks = [];
      let total = 0;
      try {
        while (true) {
          const part = await reader.read();
          if (part.done) break;
          if (!part.value || !part.value.byteLength) continue;
          total += part.value.byteLength;
          if (total > maxBytes) {
            await reader.cancel().catch(() => {});
            return null;
          }
          chunks.push(part.value);
        }
      } finally {
        reader.releaseLock?.();
      }
      if (!total) return null;
      const out = new Uint8Array(total);
      let off = 0;
      for (const c of chunks) {
        out.set(c, off);
        off += c.byteLength;
      }
      return out;
    }
    const wholeBlob = await response.blob();
    if (!wholeBlob || !wholeBlob.size || wholeBlob.size > maxBytes) return null;
    return wholeBlob;
  }

  // Read only the selected element. Never accept an arbitrary fetch URL from a range request.
  function readMediaRange(s, start, size, reqId) {
    if (!Number.isSafeInteger(start) || start < 0 || !Number.isInteger(size) || size < 1 || size > 524288) {
      return Promise.resolve({ error: "range" });
    }
    const run = async () => {
      if (C.dubbing !== s) return { error: "expired" };
      if (s.whole) {
        if (start >= s.whole.size) return { error: "range" };
        return await deliverMediaBytes(s, s.whole.slice(start, start + size), s.whole.size, reqId);
      }
      const ctrl = new AbortController();
      s.pending = ctrl;
      const timeout = setTimeout(() => ctrl.abort(), 12000);
      try {
        const response = await fetch(s.url, {
          headers: { Range: "bytes=" + start + "-" + (start + size - 1) },
          credentials: "same-origin", signal: ctrl.signal
        });
        if (!C.isSafeMediaResponseUrl(response.url, true)) {
          return { error: "blocked_redirect" };
        }
        const rawLength = response.headers.get("Content-Length");
        const length = rawLength != null && rawLength !== "" ? Number(rawLength) : NaN;
        const range = /^bytes (\d+)-(\d+)\/(\d+)$/i.exec(response.headers.get("Content-Range") || "");
        const full = response.status === 200 && start === 0 && length > 0 && length <= 16 * 1024 * 1024;
        if (s.url.startsWith("blob:") && response.status === 200 && start === 0 && !Number.isFinite(length)) {
          const capped = await readBoundedResponseBytes(response, 16 * 1024 * 1024);
          if (!capped || s !== C.dubbing) return { error: "range" };
          const wholeBlob = capped instanceof Blob ? capped : new Blob([capped]);
          if (!wholeBlob.size || wholeBlob.size > 16 * 1024 * 1024) return { error: "range" };
          s.whole = wholeBlob;
          return await deliverMediaBytes(s, wholeBlob.slice(0, size), wholeBlob.size, reqId);
        }
        if (!full && (response.status !== 206 || !range || +range[1] !== start || +range[2] >= start + size ||
            +range[2] < start || +range[3] <= +range[2])) {
          if (C.dubbing === s && s.loopbackUrl && hasCaptureStream(s.media) && startLiveAudioCapture(s)) {
            return { liveCapture: true };
          }
          return { error: "unseekable" };
        }
        const expected = full ? length : +range[2] - start + 1;
        const reader = response.body.getReader();
        const bytes = new Uint8Array(expected);
        let n = 0;
        while (true) {
          const part = await reader.read();
          if (part.done) break;
          if (n + part.value.length > expected) return { error: "range" };
          bytes.set(part.value, n);
          n += part.value.length;
        }
        if (n !== expected || s !== C.dubbing) return { error: "range" };
        if (full) s.whole = new Blob([bytes]);
        const slice = full && bytes.length > size ? bytes.slice(0, size) : bytes;
        return await deliverMediaBytes(s, slice, full ? length : +range[3], reqId);
      } catch (err) {
        if (C.dubbing === s && s.url.startsWith("blob:") && s.loopbackUrl && hasCaptureStream(s.media) && startLiveAudioCapture(s)) {
          return { liveCapture: true };
        }
        throw err;
      } finally {
        clearTimeout(timeout);
        ctrl.abort();
        if (s.pending === ctrl) s.pending = null;
      }
    };
    const next = (s.readQueue || Promise.resolve()).then(run, run);
    s.readQueue = next.then(() => undefined, () => undefined);
    return next;
  }

  async function decodeDubCueBuffer(s, item) {
    if (item.cueId && s.loopbackUrl) {
      const url = s.loopbackUrl + "/cue?session=" + encodeURIComponent(s.id) + "&id=" + encodeURIComponent(item.cueId);
      const resp = await fetch(url, { headers: { "X-MBrowser-Token": s.token } });
      if (!resp.ok) return null;
      const buf = await resp.arrayBuffer();
      const samples = Math.floor(buf.byteLength / 2);
      if (samples <= 0) return null;
      const view = new DataView(buf);
      const audio = s.context.createBuffer(1, samples, 16000);
      const track = audio.getChannelData(0);
      for (let i = 0; i < samples; i++) track[i] = view.getInt16(i * 2, true) / 32768;
      return audio;
    }
    const raw = atob(item.data || "");
    const samples = Math.floor(raw.length / 2);
    if (samples <= 0) return null;
    const audio = s.context.createBuffer(1, samples, 16000);
    const track = audio.getChannelData(0);
    for (let i = 0; i < samples; i++) {
      const value = raw.charCodeAt(i * 2) | raw.charCodeAt(i * 2 + 1) << 8;
      track[i] = (value << 16 >> 16) / 32768;
    }
    return audio;
  }

  async function dubbingCommand(msg) {
    if (msg.action === "start") return startDubbing(msg);
    const s = C.dubbing;
    if (!s || s.id !== msg.session || s.failed || mediaSource(s.media) !== s.url) return { error: "expired" };
    s.expires = Date.now() + 15000;
    if (msg.action === "stop") {
      flushLivePcm(s);
      stopDubbing();
      return { ok: true };
    }
    if (msg.action === "subtitle") {
      renderSubtitleOverlay(s, msg.text || "");
      return { ok: true };
    }
    if (msg.action === "read") return await readMediaRange(s, msg.offset, msg.size, msg.req || "");
    if (msg.action === "reset") {
      stopDubVoice(s);
      s.clips = [];
      s.since = s.media.currentTime;
      s.eof = false;
      s.until = s.media.currentTime;
      syncDubbing(s);
    }
    if (msg.action === "push") {
      const now = s.media.currentTime;
      s.since = Math.max(s.since, now - 20);
      s.clips = s.clips.filter(c => c.end >= s.since);
      for (const item of msg.clips) {
        const audio = await decodeDubCueBuffer(s, item);
        if (C.dubbing !== s || s.failed) return { error: "expired" };
        if (audio) {
          const at = item.at / 1000;
          s.clips.push({ at, end: at + audio.duration, audio });
        }
      }
      if (C.dubbing !== s || s.failed) return { error: "expired" };
      s.until = msg.until / 1000;
      s.eof = msg.eof;
      if (s.resume && (now < s.until || s.eof)) {
        s.resume = false;
        s.media.play().catch(() => { s.resume = false; });
      }
      syncDubbing(s);
    }
    return {
      time: s.media.currentTime, since: s.since, ended: s.media.ended,
      paused: s.media.paused, audio: s.context.state, streamMode: s.streamMode
    };
  }

  function isAllowedMediaContentType(rawMime) {
    const mime = String(rawMime || "").split(";", 1)[0].trim().toLowerCase();
    if (!mime) return true;
    return mime.startsWith("audio/") || mime.startsWith("video/") ||
      mime === "application/octet-stream" || mime === "binary/octet-stream" || mime === "application/ogg";
  }

  async function fetchMediaBase64(url) {
    const MAX_MEDIA_BYTES = 25 * 1024 * 1024;
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 15000);
    try {
      const parsed = new URL(url, location.href);
      if (!/^https?:$/i.test(parsed.protocol)) {
        return { ok: false, error: C.extTr("Unsupported audio URL scheme", "Неподдерживаемая схема URL аудио") };
      }
      if (!C.isPrivateOrLoopbackHost(location.hostname) && C.isPrivateOrLoopbackHost(parsed.hostname)) {
        return { ok: false, error: C.extTr("Blocked private media URL", "Заблокирован локальный URL аудио") };
      }
      const resp = await fetch(parsed.href, { credentials: "same-origin", signal: ctrl.signal });
      if (!resp.ok) return { ok: false, error: `HTTP ${resp.status}` };
      if (!C.isSafeMediaResponseUrl(resp.url, false)) {
        return { ok: false, error: C.extTr("Blocked media redirect target", "Заблокировано перенаправление аудио") };
      }
      const contentType = resp.headers?.get?.("content-type") || "";
      if (!isAllowedMediaContentType(contentType)) {
        return { ok: false, error: C.extTr("Unsupported audio content type", "Неподдерживаемый тип содержимого аудио") };
      }
      const declaredLen = Number(resp.headers?.get?.("content-length") || "0");
      if (Number.isFinite(declaredLen) && declaredLen > MAX_MEDIA_BYTES) {
        return { ok: false, error: C.extTr("Audio size exceeds the 25 MB limit", "Размер аудио превышает лимит 25 МБ") };
      }
      let blob;
      if (resp.body && typeof resp.body.getReader === "function") {
        const capped = await readBoundedResponseBytes(resp, MAX_MEDIA_BYTES);
        if (capped === null) {
          return { ok: false, error: C.extTr("Audio size exceeds the 25 MB limit", "Размер аудио превышает лимит 25 МБ") };
        }
        blob = capped instanceof Blob ? capped : new Blob([capped], { type: contentType || "audio/mpeg" });
      } else {
        blob = await resp.blob();
        if (!blob || !blob.size || blob.size > MAX_MEDIA_BYTES) {
          return { ok: false, error: C.extTr("Audio size exceeds the 25 MB limit", "Размер аудио превышает лимит 25 МБ") };
        }
      }
      const dataUrl = await C.blobAsDataUrl(blob);
      const comma = dataUrl.indexOf(",");
      if (comma < 0) return { ok: false, error: C.extTr("Failed to read audio", "Не удалось прочитать аудио") };
      return { ok: true, base64: dataUrl.slice(comma + 1), mimeType: blob.type || "audio/mpeg" };
    } catch (e) {
      return { ok: false, error: String(e?.message || e || "fetch error") };
    } finally {
      clearTimeout(timer);
      ctrl.abort();
    }
  }

  Object.assign(C, {
    mediaSource,
    stopDubVoice,
    applyDubVolume,
    removeSubtitleOverlay,
    renderSubtitleOverlay,
    hasCaptureStream,
    isHlsOrLiveUrl,
    stopLiveCapture,
    downsampleMonoToInt16,
    flushLivePcm,
    startLiveAudioCapture,
    stopDubbing,
    syncDubbing,
    startDubbing,
    deliverMediaBytes,
    readBoundedResponseBytes,
    readMediaRange,
    decodeDubCueBuffer,
    dubbingCommand,
    isAllowedMediaContentType,
    fetchMediaBase64
  });
})();
