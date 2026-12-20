package app.mbrowser.engine

import android.app.Activity
import android.graphics.Bitmap
import android.os.SystemClock
import app.mbrowser.R
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.lang.ref.WeakReference

private const val PAGE_SCROLL_TOP_TOLERANCE_PX = 6
private const val PAGE_SCROLL_SETTLE_MS = 250L

/**
 * Exposes page-level host interactions (Find-in-Page, Fullscreen/PiP, Print/Save PDF,
 * pixel capture, and top-of-scroll detection) on top of [GeckoSessionController].
 */
class GeckoPageActionsBridge internal constructor(
    private val sharedState: GeckoSharedRuntimeState,
    private val sessionController: GeckoSessionController,
    private val printBridge: GeckoPrintBridge,
    private val activitySetter: (WeakReference<Activity>?) -> Unit,
    private val viewSetter: (WeakReference<GeckoView>?) -> Unit,
    private val viewGetter: () -> GeckoView?,
) {
    fun attachActivity(activity: Activity?) {
        activitySetter(activity?.let(::WeakReference))
    }

    fun attachGeckoView(view: GeckoView?) {
        viewSetter(view?.let(::WeakReference))
    }

    fun setPipMode(inPip: Boolean) {
        sharedState.inPictureInPicture = inPip
        sharedState.visibleTabId?.let(sessionController::updateBackgroundMediaPolicy)
    }

    fun isTabAtScrollTop(tabId: String): Boolean =
        (sharedState.sessionScrollY[tabId] ?: 0) <= PAGE_SCROLL_TOP_TOLERANCE_PX

    /** At the top and not scrolled (e.g. by a fling) during the last [PAGE_SCROLL_SETTLE_MS]. */
    fun isTabSettledAtScrollTop(tabId: String): Boolean {
        if (!isTabAtScrollTop(tabId)) return false
        val changedAt = sharedState.sessionScrollChangedAtMs[tabId] ?: return true
        return SystemClock.uptimeMillis() - changedAt >= PAGE_SCROLL_SETTLE_MS
    }

    fun captureActiveTabPixels(onResult: (Bitmap?) -> Unit) = sharedState.runOnMain {
        val view = viewGetter()
        if (view == null || view.session == null || !view.isAttachedToWindow) {
            onResult(null)
            return@runOnMain
        }
        view.capturePixels().accept(
            { bitmap -> onResult(bitmap) },
            { _ -> onResult(null) },
        )
    }

    fun findInPage(
        tabId: String,
        query: String,
        flags: Int,
        onResult: (GeckoSession.FinderResult?) -> Unit,
    ) = sharedState.runOnMain {
        val session = sharedState.sessions[tabId]
        if (session == null || !session.isOpen || query.isEmpty()) {
            session?.takeIf { it.isOpen }?.finder?.clear()
            onResult(null)
            return@runOnMain
        }
        session.finder.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
        session.finder.find(query, flags).accept(
            { result -> onResult(result) },
            { _ -> onResult(null) },
        )
    }

    fun clearFindInPage(tabId: String) = sharedState.runOnMain {
        sharedState.sessions[tabId]?.takeIf { it.isOpen }?.finder?.clear()
    }

    fun exitFullScreen(tabId: String) = sharedState.runOnMain {
        sharedState.fullscreenTabs.remove(tabId)
        sharedState.sessions[tabId]?.takeIf { it.isOpen }?.exitFullScreen()
        sessionController.updateBackgroundMediaPolicy(tabId)
    }

    fun printActivePage(tabId: String): Boolean {
        val session = sharedState.sessions[tabId]?.takeIf { it.isOpen } ?: return false
        session.printPageContent()
        return true
    }

    fun saveActivePageAsPdf(
        tabId: String,
        targetFile: File,
        isPdfPage: Boolean,
        onComplete: (Result<File>) -> Unit,
    ) = sharedState.runOnMain {
        val session = sharedState.sessions[tabId]?.takeIf { it.isOpen }
        if (session == null) {
            onComplete(Result.failure(IllegalStateException(appStr(R.string.page_action_tab_inactive, "Tab is inactive"))))
            return@runOnMain
        }
        if (isPdfPage) {
            session.pdfFileSaver.save().accept(
                { resp ->
                    val body = resp?.body
                    if (body == null) {
                        onComplete(
                            Result.failure(
                                IllegalStateException(appStr(R.string.page_action_pdf_failed, "Could not get PDF")),
                            ),
                        )
                        return@accept
                    }
                    sharedState.uploadStagingExecutor.execute {
                        val res = runCatching {
                            targetFile.parentFile?.mkdirs()
                            body.use { inp -> targetFile.outputStream().use { out -> inp.copyTo(out) } }
                            targetFile
                        }
                        if (res.isFailure) targetFile.delete()
                        sharedState.mainHandler.post { onComplete(res) }
                    }
                },
                { err ->
                    onComplete(
                        Result.failure(err ?: IllegalStateException(appStr(R.string.page_action_pdf_error, "PDF error"))),
                    )
                },
            )
        } else {
            printBridge.saveSessionPdfToFile(session, targetFile, onComplete)
        }
    }
}
