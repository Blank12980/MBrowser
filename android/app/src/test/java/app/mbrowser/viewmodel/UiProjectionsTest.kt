package app.mbrowser.viewmodel

import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationProgressState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
            downloads = listOf(DownloadTaskEntry(id = "dl-1", filename = "a.zip", sourceUrl = "https://a.example/a.zip", localPath = "/tmp/a.zip", downloadedBytes = 512L)),
            adBlockConfig = base.adBlockConfig.copy(totalBlockedCount = 42L),
            translationProgress = TranslationProgressState(active = true, totalTextBlocks = 10, completedTextBlocks = 4),
            imageTranslationStatuses = mapOf(
                "img-1" to ImageTranslationStatus("img-1", "https://a.example/1.png", ImageTranslationStage.TRANSLATING, 50),
            ),
            agentLiveReply = AgentLiveReply(conversationId = "c", text = "частичный ответ"),
            archiveProgress = mapOf("a" to ArchiveProgress("a", "tab-1", "p", "Страница", progress = 0.4f)),
        )
        assertNotEquals(base, loading)
        assertEquals(base.withoutLiveFields(), loading.withoutLiveFields())

        val adBlockToggled = base.copy(adBlockConfig = AdBlockConfig(adGuardEnabled = false, totalBlockedCount = 9L))
        assertNotEquals(base.withoutLiveFields(), adBlockToggled.withoutLiveFields())
        assertFalse(adBlockToggled.withoutLiveFields().adBlockConfig.adGuardEnabled)
        assertEquals(0L, adBlockToggled.withoutLiveFields().adBlockConfig.totalBlockedCount)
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

    @Test
    fun uiStateHolderAndDerivedPropertiesReflectIncognitoAndInitialState() {
        val holder = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(BrowserTabState(id = "t-priv", profileId = "p1", incognito = true, url = "https://p.test")),
                activeTabId = "t-priv",
                agentConversations = listOf(AgentConversation(id = "pub", title = "Public", messages = listOf(AgentChatMessage("m1", true, "chat", "hi")))),
                privateAgentConversations = listOf(AgentConversation(id = "priv", title = "Private", messages = listOf(AgentChatMessage("m2", true, "chat", "secret")))),
                activeAgentConversationId = "priv",
            ),
        )
        assertEquals("priv", holder.value.currentSessionConversations.single().id)
        assertEquals("secret", holder.value.agentMessages.single().text)
        holder.setStatus("Готово")
        assertEquals("Готово", holder.value.statusBanner)

        val profile = BrowserProfile(id = "p1", name = "Main", initials = "M")
        val homeUrl = "https://start.example"
        val homeTab = BrowserTabState(id = "t-home", profileId = "p1", title = "Новая вкладка", url = homeUrl)
        val builtHome = buildInitialUiState(
            profilesList = listOf(profile),
            activeProf = profile,
            profileState = PersistedProfileState(customization = CustomizationConfig(homepageUrl = homeUrl)),
            activeTab = homeTab,
            initialPasswords = emptyList(),
        )
        assertTrue(builtHome.showNewTabHome)
        assertEquals("", builtHome.addressInput)

        val regularTab = BrowserTabState(id = "t-doc", profileId = "p1", title = "Article", url = "https://news.example/1")
        val builtRegular = buildInitialUiState(
            profilesList = listOf(profile),
            activeProf = profile,
            profileState = PersistedProfileState(customization = CustomizationConfig(homepageUrl = homeUrl)),
            activeTab = regularTab,
            initialPasswords = emptyList(),
        )
        assertFalse(builtRegular.showNewTabHome)
        assertEquals("https://news.example/1", builtRegular.addressInput)

        // BUG-042 & BUG-074: persisted readerMode resets to false; incognito new tab stays home
        val readerTab = BrowserTabState(id = "t-r", profileId = "p1", title = "Story", url = "https://news.example/2", readerMode = true)
        val builtReader = buildInitialUiState(
            profilesList = listOf(profile),
            activeProf = profile,
            profileState = PersistedProfileState(tabs = listOf(readerTab), customization = CustomizationConfig(homepageUrl = homeUrl)),
            activeTab = readerTab,
            initialPasswords = emptyList(),
        )
        assertFalse(builtReader.activeTab.readerMode)
        assertNull(builtReader.readerArticle)

        val privHome = BrowserTabState(id = "t-p", profileId = "p1", title = "Инкогнито", url = homeUrl, incognito = true)
        val builtPrivHome = buildInitialUiState(
            profilesList = listOf(profile),
            activeProf = profile,
            profileState = PersistedProfileState(tabs = listOf(privHome), customization = CustomizationConfig(homepageUrl = homeUrl)),
            activeTab = privHome,
            initialPasswords = emptyList(),
        )
        assertTrue(builtPrivHome.showNewTabHome)
        assertEquals("", builtPrivHome.addressInput)
    }
}
