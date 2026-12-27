package app.mbrowser.viewmodel

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.PointImageContextState
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.UUID

private const val PMA_MAX_NAME_CHARS = 32
private const val PMA_MAX_TITLE_ALT = 36
private const val PMA_BYTES_PER_KB = 1024

internal data class PointImageDownloadArgs(
    val format: String,
    val quality: Int,
    val maxDimPx: Int,
)

internal suspend fun downloadPointImageTask(
    ctx: PointImageContextState,
    tab: BrowserTabState,
    args: PointImageDownloadArgs,
    cacheDir: File,
    downloadsDir: File,
    translationBridge: PointMediaTranslationBridge,
    navHooks: PointNavigationHooks,
    state: UiStateHolder,
) {
    val profileId = tab.profileId
    try {
        val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
        val rawBytes = fetched?.bytes ?: ByteArray(0)
        if (state.value.activeProfileId != profileId) return
        if (rawBytes.isEmpty()) {
            reportDownloadImageEmpty(state, ctx.contextId)
            return
        }
        val rootDir = if (tab.incognito) File(cacheDir, "incognito_media") else downloadsDir
        val (file, outBytes) = PointMediaExportHelper.saveDownloadedPointImage(
            downloadsDir = rootDir,
            imageUrl = ctx.imageUrl,
            rawBytes = rawBytes,
            origMime = fetched?.mimeType,
            format = args.format,
            quality = args.quality,
            maxDimPx = args.maxDimPx,
            maxNameChars = PMA_MAX_NAME_CHARS,
        )
        if (state.value.activeProfileId != profileId) {
            file.delete()
            return
        }
        recordDownloadedPointImageHelper(navHooks, state, ctx.imageUrl, args.format, file, rawBytes.size, outBytes.size, tab.incognito)
    } finally {
        state.update { st ->
            val cur = st.pointImageContext
            if (st.activeProfileId == profileId && cur?.contextId == ctx.contextId && cur.isDownloading) {
                st.copy(pointImageContext = cur.copy(isDownloading = false))
            } else {
                st
            }
        }
    }
}

internal suspend fun openPointImageInEditorTask(
    ctx: PointImageContextState,
    tab: BrowserTabState,
    translationBridge: PointMediaTranslationBridge,
    state: UiStateHolder,
) {
    val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
    val bytes = fetched?.bytes ?: ByteArray(0)
    if (bytes.isEmpty()) {
        state.setStatus(appStr(R.string.point_open_editor_failed, "Could not open image in editor"))
        return
    }
    val mime = fetched?.mimeType?.takeIf { it.startsWith("image/") } ?: "image/png"
    val title = ctx.alt.takeIf { it.isNotBlank() }?.take(PMA_MAX_TITLE_ALT)
        ?: Uri.parse(ctx.imageUrl).lastPathSegment?.takeIf { it.isNotBlank() }
        ?: appStr(R.string.common_image, "Image")
    state.update {
        it.copy(
            statusBanner = null,
            pointImageContext = null,
            localMedia = LocalMediaSource(title = title, bytes = bytes, mimeType = mime),
        )
    }
}

internal suspend fun openPointImageAsBlobTask(
    ctx: PointImageContextState,
    tab: BrowserTabState,
    translationBridge: PointMediaTranslationBridge,
    geckoEngine: MBrowserGeckoEngine,
    state: UiStateHolder,
) {
    val profileId = tab.profileId
    val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
    val bytes = fetched?.bytes ?: ByteArray(0)
    if (state.value.activeProfileId != profileId) return
    if (bytes.isEmpty()) {
        state.setStatus(appStr(R.string.point_open_blob_failed, "Could not open image as blob"))
        return
    }
    val mime = fetched?.mimeType?.takeIf { it.startsWith("image/") } ?: "image/png"
    val viewerHtml = PointMediaExportHelper.buildBlobViewerHtml(Base64.encodeToString(bytes, Base64.NO_WRAP), mime)
    val tabId = "blob-tab-${UUID.randomUUID()}"
    val newTab = PointMediaExportHelper.buildOpenBlobTabState(tabId, profileId, tab.incognito)
    geckoEngine.offline.prepareOfflineHtml(tabId, viewerHtml)
    state.update { cur ->
        if (cur.activeProfileId != profileId) cur
        else PointMediaExportHelper.applyOpenBlobTabUiState(cur, newTab, tabId)
    }
}

internal suspend fun executePointImageRefreshTask(
    ctx: PointImageContextState,
    tab: BrowserTabState,
    proxyPort: ProxyResolutionPort,
    geckoEngine: MBrowserGeckoEngine,
    state: UiStateHolder,
    isCurrent: (String, String) -> Boolean,
) {
    val docUrl = ctx.documentUrl ?: tab.url
    runCatching {
        val fetched = PointMediaExportHelper.fetchFreshPointImageBytes(proxyPort, geckoEngine, ctx, tab, docUrl)
        if (!isCurrent(tab.id, ctx.contextId)) return
        val bytes = fetched?.takeIf(ByteArray::isNotEmpty)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val mime = bounds.outMimeType?.takeIf { it.startsWith("image/", true) }
        if (bytes == null || mime == null) {
            updateRefreshErrorHelper(state, ctx.contextId, appStr(R.string.point_redownload_failed, "Could not re-download image."))
            return
        }
        val freshDataUrl = SiteImageCacheCodec.dataUrl(mime, bytes)
        PointMediaExportHelper.pushRefreshedImageToTab(geckoEngine, ctx, tab.id, freshDataUrl)
        applyRefreshedImageStateHelper(state, ctx, tab.id, freshDataUrl, bytes.size.toLong())
    }.onFailure { err ->
        if (err is CancellationException) throw err
        updateRefreshErrorHelper(state, ctx.contextId, appStr(R.string.point_refresh_image_error, "Error refreshing image."))
    }
    state.update { st ->
        val cur = st.pointImageContext
        if (st.activeProfileId == tab.profileId && cur?.contextId == ctx.contextId && cur.isRefreshingImage) {
            st.copy(pointImageContext = cur.copy(isRefreshingImage = false))
        } else {
            st
        }
    }
}

private fun reportDownloadImageEmpty(state: UiStateHolder, contextId: String) {
    state.update { st ->
        val cur = st.pointImageContext
        val errText = appStr(R.string.point_download_image_failed, "Could not download image")
        st.copy(
            pointImageContext = if (cur?.contextId == contextId) {
                cur.copy(isDownloading = false, errorMessage = errText)
            } else {
                cur
            },
            statusBanner = errText,
        )
    }
}

private fun recordDownloadedPointImageHelper(
    navHooks: PointNavigationHooks,
    state: UiStateHolder,
    imageUrl: String,
    format: String,
    file: File,
    rawSize: Int,
    outSize: Int,
    isIncognito: Boolean,
) {
    navHooks.upsertDownload(
        DownloadTaskEntry(
            id = "dl-img-${System.currentTimeMillis()}",
            filename = file.name,
            sourceUrl = imageUrl,
            localPath = file.absolutePath,
            kind = "image",
            downloadedBytes = file.length(),
            totalBytes = file.length(),
            resumable = false,
            completed = true,
            notificationPrivate = isIncognito,
            summary = appStr(
                R.string.point_compress_ratio_info,
                "%1\$s · %2\$d KB (was %3\$d KB)",
                format,
                outSize / PMA_BYTES_PER_KB,
                rawSize / PMA_BYTES_PER_KB,
            ),
        ),
    )
    state.update {
        it.copy(
            pointImageContext = null,
            statusBanner = appStr(
                R.string.point_saved_compressed_info,
                "Saved: %1\$s (%2\$d → %3\$d KB)",
                file.name,
                rawSize / PMA_BYTES_PER_KB,
                outSize / PMA_BYTES_PER_KB,
            ),
        )
    }
}

private fun applyRefreshedImageStateHelper(
    state: UiStateHolder,
    ctx: PointImageContextState,
    tabId: String,
    freshDataUrl: String,
    sizeBytes: Long,
) {
    val isCurrent = state.value.let { it.activeTabId == tabId && it.pointImageContext?.contextId == ctx.contextId }
    if (!isCurrent) return
    state.update { curState ->
        val cur = curState.pointImageContext ?: return@update curState
        if (cur.contextId != ctx.contextId) return@update curState
        curState.copy(
            pointImageContext = cur.copy(
                isRefreshingImage = false,
                isCachedLocally = false,
                showingTranslated = false,
                originalPreviewUrl = freshDataUrl,
                originalBytes = sizeBytes,
                errorMessage = null,
            ),
            statusBanner = appStr(R.string.point_image_refreshed, "Image refreshed"),
        )
    }
}

private fun updateRefreshErrorHelper(state: UiStateHolder, contextId: String, message: String) {
    state.update { st ->
        if (st.pointImageContext?.contextId != contextId) st
        else st.copy(pointImageContext = st.pointImageContext.copy(isRefreshingImage = false, errorMessage = message))
    }
}
