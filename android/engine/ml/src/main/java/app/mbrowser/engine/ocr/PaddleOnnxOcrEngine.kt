package app.mbrowser.engine.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.configureOrtSessionOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.FloatBuffer
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline neural OCR powered by PaddleOCR PP-OCRv5/v4 ONNX models via ONNX Runtime:
 * 1) DBNet text detection (`det.onnx`)
 * 2) SVTR / CRNN CTC text recognition (`rec.onnx` + `dict.txt`)
 */
class PaddleOnnxOcrEngine(
    private val store: OcrModelStore,
) {
    private val lock = Any()
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var translationDetSession: OrtSession? = null
    private var translationDetStamp: String = ""
    private var cachedDict: List<String> = emptyList()
    private var cachedStamp: String = ""
    private var inFlightCount: Int = 0
    private var pendingRelease: Boolean = false

    private fun closeAllSessionsLocked() {
        runCatching { detSession?.close() }
        runCatching { recSession?.close() }
        runCatching { translationDetSession?.close() }
        detSession = null
        recSession = null
        translationDetSession = null
        translationDetStamp = ""
        cachedStamp = ""
        pendingRelease = false
    }

    private fun releaseInferenceLease() {
        synchronized(lock) {
            if (inFlightCount > 0) inFlightCount--
            if (inFlightCount == 0 && pendingRelease) {
                closeAllSessionsLocked()
            }
        }
    }

    suspend fun recognize(bitmap: Bitmap): Result<OcrResult> = withContext(Dispatchers.IO) {
        runCatching {
            val status = store.paddleStatus()
            check(status.ready) { mlStr(R.string.ml_ocr_paddle_missing, "PaddleOCR model pack is not installed") }
            recognizeWithSessions(bitmap, ensureSessions())
        }
    }

    suspend fun recognize(
        bitmap: Bitmap,
        detFile: File,
        recFile: File,
        dict: List<String>,
    ): Result<OcrResult> = withContext(Dispatchers.IO) {
        runCatching { recognizeWithSessions(bitmap, ensureSessions(detFile, recFile, dict)) }
    }

    /** Runs PP-OCR recognition directly on pre-detected text/bubble crops, avoiding full-frame DBNet. */
    suspend fun recognizeCrops(
        bitmap: Bitmap,
        boxes: List<NormalizedRect>,
        recFile: File,
        dict: List<String>,
        detFallbackFile: File? = null,
    ): Result<List<OcrLine>> = withContext(Dispatchers.IO) {
        runCatching {
            if (boxes.isEmpty()) return@runCatching emptyList()
            val loaded = ensureRecAndOptionalDet(recFile, dict, detFallbackFile)
            try {
                val (env, det, rec, loadedDict) = loaded
                val recHeight = inferRecInputHeight(rec)
                val out = mutableListOf<OcrLine>()
                for (box in boxes) {
                    currentCoroutineContext().ensureActive()
                    val crop = cropNormalized(bitmap, box) ?: continue
                    try {
                        val strips = splitCropIntoLineBitmaps(crop) { bmp ->
                            det?.let { runDetection(env, it, bmp) }.orEmpty()
                        }
                        val texts = mutableListOf<String>()
                        var confSum = 0f
                        var confCount = 0
                        for (strip in strips) {
                            val (raw, conf) = try {
                                runRecognition(env, rec, strip, recHeight, loadedDict)
                            } finally {
                                if (strip !== crop) strip.recycle()
                            }
                            val norm = Normalizer.normalize(raw, Normalizer.Form.NFC).trim()
                            if (norm.isNotEmpty()) {
                                texts += norm
                                confSum += conf
                                confCount++
                            }
                        }
                        val combined = texts.joinToString(" ").trim()
                        if (combined.isNotEmpty()) {
                            val avgConf = if (confCount > 0) (confSum / confCount).coerceIn(0.1f, 1f) else 0.8f
                            out += buildProportionalLine(combined, box, avgConf)
                        }
                    } finally {
                        if (crop !== bitmap) crop.recycle()
                    }
                }
                sortLinesReadingOrder(out)
            } finally {
                releaseInferenceLease()
            }
        }
    }

    fun detectTranslationRegions(bitmap: Bitmap, detector: File): List<NormalizedRect> = synchronized(lock) {
        val env = OrtEnvironment.getEnvironment()
        val modelFile = File(detector, "inference.onnx")
        val stamp = "${modelFile.absolutePath}|${modelFile.lastModified()}"
        val session = if (translationDetSession != null && translationDetStamp == stamp) {
            translationDetSession!!
        } else {
            runCatching { translationDetSession?.close() }
            translationDetSession = null
            OrtSession.SessionOptions().use { options ->
                configureOrtSessionOptions(options, lowMemory = false)
                env.createSession(modelFile.absolutePath, options).also {
                    translationDetSession = it
                    translationDetStamp = stamp
                }
            }
        }
        runDetection(env, session, bitmap)
    }

    private suspend fun recognizeWithSessions(bitmap: Bitmap, sessions: LoadedSessions): OcrResult = try {
        val started = System.currentTimeMillis()
        val (env, det, rec, dict) = sessions
        val lines = mutableListOf<OcrLine>()
        val recHeight = inferRecInputHeight(rec)
        for (normBox in runDetection(env, det, bitmap)) {
            currentCoroutineContext().ensureActive()
            val crop = cropNormalized(bitmap, normBox) ?: continue
            try {
                val (raw, conf) = runRecognition(env, rec, crop, recHeight, dict)
                val text = Normalizer.normalize(raw, Normalizer.Form.NFC)
                if (text.isNotBlank()) lines += buildProportionalLine(text, normBox, conf)
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        }
        val ordered = sortLinesReadingOrder(lines)
        OcrResult(
            engine = OcrEngineKind.PADDLE_OCR,
            lines = ordered,
            fullText = ordered.joinToString("\n") { it.text },
            durationMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
        )
    } finally {
        releaseInferenceLease()
    }

    fun releaseSessions() {
        synchronized(lock) {
            if (inFlightCount > 0) {
                pendingRelease = true
            } else {
                closeAllSessionsLocked()
            }
        }
    }

    private data class LoadedSessions(
        val env: OrtEnvironment,
        val det: OrtSession,
        val rec: OrtSession,
        val dict: List<String>,
    )

    private fun ensureSessions(
        detFile: File = store.paddleDetFile,
        recFile: File = store.paddleRecFile,
        dictionary: List<String>? = null,
    ): LoadedSessions = synchronized(lock) {
        val env = OrtEnvironment.getEnvironment()
        val dictFile = store.paddleDictFile
        val stamp = listOf(detFile.absolutePath, detFile.lastModified(), recFile.absolutePath,
            recFile.lastModified(), dictionary?.hashCode() ?: dictFile.lastModified()).joinToString("|")
        val sessionsReady = detSession != null && recSession != null
        val cacheValid = cachedStamp == stamp && cachedDict.isNotEmpty()
        if (sessionsReady && cacheValid && !pendingRelease) {
            inFlightCount++
            return@synchronized LoadedSessions(env, detSession!!, recSession!!, cachedDict)
        }
        if (pendingRelease && inFlightCount == 0) {
            closeAllSessionsLocked()
        } else {
            runCatching { detSession?.close() }
            runCatching { recSession?.close() }
            detSession = null
            recSession = null
        }
        OrtSession.SessionOptions().use { opts ->
            configureOrtSessionOptions(opts, lowMemory = false)
            detSession = env.createSession(detFile.absolutePath, opts)
            recSession = env.createSession(recFile.absolutePath, opts)
        }
        cachedDict = dictionary ?: dictFile.readLines(Charsets.UTF_8).filter(String::isNotEmpty)
        cachedStamp = stamp
        inFlightCount++
        LoadedSessions(env, detSession!!, recSession!!, cachedDict)
    }

    private fun ensureRecAndOptionalDet(
        recFile: File,
        dictionary: List<String>,
        detFallbackFile: File?,
    ): LoadedRecSession = synchronized(lock) {
        val env = OrtEnvironment.getEnvironment()
        val detKey = detFallbackFile?.takeIf(File::isFile)?.let { "${it.absolutePath}|${it.lastModified()}" } ?: ""
        val stamp = "rec:${recFile.absolutePath}|${recFile.lastModified()}|$detKey|${dictionary.hashCode()}"
        val activeRec = recSession
        val cacheValid = activeRec != null && cachedStamp == stamp && cachedDict.isNotEmpty()
        if (cacheValid && !pendingRelease) {
            inFlightCount++
            return@synchronized LoadedRecSession(env, detSession, activeRec, cachedDict)
        }
        if (pendingRelease && inFlightCount == 0) {
            closeAllSessionsLocked()
        } else {
            runCatching { detSession?.close() }
            runCatching { recSession?.close() }
            detSession = null
            recSession = null
        }
        OrtSession.SessionOptions().use { opts ->
            configureOrtSessionOptions(opts, lowMemory = false)
            recSession = env.createSession(recFile.absolutePath, opts)
            if (detFallbackFile != null && detFallbackFile.isFile) {
                detSession = env.createSession(detFallbackFile.absolutePath, opts)
            }
        }
        cachedDict = dictionary
        cachedStamp = stamp
        inFlightCount++
        LoadedRecSession(env, detSession, recSession!!, cachedDict)
    }

    private data class LoadedRecSession(
        val env: OrtEnvironment,
        val det: OrtSession?,
        val rec: OrtSession,
        val dict: List<String>,
    )

    private fun runDetection(env: OrtEnvironment, session: OrtSession, bitmap: Bitmap): List<NormalizedRect> {
        val maxSide = 960
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val scale = min(1f, maxSide.toFloat() / max(srcW, srcH))
        val targetW = (((srcW * scale) / 32f).roundToInt() * 32).coerceIn(32, 960)
        val targetH = (((srcH * scale) / 32f).roundToInt() * 32).coerceIn(32, 960)

        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        val pixels = IntArray(targetW * targetH)
        try {
            scaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }

        val chw = FloatArray(3 * targetH * targetW)
        val planeSize = targetH * targetW
        val meanB = 0.406f
        val meanG = 0.456f
        val meanR = 0.485f
        val stdB = 0.225f
        val stdG = 0.224f
        val stdR = 0.229f
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            chw[i] = (b - meanB) / stdB
            chw[planeSize + i] = (g - meanG) / stdG
            chw[planeSize * 2 + i] = (r - meanR) / stdR
        }

        val inputName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1L, 3L, targetH.toLong(), targetW.toLong()))
        return tensor.use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val outTensor = result.get(0) as OnnxTensor
                val info = outTensor.info as TensorInfo
                val shape = info.shape
                val outH = if (shape.size >= 4) shape[2].toInt() else targetH
                val outW = if (shape.size >= 4) shape[3].toInt() else targetW
                val fb = outTensor.floatBuffer
                val probMap = FloatArray(min(fb.remaining(), outH * outW))
                fb.get(probMap)
                extractDbNetBoxes(probMap, outW, outH)
            }
        }
    }

    private fun runRecognition(
        env: OrtEnvironment,
        session: OrtSession,
        crop: Bitmap,
        targetH: Int,
        dict: List<String>,
    ): Pair<String, Float> {
        val targetW = ((crop.width.toFloat() / crop.height.coerceAtLeast(1)) * targetH)
            .roundToInt()
            .coerceIn(24, 1280)
        val resized = Bitmap.createScaledBitmap(crop, targetW, targetH, true)
        val pixels = IntArray(targetW * targetH)
        try {
            resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        } finally {
            if (resized !== crop) resized.recycle()
        }

        val chw = FloatArray(3 * targetH * targetW)
        val planeSize = targetH * targetW
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = (((px ushr 16) and 0xFF) / 255f - 0.5f) / 0.5f
            val g = (((px ushr 8) and 0xFF) / 255f - 0.5f) / 0.5f
            val b = ((px and 0xFF) / 255f - 0.5f) / 0.5f
            chw[i] = b
            chw[planeSize + i] = g
            chw[planeSize * 2 + i] = r
        }

        val inputName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1L, 3L, targetH.toLong(), targetW.toLong()))
        return tensor.use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val outTensor = result.get(0) as OnnxTensor
                val info = outTensor.info as TensorInfo
                val shape = info.shape
                val timeSteps = shape.getOrNull(1)?.toInt()?.coerceAtLeast(1) ?: return@use "" to 0f
                val numClasses = shape.getOrNull(2)?.toInt()?.coerceAtLeast(2) ?: return@use "" to 0f
                val fb = outTensor.floatBuffer
                val logits = FloatArray(min(fb.remaining(), timeSteps * numClasses))
                fb.get(logits)
                decodeCtcGreedy(logits, timeSteps, numClasses, dict)
            }
        }
    }

    companion object {
        fun extractDbNetBoxes(
            probMap: FloatArray,
            width: Int,
            height: Int,
            threshold: Float = 0.30f,
        ): List<NormalizedRect> {
            if (width <= 0 || height <= 0 || probMap.size < width * height) return emptyList()
            val visited = BooleanArray(width * height)
            val queue = IntArray(width * height)
            val rawBoxes = mutableListOf<NormalizedRect>()
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val startIdx = y * width + x
                    if (!visited[startIdx] && probMap[startIdx] >= threshold) {
                        traceDbNetComponent(probMap, visited, queue, width, height, x, y, threshold)
                            ?.let { rawBoxes += it }
                    }
                }
            }
            return sortBoxesReadingOrder(rawBoxes)
        }

        private fun traceDbNetComponent(
            probMap: FloatArray,
            visited: BooleanArray,
            queue: IntArray,
            width: Int,
            height: Int,
            startX: Int,
            startY: Int,
            threshold: Float,
        ): NormalizedRect? {
            var head = 0
            var tail = 0
            val startIdx = startY * width + startX
            queue[tail++] = startIdx
            visited[startIdx] = true
            var minX = startX
            var maxX = startX
            var minY = startY
            var maxY = startY
            var count = 0
            while (head < tail) {
                val idx = queue[head++]
                val cx = idx % width
                val cy = idx / width
                count++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                tail = enqueueNeighbors(probMap, visited, queue, tail, width, height, cx, cy, threshold)
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val passesFilter = count >= MIN_DB_COMPONENT_PIXELS && bw >= MIN_DB_BOX_WIDTH && bh >= MIN_DB_BOX_HEIGHT
            if (!passesFilter) return null
            // DBNet unclip expansion (~12% horizontally, ~28% vertically) to cover ascenders/descenders
            val padX = max(2f, bw * 0.08f)
            val padY = max(2f, bh * 0.24f)
            return NormalizedRect(
                left = (minX - padX) / width.toFloat(),
                top = (minY - padY) / height.toFloat(),
                right = (maxX + 1 + padX) / width.toFloat(),
                bottom = (maxY + 1 + padY) / height.toFloat(),
            ).clamped()
        }

        private fun enqueueNeighbors(
            probMap: FloatArray,
            visited: BooleanArray,
            queue: IntArray,
            tailStart: Int,
            width: Int,
            height: Int,
            cx: Int,
            cy: Int,
            threshold: Float,
        ): Int {
            var tail = tailStart
            for (d in CARDINAL_DX.indices) {
                val nx = cx + CARDINAL_DX[d]
                val ny = cy + CARDINAL_DY[d]
                val inside = nx in 0 until width && ny in 0 until height
                if (inside) {
                    val nIdx = ny * width + nx
                    if (!visited[nIdx] && probMap[nIdx] >= threshold) {
                        visited[nIdx] = true
                        queue[tail++] = nIdx
                    }
                }
            }
            return tail
        }

        private fun <T> sortByReadingOrder(items: List<T>, boundsOf: (T) -> NormalizedRect): List<T> {
            if (items.size <= 1) return items
            val sorted = items.sortedWith(compareBy({ boundsOf(it).centerY }, { boundsOf(it).left }))
            val rows = mutableListOf<MutableList<T>>()
            var anchorCenterY = 0f
            var anchorHeight = 0f
            for (item in sorted) {
                val rect = boundsOf(item)
                val sameRow = rows.isNotEmpty() && run {
                    val avgH = ((anchorHeight + rect.height) * 0.5f).coerceAtLeast(0.01f)
                    kotlin.math.abs(rect.centerY - anchorCenterY) <= avgH * SAME_LINE_CENTER_RATIO
                }
                if (sameRow) {
                    rows.last().add(item)
                } else {
                    rows.add(mutableListOf(item))
                    anchorCenterY = rect.centerY
                    anchorHeight = rect.height
                }
            }
            return rows.flatMap { row -> row.sortedBy { boundsOf(it).left } }
        }

        fun sortBoxesReadingOrder(boxes: List<NormalizedRect>): List<NormalizedRect> =
            sortByReadingOrder(boxes) { it }

        private fun sortLinesReadingOrder(lines: List<OcrLine>): List<OcrLine> =
            sortByReadingOrder(lines) { it.bounds }

        fun decodeCtcGreedy(
            logits: FloatArray,
            timeSteps: Int,
            numClasses: Int,
            dict: List<String>,
        ): Pair<String, Float> {
            if (timeSteps <= 0 || numClasses <= 1 || logits.size < timeSteps * numClasses) return "" to 0f
            // PaddleOCR dict: index 0 is CTC blank; 1..dict.size map to dict[idx-1]; optional final space class.
            val appendSpaceIndex = if (numClasses >= dict.size + 2) dict.size + 1 else -1
            val sb = StringBuilder()
            var prevIndex = 0
            var confSum = 0f
            var confCount = 0

            for (t in 0 until timeSteps) {
                val base = t * numClasses
                var bestIdx = 0
                var bestVal = Float.NEGATIVE_INFINITY
                for (c in 0 until numClasses) {
                    val v = logits[base + c]
                    if (v > bestVal) {
                        bestVal = v
                        bestIdx = c
                    }
                }
                if (bestIdx != 0 && bestIdx != prevIndex) {
                    val ch = when {
                        bestIdx in 1..dict.size -> dict[bestIdx - 1]
                        bestIdx == appendSpaceIndex -> " "
                        else -> ""
                    }
                    if (ch.isNotEmpty()) {
                        sb.append(ch)
                        confSum += bestVal.coerceIn(0f, 1f)
                        confCount++
                    }
                }
                prevIndex = bestIdx
            }
            val text = sb.toString().trim()
            val conf = if (confCount > 0) (confSum / confCount).coerceIn(0.1f, 1f) else 0f
            return text to conf
        }

        private fun buildProportionalLine(text: String, lineRect: NormalizedRect, conf: Float): OcrLine {
            val baseLine = XiaomiOcrEngine.buildLineWithProportionalWords(text, lineRect)
            return baseLine.copy(
                words = baseLine.words.map { it.copy(confidence = conf) },
                confidence = conf,
            )
        }
    }
}

private const val MIN_INTRA_OP_THREADS = 2
private const val MAX_INTRA_OP_THREADS = 4
private const val MIN_DB_COMPONENT_PIXELS = 8
private const val MIN_DB_BOX_WIDTH = 6
private const val MIN_DB_BOX_HEIGHT = 4
private const val SAME_LINE_CENTER_RATIO = 0.55f
private val CARDINAL_DX = intArrayOf(-1, 1, 0, 0)
private val CARDINAL_DY = intArrayOf(0, 0, -1, 1)

private fun configuredIntraOpThreads(): Int =
    Runtime.getRuntime().availableProcessors().coerceIn(MIN_INTRA_OP_THREADS, MAX_INTRA_OP_THREADS)

private const val MAX_SINGLE_LINE_HEIGHT_PX = 42
private const val INK_DELTA_THRESHOLD = 36
private const val MIN_INK_RATIO = 0.03f
private const val MIN_GAP_ROWS = 3
private const val BAND_PAD_PX = 2
private const val MIN_BAND_HEIGHT_PX = 10
private const val DBNET_SPLIT_MIN_HEIGHT_PX = 76
private const val REC_MIN_HEIGHT_PX = 16
private const val REC_MAX_HEIGHT_PX = 128
private const val REC_DEFAULT_HEIGHT_PX = 48
private const val MIN_CROP_DIM_PX = 4
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE_MASK = 0xFF
private const val LUM_R = 299
private const val LUM_G = 587
private const val LUM_B = 114
private const val LUM_DIV = 1000

private fun inferRecInputHeight(session: OrtSession): Int {
    val node = session.inputInfo.values.firstOrNull()?.info as? TensorInfo
    val h = node?.shape?.getOrNull(2)?.toInt() ?: -1
    return if (h in REC_MIN_HEIGHT_PX..REC_MAX_HEIGHT_PX) h else REC_DEFAULT_HEIGHT_PX
}

private fun cropNormalized(bitmap: Bitmap, box: NormalizedRect): Bitmap? {
    val w = bitmap.width
    val h = bitmap.height
    val x1 = (box.left * w).roundToInt().coerceIn(0, w - 1)
    val y1 = (box.top * h).roundToInt().coerceIn(0, h - 1)
    val x2 = (box.right * w).roundToInt().coerceIn(x1 + 1, w)
    val y2 = (box.bottom * h).roundToInt().coerceIn(y1 + 1, h)
    val cw = x2 - x1
    val ch = y2 - y1
    return if (cw >= MIN_CROP_DIM_PX && ch >= MIN_CROP_DIM_PX) Bitmap.createBitmap(bitmap, x1, y1, cw, ch) else null
}

private fun splitCropIntoLineBitmaps(
    crop: Bitmap,
    fallbackDetect: (Bitmap) -> List<NormalizedRect>,
): List<Bitmap> {
    var result: List<Bitmap> = listOf(crop)
    if (crop.height > MAX_SINGLE_LINE_HEIGHT_PX) {
        val validBands = findHorizontalInkBands(crop)
        if (validBands.size > 1) {
            result = validBands.map { (y1, y2) -> Bitmap.createBitmap(crop, 0, y1, crop.width, y2 - y1) }
        } else if (crop.height > DBNET_SPLIT_MIN_HEIGHT_PX) {
            val localBoxes = fallbackDetect(crop)
            val detCrops = if (localBoxes.size > 1) localBoxes.mapNotNull { cropNormalized(crop, it) } else emptyList()
            if (detCrops.isNotEmpty()) result = detCrops
        }
    }
    return result
}

private fun findHorizontalInkBands(crop: Bitmap): List<Pair<Int, Int>> {
    val w = crop.width
    val h = crop.height
    val pixels = IntArray(w * h)
    crop.getPixels(pixels, 0, w, 0, 0, w, h)
    val bg = medianEdgeLuma(pixels, w, h)
    val bands = mutableListOf<Pair<Int, Int>>()
    var start: Int? = null
    var gap = 0
    for (y in 0 until h) {
        val rowActive = countRowInk(pixels, y * w, w, bg).toFloat() / w.coerceAtLeast(1) > MIN_INK_RATIO
        if (rowActive) {
            if (start == null) start = y
            gap = 0
        } else if (start != null && ++gap >= MIN_GAP_ROWS) {
            bands += (start - BAND_PAD_PX).coerceAtLeast(0) to (y - gap + MIN_GAP_ROWS).coerceAtMost(h)
            start = null
            gap = 0
        }
    }
    if (start != null) bands += (start - BAND_PAD_PX).coerceAtLeast(0) to h
    return bands.filter { (y1, y2) -> (y2 - y1) >= MIN_BAND_HEIGHT_PX }
}

private fun medianEdgeLuma(pixels: IntArray, w: Int, h: Int): Int {
    val border = IntArray(w * 2)
    for (x in 0 until w) {
        border[x] = pixelLuma(pixels[x])
        border[w + x] = pixelLuma(pixels[(h - 1) * w + x])
    }
    border.sort()
    return border[border.size / 2]
}

private fun countRowInk(pixels: IntArray, rowOffset: Int, w: Int, bg: Int): Int {
    var ink = 0
    for (x in 0 until w) {
        if (kotlin.math.abs(pixelLuma(pixels[rowOffset + x]) - bg) > INK_DELTA_THRESHOLD) ink++
    }
    return ink
}

private fun pixelLuma(px: Int): Int {
    val r = ((px ushr RED_SHIFT) and BYTE_MASK) * LUM_R
    val g = ((px ushr GREEN_SHIFT) and BYTE_MASK) * LUM_G
    val b = (px and BYTE_MASK) * LUM_B
    return (r + g + b) / LUM_DIV
}
