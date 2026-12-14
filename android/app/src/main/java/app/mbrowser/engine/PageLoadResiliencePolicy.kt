package app.mbrowser.engine

import app.mbrowser.R
import org.mozilla.geckoview.WebRequestError

internal const val MAX_AUTO_LOAD_RETRIES = 3
internal const val FOREGROUND_EPOCH_BUMP_MIN_BG_MS = 60_000L
internal const val FOREGROUND_STALLED_RELOAD_MIN_ELAPSED_MS = 25_000L
internal const val FOREGROUND_STALLED_MAX_PROGRESS = 25
internal const val PROGRESS_COMPLETE = 100
internal const val PRE_COMMIT_PROGRESS_MAX = 99
internal const val RECENT_PAGE_LOAD_WINDOW_MS = 120_000L

private const val WATCHDOG_TIMEOUT_ATTEMPT_0_MS = 22_000L
private const val WATCHDOG_TIMEOUT_ATTEMPT_1_MS = 30_000L
private const val WATCHDOG_TIMEOUT_ATTEMPT_2_MS = 38_000L

private const val RETRY_DELAY_ATTEMPT_1_MS = 600L
private const val RETRY_DELAY_ATTEMPT_2_MS = 1_800L
private const val RETRY_DELAY_ATTEMPT_3_MS = 3_500L

private val PRE_COMMIT_WATCHDOG_TIMEOUTS_MS = longArrayOf(
    WATCHDOG_TIMEOUT_ATTEMPT_0_MS,
    WATCHDOG_TIMEOUT_ATTEMPT_1_MS,
    WATCHDOG_TIMEOUT_ATTEMPT_2_MS,
)

private val TRANSIENT_RETRY_DELAYS_MS = longArrayOf(
    RETRY_DELAY_ATTEMPT_1_MS,
    RETRY_DELAY_ATTEMPT_2_MS,
    RETRY_DELAY_ATTEMPT_3_MS,
)

internal data class PageLoadPhaseState(
    val seq: Long,
    val url: String,
    val committed: Boolean = false,
    val painted: Boolean = false,
    val lastProgress: Int = 0,
)

internal enum class WatchdogAction {
    KEEP,
    RESCHEDULE,
    CANCEL,
}

internal sealed interface AutoRetryDecision {
    data object None : AutoRetryDecision

    data class DeferUntilOnline(
        val reason: String,
    ) : AutoRetryDecision

    data class Retry(
        val nextAttempt: Int,
        val maxAttempts: Int,
        val delayMs: Long,
        val recycleSession: Boolean,
        val bumpEpoch: Boolean,
        val bypassCache: Boolean,
        val reason: String,
    ) : AutoRetryDecision
}

internal fun isSameBaseHttpUrl(first: String?, second: String?): Boolean {
    val firstHttp = first != null &&
        (first.startsWith("http://", ignoreCase = true) || first.startsWith("https://", ignoreCase = true))
    val secondHttp = second != null &&
        (second.startsWith("http://", ignoreCase = true) || second.startsWith("https://", ignoreCase = true))
    return firstHttp && secondHttp && first.orEmpty().substringBefore('#') == second.orEmpty().substringBefore('#')
}

internal fun computeWatchdogTimeoutMs(attempt: Int): Long {
    val idx = attempt.coerceIn(0, PRE_COMMIT_WATCHDOG_TIMEOUTS_MS.lastIndex)
    return PRE_COMMIT_WATCHDOG_TIMEOUTS_MS[idx]
}

internal fun shouldArmPreCommitWatchdog(phase: PageLoadPhaseState?): Boolean {
    val url = phase?.url ?: return false
    val isHttp = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
    return !phase.committed && !phase.painted && isHttp
}

internal fun onDocumentCommitted(
    phase: PageLoadPhaseState?,
    committedUrl: String,
): PageLoadPhaseState? = phase?.copy(url = committedUrl, committed = true)

internal fun onContentVisiblyRendered(phase: PageLoadPhaseState?): PageLoadPhaseState? =
    phase?.copy(committed = true, painted = true)

internal fun onNavigationProgress(
    phase: PageLoadPhaseState?,
    progress: Int,
): Pair<PageLoadPhaseState?, WatchdogAction> = when {
    phase == null -> null to WatchdogAction.CANCEL
    progress >= PROGRESS_COMPLETE -> phase.copy(lastProgress = PROGRESS_COMPLETE) to WatchdogAction.CANCEL
    phase.committed || phase.painted ->
        phase.copy(lastProgress = maxOf(phase.lastProgress, progress)) to WatchdogAction.CANCEL
    progress > phase.lastProgress && progress in 1..PRE_COMMIT_PROGRESS_MAX ->
        phase.copy(lastProgress = progress) to WatchdogAction.RESCHEDULE
    else -> phase to WatchdogAction.KEEP
}

internal fun transientErrorReasonOrNull(errorCode: Int): String? = when (errorCode) {
    WebRequestError.ERROR_SECURITY_SSL -> appStr(R.string.resilience_tls_handshake, "TLS handshake failed")
    WebRequestError.ERROR_UNKNOWN_HOST -> appStr(R.string.resilience_dns_pending, "waiting for DNS")
    WebRequestError.ERROR_NET_TIMEOUT -> appStr(R.string.resilience_conn_timeout, "connection timed out")
    WebRequestError.ERROR_OFFLINE -> appStr(R.string.resilience_offline, "offline")
    WebRequestError.ERROR_PROXY_CONNECTION_REFUSED,
    WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> appStr(R.string.resilience_proxy_failure, "proxy failure")
    WebRequestError.ERROR_NET_RESET,
    WebRequestError.ERROR_NET_INTERRUPT,
    WebRequestError.ERROR_CONNECTION_REFUSED,
    WebRequestError.ERROR_UNKNOWN_SOCKET_TYPE,
    WebRequestError.ERROR_CONTENT_CRASHED ->
        appStr(R.string.resilience_conn_reset, "connection interrupted (%1\$d)", errorCode)
    else -> null
}

internal fun decideLoadErrorRetry(
    errorCode: Int,
    errorCategory: Int,
    isHttp: Boolean,
    appInForeground: Boolean,
    isNetworkOnline: Boolean,
    currentAttempt: Int,
): AutoRetryDecision {
    val reason = if (isHttp && appInForeground) transientErrorReasonOrNull(errorCode) else null
    return when {
        reason == null -> AutoRetryDecision.None
        errorCode == WebRequestError.ERROR_OFFLINE || !isNetworkOnline ->
            AutoRetryDecision.DeferUntilOnline(appStr(R.string.resilience_waiting_network, "Waiting for network"))
        currentAttempt >= MAX_AUTO_LOAD_RETRIES -> AutoRetryDecision.None
        else -> {
            val nextAttempt = currentAttempt + 1
            val delayIdx = (nextAttempt - 1).coerceIn(0, TRANSIENT_RETRY_DELAYS_MS.lastIndex)
            val isProxyOrTimeout = errorCategory == WebRequestError.ERROR_CATEGORY_PROXY ||
                errorCode == WebRequestError.ERROR_NET_TIMEOUT
            val recycleSession = errorCode == WebRequestError.ERROR_CONTENT_CRASHED ||
                (nextAttempt >= MAX_AUTO_LOAD_RETRIES && isProxyOrTimeout)
            AutoRetryDecision.Retry(
                nextAttempt = nextAttempt,
                maxAttempts = MAX_AUTO_LOAD_RETRIES,
                delayMs = TRANSIENT_RETRY_DELAYS_MS[delayIdx],
                recycleSession = recycleSession,
                bumpEpoch = errorCode != WebRequestError.ERROR_UNKNOWN_HOST,
                bypassCache = false,
                reason = reason,
            )
        }
    }
}

internal fun decideWatchdogRetry(
    phase: PageLoadPhaseState?,
    isNetworkOnline: Boolean,
    currentAttempt: Int,
): AutoRetryDecision = when {
    !shouldArmPreCommitWatchdog(phase) -> AutoRetryDecision.None
    !isNetworkOnline ->
        AutoRetryDecision.DeferUntilOnline(appStr(R.string.resilience_waiting_network, "Waiting for network"))
    currentAttempt >= MAX_AUTO_LOAD_RETRIES -> AutoRetryDecision.None
    else -> {
        val nextAttempt = currentAttempt + 1
        AutoRetryDecision.Retry(
            nextAttempt = nextAttempt,
            maxAttempts = MAX_AUTO_LOAD_RETRIES,
            delayMs = 0L,
            recycleSession = nextAttempt >= MAX_AUTO_LOAD_RETRIES,
            bumpEpoch = true,
            bypassCache = false,
            reason = appStr(R.string.resilience_server_timeout, "Server response timeout"),
        )
    }
}

internal fun shouldBumpEpochOnForegroundResume(backgroundDurationMs: Long): Boolean =
    backgroundDurationMs >= FOREGROUND_EPOCH_BUMP_MIN_BG_MS

internal fun shouldReloadOnForegroundResume(
    stalledProgress: Int,
    elapsedMs: Long,
    hasFirstPaint: Boolean,
    isCommitted: Boolean,
): Boolean =
    !hasFirstPaint &&
        !isCommitted &&
        stalledProgress < FOREGROUND_STALLED_MAX_PROGRESS &&
        elapsedMs > FOREGROUND_STALLED_RELOAD_MIN_ELAPSED_MS
