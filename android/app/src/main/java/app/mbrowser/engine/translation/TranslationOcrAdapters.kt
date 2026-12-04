package app.mbrowser.engine.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.readBounded
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal suspend fun mlKitOcr(bitmap: Bitmap, language: String): List<OcrLine> {
    val recognizer = when (language.substringBefore('-')) {
        "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        "ko" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        "ru" -> error("Для кириллицы выберите PaddleOCR или Tesseract")
        else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    try {
        return recognizer.process(InputImage.fromBitmap(bitmap, 0)).await().textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val rect = line.boundingBox ?: return@mapNotNull null
                OcrLine(
                    line.text,
                    NormalizedRect(rect.left.toFloat() / bitmap.width, rect.top.toFloat() / bitmap.height,
                        rect.right.toFloat() / bitmap.width, rect.bottom.toFloat() / bitmap.height).clamped(),
                    emptyList(),
                )
            }
        }
    } finally {
        recognizer.close()
    }
}

internal suspend fun paddleVlOcr(bitmap: Bitmap, baseUrl: String, proxy: Proxy): List<OcrLine> {
    check(baseUrl.isNotBlank()) { "Укажите URL сервера PaddleOCR-VL" }
    val endpoint = baseUrl.trimEnd('/').let { if (it.endsWith("/layout-parsing")) it else "$it/layout-parsing" }
    val url = URL(endpoint)
    check(url.protocol in setOf("http", "https")) { "Нужен HTTP(S) URL PaddleOCR-VL" }
    val bytes = ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) { "Не удалось подготовить изображение" }
        it.toByteArray()
    }
    val address = url.openConnection(proxy) as HttpURLConnection
    try {
        address.instanceFollowRedirects = false
        address.requestMethod = "POST"
        address.doOutput = true
        address.connectTimeout = 10_000
        address.readTimeout = 45_000
        address.setRequestProperty("Content-Type", "application/json")
        val request = JSONObject().put("file", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
            .put("fileType", 1).toString().encodeToByteArray()
        address.setFixedLengthStreamingMode(request.size)
        address.outputStream.use { it.write(request) }
        check(address.responseCode in 200..299) { "PaddleOCR-VL вернул HTTP ${address.responseCode}" }
        val payload = address.inputStream.use { stream ->
            JSONObject(stream.readBounded(16 * 1024 * 1024).decodeToString())
        }
        val page = payload.getJSONObject("result").getJSONArray("layoutParsingResults").getJSONObject(0)
        val blocks = page.getJSONObject("prunedResult").getJSONArray("parsing_res_list")
        currentCoroutineContext().ensureActive()
        return buildList {
            for (i in 0 until blocks.length()) {
                val block = blocks.getJSONObject(i)
                if (block.optString("block_label") in setOf("image", "chart", "formula", "seal")) continue
                val text = block.optString("block_content").trim().takeIf(String::isNotEmpty) ?: continue
                val rect = block.optJSONArray("block_bbox") ?: continue
                if (rect.length() != 4) continue
                val bounds = NormalizedRect(
                    rect.getDouble(0).toFloat() / bitmap.width, rect.getDouble(1).toFloat() / bitmap.height,
                    rect.getDouble(2).toFloat() / bitmap.width, rect.getDouble(3).toFloat() / bitmap.height,
                ).clamped()
                if (bounds.width > 0 && bounds.height > 0) add(OcrLine(text, bounds, emptyList()))
            }
        }
    } finally {
        address.disconnect()
    }
}

internal enum class ComicDetectionKind { BUBBLE, DIALOGUE, FREE_TEXT }

internal data class ComicDetection(val bounds: NormalizedRect, val kind: ComicDetectionKind, val score: Float)

internal suspend fun detectComicRegions(bitmap: Bitmap, directory: File): List<ComicDetection> =
    OfflineMlRuntimePool.withComicDetector(directory) { session ->
        val env = OrtEnvironment.getEnvironment()
        val imageKey = session.inputNames.first { !it.contains("size") }
        val shape = (session.inputInfo.getValue(imageKey).info as TensorInfo).shape
        val height = shape[2].toInt().takeIf { it > 0 } ?: 640
        val width = shape[3].toInt().takeIf { it > 0 } ?: 640
        val tensor = imageTensor(bitmap, width, height) { p -> p / 255f }
        tensor.use {
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(1, 1)), longArrayOf(1, 2)).use { target ->
                val feeds = session.inputNames.associateWith { if (it == imageKey) tensor else target }
                session.run(feeds).use { outputs ->
                    val logits = outputs.get("logits").orElse(null) as? OnnxTensor
                    if (logits != null) {
                        val boxes = (outputs.get("pred_boxes").orElseThrow() as OnnxTensor).floatBuffer
                        val scores = logits.floatBuffer
                        val classes = (logits.info as TensorInfo).shape.last().toInt()
                        List(boxes.remaining() / 4) { i ->
                            val label = (0 until minOf(classes, ComicDetectionKind.entries.size)).maxBy { scores[i * classes + it] }
                            val logit = scores[i * classes + label]
                            if (logit < .20f) null else {
                                val x = boxes[i * 4]
                                val y = boxes[i * 4 + 1]
                                val w = boxes[i * 4 + 2] / 2
                                val h = boxes[i * 4 + 3] / 2
                                ComicDetection(NormalizedRect(x - w, y - h, x + w, y + h).clamped(),
                                    ComicDetectionKind.entries[label], (1f / (1f + kotlin.math.exp(-logit))))
                            }
                        }.filterNotNull()
                    } else {
                        val boxes = (outputs.get("boxes").orElseThrow() as OnnxTensor).floatBuffer
                        val labels = (outputs.get("labels").orElseThrow() as OnnxTensor).longBuffer
                        val scores = (outputs.get("scores").orElseThrow() as OnnxTensor).floatBuffer
                        List(scores.remaining()) { i ->
                            if (labels[i] !in 0L..2L || scores[i] < .55f) null else {
                                ComicDetection(NormalizedRect(boxes[i * 4], boxes[i * 4 + 1], boxes[i * 4 + 2], boxes[i * 4 + 3]).clamped(),
                                    ComicDetectionKind.entries[labels[i].toInt()], scores[i])
                            }
                        }.filterNotNull()
                    }.filter { it.bounds.width > .002f && it.bounds.height > .002f }.sortedByDescending { it.score }.take(100)
                }
            }
        }
    }

internal suspend fun mangaOcr(bitmap: Bitmap, boxes: List<NormalizedRect>, directory: File): List<OcrLine> {
    if (boxes.isEmpty()) return emptyList()
    val env = OrtEnvironment.getEnvironment()
    return OfflineMlRuntimePool.withMangaOcr(directory) { bundle ->
        buildList {
            for (box in boxes) {
                currentCoroutineContext().ensureActive()
                val text = mangaText(
                    bitmap = bitmap,
                    box = box,
                    encoder = bundle.encoder,
                    decoder = bundle.decoder,
                    env = env,
                    vocab = bundle.vocab,
                    start = bundle.start,
                    end = bundle.end,
                )
                if (text.isNotBlank()) add(OcrLine(text, box, emptyList()))
            }
        }
    }
}

private suspend fun mangaText(
    bitmap: Bitmap,
    box: NormalizedRect,
    encoder: OrtSession,
    decoder: OrtSession,
    env: OrtEnvironment,
    vocab: List<String>,
    start: Int,
    end: Int,
): String {
    val crop = cropImage(bitmap, box)
    try {
        return imageTensor(crop, 224, 224, mono = true) { pixel -> pixel / 127.5f - 1f }.use { tensor ->
            encoder.run(mapOf(encoder.inputNames.first() to tensor)).use { encoded ->
                val hidden = encoded.get(0) as OnnxTensor
                val ids = mutableListOf(start.toLong())
                val max = 160
                for (step in 0 until max) {
                    currentCoroutineContext().ensureActive()
                    val next = OnnxTensor.createTensor(env, LongBuffer.wrap(ids.toLongArray()), longArrayOf(1, ids.size.toLong())).use { input ->
                        decoder.run(mapOf("input_ids" to input, "encoder_hidden_states" to hidden)).use { output ->
                            val logits = (output.get("logits").orElseThrow() as OnnxTensor).floatBuffer
                            val offset = logits.remaining() - vocab.size
                            (0 until vocab.size).maxBy { logits[offset + it] }
                        }
                    }
                    if (next == end) break
                    ids += next.toLong()
                    val generated = ids.drop(1).map { it.toInt() }
                    if (hasRepetitionLoop(generated)) break
                }
                val generated = trimRepetitionLoop(ids.drop(1).map { it.toInt() })
                decodeMangaTokens(generated.mapNotNull { vocab.getOrNull(it) })
            }
        }
    } finally {
        if (crop !== bitmap) crop.recycle()
    }
}

private fun decodeMangaTokens(tokens: List<String>): String {
    val out = StringBuilder()
    var prevWasAsciiAlnum = false
    for (raw in tokens) {
        if (raw == "[UNK]" || raw == "[CLS]" || raw == "[SEP]" || raw == "[PAD]" || raw == "<unk>") continue
        val isSubword = raw.startsWith("##")
        val piece = if (isSubword) raw.removePrefix("##") else raw
        if (piece.isEmpty()) continue
        val firstAscii = piece.first().code in 0x20..0x7E && piece.first().isLetterOrDigit()
        if (!isSubword && prevWasAsciiAlnum && firstAscii) {
            out.append(' ')
        }
        out.append(piece)
        val last = piece.last()
        prevWasAsciiAlnum = last.code in 0x20..0x7E && last.isLetterOrDigit()
    }
    return out.toString().replace(Regex("\\s+"), " ").trim()
}

internal fun ortSession(file: File): OrtSession = OrtSession.SessionOptions().use {
    val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
    it.setIntraOpNumThreads(threads)
    it.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    OrtEnvironment.getEnvironment().createSession(file.absolutePath, it)
}

internal fun cropImage(bitmap: Bitmap, bounds: NormalizedRect): Bitmap {
    val rect = imagePixelBounds(bitmap, bounds)
    return Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
}

internal fun imagePixelBounds(bitmap: Bitmap, bounds: NormalizedRect): Rect {
    val x = (bounds.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val y = (bounds.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    val right = (bounds.right * bitmap.width).toInt().coerceIn(x + 1, bitmap.width)
    val bottom = (bounds.bottom * bitmap.height).toInt().coerceIn(y + 1, bitmap.height)
    return Rect(x, y, right, bottom)
}

internal fun imageTensor(
    bitmap: Bitmap, width: Int, height: Int, mono: Boolean = false, normalize: (Int) -> Float,
): OnnxTensor {
    val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
    val area = width * height
    val pixels = IntArray(area)
    try {
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
    } finally {
        if (scaled !== bitmap) scaled.recycle()
    }
    val data = FloatArray(area * 3)
    for (i in pixels.indices) {
        val r = (pixels[i] ushr 16) and 255
        val g = (pixels[i] ushr 8) and 255
        val b = pixels[i] and 255
        val gray = (r * 299 + g * 587 + b * 114) / 1000
        data[i] = normalize(if (mono) gray else r)
        data[area + i] = normalize(if (mono) gray else g)
        data[area * 2 + i] = normalize(if (mono) gray else b)
    }
    return OnnxTensor.createTensor(
        OrtEnvironment.getEnvironment(), FloatBuffer.wrap(data), longArrayOf(1, 3, height.toLong(), width.toLong()),
    )
}
