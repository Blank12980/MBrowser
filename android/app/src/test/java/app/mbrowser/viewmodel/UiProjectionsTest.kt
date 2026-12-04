package app.mbrowser.viewmodel

import app.mbrowser.data.PageLoadState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiProjectionsTest {
    private fun load(url: String, progress: Int = 0) = PageLoadState(
        tabId = "tab-1",
        targetUrl = url,
        host = url.substringAfter("://"),
        routeLabel = "Прямое соединение",
        startedAtMs = 1L,
        progress = progress,
    )

    @Test
    fun statesDifferingOnlyInLiveFieldsAreEqualAfterProjection() {
        val base = MBrowserUiState(activeTabId = "tab-1")
        val loading = base.copy(
            pageProgress = 45,
            activePageLoads = mapOf("tab-1" to load("https://a.example", 45)),
            agentLiveReply = AgentLiveReply(conversationId = "c", text = "частичный ответ"),
            archiveProgress = mapOf("a" to ArchiveProgress("a", "tab-1", "p", "Страница", progress = 0.4f)),
        )
        assertNotEquals(base, loading)
        assertEquals(base.withoutLiveFields(), loading.withoutLiveFields())
    }

    @Test
    fun projectionKeepsEverythingThatIsNotLive() {
        val changed = MBrowserUiState(activeTabId = "tab-1", showNewTabHome = false, statusBanner = "Готово")
        val projected = changed.withoutLiveFields()
        assertEquals("tab-1", projected.activeTabId)
        assertEquals("Готово", projected.statusBanner)
        assertNotEquals(MBrowserUiState().withoutLiveFields(), projected)
    }

    @Test
    fun pageLoadStatusSeparatesTransitionFromProgressOnlyLoading() {
        val idle = MBrowserUiState(activeTabId = "tab-1")
        assertEquals(PageLoadStatus(hasTransition = false, isLoading = false), idle.pageLoadStatus())

        val progressOnly = idle.copy(pageProgress = 40)
        assertEquals(PageLoadStatus(hasTransition = false, isLoading = true), progressOnly.pageLoadStatus())

        val finished = idle.copy(pageProgress = 100)
        assertEquals(PageLoadStatus(hasTransition = false, isLoading = false), finished.pageLoadStatus())

        val transition = idle.copy(activePageLoads = mapOf("tab-1" to load("https://a.example")), pageProgress = 100)
        assertEquals(PageLoadStatus(hasTransition = true, isLoading = true), transition.pageLoadStatus())

        val otherTab = idle.copy(activePageLoads = mapOf("tab-2" to load("https://b.example")))
        assertEquals(PageLoadStatus(hasTransition = false, isLoading = false), otherTab.pageLoadStatus())
    }

    @Test
    fun mappedStateValueIsComputedSynchronouslyFromTheSource() {
        val source = MutableStateFlow(7)
        val mapped = source.mapState { it / 10 }
        assertEquals(0, mapped.value)
        source.value = 25
        assertEquals(2, mapped.value)
    }

    @Test
    fun mappedStateEmitsOnlyWhenTheProjectedValueChanges() = runBlocking {
        val source = MutableStateFlow(1)
        val mapped = source.mapState { it / 10 }
        val collected = async(start = CoroutineStart.UNDISPATCHED) { mapped.take(3).toList() }

        for (next in listOf(2, 3, 9, 10, 11, 19, 20)) {
            source.value = next
            yield()
        }
        val values = withTimeout(5_000) { collected.await() }
        assertEquals(listOf(0, 1, 2), values)
    }

    @Test
    fun mappedStateReplayCacheHoldsTheCurrentValue() {
        val source = MutableStateFlow("abc")
        val mapped = source.mapState { it.length }
        assertTrue(mapped.replayCache == listOf(3))
    }
}
