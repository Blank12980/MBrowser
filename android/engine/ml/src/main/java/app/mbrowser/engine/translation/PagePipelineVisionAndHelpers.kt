package app.mbrowser.engine.translation

import android.graphics.Bitmap
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger


internal data class HybridCropCandidate(
    val rect: NormalizedRect,
    val parentBubble: NormalizedRect?,
    val isSfx: Boolean,
    val hint: String,
)

internal object PipelineLocalVision {
    suspend fun detectAndOcrImageLocal(
        host: PagePipelineHost,
        job: ImageJobInput,
        bytes: ByteArray,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<ImageTextRegion>? {
        val bitmap = decodeOcrBitmap(bytes, host.concurrency.maxImageDimensionPx) ?: return null
        try {
            val allLines = scanSlicesForOcrLines(host, bitmap, detDir, dbDetDir, recDir)
            val srcLang = host.settings.sourceLanguage.ifBlank { host.documentLanguage }.ifBlank { "und" }
            val ordered = sortAndBuildRegions(allLines, "web:${job.imageId}", srcLang, bitmap.width, bitmap.height)
            return ordered.withSoundEffects(host.settings.comicSoundEffects)
                .map { it.atSource(host.documentId, host.documentId, job.imageId) }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun scanSlicesForOcrLines(
        host: PagePipelineHost,
        bitmap: Bitmap,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<OcrLine> {
        val slices = computeGutterSlices(bitmap)
        val allLines = mutableListOf<OcrLine>()
        for (slice in slices) {
            currentCoroutineContext().ensureActive()
            val tile = if (slices.size == 1) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, 0, slice.yStart, bitmap.width, slice.height)
            }
            try {
                if (!tileHasTextEnergy(tile)) continue
                val dets = detDir?.let { detectComicRegions(tile, it) }.orEmpty()
                val tileLines = runLocalOcrForTile(host, tile, dets, dbDetDir, recDir)
                val laidOut = if (dets.isEmpty()) tileLines else attachComicLayout(tileLines, dets)
                laidOut.filter { it.text.isNotBlank() }.forEach { line ->
                    allLines += line.copy(
                        bounds = mapTileRectToFull(line.bounds, slice, bitmap.height),
                        speechBubble = line.speechBubble?.let { mapTileRectToFull(it, slice, bitmap.height) },
                    )
                }
            } finally {
                if (tile !== bitmap) tile.recycle()
            }
        }
        return allLines
    }

    private suspend fun runLocalOcrForTile(
        host: PagePipelineHost,
        tile: Bitmap,
        detections: List<ComicDetection>,
        dbDetDir: File?,
        recDir: File?,
    ): List<OcrLine> {
        val mangaDir = host.models.installedPath("manga-ocr")
        val lang = host.settings.sourceLanguage.ifBlank { host.documentLanguage }.lowercase(Locale.ROOT)
        val useManga = host.settings.effectiveOcr() == TranslationOcr.MANGA && lang.startsWith("ja") && mangaDir != null
        val mangaBoxes = if (useManga) resolveMangaBoxes(host, tile, detections, dbDetDir) else emptyList()
        val canUseCrops = !useManga && recDir != null && detections.isNotEmpty()
        val cropBoxes = if (canUseCrops) comicRecognitionAreas(detections) else emptyList()

        return when {
            mangaBoxes.isNotEmpty() -> mangaOcr(tile, mangaBoxes, mangaDir!!)
            cropBoxes.isNotEmpty() -> {
                host.ocrManager.recognizeTranslationPaddleCrops(tile, cropBoxes, recDir!!, dbDetDir)
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull() ?: mlKitFallback(tile, lang)
            }
            dbDetDir != null && recDir != null -> {
                host.ocrManager.recognizeTranslationPaddle(tile, dbDetDir, recDir)
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()?.lines ?: mlKitFallback(tile, lang)
            }
            else -> mlKitFallback(tile, lang)
        }
    }

    private fun resolveMangaBoxes(
        host: PagePipelineHost,
        tile: Bitmap,
        detections: List<ComicDetection>,
        dbDetDir: File?,
    ): List<NormalizedRect> = when {
        detections.isNotEmpty() -> comicRecognitionAreas(detections)
        dbDetDir != null -> host.ocrManager.paddle.detectTranslationRegions(tile, dbDetDir)
        else -> emptyList()
    }

    private suspend fun mlKitFallback(tile: Bitmap, lang: String): List<OcrLine> =
        runCatching { mlKitOcr(tile, lang.ifBlank { "en" }) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())

    suspend fun extractHybridCropsForImage(
        host: PagePipelineHost,
        capture: CapturedPipelineImage,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<HybridCropCandidate>? {
        val bitmap = decodeOcrBitmap(capture.bytes, host.concurrency.maxImageDimensionPx) ?: return null
        try {
            val slices = computeGutterSlices(bitmap)
            val candidates = mutableListOf<HybridCropCandidate>()
            for (slice in slices) {
                currentCoroutineContext().ensureActive()
                val tile = if (slices.size == 1) {
                    bitmap
                } else {
                    Bitmap.createBitmap(bitmap, 0, slice.yStart, bitmap.width, slice.height)
                }
                try {
                    if (tileHasTextEnergy(tile)) {
                        candidates += extractSliceHybridCrops(
                            host, tile, slice, bitmap.height, detDir, dbDetDir, recDir,
                        )
                    }
                } finally {
                    if (tile !== bitmap) tile.recycle()
                }
            }
            return candidates
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun extractSliceHybridCrops(
        host: PagePipelineHost,
        tile: Bitmap,
        slice: GutterSlice,
        fullHeight: Int,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<HybridCropCandidate> {
        val dets = detDir?.let { detectComicRegions(tile, it) }.orEmpty()
        val rawBoxes = selectHybridBoxCandidates(dets, tile, dbDetDir, host.ocrManager.paddle).ifEmpty {
            mlKitFallback(tile, host.documentLanguage.ifBlank { "en" }).map { it.bounds to false }
        }
        val keepSfxOrig = host.settings.comicSoundEffects == ComicSoundEffects.KEEP_ORIGINAL
        val filtered = rawBoxes.filterNot { (_, isSfx) -> isSfx && keepSfxOrig }
        val hints = if (filtered.isNotEmpty() && recDir != null && dets.isNotEmpty()) {
            val rects = filtered.map { it.first }
            host.ocrManager.recognizeTranslationPaddleCrops(tile, rects, recDir, dbDetDir)
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
        } else emptyList()

        return filtered.map { (rect, isSfx) ->
            val fullRect = mapTileRectToFull(rect, slice, fullHeight)
            val bubble = dets.firstOrNull { det ->
                det.kind == ComicDetectionKind.BUBBLE &&
                    det.bounds.contains(rect.centerX, rect.centerY, PipelineConsts.BUBBLE_CONTAINMENT_PAD)
            }?.let { mapTileRectToFull(it.bounds, slice, fullHeight) }
            HybridCropCandidate(fullRect, bubble, isSfx, collectOcrHintText(rect, hints))
        }
    }

    private fun sortAndBuildRegions(
        lines: List<OcrLine>,
        group: String,
        sourceLang: String,
        width: Int,
        height: Int,
    ): List<ImageTextRegion> {
        val deduped = dedupOcrLines(lines)
        val verticalCount = deduped.count { line ->
            line.bounds.height * height > line.bounds.width * width * PipelineConsts.VERTICAL_ASPECT_RATIO
        }
        val vertical = sourceLang.startsWith("ja") && verticalCount > deduped.size / 2
        val ordered = if (vertical) {
            deduped.sortedWith(
                compareBy<OcrLine> { ((it.speechBubble ?: it.bounds).top * PipelineConsts.VERT_ROW_BUCKETS).toInt() }
                    .thenByDescending { (it.speechBubble ?: it.bounds).right },
            )
        } else {
            deduped.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        }
        return ordered.mapIndexed { idx, line ->
            ImageTextRegion(
                block = TranslationBlock(
                    id = "$group:$idx",
                    text = line.text,
                    sourceLanguage = sourceLang,
                    kind = if (line.soundEffect) "sfx" else "dialogue",
                    imageGroup = group,
                ),
                bounds = line.bounds,
                speechBubble = line.speechBubble,
                angle = 0f,
            )
        }
    }

    private fun dedupOcrLines(lines: List<OcrLine>): List<OcrLine> {
        val deduped = mutableListOf<OcrLine>()
        for (line in lines) {
            val dupIdx = deduped.indexOfFirst { prior ->
                val iou = intersectionFraction(prior.bounds, line.bounds)
                (prior.text == line.text && iou > PipelineConsts.DUP_TEXT_IOU) || iou > PipelineConsts.DUP_BOX_IOU
            }
            if (dupIdx == -1) {
                deduped += line
            } else {
                val existing = deduped[dupIdx]
                val better = (existing.speechBubble == null && line.speechBubble != null) ||
                    line.confidence > existing.confidence
                if (better) deduped[dupIdx] = line
            }
        }
        return deduped
    }
}

internal object PipelineHelpers {
    fun learnGlossaryTerms(host: PagePipelineHost, sources: List<String>, translated: List<String>) {
        if (!host.settings.useSeriesGlossary || sources.isEmpty()) return
        val learned = host.glossaryCache.extractProperNouns(sources, translated)
        if (learned.isNotEmpty()) host.glossaryCache.update(host.sourceUrl, learned, host.incognito)
    }

    suspend fun applyRenderedOrOverlay(
        host: PagePipelineHost,
        capture: CapturedPipelineImage,
        regions: List<ImageTextRegion>,
        translations: Map<String, String>,
        canvas: PreparedCleanCanvas?,
        composeBitmap: Boolean,
    ): String? {
        if (composeBitmap && canvas != null) {
            val rendered = typesetOntoCleanCanvas(canvas, regions, translations)
            val dataUrl = try { encodeWebTranslationBitmap(rendered) } finally { rendered.recycle() }
            if (dataUrl != null && host.swapImage(capture, dataUrl)) return dataUrl
        }
        val overlays = regions.mapNotNull { r -> translations[r.block.id]?.let(r::overlay) }
        if (overlays.isNotEmpty()) host.applyOverlays(capture, overlays)
        return null
    }

    fun persistRenderedCache(
        host: PagePipelineHost,
        scope: PageTranslationCache.PageKey,
        regions: List<ImageTextRegion>,
        translations: Map<String, String>,
        canvas: PreparedCleanCanvas?,
        bytesKey: String,
        urlKey: String?,
        composeBitmap: Boolean,
        preEncodedDataUrl: String? = null,
    ) {
        if (composeBitmap && canvas != null) {
            val dataUrl = preEncodedDataUrl ?: run {
                val rendered = typesetOntoCleanCanvas(canvas, regions, translations)
                try { encodeWebTranslationBitmap(rendered) } finally { rendered.recycle() }
            }
            if (dataUrl != null) {
                host.cache.storeRedraw(scope, bytesKey, dataUrl)
                if (urlKey != null) host.cache.storeRedraw(scope, urlKey, dataUrl)
                return
            }
        }
        val overlays = regions.mapNotNull { r -> translations[r.block.id]?.let(r::overlay) }
        if (overlays.isNotEmpty()) {
            host.cache.storeOverlay(scope, bytesKey, overlays)
            if (urlKey != null) host.cache.storeOverlay(scope, urlKey, overlays)
        }
    }

    suspend fun tryServeFromCache(
        host: PagePipelineHost,
        imgCache: PageTranslationCache.PageKey,
        job: ImageJobInput,
        capture: CapturedPipelineImage?,
        cacheKey: String,
        total: Int,
        secondaryUrlKey: String? = null,
    ): Boolean {
        val effCapture = capture ?: CapturedPipelineImage(ByteArray(0), job.imageId, job.imageUrl, null)
        return if (host.composeImages || job.isSvgOrBg) {
            serveCachedRedraw(host, imgCache, job, effCapture, cacheKey, total, secondaryUrlKey)
        } else {
            serveCachedOverlay(host, imgCache, job, effCapture, cacheKey, total, secondaryUrlKey)
        }
    }

    private suspend fun serveCachedRedraw(
        host: PagePipelineHost,
        imgCache: PageTranslationCache.PageKey,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        cacheKey: String,
        total: Int,
        secondaryUrlKey: String?,
    ): Boolean {
        val redraw = host.cache.lookupRedraw(imgCache, cacheKey)
        var served = false
        if (redraw != null) {
            if (secondaryUrlKey != null) host.cache.storeRedraw(imgCache, secondaryUrlKey, redraw)
            served = host.swapImage(capture, redraw)
            if (served) {
                val cachedLabel = mlStr(R.string.ml_pipe_from_cache, "Translated from cache")
                val cachedDetail = mlStr(R.string.ml_pipe_photo_cached, "Photo %1\$d/%2\$d: cached", job.index + 1, total)
                host.onImageStage(job, ImageTranslationStage.DONE, PipelineConsts.PCT_DONE, cachedLabel, total)
                host.onImageCompleted(fromCache = true, detail = cachedDetail)
            }
        }
        return served
    }

    private suspend fun serveCachedOverlay(
        host: PagePipelineHost,
        imgCache: PageTranslationCache.PageKey,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        cacheKey: String,
        total: Int,
        secondaryUrlKey: String?,
    ): Boolean {
        val overlays = host.cache.lookupOverlay(imgCache, cacheKey) ?: return false
        if (secondaryUrlKey != null) host.cache.storeOverlay(imgCache, secondaryUrlKey, overlays)
        if (overlays.isEmpty()) {
            val noTextCached = mlStr(R.string.ml_pipe_no_text_cached, "No text found (cached)")
            host.onImageStage(job, ImageTranslationStage.NO_TEXT, PipelineConsts.PCT_DONE, noTextCached, total)
            host.onImageCompleted(fromCache = true, noText = true)
        } else {
            host.applyOverlays(capture, overlays)
            val cachedLabel = mlStr(R.string.ml_pipe_from_cache, "Translated from cache")
            val cachedDetail = mlStr(R.string.ml_pipe_photo_cached, "Photo %1\$d/%2\$d: cached", job.index + 1, total)
            host.onImageStage(job, ImageTranslationStage.DONE, PipelineConsts.PCT_DONE, cachedLabel, total)
            host.onImageCompleted(fromCache = true, detail = cachedDetail)
        }
        return true
    }

    fun storeEmptyResult(
        cache: PageTranslationCache,
        scope: PageTranslationCache.PageKey,
        job: ImageJobInput,
        bytesKey: String,
        urlKey: String?,
        composeBitmap: Boolean,
    ) {
        if (!composeBitmap && !job.isSvgOrBg) {
            cache.storeOverlay(scope, bytesKey, emptyList())
            if (urlKey != null) cache.storeOverlay(scope, urlKey, emptyList())
        }
    }

    fun pickFastLocalEngine(
        models: TranslationModelStore,
        settings: TranslationSettings,
        docLang: String,
        targetLang: String,
    ): Pair<TranslationEngineKind, String> {
        val tgt = targetLang.substringBefore('-').lowercase(Locale.ROOT)
        val explicitId = settings.effectiveMarianModelId(images = false)
        val explicitPack = if (explicitId.isNotBlank()) {
            models.packages.firstOrNull { it.id == explicitId && it.target == tgt && models.installed(it) }
        } else null
        val src = settings.sourceLanguage.ifBlank { docLang }.substringBefore('-').lowercase(Locale.ROOT)
        val langMatch = if (explicitPack == null && src.isNotBlank() && src != "und") {
            models.packages.firstOrNull {
                it.runtime in setOf("marian", "tflite") && it.source == src && it.target == tgt && models.installed(it)
            }
        } else null
        val chosen = explicitPack ?: langMatch
        return if (chosen != null) TranslationEngineKind.MARIAN to chosen.id else TranslationEngineKind.ML_KIT to ""
    }

    fun resolveRecPackDir(
        models: TranslationModelStore,
        settings: TranslationSettings,
        docLang: String,
    ): File? {
        val explicit = settings.paddleRecPackageId
        if (explicit.isNotBlank()) models.installedPath(explicit)?.let { return it }
        val lang = settings.sourceLanguage.ifBlank { docLang }.substringBefore('-').lowercase(Locale.ROOT)
        val order = when (lang) {
            "ko" -> listOf("paddle-v5-ko", "paddle-v6-rec", "paddle-v6-tiny-rec")
            "ru" -> listOf("paddle-v5-cyrillic", "paddle-v6-rec")
            else -> listOf("paddle-v6-tiny-rec", "paddle-v6-rec")
        }
        return order.firstNotNullOfOrNull { models.installedPath(it) }
    }

    fun seriesHost(url: String): String =
        runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("").ifBlank { "offline" }
}
