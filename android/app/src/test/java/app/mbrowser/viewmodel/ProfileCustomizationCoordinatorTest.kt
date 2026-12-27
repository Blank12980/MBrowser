package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DefaultData
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.LocalDocumentSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileCustomizationCoordinatorTest {

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        var persistImmediateCalls = 0
        var persistDebouncedCalls = 0
        var deletedProfileIds = mutableListOf<String>()
        var savedProfiles: Pair<List<BrowserProfile>, String>? = null
        val statesByProfileId = mutableMapOf<String, PersistedProfileState>()
        val passwordsByProfileId = mutableMapOf<String, List<PasswordVaultEntry>>()

        override fun persistActiveProfile(immediate: Boolean) {
            if (immediate) persistImmediateCalls++ else persistDebouncedCalls++
        }
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) {
            savedProfiles = profiles to activeProfileId
        }
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState =
            statesByProfileId[profile.id] ?: PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> =
            passwordsByProfileId[profileId].orEmpty()
        override fun deleteProfileFiles(profileId: String) { deletedProfileIds += profileId }
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = "/tmp/cache/$profileId"
    }

    private class FakeMediaGateway : ProfileMediaGateway {
        var nextAvatarPath: String? = "/tmp/avatar.webp"
        var nextPresetPath: String? = "/tmp/preset.png"
        var nextBgPath: String? = "/tmp/bg.png"
        override fun saveCompressedAvatar(source: LocalDocumentSource): String? = nextAvatarPath
        override fun savePresetAvatar(presetIndex: Int, initials: String): String? = nextPresetPath
        override fun saveHomeBackgroundImage(uri: Uri): String? = nextBgPath
    }

    private class FakeHooks : ProfileSwitchHooks {
        val events = mutableListOf<String>()
        override fun pauseRunningDownloads(downloads: List<DownloadTaskEntry>) { events += "pause" }
        override fun abortActiveWorkAndCloseDocs() { events += "abort" }
        override fun closeAllEngineSessions() { events += "closeSessions" }
        override fun clearProfileEngineSessionContext(profileId: String) { events += "clearContext:$profileId" }
        override fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) {
            events += "prepareOffline:${tab.id}"
        }
        override fun restoreDownloadEntry(entry: DownloadTaskEntry): DownloadTaskEntry = entry.copy(paused = true)
        override fun switchRustCacheDir(profileId: String, cacheDirPath: String, maxCacheBytes: Long, perSiteQuotaBytes: Long) {
            events += "switchCache:$profileId:$cacheDirPath"
        }
        override fun syncEngineAndRefreshStats() { events += "syncStats" }
        override fun clearOcrCache() { events += "clearOcr" }
        override fun navigateBack() { events += "navigateBack" }
    }

    private fun build(
        state: UiStateHolder,
        scope: TestScope,
        persistence: FakePersistence = FakePersistence(),
        media: FakeMediaGateway = FakeMediaGateway(),
        hooks: FakeHooks = FakeHooks(),
    ): ProfileCustomizationCoordinator {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        return ProfileCustomizationCoordinator(
            state = state,
            persistence = persistence,
            mediaGateway = media,
            hooks = hooks,
            scope = scope,
            ioDispatcher = dispatcher,
        )
    }

    @Test
    fun createSwitchAndDeleteProfileMaintainsInvariants() = runTest {
        val defaultProf = DefaultData.defaultProfiles.first()
        val p2 = BrowserProfile(id = "prof-work", name = "Work", initials = "W", themePreference = ThemePreference.DARK)
        val persistence = FakePersistence()
        val hooks = FakeHooks()
        val state = UiStateHolder(MBrowserUiState(profiles = listOf(defaultProf, p2), activeProfileId = defaultProf.id))
        val p2Tab = BrowserTabState(id = "tab-work", profileId = p2.id, url = "https://work.example", title = "Work")
        persistence.statesByProfileId[p2.id] = PersistedProfileState(tabs = listOf(p2Tab), activeTabId = p2Tab.id)
        persistence.passwordsByProfileId[p2.id] = listOf(PasswordVaultEntry(id = "pw-w", domain = "work.example", username = "a", password = "b"))
        val coord = build(state, this, persistence, hooks = hooks)

        coord.createProfile("New Prof", "example.com", ThemePreference.DARK_HIGH_CONTRAST)
        assertEquals(3, state.value.profiles.size)
        val created = state.value.profiles.last()
        assertEquals("example.com", created.homepageUrl)
        assertEquals(created.id, state.value.activeProfileId)

        coord.switchProfile(p2.id)
        advanceUntilIdle()
        assertTrue(
            "switchRustCacheDir must receive new profileId ${p2.id}, events=${hooks.events}",
            hooks.events.any { it.startsWith("switchCache:${p2.id}:") },
        )
        assertEquals(p2.id, state.value.activeProfileId)
        assertEquals("tab-work", state.value.activeTabId)
        assertEquals("pw-w", state.value.passwords.single().id)
        assertTrue(hooks.events.contains("closeSessions"))
        assertTrue(hooks.events.contains("switchCache:prof-work:/tmp/cache/prof-work"))
        assertTrue(hooks.events.contains("syncStats"))

        // Deleting currently active non-default switches to default & deletes files
        coord.deleteProfile(p2.id)
        advanceUntilIdle()
        assertFalse(state.value.profiles.any { it.id == p2.id })
        assertTrue(persistence.deletedProfileIds.contains(p2.id))
        assertTrue(hooks.events.contains("clearContext:${p2.id}"))

        // Deleting down to 1 remaining profile stops and refuses to delete the last profile
        coord.deleteProfile(defaultProf.id)
        advanceUntilIdle()
        assertEquals(1, state.value.profiles.size)
        coord.deleteProfile(state.value.profiles.single().id)
        assertEquals(1, state.value.profiles.size)
    }

    @Test
    fun searchEngineAndHomepageAndOcrPreferencesUpdateCleanly() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val persistence = FakePersistence()
        val hooks = FakeHooks()
        val coord = build(state, this, persistence = persistence, hooks = hooks)

        coord.updateHomepageUrl("news.ycombinator.com")
        assertEquals("https://news.ycombinator.com", state.value.customization.homepageUrl)

        coord.updateHomepageUrl("   ")
        assertEquals("https://www.google.com", state.value.customization.homepageUrl)

        val beforeEngines = state.value.customization.searchEngines.size
        coord.addSearchEngine("Kagi", "kagi.com/search?q={query}")
        assertEquals(beforeEngines + 1, state.value.customization.searchEngines.size)
        val added = state.value.customization.searchEngines.last()
        assertEquals("https://kagi.com/search?q={query}", added.urlTemplate)
        assertEquals(added.id, state.value.customization.activeSearchEngineId)

        coord.deleteSearchEngine(added.id)
        assertEquals(beforeEngines, state.value.customization.searchEngines.size)

        coord.openOcrSettings()
        assertTrue(state.value.showOcrSettingsSheet)
        coord.updateOcrSettings(OcrSettings(preferredEngine = "tesseract"))
        assertEquals("tesseract", state.value.ocrSettings.preferredEngine)
        coord.closeOcrSettings()
        assertFalse(state.value.showOcrSettingsSheet)

        coord.saveHomeSettings()
        assertTrue(hooks.events.contains("navigateBack"))
    }

    @Test
    fun avatarPresetAndClearUpdatesActiveProfile() = runTest {
        val prof = BrowserProfile(id = "p1", name = "Alice", initials = "A")
        val state = UiStateHolder(MBrowserUiState(profiles = listOf(prof), activeProfileId = "p1"))
        val media = FakeMediaGateway()
        val coord = build(state, this, media = media)

        coord.setProfilePresetAvatar(2)
        advanceUntilIdle()
        assertEquals("/tmp/preset.png", state.value.activeProfile.avatarPath)

        coord.clearProfileAvatar()
        assertNull(state.value.activeProfile.avatarPath)

        coord.setProfileAvatar(AgentAttachment("a.jpg", "/tmp/a.jpg", 120L, isImage = true))
        advanceUntilIdle()
        assertEquals("/tmp/avatar.webp", state.value.activeProfile.avatarPath)

        coord.updateCustomization { copy(homeBackgroundType = HomeBackgroundType.IMAGE_FILE, homeBackgroundImagePath = "/old") }
        coord.setTranslationBarVisible(false)
        assertTrue(state.value.customization.translationBarHidden)
        coord.hideTranslationBar()
        assertTrue(state.value.customization.translationBarHidden)
    }

    @Test
    fun bug075And076And077ValidateUrlsAndMigrateEmptyNewTabsOnly() = runTest {
        val emptyNewTab = BrowserTabState(
            id = "home",
            profileId = "p1",
            url = "https://www.google.com",
            title = "New tab",
            isNewTabHome = true,
        )
        val realPageAtOldHome = BrowserTabState(
            id = "real",
            profileId = "p1",
            url = "https://www.google.com",
            title = "Google Search",
            isNewTabHome = false,
        )
        val state = UiStateHolder(MBrowserUiState(activeProfileId = "p1", tabs = listOf(emptyNewTab, realPageAtOldHome), activeTabId = "home"))
        val coord = build(state, this)

        assertFalse(coord.updateHomepageUrl("example site"))
        assertEquals("https://www.google.com", state.value.customization.homepageUrl)

        assertTrue(coord.updateHomepageUrl("start.example"))
        assertEquals("https://start.example", state.value.customization.homepageUrl)
        assertEquals("https://start.example", state.value.tabs.first { it.id == "home" }.url)
        assertEquals("https://www.google.com", state.value.tabs.first { it.id == "real" }.url)

        val prevEngineId = state.value.customization.activeSearchEngineId
        assertFalse(coord.addSearchEngine("Bad1", "https:///?q={query}"))
        assertFalse(coord.addSearchEngine("Bad2", "https://bad host/?q=%s"))
        assertEquals(prevEngineId, state.value.customization.activeSearchEngineId)
    }
}
