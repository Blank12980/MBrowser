package app.mbrowser.engine.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.graphics.Rect
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ProxyHttpExecutor
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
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
import java.net.Proxy
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer

suspend fun mlKitOcr(bitmap: Bitmap, language: String): List<OcrLine> {
    if (bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
    val recognizer = when (language.substringBefore('-')) {
        "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        "ko" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        "ru" -> error(mlStr(R.string.ml_ocr_mlkit_cyrillic, "For Cyrillic, select PaddleOCR or Tesseract"))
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

private const val PADDLE_VL_JPEG_QUALITY = 90
private const val PADDLE_VL_CONNECT_TIMEOUT_MS = 10_000
private const val PADDLE_VL_READ_TIMEOUT_MS = 45_000
private const val PADDLE_VL_MAX_RESPONSE_BYTES = 16 * 1024 * 1024
private const val BBOX_COORD_COUNT = 4
private const val BBOX_LEFT_INDEX = 0
private const val BBOX_TOP_INDEX = 1
private const val BBOX_RIGHT_INDEX = 2
private const val BBOX_BOTTOM_INDEX = 3
private const val COMIC_DETECTOR_DEFAULT_SIZE = 640
private const val SHAPE_HEIGHT_INDEX = 2
private const val SHAPE_WIDTH_INDEX = 3
private const val LOGIT_MIN_SCORE = 0.20f
private const val BOX_MIN_SCORE = 0.55f
private const val MAX_COMIC_LABEL_ID = 2L
private const val MIN_DETECTION_FRACTION = 0.002f
private const val MAX_COMIC_DETECTIONS = 100
private const val MANGA_INPUT_SIZE = 224
private const val MANGA_PIXEL_MIDPOINT = 127.5f
private const val MANGA_MAX_TOKENS = 160
private const val ASCII_PRINTABLE_MIN = 0x20
private const val ASCII_PRINTABLE_MAX = 0x7E
private const val MIN_ORT_THREADS = 2
private const val MAX_ORT_THREADS = 4
private const val RGB_CHANNEL_COUNT = 3
private const val RGB_RED_SHIFT = 16
private const val RGB_GREEN_SHIFT = 8
private const val RGB_BYTE_MASK = 255
private const val LUMA_RED_WEIGHT = 299
private const val LUMA_GREEN_WEIGHT = 587
private const val LUMA_BLUE_WEIGHT = 114
private const val LUMA_DIVISOR = 1000
private val HTTP_SUCCESS_RANGE = 200..299
private val SKIPPED_LAYOUT_LABELS = setOf("image", "chart", "formula", "seal")
private val SKIPPED_MANGA_TOKENS = setOf("[UNK]", "[CLS]", "[SEP]", "[PAD]", "<unk>")

suspend fun paddleVlOcr(
    bitmap: Bitmap,
    baseUrl: String,
    proxy: Proxy,
    proxyCredentials: HttpProxyCredentials? = null,
): List<OcrLine> {
    check(baseUrl.isNotBlank()) { mlStr(R.string.ml_ocr_paddlevl_url, "Enter PaddleOCR-VL server URL") }
    val endpoint = baseUrl.trimEnd('/').let { if (it.endsWith("/layout-parsing")) it else "$it/layout-parsing" }
    val url = URL(endpoint)
    check(url.protocol in setOf("http", "https")) {
        mlStr(R.string.ml_ocr_paddlevl_http, "PaddleOCR-VL requires an HTTP(S) URL")
    }
    val bytes = ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, PADDLE_VL_JPEG_QUALITY, it)) {
            mlStr(R.string.ml_ocr_img_prep, "Failed to prepare image")
        }
        it.toByteArray()
    }
    val request = JSONObject().put("file", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
        .put("fileType", 1).toString().encodeToByteArray()
    return ProxyHttpExecutor.postStream(
        url = endpoint,
        headers = mapOf("Content-Type" to "application/json"),
        bodyBytes = request,
        proxy = proxy,
        proxyCredentials = proxyCredentials,
        connectTimeoutMs = PADDLE_VL_CONNECT_TIMEOUT_MS,
        readTimeoutMs = PADDLE_VL_READ_TIMEOUT_MS,
    ).use { resp ->
        check(resp.statusCode in HTTP_SUCCESS_RANGE) {
            mlStr(R.string.ml_ocr_paddlevl_http_err, "PaddleOCR-VL returned HTTP %1\$d", resp.statusCode)
        }
        val payload = JSONObject(resp.bodyStream.readBounded(PADDLE_VL_MAX_RESPONSE_BYTES).decodeToString())
        val page = payload.getJSONObject("result").getJSONArray("layoutParsingResults").getJSONObject(0)
        val blocks = page.getJSONObject("prunedResult").getJSONArray("parsing_res_list")
        currentCoroutineContext().ensureActive()
        buildList {
            for (i in 0 until blocks.length()) {
                parsePaddleVlBlock(blocks.getJSONObject(i), bitmap.width, bitmap.height)?.let { add(it) }
            }
        }
    }
}

private fun parsePaddleVlBlock(block: JSONObject, imageWidth: Int, imageHeight: Int): OcrLine? {
    if (imageWidth <= 0 || imageHeight <= 0) return null
    val label = block.optString("block_label")
    val text = block.optString("block_content").trim()
    val rect = block.optJSONArray("block_bbox")
    val validRect = label !in SKIPPED_LAYOUT_LABELS && text.isNotEmpty() && rect != null && rect.length() == BBOX_COORD_COUNT
    if (!validRect) return null
    val bounds = NormalizedRect(
        left = rect.getDouble(BBOX_LEFT_INDEX).toFloat() / imageWidth,
        top = rect.getDouble(BBOX_TOP_INDEX).toFloat() / imageHeight,
        right = rect.getDouble(BBOX_RIGHT_INDEX).toFloat() / imageWidth,
        bottom = rect.getDouble(BBOX_BOTTOM_INDEX).toFloat() / imageHeight,
    ).clamped()
    return if (bounds.width > 0 && bounds.height > 0) OcrLine(text, bounds, emptyList()) else null
}

enum class ComicDetectionKind { BUBBLE, DIALOGUE, FREE_TEXT }

data class ComicDetection(val bounds: NormalizedRect, val kind: ComicDetectionKind, val score: Float)

suspend fun detectComicRegions(bitmap: Bitmap, directory: File): List<ComicDetection> =
    OfflineMlRuntimePool.withComicDetector(directory) { session ->
        val env = OrtEnvironment.getEnvironment()
        val imageKey = session.inputNames.first { !it.contains("size") }
        val shape = (session.inputInfo.getValue(imageKey).info as TensorInfo).shape
        val height = shape.getOrNull(SHAPE_HEIGHT_INDEX)?.toInt()?.takeIf { it > 0 } ?: COMIC_DETECTOR_DEFAULT_SIZE
        val width = shape.getOrNull(SHAPE_WIDTH_INDEX)?.toInt()?.takeIf { it > 0 } ?: COMIC_DETECTOR_DEFAULT_SIZE
        val tensor = imageTensor(bitmap, width, height) { p -> p / RGB_BYTE_MASK.toFloat() }
        tensor.use {
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(1, 1)), longArrayOf(1, 2)).use { target ->
                val feeds = session.inputNames.associateWith { if (it == imageKey) tensor else target }
                session.run(feeds).use { outputs ->
                    val detections = decodeComicOutputs(outputs)
                    detections
                        .filter { it.bounds.width > MIN_DETECTION_FRACTION && it.bounds.height > MIN_DETECTION_FRACTION }
                        .sortedByDescending { it.score }
                        .take(MAX_COMIC_DETECTIONS)
                }
            }
        }
    }

private fun decodeComicOutputs(outputs: OrtSession.Result): List<ComicDetection> {
    val logits = outputs.get("logits").orElse(null) as? OnnxTensor
    if (logits != null) {
        val boxes = (outputs.get("pred_boxes").orElseThrow() as OnnxTensor).floatBuffer
        val scores = logits.floatBuffer
        val classes = (logits.info as TensorInfo).shape.lastOrNull()?.toInt() ?: return emptyList()
        if (classes <= 0) return emptyList()
        val count = minOf(boxes.remaining() / BBOX_COORD_COUNT, scores.remaining() / classes)
        return List(count) { i ->
            val label = (0 until minOf(classes, ComicDetectionKind.entries.size)).maxBy { scores[i * classes + it] }
            val logit = scores[i * classes + label]
            if (logit < LOGIT_MIN_SCORE) null else {
                val base = i * BBOX_COORD_COUNT
                val x = boxes[base + BBOX_LEFT_INDEX]
                val y = boxes[base + BBOX_TOP_INDEX]
                val w = boxes[base + BBOX_RIGHT_INDEX] / 2
                val h = boxes[base + BBOX_BOTTOM_INDEX] / 2
                ComicDetection(
                    bounds = NormalizedRect(x - w, y - h, x + w, y + h).clamped(),
                    kind = ComicDetectionKind.entries[label],
                    score = 1f / (1f + kotlin.math.exp(-logit)),
                )
            }
        }.filterNotNull()
    }
    val boxes = (outputs.get("boxes").orElseThrow() as OnnxTensor).floatBuffer
    val labels = (outputs.get("labels").orElseThrow() as OnnxTensor).longBuffer
    val scores = (outputs.get("scores").orElseThrow() as OnnxTensor).floatBuffer
    val count = minOf(scores.remaining(), labels.remaining(), boxes.remaining() / BBOX_COORD_COUNT)
    return List(count) { i ->
        if (labels[i] !in 0L..MAX_COMIC_LABEL_ID || scores[i] < BOX_MIN_SCORE) null else {
            val base = i * BBOX_COORD_COUNT
            val rect = NormalizedRect(
                boxes[base + BBOX_LEFT_INDEX],
                boxes[base + BBOX_TOP_INDEX],
                boxes[base + BBOX_RIGHT_INDEX],
                boxes[base + BBOX_BOTTOM_INDEX],
            ).clamped()
            ComicDetection(rect, ComicDetectionKind.entries[labels[i].toInt()], scores[i])
        }
    }.filterNotNull()
}

suspend fun mangaOcr(bitmap: Bitmap, boxes: List<NormalizedRect>, directory: File): List<OcrLine> {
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
        return imageTensor(crop, MANGA_INPUT_SIZE, MANGA_INPUT_SIZE, mono = true) { pixel ->
            pixel / MANGA_PIXEL_MIDPOINT - 1f
        }.use { tensor ->
            encoder.run(mapOf(encoder.inputNames.first() to tensor)).use { encoded ->
                val hidden = encoded.get(0) as OnnxTensor
                val ids = decodeMangaTokenIds(hidden, decoder, env, vocab.size, start, end)
                val generated = trimRepetitionLoop(ids.drop(1).map { it.toInt() })
                decodeMangaTokens(generated.mapNotNull { vocab.getOrNull(it) })
            }
        }
    } finally {
        if (crop !== bitmap) crop.recycle()
    }
}

private suspend fun decodeMangaTokenIds(
    hidden: OnnxTensor,
    decoder: OrtSession,
    env: OrtEnvironment,
    vocabSize: Int,
    start: Int,
    end: Int,
): List<Long> {
    val ids = mutableListOf(start.toLong())
    var step = 0
    var stop = false
    while (step < MANGA_MAX_TOKENS && !stop) {
        currentCoroutineContext().ensureActive()
        val shape = longArrayOf(1, ids.size.toLong())
        val next = OnnxTensor.createTensor(env, LongBuffer.wrap(ids.toLongArray()), shape).use { input ->
            decoder.run(mapOf("input_ids" to input, "encoder_hidden_states" to hidden)).use { output ->
                val logits = (output.get("logits").orElseThrow() as OnnxTensor).floatBuffer
                val offset = logits.remaining() - vocabSize
                if (vocabSize <= 0 || offset < 0) -1 else (0 until vocabSize).maxBy { logits[offset + it] }
            }
        }
        if (next < 0 || next == end) {
            stop = true
        } else {
            ids += next.toLong()
            val generated = ids.drop(1).map { it.toInt() }
            if (hasRepetitionLoop(generated)) stop = true
            step++
        }
    }
    return ids
}

private fun decodeMangaTokens(tokens: List<String>): String {
    val out = StringBuilder()
    var prevWasAsciiAlnum = false
    for (raw in tokens) {
        if (raw !in SKIPPED_MANGA_TOKENS) {
            val isSubword = raw.startsWith("##")
            val piece = if (isSubword) raw.removePrefix("##") else raw
            if (piece.isNotEmpty()) {
                val first = piece.first()
                val firstAscii = first.code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX && first.isLetterOrDigit()
                if (!isSubword && prevWasAsciiAlnum && firstAscii) {
                    out.append(' ')
                }
                out.append(piece)
                val last = piece.last()
                prevWasAsciiAlnum = last.code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX && last.isLetterOrDigit()
            }
        }
    }
    return out.toString().replace(Regex("\\s+"), " ").trim()
}

fun configureOrtSessionOptions(options: OrtSession.SessionOptions, lowMemory: Boolean = false) {
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(MIN_ORT_THREADS, MAX_ORT_THREADS)
    options.setIntraOpNumThreads(threads)
    options.setInterOpNumThreads(1)
    options.setOptimizationLevel(
        if (lowMemory) OrtSession.SessionOptions.OptLevel.BASIC_OPT else OrtSession.SessionOptions.OptLevel.ALL_OPT,
    )
    if (!lowMemory) {
        runCatching { options.addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
    }
}

fun ortSession(file: File): OrtSession = OrtSession.SessionOptions().use {
    configureOrtSessionOptions(it, lowMemory = false)
    OrtEnvironment.getEnvironment().createSession(file.absolutePath, it)
}

fun cropImage(bitmap: Bitmap, bounds: NormalizedRect): Bitmap {
    val rect = imagePixelBounds(bitmap, bounds)
    return Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
}

fun imagePixelBounds(bitmap: Bitmap, bounds: NormalizedRect): Rect {
    if (bitmap.width <= 0 || bitmap.height <= 0) return Rect(0, 0, 0, 0)
    val x = (bounds.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val y = (bounds.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    val right = (bounds.right * bitmap.width).toInt().coerceIn(x + 1, bitmap.width)
    val bottom = (bounds.bottom * bitmap.height).toInt().coerceIn(y + 1, bitmap.height)
    return Rect(x, y, right, bottom)
}

fun imageTensor(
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
    val data = FloatArray(area * RGB_CHANNEL_COUNT)
    for (i in pixels.indices) {
        val r = (pixels[i] ushr RGB_RED_SHIFT) and RGB_BYTE_MASK
        val g = (pixels[i] ushr RGB_GREEN_SHIFT) and RGB_BYTE_MASK
        val b = pixels[i] and RGB_BYTE_MASK
        val gray = (r * LUMA_RED_WEIGHT + g * LUMA_GREEN_WEIGHT + b * LUMA_BLUE_WEIGHT) / LUMA_DIVISOR
        data[i] = normalize(if (mono) gray else r)
        data[area + i] = normalize(if (mono) gray else g)
        data[area * 2 + i] = normalize(if (mono) gray else b)
    }
    return OnnxTensor.createTensor(
        OrtEnvironment.getEnvironment(),
        FloatBuffer.wrap(data),
        longArrayOf(1, RGB_CHANNEL_COUNT.toLong(), height.toLong(), width.toLong()),
    )
}
