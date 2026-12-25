package app.mbrowser.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoNavigationPolicyTest {
    @Test
    fun ignoresSyntheticAboutBlankBeforeCommitOrDuringPendingHttpOrOffline() {
        assertTrue(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "about:blank",
                hasCommittedUrl = false,
                hasOfflineTarget = false,
                pendingLoadPhase = null,
            ),
        )
        assertTrue(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "ABOUT:BLANK",
                hasCommittedUrl = false,
                hasOfflineTarget = false,
                pendingLoadPhase = null,
            ),
        )
        assertTrue(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "about:blank",
                hasCommittedUrl = true,
                hasOfflineTarget = false,
                pendingLoadPhase = PageLoadPhaseState(seq = 1L, url = "http://127.0.0.1:8080/article", committed = false),
            ),
        )
        assertTrue(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "about:blank",
                hasCommittedUrl = true,
                hasOfflineTarget = false,
                pendingLoadPhase = PageLoadPhaseState(seq = 2L, url = "https://example.com/page", committed = false),
            ),
        )
        assertTrue(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "about:blank",
                hasCommittedUrl = true,
                hasOfflineTarget = true,
                pendingLoadPhase = null,
            ),
        )
    }

    @Test
    fun doesNotIgnorePostCommitAboutBlankOrOtherNonHttpSchemes() {
        assertFalse(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "about:blank",
                hasCommittedUrl = true,
                hasOfflineTarget = false,
                pendingLoadPhase = null,
            ),
        )
        assertFalse(
            shouldIgnoreSyntheticBlankLocation(
                targetUrl = "about:blank",
                hasCommittedUrl = true,
                hasOfflineTarget = false,
                pendingLoadPhase = PageLoadPhaseState(seq = 1L, url = "https://example.com", committed = true),
            ),
        )
        listOf(
            "data:text/html,<h1>Fake</h1>",
            "blob:https://example.com/1",
            "about:srcdoc",
            "moz-extension://id/opt.html",
        ).forEach { schemeUrl ->
            assertFalse(
                "Expected $schemeUrl not to be ignored",
                shouldIgnoreSyntheticBlankLocation(
                    targetUrl = schemeUrl,
                    hasCommittedUrl = false,
                    hasOfflineTarget = false,
                    pendingLoadPhase = null,
                ),
            )
        }
    }
}
