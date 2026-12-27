use serde::{Deserialize, Serialize};

fn default_true_bool() -> bool {
    true
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct FingerprintPolicy {
    pub custom_user_agent: String,
    pub accept_language: String,
    pub send_client_hints: bool,
    pub canvas_noise: bool,
    pub audio_context_noise: bool,
    pub webgl_spoof: bool,
    pub webgl_vendor: String,
    pub webrtc_policy: String,
    pub hardware_concurrency: u32,
    pub device_memory_gb: u32,
    pub referrer_policy: String,
    pub send_dnt: bool,
    pub send_gpc: bool,
    pub block_third_party_cookies: bool,
    pub timezone_override: String,
    pub screen_width_override: u32,
    pub screen_height_override: u32,
    pub device_pixel_ratio_override: f64,
    pub spoof_fonts: bool,
    pub platform_override: String,
    #[serde(default = "default_true_bool")]
    pub spoof_webgl2: bool,
    #[serde(default = "default_true_bool")]
    pub spoof_canvas_readback: bool,
    pub desktop_mode: bool,
    pub block_clipboard_read: bool,
}

fn js_string_literal(value: &str) -> String {
    serde_json::to_string(value)
        .unwrap_or_else(|_| "\"\"".to_string())
        .replace('\u{2028}', "\\u2028")
        .replace('\u{2029}', "\\u2029")
}

fn timezone_offset_minutes(tz: &str) -> i32 {
    match tz.trim() {
        "UTC" | "Etc/UTC" | "GMT" | "Europe/London" => 0,
        "Europe/Berlin" | "Europe/Paris" => -60,
        "Europe/Kyiv" | "Europe/Helsinki" => -120,
        "Europe/Moscow" | "Europe/Istanbul" => -180,
        "Asia/Dubai" => -240,
        "Asia/Tokyo" | "Asia/Seoul" => -540,
        "Asia/Shanghai" | "Asia/Singapore" => -480,
        "America/New_York" => 300,
        "America/Chicago" => 360,
        "America/Los_Angeles" => 480,
        _ => 0,
    }
}

/// Generates hardened anti-fingerprinting JS injected into GeckoView before document scripts execute.
pub fn build_anti_fingerprint_script(policy: &FingerprintPolicy, is_incognito: bool) -> String {
    build_anti_fingerprint_script_with_dnt(policy, is_incognito, None)
}

/// Variant that allows a declarative plugin `do_not_track` override without arbitrary JS execution.
pub fn build_anti_fingerprint_script_with_dnt(
    policy: &FingerprintPolicy,
    is_incognito: bool,
    dnt_override: Option<&str>,
) -> String {
    let hw = if is_incognito {
        4
    } else if policy.hardware_concurrency > 0 {
        policy.hardware_concurrency.clamp(2, 16)
    } else {
        0
    };
    let mem = if is_incognito {
        4
    } else if policy.device_memory_gb > 0 {
        policy.device_memory_gb.clamp(2, 32)
    } else {
        0
    };
    let default_vendor = if policy.webgl_vendor.trim().is_empty() {
        "Generic GPU"
    } else {
        policy.webgl_vendor.trim()
    };
    let default_renderer = if policy.webgl_vendor.trim().is_empty() {
        "Generic Renderer"
    } else {
        policy.webgl_vendor.trim()
    };
    let vendor = js_string_literal(default_vendor);
    let renderer = js_string_literal(default_renderer);
    let lang_raw = policy
        .accept_language
        .split(',')
        .next()
        .unwrap_or("")
        .split(';')
        .next()
        .unwrap_or("")
        .trim();
    let lang = js_string_literal(lang_raw);
    let ua_raw = if policy.desktop_mode {
        String::new()
    } else {
        policy.custom_user_agent.clone()
    };
    let ua = js_string_literal(&ua_raw);
    let platform_raw = if !policy.platform_override.trim().is_empty() {
        policy.platform_override.trim().to_string()
    } else if policy.desktop_mode {
        "Win32".into()
    } else {
        String::new()
    };
    let platform = js_string_literal(&platform_raw);
    let tz_raw = if !policy.timezone_override.trim().is_empty() {
        policy.timezone_override.trim().to_string()
    } else if is_incognito {
        "UTC".into()
    } else {
        String::new()
    };
    let tz = js_string_literal(&tz_raw);
    let tz_offset = timezone_offset_minutes(&tz_raw);
    let sw = policy.screen_width_override;
    let sh = policy.screen_height_override;
    let dpr = if policy.device_pixel_ratio_override.is_finite()
        && policy.device_pixel_ratio_override > 0.0
    {
        policy.device_pixel_ratio_override
    } else {
        0.0
    };
    let canvas = policy.canvas_noise || is_incognito;
    let canvas_readback = canvas && policy.spoof_canvas_readback;
    let audio = policy.audio_context_noise || is_incognito;
    let webgl = policy.webgl_spoof || is_incognito;
    let webgl2 = webgl && policy.spoof_webgl2;
    let spoof_fonts = policy.spoof_fonts || is_incognito;
    let disable_webrtc = policy.webrtc_policy == "disable_non_proxied" || is_incognito;
    let block_clipboard = policy.block_clipboard_read;
    let harden_surfaces = is_incognito || canvas || webgl;
    let dnt = match dnt_override {
        Some("1") => "'1'",
        Some("0") => "'0'",
        Some("unspecified") => "'unspecified'",
        _ if policy.send_dnt || is_incognito => "'1'",
        _ => "null",
    };
    let gpc = policy.send_gpc || is_incognito;

    format!(
        r#"(function() {{
  'use strict';
  try {{
    Object.defineProperty(navigator, 'webdriver', {{ get: () => false }});
    if ({hw} > 0) {{
      Object.defineProperty(navigator, 'hardwareConcurrency', {{ get: () => {hw} }});
    }}
    if ({mem} > 0) {{
      Object.defineProperty(navigator, 'deviceMemory', {{ get: () => {mem} }});
    }}
    if ({lang}) {{
      Object.defineProperty(navigator, 'language', {{ get: () => {lang} }});
      Object.defineProperty(navigator, 'languages', {{ get: () => [{lang}] }});
    }}
    Object.defineProperty(navigator, 'doNotTrack', {{ get: () => {dnt} }});
    Object.defineProperty(navigator, 'globalPrivacyControl', {{ get: () => {gpc} }});
    if ({ua}) {{
      Object.defineProperty(navigator, 'userAgent', {{ get: () => {ua} }});
    }}
    if ({platform}) {{
      Object.defineProperty(navigator, 'platform', {{ get: () => {platform} }});
    }}
    if ({harden_surfaces}) {{
      Object.defineProperty(navigator, 'plugins', {{ get: () => [] }});
      if ('getBattery' in navigator) {{
        navigator.getBattery = () => Promise.reject(new DOMException('Disabled', 'NotAllowedError'));
      }}
    }}
  }} catch (e) {{}}
  if ({canvas}) {{
    try {{
      const cloneCanvasWithNoise = (canvasEl) => {{
        const w = canvasEl.width | 0;
        const h = canvasEl.height | 0;
        if (w <= 0 || h <= 0) return canvasEl;
        const copy = document.createElement('canvas');
        copy.width = w;
        copy.height = h;
        const ctx = copy.getContext && copy.getContext('2d');
        if (!ctx) return canvasEl;
        ctx.drawImage(canvasEl, 0, 0);
        try {{
          const img = ctx.getImageData(0, 0, 1, 1);
          if (img && img.data && img.data.length >= 4) {{
            img.data[0] = img.data[0] ^ 1;
            ctx.putImageData(img, 0, 0);
          }}
        }} catch (_) {{}}
        return copy;
      }};
      const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
      HTMLCanvasElement.prototype.toDataURL = function() {{
        return origToDataURL.apply(cloneCanvasWithNoise(this), arguments);
      }};
      if ({canvas_readback}) {{
        const origToBlob = HTMLCanvasElement.prototype.toBlob;
        if (origToBlob) {{
          HTMLCanvasElement.prototype.toBlob = function() {{
            return origToBlob.apply(cloneCanvasWithNoise(this), arguments);
          }};
        }}
        const origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
        if (origGetImageData) {{
          CanvasRenderingContext2D.prototype.getImageData = function(sx, sy, sw, sh) {{
            const img = origGetImageData.apply(this, arguments);
            if (img && img.data && img.data.length >= 4 && (sx | 0) <= 0 && (sy | 0) <= 0) {{
              img.data[0] = img.data[0] ^ 1;
            }}
            return img;
          }};
        }}
      }}
    }} catch (e) {{}}
  }}
  if ({audio}) {{
    try {{
      const noisedBuffers = new WeakSet();
      const applyAudioNoise = (buf, data) => {{
        if (!data || data.length === 0 || noisedBuffers.has(buf)) return;
        noisedBuffers.add(buf);
        data[0] = data[0] + 1e-7;
      }};
      const origGetChannelData = AudioBuffer.prototype.getChannelData;
      AudioBuffer.prototype.getChannelData = function() {{
        const data = origGetChannelData.apply(this, arguments);
        applyAudioNoise(this, data);
        return data;
      }};
      const origCopyFromChannel = AudioBuffer.prototype.copyFromChannel;
      if (origCopyFromChannel) {{
        AudioBuffer.prototype.copyFromChannel = function(dest, channelNumber, startInChannel) {{
          origCopyFromChannel.apply(this, arguments);
          if (dest && dest.length > 0 && (!startInChannel || startInChannel === 0)) {{
            dest[0] = dest[0] + 1e-7;
          }}
        }};
      }}
    }} catch (e) {{}}
  }}
  if ({webgl}) {{
    try {{
      const patchWebGl = (proto) => {{
        if (!proto || !proto.getParameter) return;
        const orig = proto.getParameter;
        proto.getParameter = function(p) {{
          if (p === 37445 || p === 7936) return {vendor};
          if (p === 37446 || p === 7937) return {renderer};
          return orig.apply(this, arguments);
        }};
      }};
      patchWebGl(WebGLRenderingContext.prototype);
      if ({webgl2} && typeof WebGL2RenderingContext !== 'undefined') {{
        patchWebGl(WebGL2RenderingContext.prototype);
      }}
    }} catch (e) {{}}
  }}
  if ({tz}) {{
    try {{
      const origDateTimeFormat = Intl.DateTimeFormat;
      const origResolved = origDateTimeFormat.prototype.resolvedOptions;
      const explicitTimeZones = new WeakMap();
      const computeOffsetMinutes = (date) => {{
        try {{
          const fmt = new origDateTimeFormat('en-US', {{
            timeZone: {tz},
            year: 'numeric', month: '2-digit', day: '2-digit',
            hour: '2-digit', minute: '2-digit', second: '2-digit',
            hour12: false
          }});
          const parts = fmt.formatToParts(date);
          const pick = (type) => Number((parts.find((p) => p.type === type) || {{}}).value || 0);
          const h = pick('hour') % 24;
          const asUtc = Date.UTC(pick('year'), pick('month') - 1, pick('day'), h, pick('minute'), pick('second'));
          return Math.round((date.getTime() - asUtc) / 60000);
        }} catch (_) {{
          return {tz_offset};
        }}
      }};
      Intl.DateTimeFormat = function(locales, options) {{
        const hasExplicit = options && typeof options.timeZone === 'string' && options.timeZone.trim() !== '';
        const merged = hasExplicit ? options : Object.assign({{}}, options || {{}}, {{ timeZone: {tz} }});
        const inst = new origDateTimeFormat(locales, merged);
        explicitTimeZones.set(inst, Boolean(hasExplicit));
        return inst;
      }};
      Intl.DateTimeFormat.prototype = origDateTimeFormat.prototype;
      Intl.DateTimeFormat.supportedLocalesOf = origDateTimeFormat.supportedLocalesOf.bind(origDateTimeFormat);
      origDateTimeFormat.prototype.resolvedOptions = function() {{
        const opts = origResolved.apply(this, arguments);
        if (!explicitTimeZones.get(this)) {{
          opts.timeZone = {tz};
        }}
        return opts;
      }};
      Date.prototype.getTimezoneOffset = function() {{ return computeOffsetMinutes(this); }};
      const origToString = Date.prototype.toString;
      const origToTimeString = Date.prototype.toTimeString;
      Date.prototype.toTimeString = function() {{
        try {{
          return new origDateTimeFormat('en-US', {{
            timeZone: {tz}, hour: '2-digit', minute: '2-digit', second: '2-digit',
            timeZoneName: 'short', hour12: false
          }}).format(this);
        }} catch (_) {{
          return origToTimeString.apply(this, arguments);
        }}
      }};
      Date.prototype.toString = function() {{
        try {{
          return new origDateTimeFormat('en-US', {{
            timeZone: {tz}, weekday: 'short', year: 'numeric', month: 'short', day: '2-digit',
            hour: '2-digit', minute: '2-digit', second: '2-digit',
            timeZoneName: 'short', hour12: false
          }}).format(this);
        }} catch (_) {{
          return origToString.apply(this, arguments);
        }}
      }};
    }} catch (e) {{}}
  }}
  if ({sw} > 0 && {sh} > 0) {{
    try {{
      Object.defineProperty(screen, 'width', {{ get: () => {sw} }});
      Object.defineProperty(screen, 'height', {{ get: () => {sh} }});
      Object.defineProperty(screen, 'availWidth', {{ get: () => {sw} }});
      Object.defineProperty(screen, 'availHeight', {{ get: () => {sh} }});
    }} catch (e) {{}}
  }}
  if ({dpr} > 0) {{
    try {{
      Object.defineProperty(window, 'devicePixelRatio', {{ get: () => {dpr} }});
    }} catch (e) {{}}
  }}
  if ({spoof_fonts}) {{
    try {{
      if (document.fonts && document.fonts.check) {{
        const allowed = /(?:^|[,\s"''])(sans-serif|serif|monospace|system-ui|roboto|arial|times|courier)(?:$|[,\s"''])/i;
        const origCheck = document.fonts.check.bind(document.fonts);
        document.fonts.check = function(font) {{
          return allowed.test(String(font || '')) ? origCheck.apply(document.fonts, arguments) : false;
        }};
      }}
    }} catch (e) {{}}
  }}
  if ({block_clipboard}) {{
    try {{
      if (navigator.clipboard) {{
        navigator.clipboard.readText = () => Promise.reject(new DOMException('Clipboard read blocked', 'NotAllowedError'));
        if (navigator.clipboard.read) {{
          navigator.clipboard.read = () => Promise.reject(new DOMException('Clipboard read blocked', 'NotAllowedError'));
        }}
      }}
    }} catch (e) {{}}
  }}
  if ({disable_webrtc}) {{
    try {{
      window.RTCPeerConnection = function() {{
        throw new DOMException('WebRTC blocked by MBrowser Privacy Shield', 'SecurityError');
      }};
      window.webkitRTCPeerConnection = window.RTCPeerConnection;
    }} catch (e) {{}}
  }}
}})();"#,
        hw = hw,
        mem = mem,
        lang = lang,
        dnt = dnt,
        gpc = gpc,
        ua = ua,
        platform = platform,
        harden_surfaces = harden_surfaces,
        canvas = canvas,
        canvas_readback = canvas_readback,
        audio = audio,
        webgl = webgl,
        webgl2 = webgl2,
        vendor = vendor,
        renderer = renderer,
        tz = tz,
        tz_offset = tz_offset,
        sw = sw,
        sh = sh,
        dpr = dpr,
        spoof_fonts = spoof_fonts,
        block_clipboard = block_clipboard,
        disable_webrtc = disable_webrtc,
    )
}
