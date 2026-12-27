package app.mbrowser.engine.ocr

import android.graphics.Bitmap
import android.util.Base64
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.NetworkAddressPolicy
import app.mbrowser.engine.ProxyHttpExecutor
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import kotlin.math.roundToInt

/**
 * Integrates Xiaomi-OCR-0 (https://github.com/xiaomi-research/Xiaomi-OCR-0, 0.8B Qwen3.5 VLM)
 * via OpenAI-compatible /v1/chat/completions (vLLM, SGLang, Ollama /v1, or any compatible endpoint),
 * with optional fallback to MBrowser's active Vision AI model.
 */
class XiaomiOcrEngine {
    data class EndpointConfig(
        val baseUrl: String,
        val modelName: String,
        val apiKey: String = "",
        val proxy: Proxy = Proxy.NO_PROXY,
        val proxyCredentials: HttpProxyCredentials? = null,
        val hasExplicitProxy: Boolean = false,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    suspend fun recognize(
        bitmap: Bitmap,
        endpoint: EndpointConfig,
        markdownMode: Boolean = false,
    ): Result<OcrResult> = withContext(Dispatchers.IO) {
        runCatching {
            val started = System.currentTimeMillis()
            val dataUrl = encodeBitmapForVlm(bitmap)
            val prompt = buildRecognitionPrompt(markdownMode)
            val payload = buildChatPayload(endpoint, prompt, dataUrl)
            val rawResponse = postChatCompletions(endpoint, payload)
            val content = extractAssistantContent(rawResponse)
            val duration = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            if (markdownMode) buildMarkdownResult(content, duration) else parseStructuredBoxesOrText(content, duration)
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun buildRecognitionPrompt(markdownMode: Boolean): String =
        if (markdownMode) {
            "Extract all information from the main body of the document image and represent it in markdown format, " +
                "ignoring headers and footers. Tables should be expressed in OTSL format, formulas in the document " +
                "should be represented using LATEX format, and the parsing should be organized according to the reading order."
        } else {
            """Extract all text lines visible in the image with normalized coordinates in 0..1000. Return ONLY JSON array: [{"text":"...","box":[ymin,xmin,ymax,xmax]}]. Keep exact reading order and original language."""
        }

    private fun buildChatPayload(endpoint: EndpointConfig, prompt: String, dataUrl: String): JsonObject =
        buildJsonObject {
            put("model", endpoint.modelName.ifBlank { "xiaomi-ocr-0" })
            put("temperature", 0.0)
            put("max_tokens", MAX_VLM_TOKENS)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", prompt)
                        })
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject { put("url", dataUrl) })
                        })
                    })
                })
            })
        }

    internal fun validateEndpointUrl(rawBaseUrl: String): String {
        val cleanBase = rawBaseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(cleanBase).parseServerAuthority() }.getOrNull()
        val scheme = uri?.scheme?.lowercase(java.util.Locale.ROOT).orEmpty()
        val host = uri?.host?.let(NetworkAddressPolicy::normalizeHost).orEmpty()
        check((scheme == "https" || scheme == "http") && host.isNotEmpty()) {
            mlStr(R.string.ml_ocr_xiaomi_url, "Enter a valid Xiaomi-OCR-0 server URL (vLLM / Ollama)")
        }
        if (scheme == "http") {
            val isLoopback = host == "localhost" ||
                NetworkAddressPolicy.parseIpLiteralOrNull(host)?.isLoopbackAddress == true ||
                runCatching {
                    val addrs = InetAddress.getAllByName(host)
                    addrs.isNotEmpty() && addrs.all(InetAddress::isLoopbackAddress)
                }.getOrDefault(false)
            check(isLoopback) {
                mlStr(R.string.ml_ocr_xiaomi_https, "Xiaomi-OCR-0 requires HTTPS for remote servers")
            }
        }
        return if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"
    }

    private fun postChatCompletions(endpoint: EndpointConfig, payload: JsonObject): String {
        val url = validateEndpointUrl(endpoint.baseUrl)
        val headers = linkedMapOf("Content-Type" to "application/json")
        if (endpoint.apiKey.isNotBlank()) {
            headers["Authorization"] = "Bearer ${endpoint.apiKey.trim()}"
        }
        headers.putAll(endpoint.extraHeaders)
        return ProxyHttpExecutor.postStream(
            url = url,
            headers = headers,
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8),
            proxy = endpoint.proxy,
            proxyCredentials = endpoint.proxyCredentials,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
        ).use { resp ->
            val body = readBoundedResponse(resp.bodyStream)
            check(resp.statusCode in HTTP_SUCCESS_RANGE) {
                "Xiaomi-OCR-0 HTTP ${resp.statusCode}: ${body.take(ERROR_PREVIEW_CHARS)}"
            }
            body
        }
    }

    private fun readBoundedResponse(stream: java.io.InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_BUF_BYTES)
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            check(out.size() + read <= MAX_RESPONSE_BYTES) {
                mlStr(R.string.ml_ocr_xiaomi_resp_large, "Xiaomi-OCR-0 response exceeds 4 MB limit")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun buildMarkdownResult(content: String, duration: Long): OcrResult {
        val plainLines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return OcrResult(
            engine = OcrEngineKind.XIAOMI_OCR_0,
            lines = synthesizeLinesFromText(plainLines),
            fullText = content.trim(),
            markdown = content.trim(),
            durationMs = duration,
        )
    }

    fun extractAssistantContent(rawJson: String): String {
        val root = runCatching { Json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return ""
        val choices = root["choices"] as? JsonArray ?: return ""
        val msg = (choices.firstOrNull() as? JsonObject)?.get("message") as? JsonObject ?: return ""
        return when (val content = msg["content"]) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.mapNotNull { part ->
                ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }.joinToString("\n")
            else -> ""
        }
    }

    fun parseStructuredBoxesOrText(content: String, durationMs: Long): OcrResult {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start >= 0 && end > start) {
            val parsed = parseStructuredJsonArray(content.substring(start, end + 1))
            if (!parsed.isNullOrEmpty()) {
                return OcrResult(
                    engine = OcrEngineKind.XIAOMI_OCR_0,
                    lines = parsed,
                    fullText = parsed.joinToString("\n") { it.text },
                    durationMs = durationMs,
                )
            }
        }
        val plain = content.trim()
        val lines = synthesizeLinesFromText(plain.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList())
        return OcrResult(
            engine = OcrEngineKind.XIAOMI_OCR_0,
            lines = lines,
            fullText = plain,
            durationMs = durationMs,
        )
    }

    private fun parseStructuredJsonArray(jsonArraySlice: String): List<OcrLine>? =
        runCatching {
            val arr = Json.parseToJsonElement(jsonArraySlice).jsonArray
            val lines = mutableListOf<OcrLine>()
            arr.forEachIndexed { index, element ->
                parseStructuredEntry(element, index, arr.size)?.let { lines.add(it) }
            }
            lines
        }.getOrNull()

    private fun parseStructuredEntry(element: kotlinx.serialization.json.JsonElement, index: Int, total: Int): OcrLine? {
        val obj = element as? JsonObject ?: return null
        val text = (obj["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) return null
        val box = obj["box"] as? JsonArray
        val rect = if (box != null && box.size >= BOX_COORDS_COUNT) {
            val a = (box[0] as? JsonPrimitive)?.doubleOrNull?.toFloat() ?: 0f
            val b = (box[1] as? JsonPrimitive)?.doubleOrNull?.toFloat() ?: 0f
            val c = (box[2] as? JsonPrimitive)?.doubleOrNull?.toFloat() ?: 0f
            val d = (box[BOX_COORDS_COUNT - 1] as? JsonPrimitive)?.doubleOrNull?.toFloat() ?: 0f
            val scale = if (maxOf(a, b, c, d) > NORMALIZED_OVERFLOW_THRESHOLD) VLM_COORD_SCALE else 1f
            // Support [ymin, xmin, ymax, xmax] (Qwen/Xiaomi-OCR)
            NormalizedRect(left = b / scale, top = a / scale, right = d / scale, bottom = c / scale).clamped()
        } else {
            val y0 = (index.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, FALLBACK_MAX_Y)
            NormalizedRect(DEFAULT_LEFT_INSET, y0, DEFAULT_RIGHT_INSET, (y0 + FALLBACK_LINE_HEIGHT).coerceAtMost(1f))
        }
        return buildLineWithProportionalWords(text, rect)
    }

    private fun encodeBitmapForVlm(bitmap: Bitmap): String {
        val maxSide = 1600
        val longSide = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longSide > maxSide) {
            val s = maxSide.toFloat() / longSide.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * s).roundToInt().coerceAtLeast(1),
                (bitmap.height * s).roundToInt().coerceAtLeast(1),
                true,
            )
        } else bitmap
        val out = ByteArrayOutputStream()
        try {
            check(scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_ENCODE_QUALITY, out)) {
                mlStr(R.string.ml_ocr_img_prep, "Failed to prepare image")
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    companion object {
        private const val STREAM_BUF_BYTES = 8192
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val MAX_VLM_TOKENS = 4096
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 90_000
        private const val ERROR_PREVIEW_CHARS = 180
        private val HTTP_SUCCESS_RANGE = 200..299
        private const val BOX_COORDS_COUNT = 4
        private const val NORMALIZED_OVERFLOW_THRESHOLD = 1.5f
        private const val VLM_COORD_SCALE = 1000f
        private const val FALLBACK_MAX_Y = 0.96f
        private const val FALLBACK_LINE_HEIGHT = 0.035f
        private const val JPEG_ENCODE_QUALITY = 88
        private const val SYNTH_SPAN_RATIO = 0.90f
        private const val SYNTH_MAX_LINE_HEIGHT = 0.045f
        private const val SYNTH_MAX_BOTTOM = 0.99f
        private const val DEFAULT_LEFT_INSET = 0.05f
        private const val DEFAULT_RIGHT_INSET = 0.95f

        fun synthesizeLinesFromText(rawLines: List<String>): List<OcrLine> {
            val total = rawLines.size.coerceAtLeast(1)
            return rawLines.mapIndexed { idx, text ->
                val top = (idx.toFloat() / total) * 0.92f + 0.04f
                val bottom = (top + (SYNTH_SPAN_RATIO / total).coerceAtMost(SYNTH_MAX_LINE_HEIGHT))
                    .coerceAtMost(SYNTH_MAX_BOTTOM)
                buildLineWithProportionalWords(
                    text,
                    NormalizedRect(DEFAULT_LEFT_INSET, top, DEFAULT_RIGHT_INSET, bottom),
                )
            }
        }

        fun buildLineWithProportionalWords(text: String, lineRect: NormalizedRect): OcrLine {
            val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) {
                return OcrLine(text, lineRect, emptyList())
            }
            val totalChars = tokens.sumOf { it.length }.coerceAtLeast(1)
            val gapWeight = 0.6f
            val totalWeight = totalChars.toFloat() + (tokens.size - 1).coerceAtLeast(0) * gapWeight
            var cursor = lineRect.left
            val width = lineRect.width.coerceAtLeast(0.001f)
            val words = tokens.mapIndexed { idx, token ->
                val wFrac = token.length.toFloat() / totalWeight
                val wSpan = width * wFrac
                val left = cursor
                val right = if (idx == tokens.lastIndex) lineRect.right else (left + wSpan).coerceAtMost(lineRect.right)
                cursor = (right + width * (gapWeight / totalWeight)).coerceAtMost(lineRect.right)
                OcrWord(token, NormalizedRect(left, lineRect.top, right, lineRect.bottom).clamped())
            }
            return OcrLine(text, lineRect, words)
        }
    }
}
