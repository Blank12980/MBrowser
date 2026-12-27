package app.mbrowser.viewmodel

import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.CustomizationConfig
import java.net.URI
import java.util.Locale

object ChromeVisibilityPolicy {
    const val MULTI_TAP_SUPPRESS_SINGLE_TAP_MS = 450L
    const val DEFAULT_COOLDOWN_MS = 750

    fun isCooldownActive(
        nowMs: Long,
        lastTransitionMs: Long,
        cooldownMs: Int,
    ): Boolean {
        val required = cooldownMs.coerceAtLeast(0).toLong()
        return required > 0L && lastTransitionMs >= 0L && (nowMs - lastTransitionMs) < required
    }

    fun shouldHideOnScrollDown(
        customization: CustomizationConfig,
        currentlyHidden: Boolean,
        nowMs: Long,
        lastTransitionMs: Long,
    ): Boolean = customization.autoHideChrome &&
        !customization.chromePinned &&
        !currentlyHidden &&
        !isCooldownActive(nowMs, lastTransitionMs, customization.chromeToggleCooldownMs)

    fun shouldShowOnScrollUp(
        customization: CustomizationConfig,
        currentlyHidden: Boolean,
        manuallyHidden: Boolean,
        nowMs: Long,
        lastTransitionMs: Long,
    ): Boolean = currentlyHidden &&
        !manuallyHidden &&
        customization.chromeRevealMode == ChromeRevealMode.SCROLL_OR_DOUBLE_TAP &&
        !isCooldownActive(nowMs, lastTransitionMs, customization.chromeToggleCooldownMs)

    fun shouldHideOnSingleTap(
        customization: CustomizationConfig,
        currentlyHidden: Boolean,
        nowMs: Long,
        lastTransitionMs: Long,
        lastMultiTapMs: Long,
    ): Boolean = customization.autoHideChrome &&
        !customization.chromePinned &&
        customization.chromeHideOnSingleTap &&
        !currentlyHidden &&
        (nowMs - lastMultiTapMs) >= MULTI_TAP_SUPPRESS_SINGLE_TAP_MS &&
        !isCooldownActive(nowMs, lastTransitionMs, customization.chromeToggleCooldownMs)

    fun shouldShowOnMultiTap(
        customization: CustomizationConfig,
        currentlyHidden: Boolean,
        tapCount: Int,
        nowMs: Long,
        lastTransitionMs: Long,
    ): Boolean {
        val modeMatches = when (customization.chromeRevealMode) {
            ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            ChromeRevealMode.DOUBLE_TAP_ONLY -> tapCount >= 2
            ChromeRevealMode.TRIPLE_TAP_ONLY -> tapCount >= 3
            ChromeRevealMode.MANUAL_ONLY -> false
        }
        return currentlyHidden &&
            modeMatches &&
            !isCooldownActive(nowMs, lastTransitionMs, customization.chromeToggleCooldownMs)
    }

    fun shouldKeepChromeHiddenOnNavigation(
        customization: CustomizationConfig,
        currentlyHidden: Boolean,
        manuallyHidden: Boolean,
        previousUrl: String,
        nextUrl: String,
    ): Boolean {
        val prevHost = normalizedHost(previousUrl)
        val nextHost = normalizedHost(nextUrl)
        val sameHost = prevHost.isNotEmpty() && prevHost == nextHost
        return currentlyHidden && (
            manuallyHidden ||
                customization.chromeRevealMode != ChromeRevealMode.SCROLL_OR_DOUBLE_TAP ||
                (customization.keepChromeHiddenOnSameHostNavigation && sameHost)
            )
    }

    fun nextRevealMode(current: ChromeRevealMode): ChromeRevealMode {
        val all = ChromeRevealMode.entries
        return all[(current.ordinal + 1) % all.size]
    }

    private fun normalizedHost(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val parsedHost = runCatching { URI(trimmed).host.orEmpty() }.getOrDefault("")
        val candidate = if (parsedHost.isNotBlank()) {
            parsedHost
        } else {
            val authority = trimmed.substringAfter("://", "")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('@')
            if (authority.startsWith('[')) {
                authority.substringBefore(']').removePrefix("[")
            } else {
                authority.substringBefore(':')
            }
        }
        return candidate
            .trim()
            .removeSurrounding("[", "]")
            .trimEnd('.')
            .lowercase(Locale.ROOT)
            .removePrefix("www.")
    }
}
