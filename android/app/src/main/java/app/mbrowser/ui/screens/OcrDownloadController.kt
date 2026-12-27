package app.mbrowser.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.mbrowser.R
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrEngineManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.Proxy

private const val PADDLE_MODEL_HOST_URL = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main"
private const val TESSDATA_HOST_URL = "https://github.com/tesseract-ocr/tessdata_fast/raw/main"
private const val PADDLE_INITIAL_PROGRESS = 0.02f
private const val TESS_INITIAL_PROGRESS = 0.05f

@Stable
internal class OcrDownloadController(
    private val scope: CoroutineScope,
    private val ocrManager: OcrEngineManager,
    private val resolveProxy: (String) -> Proxy?,
) {
    var downloadLabel by mutableStateOf<String?>(null)
        private set
    var downloadProgress by mutableFloatStateOf(0f)
        private set
    var downloadError by mutableStateOf<String?>(null)
        private set
    var refreshTick by mutableIntStateOf(0)
        private set
    private var downloadJob: Job? = null

    fun bumpRefresh() {
        refreshTick++
    }

    fun setImportError(msg: String?) {
        downloadError = msg
    }

    fun cancel() {
        downloadJob?.cancel()
        downloadJob = null
        downloadLabel = null
    }

    fun startPaddleDownload(languageGroup: String) {
        if (downloadLabel != null) return
        val proxy = resolveProxy(PADDLE_MODEL_HOST_URL)
        if (proxy == null) {
            downloadError = appStr(R.string.ocr_download_err_title, "Download failed")
            return
        }
        downloadError = null
        downloadLabel = appStr(R.string.ocr_paddle_preparing, "Preparing PaddleOCR...")
        downloadProgress = PADDLE_INITIAL_PROGRESS
        downloadJob = scope.launch {
            try {
                ocrManager.store.downloadPaddleOcrPack(
                    languageGroup = languageGroup,
                    proxy = proxy,
                    onProgress = { stage, prog ->
                        downloadLabel = stage
                        downloadProgress = prog
                    },
                ).onSuccess {
                    downloadLabel = null
                    ocrManager.paddle.releaseSessions()
                    ocrManager.clearCache()
                    refreshTick++
                }.onFailure { err ->
                    downloadLabel = null
                    downloadError = err.message ?: appStr(R.string.ocr_paddle_failed, "Failed to download PaddleOCR")
                }
            } catch (cancelled: CancellationException) {
                downloadLabel = null
                throw cancelled
            } finally {
                downloadJob = null
            }
        }
    }

    fun startTesseractDownload(
        code: String,
        label: String,
        currentSettings: OcrSettings,
        onUpdateSettings: (OcrSettings) -> Unit,
    ) {
        if (downloadLabel != null) return
        val proxy = resolveProxy("$TESSDATA_HOST_URL/$code.traineddata")
        if (proxy == null) {
            downloadError = appStr(R.string.ocr_download_err_title, "Download failed")
            return
        }
        downloadError = null
        downloadLabel = appStr(R.string.ocr_downloading_pack, "Downloading %1\$s...", label)
        downloadProgress = TESS_INITIAL_PROGRESS
        downloadJob = scope.launch {
            try {
                ocrManager.store.downloadTesseractLanguage(
                    code = code,
                    proxy = proxy,
                    onProgress = { p -> downloadProgress = p },
                ).onSuccess {
                    downloadLabel = null
                    if (code !in currentSettings.languages) {
                        onUpdateSettings(currentSettings.copy(languages = currentSettings.languages + code))
                    }
                    ocrManager.clearCache()
                    refreshTick++
                }.onFailure { err ->
                    downloadLabel = null
                    downloadError = err.message ?: appStr(R.string.ocr_download_failed_title, "Download failed")
                }
            } catch (cancelled: CancellationException) {
                downloadLabel = null
                throw cancelled
            } finally {
                downloadJob = null
            }
        }
    }
}

@Composable
internal fun rememberOcrDownloadController(
    ocrManager: OcrEngineManager,
    resolveProxy: (String) -> Proxy?,
): OcrDownloadController {
    val scope = rememberCoroutineScope()
    return remember(ocrManager) { OcrDownloadController(scope, ocrManager, resolveProxy) }
}
