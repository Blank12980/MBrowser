package app.mbrowser.engine.ocr

import android.graphics.Bitmap
import android.util.Base64
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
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
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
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
        }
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

    private fun postChatCompletions(endpoint: EndpointConfig, payload: JsonObject): String {
        val cleanBase = endpoint.baseUrl.trim().trimEnd('/')
        check(cleanBase.startsWith("http://", true) || cleanBase.startsWith("https://", true)) {
            mlStr(R.string.ml_ocr_xiaomi_url, "Enter a valid Xiaomi-OCR-0 server URL (vLLM / Ollama)")
        }
        val url = if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"
        val conn = (URL(url).openConnection(endpoint.proxy) as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            if (endpoint.apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${endpoint.apiKey.trim()}")
            }
        }
        return try {
            conn.outputStream.bufferedWriter().use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in HTTP_SUCCESS_RANGE) conn.inputStream else conn.errorStream
            val body = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(STREAM_BUF_BYTES)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    check(out.size() + read <= MAX_RESPONSE_BYTES) {
                        mlStr(R.string.ml_ocr_xiaomi_url, "Xiaomi-OCR-0 response exceeds 4 MB limit")
                    }
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
            check(code in HTTP_SUCCESS_RANGE) { "Xiaomi-OCR-0 HTTP $code: ${body.take(ERROR_PREVIEW_CHARS)}" }
            body
        } finally {
            conn.disconnect()
        }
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
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_ENCODE_QUALITY, out)
        if (scaled !== bitmap) scaled.recycle()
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
