package app.mbrowser.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.decodeOcrBitmap
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.translateImageRedraw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID


internal data class PointCompletionOutcome(
    val error: String? = null,
    val dataUrl: String? = null,
    val source: CapturedImage? = null,
    val applied: Boolean = false,
    val cached: Boolean = false,
    val outputBytes: Long = 0L,
    val logs: List<AiRequestTelemetryDto> = emptyList(),
)


internal object PointMediaRedrawHelper {
    private const val ONE_HOUR_MS = 3_600_000L
    private const val MAX_QR_HOST = 28

    fun shareQrBitmap(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        cacheDir: File,
        bitmap: Bitmap,
        state: UiStateHolder,
        onShare: (File, String) -> Unit,
    ) {
        scope.launch(ioDispatcher) {
            val file = PointMediaExportHelper.buildQrShareFile(cacheDir, bitmap, ONE_HOUR_MS)
            if (file != null) onShare(file, "image/png")
            else state.setStatus(appStr(R.string.point_qr_prepare_failed, "Could not prepare QR code to share"))
        }
    }

    fun saveQrBitmap(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        appCacheDir: File,
        downloadsDir: File,
        bitmap: Bitmap,
        url: String,
        state: UiStateHolder,
        navHooks: PointNavigationHooks,
    ) {
        val profileId = state.value.activeProfileId
        val isIncognito = state.value.activeTab.incognito
        scope.launch(ioDispatcher) {
            val rootDir = if (isIncognito) File(appCacheDir, "incognito_media") else downloadsDir
            val saved = PointMediaExportHelper.saveQrBitmapFile(rootDir, url, bitmap, MAX_QR_HOST)
            if (state.value.activeProfileId != profileId) {
                saved?.second?.delete()
                return@launch
            }
            if (saved != null) {
                val (filename, dest) = saved
                if (!isIncognito) {
                    recordDownloadedQrBitmap(navHooks, state, url, filename, dest, false)
                } else {
                    state.setStatus(appStr(R.string.point_qr_saved, "QR code saved to Downloads"))
                }
            } else {
                state.setStatus(appStr(R.string.point_qr_save_failed, "Could not save QR code"))
            }
        }
    }
    fun openLinkContextFromImage(state: UiStateHolder, url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
        state.update { st ->
            st.copy(
                pointImageContext = null,
                pointLinkContext = PointLinkContextState(url = clean, text = st.pointImageContext?.alt.orEmpty()),
            )
        }
    }

    fun copyPointLink(geckoEngine: MBrowserGeckoEngine, state: UiStateHolder, url: String) {
        geckoEngine.actions.copyToClipboard(appStr(R.string.common_link, "Link"), url)
        state.update {
            it.copy(pointLinkContext = null, statusBanner = appStr(R.string.common_link_copied, "Link copied"))
        }
    }

    fun sharePointLink(geckoEngine: MBrowserGeckoEngine, state: UiStateHolder, title: String, url: String) {
        state.update { it.copy(pointLinkContext = null) }
        geckoEngine.actions.shareLink(title.ifBlank { url }, url)
    }
}

internal fun recordDownloadedQrBitmap(
    navHooks: PointNavigationHooks,
    state: UiStateHolder,
    url: String,
    filename: String,
    dest: java.io.File,
    isIncognito: Boolean,
) {
    navHooks.upsertDownload(
        DownloadTaskEntry(
            id = "dl-qr-${System.currentTimeMillis()}",
            filename = filename,
            sourceUrl = url,
            localPath = dest.absolutePath,
            totalBytes = dest.length(),
            downloadedBytes = dest.length(),
            completed = true,
            notificationPrivate = isIncognito,
            kind = "image",
        ),
    )
    state.setStatus(appStr(R.string.point_qr_saved, "QR code saved to Downloads"))
}
