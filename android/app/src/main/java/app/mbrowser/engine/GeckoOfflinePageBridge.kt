package app.mbrowser.engine

import android.net.Uri
import org.mozilla.geckoview.GeckoSession
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages local offline archive and viewer HTML endpoints served to GeckoView over loopback HTTP.
 */
class GeckoOfflinePageBridge internal constructor(
    private val state: GeckoSharedRuntimeState,
    private val onContentPortInvalidated: (String) -> Unit,
) {
    private val offlineTabFiles = ConcurrentHashMap<String, File>()
    private val offlineTabUrls = ConcurrentHashMap<String, String>()
    private val offlineTabHtml = ConcurrentHashMap<String, ByteArray>()
    private val offlineServer = OfflinePageHttpServer()

    fun prepareOfflineFile(tabId: String, file: File) {
        offlineTabFiles[tabId] = file
    }

    fun prepareOfflineHtml(tabId: String, htmlContent: String) {
        offlineTabHtml[tabId] = htmlContent.toByteArray(Charsets.UTF_8)
    }

    fun openCachedPage(tabId: String, file: File) = state.runOnMain {
        onContentPortInvalidated(tabId)
        val targetUrl = registerOfflineFileUrl(tabId, file)
        state.sessions[tabId]?.load(
            GeckoSession.Loader().uri(targetUrl).flags(GeckoSession.LOAD_FLAGS_REPLACE_HISTORY),
        )
    }

    internal fun fileForTab(tabId: String): File? = offlineTabFiles[tabId]

    internal fun htmlForTab(tabId: String): ByteArray? = offlineTabHtml[tabId]

    internal fun urlForTab(tabId: String): String? = offlineTabUrls[tabId]

    internal fun isOwnOfflineUrl(url: String?): Boolean = offlineServer.isOwnOfflineUrl(url)

    internal fun hasOfflineTarget(tabId: String): Boolean =
        offlineTabFiles.containsKey(tabId) ||
            offlineTabUrls.containsKey(tabId) ||
            offlineTabHtml.containsKey(tabId)

    internal fun registerOfflineFileUrl(tabId: String, file: File): String =
        runCatching { offlineServer.registerFile(tabId, file) }
            .onSuccess { offlineTabUrls[tabId] = it }
            .getOrElse { Uri.fromFile(file).toString() }

    internal fun registerOfflineHtmlUrl(tabId: String, bytes: ByteArray): String {
        val url = offlineServer.registerBytes(tabId, bytes)
        offlineTabUrls[tabId] = url
        return url
    }

    internal fun clearTab(tabId: String) {
        offlineTabFiles.remove(tabId)
        offlineTabUrls.remove(tabId)
        offlineTabHtml.remove(tabId)
        offlineServer.unregister(tabId)
    }

    internal fun stop() {
        offlineTabFiles.clear()
        offlineTabUrls.clear()
        offlineTabHtml.clear()
        offlineServer.stop()
    }
}
