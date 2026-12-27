package app.mbrowser.data

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MBrowserRepositoryTest {

    private class InMemoryVault : VaultStore {
        private val entries = linkedMapOf<String, String>()
        override fun get(key: String): String? = entries[key]
        override fun put(key: String, value: String) {
            entries[key] = value
        }
        override fun remove(key: String) {
            entries.remove(key)
        }
        override fun exportAllEntries(): Map<String, String> = entries.toMap()
        override fun replaceAllEntries(entries: Map<String, String>) {
            this.entries.clear()
            this.entries.putAll(entries)
        }
    }

    @Test
    fun tabSessionStatesSaveLoadPruneDeleteAndClearCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app)
        repo.clearProfileSessionStates("p-test")

        val sample1 = """{"url":"https://example.org"}"""
        val sample2 = """{"url":"https://two.test"}"""
        repo.saveTabSessionState("p-test", "tab/1", sample1)
        repo.saveTabSessionState("p-test", "tab-2", sample2)
        repo.saveTabSessionState("", "ignored", "x")

        assertEquals(sample1, repo.loadTabSessionState("p-test", "tab/1"))
        assertNull(repo.loadTabSessionState("p-test", "missing"))
        assertNull(repo.loadTabSessionState("", "tab/1"))

        repo.pruneTabSessionStates("p-test", setOf("tab-2"))
        assertNull(repo.loadTabSessionState("p-test", "tab/1"))
        assertEquals(sample2, repo.loadTabSessionState("p-test", "tab-2"))

        repo.deleteTabSessionState("p-test", "tab-2")
        assertNull(repo.loadTabSessionState("p-test", "tab-2"))

        repo.clearProfileSessionStates("p-test")
        repo.deleteProfileFiles("p-test")
    }

    @Test
    fun profileStateSanitizesIncognitoTabsAndMigratesLegacySessions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app)
        val profile = BrowserProfile(id = "p-san", name = "Work", initials = "W")

        assertEquals(DefaultData.defaultProfiles.size, repo.loadProfiles().size)
        val initial = repo.loadProfileState(profile)
        assertTrue(initial.tabs.isNotEmpty())

        val stateToSave = initial.copy(
            tabs = listOf(
                BrowserTabState(id = "t-norm", profileId = profile.id, url = "https://norm.test"),
                BrowserTabState(id = "t-inc", profileId = profile.id, url = "https://incog.test", incognito = true),
            ),
            closedTabs = listOf(
                ClosedTabRecord(BrowserTabState(id = "c-inc", profileId = profile.id, incognito = true)),
                ClosedTabRecord(BrowserTabState(id = "c-ok", profileId = profile.id)),
            ),
            agentConversations = listOf(
                AgentConversation(id = "conv-priv", title = "Secret", isPrivate = true),
                AgentConversation(id = "conv-pub", title = "Public", isPrivate = false),
            ),
        )
        repo.saveProfileState(profile.id, stateToSave)

        val reloaded = repo.loadProfileState(profile)
        assertEquals(1, reloaded.tabs.size)
        assertEquals("t-norm", reloaded.tabs.single().id)
        assertEquals(1, reloaded.closedTabs.size)
        assertEquals("c-ok", reloaded.closedTabs.single().tab.id)
        assertEquals(1, reloaded.agentConversations.size)
        assertEquals("conv-pub", reloaded.agentConversations.single().id)

        repo.deleteProfileFiles(profile.id)
    }

    @Test
    fun attachmentsSkillsAndDirectoriesPersistOnDisk() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app)

        assertTrue(repo.archivesDirectory().exists())
        assertTrue(repo.downloadsDirectory().exists())
        assertTrue(File(repo.cacheDirectoryPath("prof 1")).exists())

        val memAttachment = repo.saveAgentAttachmentFromMemory(
            AgentAttachment(
                filename = "hello.txt",
                localPath = "",
                sizeBytes = 5L,
                memoryBytes = "world".encodeToByteArray(),
            ),
        )
        assertNull(memAttachment.memoryBytes)
        assertTrue(File(memAttachment.localPath).isFile)

        val tmpPic = File(app.cacheDir, "sample.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val skillSrc = File(app.cacheDir, "imported_skill.txt").apply { writeText("\uFEFFTone: calm") }
        val authority = "app.mbrowser.test.provider"
        val picUri = Uri.parse("content://$authority/sample.png")
        val skillUri = Uri.parse("content://$authority/imported_skill.txt")
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                addRow(arrayOf(uri.lastPathSegment))
            }
            override fun getType(uri: Uri): String =
                if (uri.lastPathSegment?.endsWith(".png") == true) "image/png" else "text/plain"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                val target = if (uri.lastPathSegment == "sample.png") tmpPic else skillSrc
                return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor =
                AssetFileDescriptor(openFile(uri, mode), 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
        }
        provider.attachInfo(app, ProviderInfo().apply { this.authority = authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)

        // file:// URIs must be rejected (B163(e)).
        assertNull(repo.saveAgentAttachmentFromUri(Uri.fromFile(tmpPic), isImage = false))
        assertNull(repo.saveHomeBackgroundImage(Uri.fromFile(tmpPic)))
        assertNull(repo.importTtsSkillFromUri(Uri.fromFile(skillSrc)))

        val uriAttachment = repo.saveAgentAttachmentFromUri(picUri, isImage = false)
        assertTrue(uriAttachment?.isImage == true)
        assertTrue(File(uriAttachment!!.localPath).isFile)

        val bgPath = repo.saveHomeBackgroundImage(picUri)
        assertTrue(bgPath != null && File(bgPath).isFile)

        val savedSkillPath = repo.saveTtsSkillText("voice_guide", "Speak slowly.")
        assertTrue(savedSkillPath.endsWith(".md"))
        assertEquals("Speak slowly.", repo.readTtsSkillContent(savedSkillPath))

        val imported = repo.importTtsSkillFromUri(skillUri)
        assertEquals("imported_skill.txt", imported?.first)
        assertEquals("Tone: calm", repo.readTtsSkillContent(imported!!.second))

        // Path traversal outside tts_skills must fall back instead of reading arbitrary files (B150).
        assertEquals("fallback", repo.readTtsSkillContent(tmpPic.absolutePath, "fallback"))

        repo.deleteTtsSkillFile(savedSkillPath)
        assertFalse(File(savedSkillPath).exists())
        repo.deleteTtsSkillFile(imported.second)
    }

    @Test
    fun aiLogMediaIsExternalizedHydratedAndGarbageCollected() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app)
        val profile = BrowserProfile(id = "p-media-gc", name = "Media", initials = "M")
        repo.deleteProfileFiles(profile.id)

        val largeDataUrl = "data:image/png;base64," + "A".repeat(6_000)
        val logEntry = AiRequestTelemetryDto(
            id = "log-1",
            timestampMs = 1_000L,
            feature = "translate_image",
            provider = "local",
            modelName = "edit-1",
            role = "image_generate",
            status = "success",
            proxyUsed = "direct",
            promptImages = listOf(PromptImageRefDto(label = "in", dataUrl = largeDataUrl)),
        )
        repo.saveProfileState(profile.id, PersistedProfileState(aiLogs = listOf(logEntry)))

        val mediaDir = File(app.filesDir, "profiles/${profile.id}/ai_log_media")
        val sidecars = mediaDir.listFiles().orEmpty().toList()
        assertEquals(1, sidecars.size)
        val stateJson = File(app.filesDir, "profiles/${profile.id}/state.json").readText()
        assertTrue(stateJson.contains("mb-log-img://"))
        assertFalse(stateJson.contains("A".repeat(1_000)))

        val hydrated = repo.loadProfileState(profile).aiLogs
        assertEquals(1, hydrated.size)
        assertEquals(largeDataUrl, hydrated.single().promptImages.single().dataUrl)

        // Clearing aiLogs garbage-collects unreferenced sidecar files on save
        repo.saveProfileState(profile.id, PersistedProfileState(aiLogs = emptyList()))
        assertTrue(mediaDir.listFiles().orEmpty().isEmpty())

        repo.deleteProfileFiles(profile.id)
    }

    @Test
    fun syncSecretsPreserveUntouchedFieldsAndRepositorySanitizesLegacySettingsAndReaderMode() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app, InMemoryVault())
        val profile = BrowserProfile(id = "p-san-sync", name = "Sync", initials = "S")
        repo.deleteProfileFiles(profile.id)
        repo.clearCloudSyncSecrets(profile.id)

        // BUG-004: saving only one secret preserves the other
        repo.saveCloudSyncSecrets(profile.id, "bearer-one", "passphrase-twelve")
        repo.saveCloudSyncSecrets(profile.id, "bearer-two", "")
        assertEquals("bearer-two" to "passphrase-twelve", repo.loadCloudSyncSecrets(profile.id))
        repo.saveCloudSyncSecrets(profile.id, "", "new-passphrase-12")
        assertEquals("bearer-two" to "new-passphrase-12", repo.loadCloudSyncSecrets(profile.id))
        repo.clearCloudSyncSecrets(profile.id)

        // BUG-042 & BUG-078: readerMode reset on save/load and autoSleepTabsMinutes >= 1
        repo.saveProfileState(
            profile.id,
            PersistedProfileState(
                tabs = listOf(BrowserTabState(id = "t1", profileId = profile.id, url = "https://ex.org", readerMode = true)),
                closedTabs = listOf(ClosedTabRecord(BrowserTabState(id = "t2", profileId = profile.id, url = "https://ex.org/2", readerMode = true))),
                concurrencySettings = ConcurrencyAndCacheSettings(autoSleepTabsMinutes = 0, maxParallelAiRequests = 0),
            ),
        )
        val loaded = repo.loadProfileState(profile)
        assertFalse(loaded.tabs.single().readerMode)
        assertFalse(loaded.closedTabs.single().tab.readerMode)
        assertEquals(1, loaded.concurrencySettings.autoSleepTabsMinutes)
        assertEquals(1, loaded.concurrencySettings.maxParallelAiRequests)

        // BUG-080: withRecommendedLimits keeps independent toggles intact
        val custom = ConcurrencyAndCacheSettings(
            maxParallelAiRequests = 12,
            autoSleepTabsMinutes = 30,
            modelDownloadsUnmeteredOnly = true,
            imageCompressionEnabled = false,
            enableFallbackModel = false,
            browserHttp3Experiment = true,
            browserDohResolver = "https://dns.example/dns-query",
        )
        val reset = custom.withRecommendedLimits()
        assertEquals(4, reset.maxParallelAiRequests)
        assertEquals(5, reset.autoSleepTabsMinutes)
        assertTrue(reset.modelDownloadsUnmeteredOnly)
        assertFalse(reset.imageCompressionEnabled)
        assertFalse(reset.enableFallbackModel)
        assertTrue(reset.browserHttp3Experiment)
        assertEquals("https://dns.example/dns-query", reset.browserDohResolver)

        repo.deleteProfileFiles(profile.id)
    }
}
