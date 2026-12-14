package app.mbrowser.viewmodel

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.ImageExportFormat
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationSettings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal object PublicMediaStore {
    private const val MIN_SCOPED_STORAGE_SDK = 29

    fun saveBytesToPublicGallery(
        resolver: ContentResolver,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
    ): Uri? = runCatching {
        if (Build.VERSION.SDK_INT >= MIN_SCOPED_STORAGE_SDK) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MBrowser")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MBrowser").apply { mkdirs() }
            val out = File(dir, filename).apply { writeBytes(bytes) }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, out.absolutePath)
            }
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }
    }.getOrNull()

    fun decodeImageDataUrlOrBase64(dataUrl: String): Pair<ByteArray, String>? {
        val trimmed = dataUrl.trim()
        if (trimmed.isBlank()) return null
        val header = trimmed.substringBefore("base64,", "")
        val b64 = if (trimmed.contains("base64,")) trimmed.substringAfter("base64,") else trimmed
        val bytes = runCatching { Base64.decode(b64.trim(), Base64.DEFAULT) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val mime = header.removePrefix("data:").substringBefore(';').trim().takeIf { it.startsWith("image/") }
            ?: run {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                opts.outMimeType ?: "image/png"
            }
        return bytes to mime
    }
}

internal data class PageImageInput(
    val id: String,
    val key: String,
    val alt: String,
    val bytes: ByteArray,
    val mimeType: String,
) {
    fun payload(host: String): JSONObject = JSONObject()
        .put("id", id)
        .put("host", host)
        .put("mimeType", mimeType)
        .put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        .put("alt", alt)
}

internal data class CapturedImage(
    val bytes: ByteArray,
    val mimeType: String,
    val imageId: String,
    val sourceUrl: String,
    val documentId: String?,
    val documentUrl: String?,
    val version: Int?,
) {
    fun message(json: JSONObject, showTranslated: Boolean) {
        json.put("imageId", imageId).put("imageUrl", sourceUrl).put("showTranslated", showTranslated)
        documentId?.let { json.put("documentId", it) }
        documentUrl?.let { json.put("documentUrl", it) }
        version?.let { json.put("imageVersion", it) }
    }
}

internal interface PointMediaTranslationBridge {
    suspend fun captureImage(
        imageId: String,
        imageUrl: String,
        tab: BrowserTabState,
        documentId: String? = null,
        documentUrl: String? = null,
    ): CapturedImage?

    fun emitImageStatuses(
        tab: BrowserTabState,
        documentId: String?,
        documentUrl: String?,
        updates: List<ImageTranslationStatus>,
    )

    suspend fun translateRasterWithEngine(
        bitmap: Bitmap,
        tab: BrowserTabState,
        targetLanguage: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        allowNoText: Boolean,
        useCache: Boolean,
    ): Bitmap

    fun redrawPayload(
        images: List<PageImageInput>,
        host: String,
        targetLanguage: String,
        primary: ResolvedAiModelRuntime,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject
}

internal interface PointNavigationHooks {
    fun createTab(incognito: Boolean = false, url: String? = null)
    fun navigateToUrl(rawInput: String)
    fun upsertDownload(entry: DownloadTaskEntry)
}

internal object PointMediaExportHelper {
    private const val FULL_PCT = 100
    private const val API_WEBP_LOSSY = 30
    private const val MIN_IMG_QUALITY = 10
    private const val STRIP_ASPECT_RATIO = 2.2f
    private const val MIN_SHORT_CAP = 768
    private const val MAX_SHORT_CAP = 1600
    private const val STRIP_PIXEL_TARGET = 12_000_000
    private const val MAX_PIXEL_BUDGET = 16_000_000
    private const val MIN_DIM_FLOOR = 256
    private const val MAX_DIM_CAP = 2048

    fun reencodePointImage(
        rawBytes: ByteArray,
        origMime: String?,
        format: String,
        quality: Int,
        maxDimPx: Int,
    ): Pair<ByteArray, String> {
        val kind = ImageExportFormat.fromWireOrLegacy(format)
        if (kind == ImageExportFormat.ORIGINAL && maxDimPx <= 0) {
            val origExt = when {
                origMime?.contains("png", true) == true -> "png"
                origMime?.contains("webp", true) == true -> "webp"
                else -> "jpg"
            }
            return rawBytes to origExt
        }
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes to "bin"
        val scaled = scaleBitmapIfNeeded(bmp, maxDimPx)
        val compressFmt = resolveCompressFormat(format)
        val targetExt = kind.extension ?: "webp"
        val baos = ByteArrayOutputStream()
        scaled.compress(compressFmt, quality.coerceIn(MIN_IMG_QUALITY, FULL_PCT), baos)
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        return baos.toByteArray() to targetExt
    }

    private fun resolveCompressFormat(format: String): Bitmap.CompressFormat = when (format) {
        "PNG" -> Bitmap.CompressFormat.PNG
        "JPEG" -> Bitmap.CompressFormat.JPEG
        else -> if (Build.VERSION.SDK_INT >= API_WEBP_LOSSY) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
    }

    private fun scaleBitmapIfNeeded(bmp: Bitmap, maxDimPx: Int): Bitmap {
        if (maxDimPx <= 0) return bmp
        val longSide = max(bmp.width, bmp.height)
        val shortSide = minOf(bmp.width, bmp.height).coerceAtLeast(1)
        val aspect = longSide.toFloat() / shortSide.toFloat()
        val needScale = if (aspect > STRIP_ASPECT_RATIO) shortSide > maxDimPx else longSide > maxDimPx
        if (!needScale) return bmp
        val scale = if (aspect > STRIP_ASPECT_RATIO) maxDimPx.toFloat() / shortSide.toFloat() else maxDimPx.toFloat() / longSide.toFloat()
        return Bitmap.createScaledBitmap(
            bmp,
            (bmp.width * scale).roundToInt().coerceAtLeast(1),
            (bmp.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
    }

    fun toModelInput(source: CapturedImage, maxDimension: Int): Pair<ByteArray, String>? {
        if (source.mimeType in setOf("image/png", "image/jpeg", "image/webp")) return source.bytes to source.mimeType
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val sampleSize = computeModelInputSampleSize(w, h, maxDimension)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size, opts) ?: return null
        return try {
            val encoded = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.PNG, FULL_PCT, encoded)) encoded.toByteArray() to "image/png" else null
        } finally {
            bitmap.recycle()
        }
    }

    private fun computeModelInputSampleSize(w: Int, h: Int, maxDimension: Int): Int {
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h).coerceAtLeast(1)
        val aspect = longSide.toFloat() / shortSide.toFloat()
        var sampleSize = 1
        if (aspect > STRIP_ASPECT_RATIO) {
            val shortCap = maxDimension.coerceIn(MIN_SHORT_CAP, MAX_SHORT_CAP)
            while (shortSide / sampleSize / 2 >= shortCap && (w / sampleSize) * (h / sampleSize) > STRIP_PIXEL_TARGET) sampleSize *= 2
            while ((w / sampleSize) * (h / sampleSize) > MAX_PIXEL_BUDGET) sampleSize *= 2
        } else {
            while (longSide / sampleSize > maxDimension.coerceIn(MIN_DIM_FLOOR, MAX_DIM_CAP) * 2) sampleSize *= 2
        }
        return sampleSize
    }

    fun buildBlobViewerHtml(b64: String, mime: String): String = """
        <!doctype html>
        <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>Blob Image</title>
        <style>
        body{margin:0;min-height:100vh;background:#111311;color:#f3f2e9;font-family:sans-serif;display:flex;flex-direction:column}
        header{padding:10px 14px;background:#1c1f1c;border-bottom:1px solid #353b35;font:12px/1.4 monospace;word-break:break-all}
        main{flex:1;display:flex;align-items:center;justify-content:center;padding:12px}
        img{max-width:100%;max-height:85vh;object-fit:contain;border-radius:8px}
        </style></head>
        <body>
        <header id="hdr">${appStr(R.string.blob_creating_url, "Creating blob: URL...")}</header>
        <main><img id="preview" alt="Blob preview"/></main>
        <script>
        const bin = atob("$b64");
        const arr = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
        const blob = new Blob([arr], { type: "$mime" });
        const url = URL.createObjectURL(blob);
        document.getElementById("hdr").textContent = url + " (" + Math.round(blob.size / 1024) + " KB)";
        document.getElementById("preview").src = url;
        </script>
        </body></html>
    """.trimIndent()

    fun buildQrShareFile(cacheDir: File, bitmap: Bitmap, oneHourMs: Long): File? {
        val dir = File(cacheDir, "qr_share").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > oneHourMs) it.delete() }
        val file = File(dir, "qr_${System.currentTimeMillis()}.png")
        val ok = runCatching {
            file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, FULL_PCT, out) }
            file.exists() && file.length() > 0L
        }.getOrDefault(false)
        return file.takeIf { ok }
    }

    fun saveQrBitmapFile(downloadsDir: File, url: String, bitmap: Bitmap, maxQrHost: Int): Pair<String, File>? {
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_").take(maxQrHost).ifBlank { "link" }
        val filename = "qr_${host}_${System.currentTimeMillis()}.png"
        val dest = File(downloadsDir, filename).apply { parentFile?.mkdirs() }
        val ok = runCatching {
            dest.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, FULL_PCT, out) }
            dest.exists() && dest.length() > 0L
        }.getOrDefault(false)
        return (filename to dest).takeIf { ok }
    }

    fun writeSharedPointImage(cacheDir: File, bytes: ByteArray, mimeType: String): File {
        val ext = when {
            mimeType.contains("webp", true) -> "webp"
            mimeType.contains("jpeg", true) || mimeType.contains("jpg", true) -> "jpg"
            else -> "png"
        }
        val shareDir = File(cacheDir, "shared").apply { mkdirs() }
        return File(shareDir, "share_${System.currentTimeMillis()}.$ext").apply { writeBytes(bytes) }
    }

    fun saveDownloadedPointImage(
        downloadsDir: File,
        imageUrl: String,
        rawBytes: ByteArray,
        origMime: String?,
        format: String,
        quality: Int,
        maxDimPx: Int,
        maxNameChars: Int,
    ): Pair<File, ByteArray> {
        val (outBytes, ext) = reencodePointImage(rawBytes, origMime, format, quality, maxDimPx)
        val baseName = Uri.parse(imageUrl).lastPathSegment?.substringBeforeLast('.')
            ?.replace(Regex("[^a-zA-Z0-9_-]"), "_")?.take(maxNameChars)?.ifBlank { "image" } ?: "image"
        downloadsDir.mkdirs()
        val filename = "${baseName}_${System.currentTimeMillis() / MILLIS_PER_SEC}.$ext"
        val file = File(downloadsDir, filename).apply { writeBytes(outBytes) }
        return file to outBytes
    }

    private const val MILLIS_PER_SEC = 1000L
    private const val BYTES_PER_KB = 1024.0
    private const val SWAP_LEGACY_TIMEOUT_MS = 4_000L
    private const val REFRESH_DOM_TIMEOUT_MS = 7_600L
    private const val MAX_REFRESH_BYTES = 12 * 1024 * 1024

    fun buildCachedImageTelemetry(
        imageId: String,
        cachedUrl: String,
        outputBytes: Long,
        durationMs: Long,
    ): app.mbrowser.rust.AiRequestTelemetryDto = app.mbrowser.rust.AiRequestTelemetryDto(
        id = "image-cache-${java.util.UUID.randomUUID()}",
        timestampMs = System.currentTimeMillis(),
        feature = "translate_image",
        provider = appStr(R.string.mbrowser_cache_provider, "MBrowser Cache"),
        modelName = "",
        role = app.mbrowser.data.AiModelRole.IMAGE_GENERATE.wire,
        status = "cached",
        proxyUsed = "local_cache",
        responseImages = listOf(
            app.mbrowser.rust.PromptImageRefDto(
                label = appStr(R.string.point_cache_label_suffix, "%1\$s (cached)", imageId.ifBlank { "image" }),
                dataUrl = cachedUrl,
                compressedKb = outputBytes.toDouble() / BYTES_PER_KB,
            ),
        ),
        totalDurationMs = durationMs,
    )

    suspend fun fetchFreshPointImageBytes(
        proxyPort: ProxyResolutionPort,
        geckoEngine: app.mbrowser.engine.MBrowserGeckoEngine,
        ctx: app.mbrowser.data.PointImageContextState,
        tab: BrowserTabState,
        docUrl: String,
    ): ByteArray? = proxyPort.fetchBytesWithProxy(
        url = ctx.imageUrl,
        incognito = tab.incognito,
        imageDocumentUrl = docUrl,
        maxBytes = MAX_REFRESH_BYTES,
        bypassCache = true,
    )?.first ?: geckoEngine.requestTabCommand("fetchImageBase64", tab.id, timeoutMs = REFRESH_DOM_TIMEOUT_MS) {
        ctx.documentId?.let { put("documentId", it) }
        ctx.documentUrl?.let { put("documentUrl", it) }
        put("imageId", ctx.imageId)
        put("imageUrl", ctx.imageUrl)
        put("bypassCache", true)
    }?.optString("dataUrl").orEmpty().takeIf { it.startsWith("data:", true) }
        ?.let { proxyPort.fetchBytesWithProxy(it, maxBytes = MAX_REFRESH_BYTES)?.first }

    suspend fun pushRefreshedImageToTab(
        geckoEngine: app.mbrowser.engine.MBrowserGeckoEngine,
        ctx: app.mbrowser.data.PointImageContextState,
        tabId: String,
        freshDataUrl: String,
    ) {
        val item = JSONObject()
            .put("imageId", ctx.imageId)
            .put("imageUrl", ctx.imageUrl)
            .put("dataUrl", freshDataUrl)
            .put("force", true)
        geckoEngine.requestTabCommand("applyCachedImages", tabId, timeoutMs = SWAP_LEGACY_TIMEOUT_MS) {
            ctx.documentId?.let { put("documentId", it) }
            ctx.documentUrl?.let { put("documentUrl", it) }
            put("items", org.json.JSONArray().put(item))
        }
    }

    fun buildOpenBlobTabState(
        tabId: String,
        profileId: String,
        incognito: Boolean,
    ): BrowserTabState = BrowserTabState(
        id = tabId,
        profileId = profileId,
        url = "archive://blob_${System.currentTimeMillis() % BLOB_URL_MOD}.html",
        title = appStr(R.string.blob_image_tab_title, "Image (blob)"),
        incognito = incognito,
    )

    fun applyCompletedPointTranslationState(
        ui: MBrowserUiState,
        tab: BrowserTabState,
        contextId: String,
        language: String,
        dataUrl: String?,
        source: CapturedImage?,
        applied: Boolean,
        cached: Boolean,
        outputBytes: Long,
        error: String?,
        logs: List<app.mbrowser.rust.AiRequestTelemetryDto>,
        originalPreview: String?,
    ): MBrowserUiState {
        val image = ui.pointImageContext
        return if (ui.activeTabId != tab.id || image?.contextId != contextId) {
            ui
        } else {
            val updatedContext = buildUpdatedPointContext(
                image, language, dataUrl, source, applied, outputBytes, error, originalPreview,
            )
            AiModelsCoordinator.appendLogsToState(ui, logs, tab.incognito).copy(
                pointImageContext = updatedContext,
                statusBanner = when {
                    error != null -> appStr(R.string.point_photo_translation_error, "Photo translation error: %1\$s", error)
                    cached -> appStr(R.string.point_cached_translation_status, "Image translation from cache")
                    applied -> appStr(R.string.point_image_translated, "Image translated")
                    else -> appStr(R.string.point_preview_ready, "Translation ready in preview")
                },
            )
        }
    }

    private fun buildUpdatedPointContext(
        image: app.mbrowser.data.PointImageContextState,
        language: String,
        dataUrl: String?,
        source: CapturedImage?,
        applied: Boolean,
        outputBytes: Long,
        error: String?,
        originalPreview: String?,
    ): app.mbrowser.data.PointImageContextState = image.copy(
        imageId = source?.imageId ?: image.imageId,
        imageUrl = source?.sourceUrl ?: image.imageUrl,
        documentId = source?.documentId ?: image.documentId,
        documentUrl = source?.documentUrl ?: image.documentUrl,
        targetLanguage = language,
        translatedLanguage = if (dataUrl != null) language else image.translatedLanguage,
        isTranslating = false,
        errorMessage = error,
        showingTranslated = dataUrl != null || image.showingTranslated,
        hasCachedTranslation = dataUrl != null || image.hasCachedTranslation,
        cachedDataUrl = dataUrl ?: image.cachedDataUrl,
        appliedToPage = if (dataUrl != null) applied else image.appliedToPage,
        originalPreviewUrl = originalPreview ?: image.originalPreviewUrl,
        originalBytes = source?.bytes?.size?.toLong() ?: image.originalBytes,
        compressedBytes = if (dataUrl != null) outputBytes else image.compressedBytes,
    )

    fun applyOpenBlobTabUiState(
        st: MBrowserUiState,
        newTab: BrowserTabState,
        tabId: String,
    ): MBrowserUiState = st.copy(
        tabs = listOf(newTab) + st.tabs,
        activeTabId = tabId,
        addressInput = "blob://image",
        showNewTabHome = false,
        activeScreen = MBrowserScreen.BROWSER,
        pointImageContext = null,
        statusBanner = appStr(R.string.point_opened_in_blob_tab, "Image opened in blob tab"),
    )

    suspend fun runNativeRasterTranslation(
        bridge: PointMediaTranslationBridge,
        source: CapturedImage,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        language: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        forceRegenerate: Boolean,
        computeDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        onStage: (ImageTranslationStage, Int, String) -> Unit,
    ): Pair<String, Long> {
        onStage(
            ImageTranslationStage.OCR,
            OCR_PCT,
            appStr(R.string.tr_recognizing_text_engine, "Recognizing text (%1\$s)…", settings.effectiveOcr().label),
        )
        val bitmap = checkNotNull(
            app.mbrowser.engine.translation.decodeOcrBitmap(source.bytes, cfg.maxImageDimensionPx),
        ) { appStr(R.string.tr_image_format_unsupported, "Image format not supported") }
        val rendered = try {
            onStage(
                ImageTranslationStage.TRANSLATING,
                TRANSLATE_PCT,
                appStr(R.string.point_translating_rendering_model, "Translating & rendering (%1\$s)…", engine.label),
            )
            bridge.translateRasterWithEngine(
                bitmap, tab, language, engine, settings, allowNoText = false, useCache = !forceRegenerate,
            )
        } finally {
            bitmap.recycle()
        }
        onStage(ImageTranslationStage.COMPOSING, COMPOSE_PCT, appStr(R.string.point_encoding_image, "Encoding final image…"))
        val encoded = try {
            kotlinx.coroutines.withContext(computeDispatcher) {
                ByteArrayOutputStream().use {
                    check(rendered.compress(Bitmap.CompressFormat.PNG, FULL_PCT, it)) {
                        appStr(R.string.point_assemble_image_failed, "Could not assemble image")
                    }
                    it.toByteArray()
                }
            }
        } finally {
            rendered.recycle()
        }
        return SiteImageCacheCodec.dataUrl("image/png", encoded) to encoded.size.toLong()
    }

    private const val BLOB_URL_MOD = 10_000L
    private const val OCR_PCT = 45
    private const val TRANSLATE_PCT = 70
    private const val COMPOSE_PCT = 88
}
