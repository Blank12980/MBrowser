package app.mbrowser.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DefaultData
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.NewTabTitleUtil
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.readBounded
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.withinImageBudget
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.URI

private const val DEFAULT_HOMEPAGE_URL = "https://www.google.com"
private const val MAX_VALID_PORT = 65_535
private const val FULL_PROGRESS_PCT = 100
private val EXPLICIT_SCHEME_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")
private val HOST_PORT_PREFIX_REGEX = Regex("""^[a-zA-Z0-9.-]+:\d+(?:/|$|\?|#)""")

private fun hasValidHttpHostAndPort(uri: URI): Boolean {
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return false
    val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
    val hostOk = host.contains('.') || host.equals("localhost", ignoreCase = true) || host.startsWith("[")
    return hostOk && (uri.port == -1 || uri.port in 1..MAX_VALID_PORT)
}

internal fun normalizeAndValidateHomepageUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return DEFAULT_HOMEPAGE_URL
    if (trimmed.any(Char::isWhitespace)) return null
    val hasHttp = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
    if (!hasHttp && EXPLICIT_SCHEME_REGEX.containsMatchIn(trimmed) && !HOST_PORT_PREFIX_REGEX.containsMatchIn(trimmed)) {
        return null
    }
    val candidate = if (hasHttp) trimmed else "https://$trimmed"
    val parsed = runCatching { URI(candidate) }.getOrNull() ?: return null
    return if (hasValidHttpHostAndPort(parsed)) candidate else null
}

internal fun normalizeAndValidateSearchEngineTemplate(rawTemplate: String): String? {
    val trimmed = rawTemplate.trim()
    if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return null
    if (!trimmed.contains("{query}") && !trimmed.contains("%s")) return null
    val hasHttp = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
    if (!hasHttp && EXPLICIT_SCHEME_REGEX.containsMatchIn(trimmed) && !HOST_PORT_PREFIX_REGEX.containsMatchIn(trimmed)) {
        return null
    }
    val normalized = if (hasHttp) trimmed else "https://$trimmed"
    val sampleUrl = SearchEngineEntry("", "", normalized).buildSearchUrl("test query", "test%20query")
    val parsed = runCatching { URI(sampleUrl) }.getOrNull() ?: return null
    return if (hasValidHttpHostAndPort(parsed)) normalized else null
}

internal interface ProfileMediaGateway {
    fun saveCompressedAvatar(source: LocalDocumentSource): String?
    fun savePresetAvatar(presetIndex: Int, initials: String): String?
    fun saveHomeBackgroundImage(uri: Uri): String?
}

internal class AndroidProfileMediaGateway(
    private val appContext: Context,
    private val repo: MBrowserRepository,
) : ProfileMediaGateway {
    override fun saveCompressedAvatar(source: LocalDocumentSource): String? = runCatching {
        val bytes = source.open(appContext).use { it.readBounded(MAX_AVATAR_BYTES) }
        val image = RustBridge.compressImage(bytes, AVATAR_SIZE_PX, AVATAR_WEBP_QUALITY)
        check(image.dataBase64.isNotBlank()) { appStr(R.string.point_image_process_failed, "Could not process image.") }
        val avatar = Base64.decode(image.dataBase64, Base64.DEFAULT)
        repo.saveAgentAttachmentFromMemory(
            AgentAttachment(
                filename = "profile-avatar.webp",
                localPath = "",
                sizeBytes = avatar.size.toLong(),
                isImage = true,
                memoryBytes = avatar,
            ),
        ).localPath
    }.getOrNull()

    override fun savePresetAvatar(presetIndex: Int, initials: String): String? = runCatching {
        val palette = presetAvatarPalette.getOrElse(presetIndex.coerceAtLeast(0) % presetAvatarPalette.size) {
            presetAvatarPalette.first()
        }
        val bitmap = Bitmap.createBitmap(AVATAR_SIZE_PX, AVATAR_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.first
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, AVATAR_SIZE_PX.toFloat(), AVATAR_SIZE_PX.toFloat(), bgPaint)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.second
            alpha = PRESET_RING_ALPHA
            style = Paint.Style.STROKE
            strokeWidth = PRESET_RING_STROKE
        }
        canvas.drawCircle(AVATAR_CENTER_PX, AVATAR_CENTER_PX, PRESET_RING_RADIUS, ringPaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.second
            textSize = if (initials.length <= 1) PRESET_SINGLE_CHAR_PX else PRESET_MULTI_CHAR_PX
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baseline = AVATAR_CENTER_PX - (fm.ascent + fm.descent) / 2f
        canvas.drawText(initials, AVATAR_CENTER_PX, baseline, textPaint)
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, PRESET_PNG_QUALITY, out)
            bitmap.recycle()
            out.toByteArray()
        }
        repo.saveAgentAttachmentFromMemory(
            AgentAttachment(
                filename = "profile-preset-$presetIndex.png",
                localPath = "",
                sizeBytes = bytes.size.toLong(),
                isImage = true,
                memoryBytes = bytes,
            ),
        ).localPath
    }.getOrNull()

    override fun saveHomeBackgroundImage(uri: Uri): String? = repo.saveHomeBackgroundImage(uri)

    private companion object {
        const val MAX_AVATAR_BYTES = 20 * 1024 * 1024
        const val AVATAR_SIZE_PX = 384
        const val AVATAR_CENTER_PX = 192f
        const val AVATAR_WEBP_QUALITY = 92
        const val PRESET_RING_ALPHA = 48
        const val PRESET_RING_STROKE = 10f
        const val PRESET_RING_RADIUS = 146f
        const val PRESET_SINGLE_CHAR_PX = 168f
        const val PRESET_MULTI_CHAR_PX = 142f
        const val PRESET_PNG_QUALITY = 100

        val presetAvatarPalette = listOf(
            0xFF155B5D.toInt() to 0xFFFFFFFF.toInt(),
            0xFF365F3D.toInt() to 0xFFF7F6F1.toInt(),
            0xFF54436E.toInt() to 0xFFF3F2E9.toInt(),
            0xFF825313.toInt() to 0xFFFDFCF8.toInt(),
            0xFF20251F.toInt() to 0xFFA2DDD4.toInt(),
            0xFF922E2C.toInt() to 0xFFFDFCF8.toInt(),
        )
    }
}

internal interface ProfileSwitchHooks {
    fun pauseRunningDownloads(downloads: List<DownloadTaskEntry>)
    fun abortActiveWorkAndCloseDocs()
    fun closeAllEngineSessions()
    fun clearProfileEngineSessionContext(profileId: String)
    fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>)
    fun restoreDownloadEntry(entry: DownloadTaskEntry): DownloadTaskEntry
    fun switchRustCacheDir(profileId: String, cacheDirPath: String, maxCacheBytes: Long, perSiteQuotaBytes: Long)
    fun syncEngineAndRefreshStats()
    fun clearOcrCache()
    fun navigateBack()
    fun resetBiometricSession() = Unit
    fun clearTransientCoordinatorsState() = Unit
}

class ProfileCustomizationCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val mediaGateway: ProfileMediaGateway,
    private val hooks: ProfileSwitchHooks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun switchProfile(profileId: String) {
        val current = state.value
        val profile = current.profiles.firstOrNull { it.id == profileId } ?: return
        if (current.activeProfileId != profileId) {
            hooks.pauseRunningDownloads(current.downloads)
        }
        persistence.persistActiveProfile(immediate = true)
        hooks.abortActiveWorkAndCloseDocs()
        hooks.resetBiometricSession()
        hooks.clearTransientCoordinatorsState()
        hooks.closeAllEngineSessions()
        val loaded = persistence.loadLatestProfileState(profile)
        val profilePasswords = persistence.loadPasswords(profile.id)
        val cleanLoaded = loaded.copy(
            tabs = loaded.tabs.map { if (it.readerMode) it.copy(readerMode = false) else it },
            closedTabs = loaded.closedTabs.map { rec ->
                if (rec.tab.readerMode) rec.copy(tab = rec.tab.copy(readerMode = false)) else rec
            },
        )
        val tabs = cleanLoaded.tabs.ifEmpty { DefaultData.initialProfileState(profile).tabs }
        val activeTab = tabs.firstOrNull { it.id == cleanLoaded.activeTabId } ?: tabs.first()
        hooks.prepareRestoredOffline(activeTab, cleanLoaded.readingList)
        hooks.switchRustCacheDir(
            profile.id,
            persistence.cacheDirectoryPath(profile.id),
            cleanLoaded.concurrencySettings.maxCacheBudgetMb.coerceAtLeast(1).toLong() * BYTES_PER_MB,
            cleanLoaded.concurrencySettings.perSiteQuotaMb.coerceAtLeast(1).toLong() * BYTES_PER_MB,
        )
        state.update { st -> applySwitchedProfileState(st, profile, cleanLoaded, tabs, activeTab, profilePasswords) }
        hooks.syncEngineAndRefreshStats()
        if (!persistence.suppressPersistenceForPendingRestart) {
            persistence.saveProfiles(state.value.profiles, profile.id)
        }
        scope.launch(ioDispatcher) {
            persistence.pruneTabSessionStates(profile.id, tabs.map { it.id }.toSet())
        }
    }

    private fun applySwitchedProfileState(
        st: MBrowserUiState,
        profile: BrowserProfile,
        loaded: PersistedProfileState,
        tabs: List<BrowserTabState>,
        activeTab: BrowserTabState,
        profilePasswords: List<PasswordVaultEntry>,
    ): MBrowserUiState {
        val withProfileData = applyLoadedProfileData(st, profile, loaded, tabs, activeTab, profilePasswords)
        return clearTransientSwitchFields(withProfileData, profile, loaded, activeTab)
    }

    private fun applyLoadedProfileData(
        st: MBrowserUiState,
        profile: BrowserProfile,
        loaded: PersistedProfileState,
        tabs: List<BrowserTabState>,
        activeTab: BrowserTabState,
        profilePasswords: List<PasswordVaultEntry>,
    ): MBrowserUiState {
        val display = resolveTabDisplayState(activeTab, loaded.customization.homepageUrl)
        return st.copy(
            activeProfileId = profile.id,
            tabs = tabs,
            closedTabs = loaded.closedTabs,
            activeTabId = activeTab.id,
            tabGroups = loaded.tabGroups,
            addressInput = display.addressInput,
            showNewTabHome = display.showNewTabHome,
            bookmarks = loaded.bookmarks,
            libraryBooks = loaded.libraryBooks,
            opdsCatalogs = loaded.opdsCatalogs,
            readingList = loaded.readingList,
            history = loaded.history,
            downloads = loaded.downloads.map(hooks::restoreDownloadEntry),
            passwords = profilePasswords,
            proxyProfiles = loaded.proxyProfiles.ifEmpty { DefaultData.defaultProxyProfiles },
            siteProxyRules = loaded.siteProxyRules,
            globalProxyId = loaded.globalProxyId,
            incognitoDefaultProxyId = loaded.incognitoDefaultProxyId,
            proxyKillSwitch = loaded.proxyKillSwitch,
            adBlockConfig = loaded.adBlockConfig,
            fingerprintConfig = loaded.fingerprintConfig,
            cameraPrivacyConfig = loaded.cameraPrivacyConfig,
            sitePermissions = loaded.sitePermissions,
            aiProviders = loaded.aiProviders,
            aiApiKeys = loaded.aiApiKeys,
            aiModels = loaded.aiModels,
            ttsVoices = loaded.ttsVoices,
            aiFeatureRouting = loaded.aiFeatureRouting,
            concurrencySettings = loaded.concurrencySettings,
            aiLogs = loaded.aiLogs.take(MAX_AI_LOG_ENTRIES).withinImageBudget(),
            logVisibility = loaded.logVisibility,
            readerPreferences = loaded.readerPreferences,
            customization = loaded.customization,
            ocrSettings = loaded.ocrSettings,
            translationSettings = loaded.translationSettings,
            agentConversations = loaded.agentConversations,
            siteZoomLevels = loaded.siteZoomLevels,
            cloudSyncConfig = loaded.cloudSyncConfig,
            siteCachedImageHosts = loaded.siteCachedImageHosts,
        )
    }

    private fun clearTransientSwitchFields(
        st: MBrowserUiState,
        profile: BrowserProfile,
        loaded: PersistedProfileState,
        activeTab: BrowserTabState,
    ): MBrowserUiState = st.copy(
        readerArticlesByTab = emptyMap(),
        activePageLoads = emptyMap(),
        tabPageProgress = emptyMap(),
        pageProgress = FULL_PROGRESS_PCT,
        privateAgentConversations = emptyList(),
        privateAiLogs = emptyList(),
        agentPendingAttachments = emptyList(),
        pendingQuote = null,
        pendingQuoteFromIncognito = false,
        pendingAttachment = null,
        pendingCredentialSave = null,
        deletedBookmarksBackup = emptyList(),
        undoBanner = null,
        agentLastError = null,
        agentLiveReply = null,
        agentDraftSeed = null,
        agentConfirmation = null,
        showAgentSheet = false,
        showAgentHistory = false,
        showOcrSettingsSheet = false,
        pointImageContext = null,
        pointLinkContext = null,
        pointTextState = null,
        audioTranscriptState = null,
        cleanLinkPreview = null,
        activeTextSelection = null,
        missingOfflineEntry = null,
        pendingWebFilePrompt = null,
        pendingMediaPermission = null,
        pendingContentPermission = null,
        imageTranslationStatuses = emptyMap(),
        translationError = null,
        activeTabsCollection = if (activeTab.incognito) 1 else 0,
        activeAgentConversationId = loaded.activeConversationId,
        agentSelectedModelId = loaded.agentConversations
            .firstOrNull { it.id == loaded.activeConversationId }?.selectedModelId,
        backStack = emptyList(),
        statusBanner = appStr(R.string.profile_active_named, "Active profile · %1\$s", profile.name),
    )

    fun deleteProfile(profileId: String) {
        val st = state.value
        if (st.profiles.size <= 1) {
            state.setStatus(appStr(R.string.profile_cannot_delete_only, "Cannot delete the only profile"))
            return
        }
        val target = st.profiles.firstOrNull { it.id == profileId } ?: return
        val remaining = st.profiles.filterNot { it.id == profileId }
        if (st.activeProfileId == profileId) {
            switchProfile(remaining.first().id)
        }
        state.update { cur ->
            cur.copy(
                profiles = cur.profiles.filterNot { it.id == profileId },
                statusBanner = appStr(R.string.profile_deleted_named, "Profile \"%1\$s\" deleted", target.name),
            )
        }
        if (!persistence.suppressPersistenceForPendingRestart) {
            persistence.saveProfiles(state.value.profiles, state.value.activeProfileId)
        }
        hooks.clearProfileEngineSessionContext(profileId)
        scope.launch(ioDispatcher) {
            persistence.deleteProfileFiles(profileId)
        }
    }

    fun createProfile(name: String, homepageUrl: String, theme: ThemePreference) {
        if (name.isBlank()) return
        val initials = name.trim().take(2).uppercase()
        val profile = BrowserProfile(
            id = "profile-${System.currentTimeMillis()}",
            name = name.trim(),
            initials = initials,
            homepageUrl = homepageUrl.ifBlank { DEFAULT_HOMEPAGE_URL },
            themePreference = theme,
        )
        state.update { it.copy(profiles = it.profiles + profile) }
        if (!persistence.suppressPersistenceForPendingRestart) {
            persistence.saveProfiles(state.value.profiles, state.value.activeProfileId)
        }
        switchProfile(profile.id)
    }

    fun updateHomepageUrl(rawUrl: String): Boolean {
        val normalized = normalizeAndValidateHomepageUrl(rawUrl) ?: return false
        updateCustomization { copy(homepageUrl = normalized) }
        state.setStatus(appStr(R.string.home_page_saved, "Start page saved"))
        return true
    }

    fun markHomeConfigured() {
        updateCustomization { copy(homeConfigured = true) }
    }

    fun saveHomeSettings() {
        updateCustomization { copy(homeConfigured = true) }
        hooks.navigateBack()
    }

    fun hideTranslationBar() {
        updateCustomization { copy(translationBarHidden = true) }
        state.setStatus(
            appStr(
                R.string.banner_collapsed_hint,
                "Banner collapsed. You can re-enable it in translation settings.",
            ),
        )
    }

    fun setTranslationBarVisible(visible: Boolean) {
        updateCustomization { copy(translationBarHidden = !visible) }
    }

    fun updateCustomization(update: CustomizationConfig.() -> CustomizationConfig) {
        state.update { st ->
            val oldHome = st.customization.homepageUrl
            val next = st.customization.update()
            val homeChanged = next.homepageUrl != oldHome
            val nextTabs = if (homeChanged) {
                st.tabs.map { tab ->
                    if (NewTabTitleUtil.isNewTabHome(tab, oldHome)) tab.copy(url = next.homepageUrl, isNewTabHome = true) else tab
                }
            } else {
                st.tabs
            }
            val nextClosed = if (homeChanged) {
                st.closedTabs.map { rec ->
                    if (NewTabTitleUtil.isNewTabHome(rec.tab, oldHome)) {
                        rec.copy(tab = rec.tab.copy(url = next.homepageUrl, isNewTabHome = true))
                    } else {
                        rec
                    }
                }
            } else {
                st.closedTabs
            }
            st.copy(
                tabs = nextTabs,
                closedTabs = nextClosed,
                customization = next,
                profiles = st.profiles.map {
                    if (it.id == st.activeProfileId) {
                        it.copy(homepageUrl = next.homepageUrl, themePreference = next.theme)
                    } else it
                },
            )
        }
        persistence.persistActiveProfile()
    }

    fun addSearchEngine(name: String, urlTemplate: String): Boolean {
        val cleanName = name.trim()
        val normalizedTpl = normalizeAndValidateSearchEngineTemplate(urlTemplate)
        if (cleanName.isEmpty() || normalizedTpl == null) return false
        val entry = SearchEngineEntry(
            id = "se-${System.currentTimeMillis()}",
            name = cleanName,
            urlTemplate = normalizedTpl,
            isBuiltIn = false,
        )
        updateCustomization {
            copy(searchEngines = searchEngines + entry, activeSearchEngineId = entry.id)
        }
        state.setStatus(appStr(R.string.search_engine_added, "Search engine \"%1\$s\" added", cleanName))
        return true
    }

    fun deleteSearchEngine(engineId: String) {
        updateCustomization {
            val remaining = searchEngines.filterNot { it.id == engineId && !it.isBuiltIn }
            val fallbackId = remaining.firstOrNull()?.id ?: "google"
            copy(
                searchEngines = remaining,
                activeSearchEngineId = if (activeSearchEngineId == engineId) fallbackId else activeSearchEngineId,
                homeSearchEngineId = if (homeSearchEngineId == engineId) fallbackId else homeSearchEngineId,
            )
        }
    }

    fun setProfileAvatar(attachment: AgentAttachment) {
        if (!attachment.isImage || state.value.activeTab.incognito) return
        setProfileAvatar(LocalDocumentSource(attachment.filename, path = attachment.localPath, bytes = attachment.memoryBytes))
    }

    fun setProfileAvatarFromUri(uri: Uri) =
        setProfileAvatar(LocalDocumentSource(appStr(R.string.profile_avatar_title, "Avatar"), uri = uri))

    private fun setProfileAvatar(source: LocalDocumentSource) {
        val profile = state.value.activeProfileId
        scope.launch {
            val path = withContext(ioDispatcher) { mediaGateway.saveCompressedAvatar(source) }
            applySavedAvatarPath(
                profile,
                path,
                appStr(R.string.profile_avatar_save_failed, "Could not save avatar"),
            )
        }
    }

    fun setProfilePresetAvatar(presetIndex: Int) {
        val profile = state.value.activeProfile
        scope.launch {
            val path = withContext(ioDispatcher) { mediaGateway.savePresetAvatar(presetIndex, profile.initials) }
            applySavedAvatarPath(
                profile.id,
                path,
                appStr(R.string.profile_avatar_generate_failed, "Could not create avatar"),
            )
        }
    }

    private fun applySavedAvatarPath(profileId: String, path: String?, failureMessage: String) {
        if (state.value.activeProfileId != profileId) return
        state.update { current ->
            if (path == null) {
                current.copy(statusBanner = failureMessage)
            } else {
                current.copy(
                    profiles = current.profiles.map { if (it.id == profileId) it.copy(avatarPath = path) else it },
                    statusBanner = appStr(R.string.profile_avatar_updated, "Profile avatar updated"),
                )
            }
        }
        if (path != null && !persistence.suppressPersistenceForPendingRestart) {
            persistence.saveProfiles(state.value.profiles, profileId)
        }
    }

    fun clearProfileAvatar() {
        val profile = state.value.activeProfileId
        state.update { st ->
            st.copy(
                profiles = st.profiles.map { if (it.id == profile) it.copy(avatarPath = null) else it },
                statusBanner = appStr(R.string.profile_avatar_reset, "Avatar reset"),
            )
        }
        if (!persistence.suppressPersistenceForPendingRestart) {
            persistence.saveProfiles(state.value.profiles, profile)
        }
    }

    fun setHomeBackgroundImageFromUri(uri: Uri) {
        scope.launch(ioDispatcher) {
            val savedPath = mediaGateway.saveHomeBackgroundImage(uri)
            if (savedPath != null) {
                updateCustomization {
                    copy(homeBackgroundType = HomeBackgroundType.IMAGE_FILE, homeBackgroundImagePath = savedPath)
                }
                state.setStatus(appStr(R.string.home_wallpaper_updated, "Start page wallpaper updated"))
            }
        }
    }

    fun updateReaderPreferences(update: ReaderPreferences.() -> ReaderPreferences) {
        state.update { it.copy(readerPreferences = it.readerPreferences.update()) }
        persistence.persistActiveProfile()
    }

    fun openOcrSettings() {
        state.update { it.copy(showOcrSettingsSheet = true) }
    }

    fun closeOcrSettings() {
        state.update { it.copy(showOcrSettingsSheet = false) }
    }

    fun updateOcrSettings(next: OcrSettings) {
        hooks.clearOcrCache()
        state.update { it.copy(ocrSettings = next) }
        persistence.persistActiveProfile()
    }

    private companion object {
        const val MAX_AI_LOG_ENTRIES = 250
        const val BYTES_PER_MB = 1024L * 1024L
    }
}
