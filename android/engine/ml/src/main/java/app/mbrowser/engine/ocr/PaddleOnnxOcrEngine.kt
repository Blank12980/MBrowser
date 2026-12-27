package app.mbrowser.engine.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.configureOrtSessionOptions
import kotlinx.coroutines.CancellationException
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
    private class ManagedSession(val session: OrtSession) {
        var refs: Int = 0
        var retired: Boolean = false

        fun acquire() {
            refs++
        }

        fun release() {
            if (refs > 0) refs--
            if (refs == 0 && retired) runCatching { session.close() }
        }

        fun retire() {
            retired = true
            if (refs == 0) runCatching { session.close() }
        }
    }

    private val lock = Any()
    private var detSession: ManagedSession? = null
    private var recSession: ManagedSession? = null
    private var translationDetSession: ManagedSession? = null
    private var translationDetStamp: String = ""
    private var cachedDict: List<String> = emptyList()
    private var cachedStamp: String = ""

    private fun retireAllSessionsLocked() {
        detSession?.retire()
        recSession?.retire()
        translationDetSession?.retire()
        detSession = null
        recSession = null
        translationDetSession = null
        translationDetStamp = ""
        cachedStamp = ""
    }

    private fun releaseSessionSlots(vararg slots: ManagedSession?) {
        synchronized(lock) {
            slots.forEach { it?.release() }
        }
    }

    suspend fun recognize(bitmap: Bitmap): Result<OcrResult> = withContext(Dispatchers.IO) {
        runCatching {
            val status = store.paddleStatus()
            check(status.ready) { mlStr(R.string.ml_ocr_paddle_missing, "PaddleOCR model pack is not installed") }
            recognizeWithSessions(bitmap, ensureSessions())
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun recognize(
        bitmap: Bitmap,
        detFile: File,
        recFile: File,
        dict: List<String>,
    ): Result<OcrResult> = withContext(Dispatchers.IO) {
        runCatching { recognizeWithSessions(bitmap, ensureSessions(detFile, recFile, dict)) }
            .onFailure { if (it is CancellationException) throw it }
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
                recognizeCropList(bitmap, boxes, loaded)
            } finally {
                releaseSessionSlots(loaded.det, loaded.rec)
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun recognizeCropList(
        bitmap: Bitmap,
        boxes: List<NormalizedRect>,
        loaded: LoadedRecSession,
    ): List<OcrLine> {
        val env = loaded.env
        val det = loaded.det?.session
        val rec = loaded.rec.session
        val recHeight = inferRecInputHeight(rec)
        val out = mutableListOf<OcrLine>()
        for (box in boxes) {
            currentCoroutineContext().ensureActive()
            val crop = cropNormalized(bitmap, box) ?: continue
            try {
                recognizeSingleCrop(env, det, rec, recHeight, loaded.dict, crop, box)?.let { out += it }
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        }
        return PaddleOnnxOcrHelpers.sortLinesReadingOrder(out)
    }

    private suspend fun recognizeSingleCrop(
        env: OrtEnvironment,
        det: OrtSession?,
        rec: OrtSession,
        recHeight: Int,
        loadedDict: List<String>,
        crop: Bitmap,
        box: NormalizedRect,
    ): OcrLine? {
        val strips = splitCropIntoLineBitmaps(crop) { bmp ->
            det?.let { runDetection(env, it, bmp) }.orEmpty()
        }
        val texts = mutableListOf<String>()
        var confSum = 0f
        var confCount = 0
        try {
            for (strip in strips) {
                currentCoroutineContext().ensureActive()
                val (raw, conf) = runRecognition(env, rec, strip, recHeight, loadedDict)
                val norm = Normalizer.normalize(raw, Normalizer.Form.NFC).trim()
                if (norm.isNotEmpty()) {
                    texts += norm
                    confSum += conf
                    confCount++
                }
            }
        } finally {
            strips.forEach { if (it !== crop && !it.isRecycled) it.recycle() }
        }
        val combined = texts.joinToString(" ").trim()
        if (combined.isEmpty()) return null
        val avgConf = if (confCount > 0) (confSum / confCount).coerceIn(0.1f, 1f) else 0.8f
        return PaddleOnnxOcrHelpers.buildProportionalLine(combined, box, avgConf)
    }

    fun detectTranslationRegions(bitmap: Bitmap, detector: File): List<NormalizedRect> {
        val env = OrtEnvironment.getEnvironment()
        val modelFile = File(detector, "inference.onnx")
        val stamp = "${modelFile.absolutePath}|${modelFile.lastModified()}"
        val slot = synchronized(lock) {
            val active = translationDetSession
            if (active != null && translationDetStamp == stamp && !active.retired) {
                active.also { it.acquire() }
            } else {
                active?.retire()
                translationDetSession = null
                val created = OrtSession.SessionOptions().use { options ->
                    configureOrtSessionOptions(options, lowMemory = false)
                    ManagedSession(env.createSession(modelFile.absolutePath, options))
                }
                created.acquire()
                translationDetSession = created
                translationDetStamp = stamp
                created
            }
        }
        return try {
            runDetection(env, slot.session, bitmap)
        } finally {
            releaseSessionSlots(slot)
        }
    }

    private suspend fun recognizeWithSessions(bitmap: Bitmap, sessions: LoadedSessions): OcrResult = try {
        val started = System.currentTimeMillis()
        val env = sessions.env
        val det = sessions.det.session
        val rec = sessions.rec.session
        val lines = mutableListOf<OcrLine>()
        val recHeight = inferRecInputHeight(rec)
        for (normBox in runDetection(env, det, bitmap)) {
            currentCoroutineContext().ensureActive()
            val crop = cropNormalized(bitmap, normBox) ?: continue
            try {
                val (raw, conf) = runRecognition(env, rec, crop, recHeight, sessions.dict)
                val text = Normalizer.normalize(raw, Normalizer.Form.NFC)
                if (text.isNotBlank()) lines += PaddleOnnxOcrHelpers.buildProportionalLine(text, normBox, conf)
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        }
        val ordered = PaddleOnnxOcrHelpers.sortLinesReadingOrder(lines)
        OcrResult(
            engine = OcrEngineKind.PADDLE_OCR,
            lines = ordered,
            fullText = ordered.joinToString("\n") { it.text },
            durationMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
        )
    } finally {
        releaseSessionSlots(sessions.det, sessions.rec)
    }

    fun releaseSessions() {
        synchronized(lock) {
            retireAllSessionsLocked()
        }
    }

    private data class LoadedSessions(
        val env: OrtEnvironment,
        val det: ManagedSession,
        val rec: ManagedSession,
        val dict: List<String>,
    )

    private fun ensureSessions(
        detFile: File = store.paddleDetFile,
        recFile: File = store.paddleRecFile,
        dictionary: List<String>? = null,
    ): LoadedSessions = synchronized(lock) {
        val env = OrtEnvironment.getEnvironment()
        val dictFile = store.paddleDictFile
        val stamp = listOf(
            detFile.absolutePath, detFile.lastModified(), recFile.absolutePath,
            recFile.lastModified(), dictionary?.hashCode() ?: dictFile.lastModified(),
        ).joinToString("|")
        val curDet = detSession
        val curRec = recSession
        val valid = curDet != null && curRec != null && !curDet.retired && !curRec.retired &&
            cachedStamp == stamp && cachedDict.isNotEmpty()
        if (valid) {
            curDet.acquire()
            curRec.acquire()
            return@synchronized LoadedSessions(env, curDet, curRec, cachedDict)
        }
        curDet?.retire()
        curRec?.retire()
        detSession = null
        recSession = null
        var newDet: ManagedSession? = null
        var newRec: ManagedSession? = null
        val loadedDict = dictionary ?: dictFile.readLines(Charsets.UTF_8).filter(String::isNotEmpty)
        var installed = false
        try {
            val (det, rec) = OrtSession.SessionOptions().use { opts ->
                configureOrtSessionOptions(opts, lowMemory = false)
                val d = ManagedSession(env.createSession(detFile.absolutePath, opts)).also { newDet = it }
                val r = ManagedSession(env.createSession(recFile.absolutePath, opts)).also { newRec = it }
                d to r
            }
            det.acquire()
            rec.acquire()
            detSession = det
            recSession = rec
            cachedDict = loadedDict
            cachedStamp = stamp
            installed = true
            LoadedSessions(env, det, rec, cachedDict)
        } finally {
            if (!installed) {
                newDet?.let { runCatching { it.session.close() } }
                newRec?.let { runCatching { it.session.close() } }
            }
        }
    }

    private fun ensureRecAndOptionalDet(
        recFile: File,
        dictionary: List<String>,
        detFallbackFile: File?,
    ): LoadedRecSession = synchronized(lock) {
        val env = OrtEnvironment.getEnvironment()
        val detFile = detFallbackFile?.takeIf(File::isFile)
        val detKey = detFile?.let { "${it.absolutePath}|${it.lastModified()}" }.orEmpty()
        val stamp = "rec:${recFile.absolutePath}|${recFile.lastModified()}|$detKey|${dictionary.hashCode()}"
        tryAcquireCachedRecSession(env, stamp) ?: openAndCacheRecSession(env, stamp, recFile, detFile, dictionary)
    }

    private fun tryAcquireCachedRecSession(env: OrtEnvironment, stamp: String): LoadedRecSession? {
        val activeRec = recSession ?: return null
        val activeDet = detSession
        val cacheValid = !activeRec.retired && (activeDet == null || !activeDet.retired) &&
            cachedStamp == stamp && cachedDict.isNotEmpty()
        if (!cacheValid) return null
        activeDet?.acquire()
        activeRec.acquire()
        return LoadedRecSession(env, activeDet, activeRec, cachedDict)
    }

    private fun openAndCacheRecSession(
        env: OrtEnvironment,
        stamp: String,
        recFile: File,
        detFile: File?,
        dictionary: List<String>,
    ): LoadedRecSession {
        detSession?.retire()
        recSession?.retire()
        detSession = null
        recSession = null
        var newRec: ManagedSession? = null
        var newDet: ManagedSession? = null
        var installed = false
        try {
            val (rec, det) = OrtSession.SessionOptions().use { opts ->
                configureOrtSessionOptions(opts, lowMemory = false)
                val r = ManagedSession(env.createSession(recFile.absolutePath, opts)).also { newRec = it }
                val d = detFile?.let { ManagedSession(env.createSession(it.absolutePath, opts)).also { s -> newDet = s } }
                r to d
            }
            det?.acquire()
            rec.acquire()
            recSession = rec
            detSession = det
            cachedDict = dictionary
            cachedStamp = stamp
            installed = true
            return LoadedRecSession(env, det, rec, cachedDict)
        } finally {
            if (!installed) {
                newRec?.let { runCatching { it.session.close() } }
                newDet?.let { runCatching { it.session.close() } }
            }
        }
    }

    private data class LoadedRecSession(
        val env: OrtEnvironment,
        val det: ManagedSession?,
        val rec: ManagedSession,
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
                val outH = if (shape.size >= 4) shape[2].toInt().takeIf { it > 0 } ?: targetH else targetH
                val outW = if (shape.size >= 4) shape[3].toInt().takeIf { it > 0 } ?: targetW else targetW
                val area = outH.toLong() * outW.toLong()
                if (area <= 0L || area > Int.MAX_VALUE) return@use emptyList()
                val fb = outTensor.floatBuffer
                val probMap = FloatArray(min(fb.remaining(), area.toInt()))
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
                val timeSteps = shape.getOrNull(1)?.toInt()?.takeIf { it > 0 } ?: return@use "" to 0f
                val numClasses = shape.getOrNull(2)?.toInt()?.takeIf { it > 1 } ?: return@use "" to 0f
                val total = timeSteps.toLong() * numClasses.toLong()
                if (total <= 0L || total > Int.MAX_VALUE) return@use "" to 0f
                val fb = outTensor.floatBuffer
                val logits = FloatArray(min(fb.remaining(), total.toInt()))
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
        ): List<NormalizedRect> = PaddleOnnxOcrHelpers.extractDbNetBoxes(probMap, width, height, threshold)

        fun sortBoxesReadingOrder(boxes: List<NormalizedRect>): List<NormalizedRect> =
            PaddleOnnxOcrHelpers.sortBoxesReadingOrder(boxes)

        fun decodeCtcGreedy(
            logits: FloatArray,
            timeSteps: Int,
            numClasses: Int,
            dict: List<String>,
        ): Pair<String, Float> = PaddleOnnxOcrHelpers.decodeCtcGreedy(logits, timeSteps, numClasses, dict)
    }
}
