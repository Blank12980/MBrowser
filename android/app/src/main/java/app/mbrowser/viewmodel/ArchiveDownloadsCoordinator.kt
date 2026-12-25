package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.engine.ProxyRouteBlocked
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.work.WorkManager
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.ArchiveWorkInput
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.PageArchiveWorker
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.appStr
import app.mbrowser.engine.isSupportedImageFilename
import app.mbrowser.engine.supportsLocalDocument
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.screens.mimeTypeForFilename
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

internal data class OfflineOrigin(
    val tabId: String,
    val screen: MBrowserScreen,
    val stack: List<MBrowserScreen>,
    val wasHome: Boolean,
    val libraryTab: LibrarySubTab,
)

class ArchiveDownloadsCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val repo: MBrowserRepository,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val geckoEngine: MBrowserGeckoEngine,
    private val downloadManager: DownloadManagerEngine,
    private val downloadNotifications: DownloadNotifications,
    private val modelDownloadsActive: () -> Set<String>,
    private val isReady: () -> Boolean,
    private val navigateScreen: (MBrowserScreen) -> Unit,
    private val navigateToInput: (String) -> Unit,
    private val selectLibraryTab: (LibrarySubTab) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val archiveWorkHooks: ArchiveWorkTestHooks = ArchiveWorkTestHooks(),
) {
    private val archiveTracker = ActiveArchiveTracker()
    private val offlineOrigins = mutableMapOf<String, OfflineOrigin>()
    private val downloadCheckpointAt = mutableMapOf<String, Long>()
    private val _modelCatalogOpenRequests = MutableStateFlow(0)
    val modelCatalogOpenRequests: StateFlow<Int> = _modelCatalogOpenRequests.asStateFlow()

    internal var openDownloadsOnStartup = false
    internal var openModelCatalogOnStartup = false
    internal var openOfflineAgentModelsOnStartup = false

    fun archiveActivePageInBackground() = archivePage(state.value.activeTab)

    private fun beginArchive(tab: BrowserTabState): ArchiveProgress {
        val progress = ArchiveProgress(UUID.randomUUID().toString(), tab.id, tab.profileId, tab.title)
        state.update { it.copy(archiveProgress = it.archiveProgress + (progress.id to progress)) }
        return progress
    }

    private fun updateArchive(progress: ArchiveProgress, phase: String, fraction: Float) {
        state.update { st ->
            if (progress.id !in st.archiveProgress) st else st.copy(
                archiveProgress = st.archiveProgress + (progress.id to progress.copy(phase = phase, progress = fraction)),
            )
        }
    }

    private fun finishArchive(progress: ArchiveProgress) {
        state.update { it.copy(archiveProgress = it.archiveProgress - progress.id) }
    }

    private fun archivePage(tab: BrowserTabState, retry: DownloadTaskEntry? = null) {
        val progress = beginArchive(tab)
        val safeTitle = tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(MAX_TITLE_CHARS).ifBlank { "page" }
        val filename = "${safeTitle}_${System.currentTimeMillis()}.zip"
        val archivingMsg = appStr(R.string.archive_bg_phase, "Archiving page in background…")
        val pending = retry?.copy(failedMessage = null, paused = false, summary = archivingMsg) ?: DownloadTaskEntry(
            id = "arch-${UUID.randomUUID()}",
            filename = filename,
            sourceUrl = tab.offlineSourceUrl ?: tab.url,
            localPath = File(repo.archivesDirectory(), filename).absolutePath,
            kind = "archive",
            summary = archivingMsg,
        )
        archiveTracker.markStarted(pending.id, progress.id)
        state.update { it.copy(downloads = listOf(pending) + it.downloads.filterNot { entry -> entry.id == pending.id }) }
        persistence.persistActiveProfile()

        val job = scope.launch(ioDispatcher) { runArchiveJob(tab, progress, pending) }
        archiveTracker.registerJob(pending.id, job)
    }

    private suspend fun runArchiveJob(tab: BrowserTabState, progress: ArchiveProgress, pending: DownloadTaskEntry) {
        try {
            if (!archiveTracker.isCancelled(pending.id)) executeArchiveStages(tab, progress, pending)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            failArchive(tab, pending, e.message)
        } catch (e: org.json.JSONException) {
            failArchive(tab, pending, e.message)
        } catch (e: java.io.IOException) {
            failArchive(tab, pending, e.message)
        } finally {
            cleanupCancelledArchiveRun(archiveTracker, pending, repo, ioDispatcher, ::cancelArchiveWork)
            finishArchive(progress)
        }
    }

    private suspend fun executeArchiveStages(tab: BrowserTabState, progress: ArchiveProgress, pending: DownloadTaskEntry) {
        val snapshot = archiveWorkHooks.captureSnapshot?.invoke(tab, progress.id)
            ?: captureOfflinePage(tab, progress.id, extractImagesSeparately = true)
        if (archiveTracker.isCancelled(pending.id)) return
        updateArchive(progress, appStr(R.string.archive_compressing_zip, "Compressing and writing ZIP"), ARCHIVE_ZIP_PROGRESS)
        val input = buildArchiveWorkInput(snapshot, tab, pending.localPath)
        val (workId, inputFile) = (archiveWorkHooks.enqueueWork ?: PageArchiveWorker::enqueueWork)(appContext, input)
        archiveTracker.registerWork(pending.id, workId, inputFile)
        if (archiveTracker.isCancelled(pending.id)) return
        val outcome = awaitArchiveWork(workId, progress)
        if (archiveTracker.isCancelled(pending.id)) return
        val size = File(pending.localPath).length()
        check(outcome?.succeeded == true && size > 0) {
            outcome?.error ?: appStr(R.string.archive_write_zip_failed, "Could not write ZIP archive")
        }
        val missed = snapshot.optInt("skippedResources") + (outcome?.skippedAssets ?: 0)
        publishCompletedArchive(tab, pending, size, missed)
        updateArchive(progress, appStr(R.string.common_done, "Done"), 1f)
        delay(ARCHIVE_DONE_DELAY_MS)
    }

    private fun cancelArchiveWork(workId: UUID) {
        archiveWorkHooks.cancelWork?.invoke(workId) ?: WorkManager.getInstance(appContext).cancelWorkById(workId)
    }

    private suspend fun awaitArchiveWork(workId: UUID, progress: ArchiveProgress): ArchiveWorkOutcome? =
        archiveWorkHooks.awaitWork?.invoke(workId, progress) ?: awaitWorkManagerArchive(appContext, workId) {
            updateArchive(progress, appStr(R.string.archive_writing_zip, "Writing ZIP"), ARCHIVE_WRITE_PROGRESS)
        }

    private fun isArchiveStillActive(tab: BrowserTabState, id: String): Boolean = synchronized(this) {
        state.value.activeProfileId == tab.profileId && !archiveTracker.isCancelled(id) && state.value.downloads.any { it.id == id }
    }

    private suspend fun publishCompletedArchive(tab: BrowserTabState, pending: DownloadTaskEntry, size: Long, missed: Int) {
        withContext(mainDispatcher) {
            if (!isArchiveStillActive(tab, pending.id)) {
                withContext(ioDispatcher) { deleteDownloadFilesOnDisk(pending.id, pending.localPath) }
                return@withContext
            }
            upsertDownload(
                pending.copy(downloadedBytes = size, totalBytes = size, completed = true, summary = formatArchiveSummary(missed)),
            )
            state.setStatus(formatArchiveSavedBanner(missed))
        }
    }

    private suspend fun failArchive(tab: BrowserTabState, pending: DownloadTaskEntry, error: String?) {
        withContext(mainDispatcher) {
            if (!isArchiveStillActive(tab, pending.id)) {
                withContext(ioDispatcher) { deleteDownloadFilesOnDisk(pending.id, pending.localPath) }
                return@withContext
            }
            val message = error ?: appStr(R.string.archive_create_zip_failed, "Could not create ZIP archive")
            upsertDownload(pending.copy(failedMessage = message))
            state.setStatus(message)
        }
    }

    private suspend fun captureOfflinePage(
        tab: BrowserTabState,
        operationId: String,
        extractImagesSeparately: Boolean = false,
    ): JSONObject {
        val snapshot = geckoEngine.requestTabCommand("captureSnapshot", tab.id, timeoutMs = CAPTURE_TIMEOUT_MS) {
            put("includeAssets", true)
            put("operationId", operationId)
            put("extractImagesSeparately", extractImagesSeparately)
        }
        check(
            snapshot != null && snapshot.optString("htmlSnapshot").isNotBlank() &&
                Uri.parse(snapshot.optString("url")).let { (it.scheme == "file" && tab.isOffline) || it.toString() == tab.url },
        ) { appStr(R.string.archive_wait_load_retry, "Could not save page. Wait for loading to finish and retry.") }

        val pending = snapshot.optJSONArray("pendingAssets")
        if (pending != null && pending.length() > 0) {
            resolvePendingSnapshotAssets(tab, snapshot, pending, extractImagesSeparately)
        }
        return snapshot
    }

    private suspend fun resolvePendingSnapshotAssets(
        tab: BrowserTabState,
        snapshot: JSONObject,
        pending: JSONArray,
        extractImagesSeparately: Boolean,
    ) {
        val sourceUrl = tab.offlineSourceUrl ?: snapshot.optString("url").ifBlank { tab.url }
        val host = runCatching { Uri.parse(sourceUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val ttlMs = state.value.concurrencySettings.cacheTtlHours.coerceAtLeast(1).toLong() * MILLIS_PER_HOUR
        val sem = Semaphore(ASSET_FETCH_CONCURRENCY)
        val entries = (0 until pending.length()).mapNotNull { i ->
            pending.optJSONObject(i)?.let { obj ->
                val token = obj.optString("token")
                val url = obj.optString("url")
                val refPolicy = obj.optString("referrerPolicy")
                if (token.isNotBlank() && url.isNotBlank()) Triple(token, url, refPolicy) else null
            }
        }
        val fetchedResults = coroutineScope {
            entries.map { (token, url, refPolicy) ->
                async(ioDispatcher) { sem.withPermit { fetchSnapshotAsset(tab, host, ttlMs, sourceUrl, token, url, refPolicy) } }
            }.awaitAll()
        }
        applyResolvedSnapshotAssets(snapshot, fetchedResults, extractImagesSeparately)
    }

    private fun isAllowedSnapshotAssetUrl(tab: BrowserTabState, sourceUrl: String, url: String): Boolean {
        val parsed = runCatching { java.net.URL(url) }.getOrNull() ?: return false
        if (parsed.protocol !in setOf("http", "https")) return false
        val route = runCatching {
            state.value.proxyRouting().resolve(url, tab.incognito, tab.incognitoProxyEnabled, sourceUrl)
        }.getOrNull() ?: return false
        if (route.blocked) return false
        return route.profile != null || app.mbrowser.engine.NetworkAddressPolicy.isLexicallyPublicHost(parsed.host)
    }

    private fun fetchSnapshotAsset(
        tab: BrowserTabState,
        host: String,
        ttlMs: Long,
        sourceUrl: String,
        token: String,
        url: String,
        refPolicy: String,
    ): Pair<String, Pair<ByteArray, String>?> {
        if (!isAllowedSnapshotAssetUrl(tab, sourceUrl, url)) return token to null
        val fromCache = if (!tab.incognito && host.isNotBlank()) {
            runCatching {
                val raw = RustBridge.cacheGet(host, SiteImageCacheCodec.cacheKey(url), ttlMs)
                if (raw.isNotEmpty()) SiteImageCacheCodec.decode(raw)?.let { it.second to it.first } else null
            }.getOrNull()
        } else null
        val fetched = fromCache ?: proxyPort.fetchBytesWithProxy(
            url = url,
            incognito = tab.incognito,
            imageDocumentUrl = sourceUrl,
            imageReferrerPolicy = refPolicy,
            maxBytes = MAX_ASSET_BYTES,
        ) ?: return token to null
        val bytes = fetched.first
        if (bytes.isEmpty()) return token to null
        val detectedMime = OfflinePageFiles.detectOfflineImageMime(bytes, fetched.second) ?: run {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            bounds.outMimeType?.takeIf { it.startsWith("image/", ignoreCase = true) }
        } ?: return token to null
        return token to (bytes to detectedMime)
    }

    private fun applyResolvedSnapshotAssets(
        snapshot: JSONObject,
        fetchedResults: List<Pair<String, Pair<ByteArray, String>?>>,
        extractImagesSeparately: Boolean,
    ) {
        val replacements = linkedMapOf<String, String>()
        val unresolved = linkedSetOf<String>()
        val imagesArr = snapshot.optJSONArray("images") ?: JSONArray()
        var nextImgIndex = imagesArr.length()
        var fallbackBytes = 0L
        for ((token, payload) in fetchedResults) {
            if (payload == null || fallbackBytes + payload.first.size > MAX_FALLBACK_BUDGET) {
                unresolved += token
                continue
            }
            val (bytes, mime) = payload
            fallbackBytes += bytes.size
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            if (extractImagesSeparately) {
                val name = "img_${nextImgIndex++}"
                imagesArr.put(JSONObject().put("filename", name).put("data", b64))
                replacements[token] = "assets/$name.asset"
            } else {
                replacements[token] = "data:$mime;base64,$b64"
            }
        }
        snapshot.put(
            "htmlSnapshot",
            OfflinePageFiles.applyPendingAssetsToHtml(snapshot.getString("htmlSnapshot"), replacements, unresolved),
        )
        snapshot.put("images", imagesArr)
        snapshot.put("skippedResources", snapshot.optInt("skippedResources") + unresolved.size)
    }

    fun saveActivePageToReadingList() {
        val tab = state.value.activeTab
        val progress = beginArchive(tab)
        scope.launch {
            try {
                val (item, skipped) = withContext(ioDispatcher) {
                    val snapshot = captureOfflinePage(tab, progress.id)
                    updateArchive(progress, appStr(R.string.archive_writing_offline_copy, "Writing offline copy"), READING_WRITE_PROGRESS)
                    buildReadingListEntry(snapshot, tab, repo.archivesDirectory())
                }
                if (state.value.activeProfileId != tab.profileId) return@launch
                val msg = if (skipped == 0) appStr(R.string.archive_saved_to_offline, "Saved to Offline")
                else appStr(R.string.archive_saved_to_offline_missed, "Copy saved · skipped resources: %1\$d", skipped)
                state.update { it.copy(readingList = listOf(item) + it.readingList, statusBanner = msg) }
                persistence.persistActiveProfile()
                updateArchive(progress, appStr(R.string.common_done, "Done"), 1f)
                delay(ARCHIVE_DONE_DELAY_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                if (state.value.activeProfileId == tab.profileId) {
                    state.setStatus(e.message ?: appStr(R.string.archive_save_page_failed, "Could not save page"))
                }
            } catch (e: java.io.IOException) {
                if (state.value.activeProfileId == tab.profileId) {
                    state.setStatus(e.message ?: appStr(R.string.archive_save_page_failed, "Could not save page"))
                }
            } finally {
                finishArchive(progress)
            }
        }
    }

    fun openDownloadedArchiveInBrowser(item: DownloadTaskEntry) {
        val origin = offlineOrigin()
        val profileId = state.value.activeProfileId
        scope.launch {
            val source = File(item.localPath)
            val isHtml = item.filename.endsWith(".html", true) || item.filename.endsWith(".htm", true)
            val isZip = item.kind == "archive" || item.filename.endsWith(".zip", true)
            when {
                !source.isFile -> state.setStatus(appStr(R.string.file_not_found_named, "File not found: %1\$s", item.filename))
                isSupportedImageFilename(item.filename) -> state.update {
                    it.copy(localMedia = app.mbrowser.engine.LocalMediaSource(title = item.filename, path = source.absolutePath))
                }
                supportsLocalDocument(item.filename) -> state.update {
                    it.copy(localDocument = app.mbrowser.engine.LocalDocumentSource(item.filename, path = source.absolutePath))
                }
                !isHtml && !isZip -> geckoEngine.actions.openLocalFile(item.localPath, mimeTypeForFilename(item.filename))
                else -> {
                    val file = withContext(ioDispatcher) {
                        runCatching { OfflinePageFiles.prepare(source, offlineViewerFile(item.id), zipped = isZip && !isHtml) }.getOrNull()
                    }
                    if (state.value.activeProfileId != profileId || offlineOrigin() != origin) return@launch
                    if (file == null) {
                        state.setStatus(
                            appStr(R.string.archive_open_failed_named, "Could not open archive: %1\$s", item.filename),
                        )
                    } else {
                        showOfflinePage(file, item.filename, item.sourceUrl, origin)
                    }
                }
            }
        }
    }

    fun openOfflineReadingItemInBrowser(item: ReadingListEntry) {
        val origin = offlineOrigin()
        val profileId = state.value.activeProfileId
        scope.launch {
            val file = withContext(ioDispatcher) { resolveOfflineReadingFile(item, offlineViewerFile(item.id)) }
            if (state.value.activeProfileId != profileId || offlineOrigin() != origin) return@launch
            if (file == null) {
                state.update { st ->
                    st.copy(
                        missingOfflineEntry = item,
                        showNewTabHome = false,
                        activeScreen = MBrowserScreen.BROWSER,
                        backStack = origin.stack + origin.screen,
                        statusBanner = appStr(R.string.archive_local_copy_unavailable, "Local offline copy file is unavailable"),
                    )
                }
            } else {
                showOfflinePage(file, item.title, item.url, origin, item.id)
            }
        }
    }

    fun clearMissingOfflineEntry() {
        state.update { it.copy(missingOfflineEntry = null) }
    }

    internal fun takeOfflineOrigin(tabId: String): OfflineOrigin? = offlineOrigins.remove(tabId)
    internal fun clearOfflineOrigins() = offlineOrigins.clear()

    private fun offlineViewerFile(id: String) =
        File(repo.archivesDirectory(), "view_${id.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.html")

    private fun offlineOrigin() = state.value.let {
        OfflineOrigin(it.activeTabId, it.activeScreen, it.backStack, it.showNewTabHome, it.activeLibraryTab)
    }

    private fun showOfflinePage(file: File, title: String, sourceUrl: String, origin: OfflineOrigin, readingId: String? = null) {
        val tabId = "offline-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        val tab = BrowserTabState(
            id = tabId,
            profileId = state.value.activeProfileId,
            url = if (readingId != null) "offline://$readingId" else "archive://$tabId",
            title = title,
            offlineEntryId = readingId,
            offlineFilePath = file.absolutePath,
            offlineSourceUrl = sourceUrl,
            lastActiveAtMs = now,
        )
        geckoEngine.offline.prepareOfflineFile(tabId, file)
        offlineOrigins[tabId] = origin
        state.update { st ->
            val outgoingId = st.activeTabId
            val updated = st.tabs.map { if (it.id == outgoingId) it.copy(lastActiveAtMs = now) else it }
            st.copy(
                tabs = listOf(tab) + updated,
                activeTabId = tabId,
                addressInput = sourceUrl,
                missingOfflineEntry = null,
                showNewTabHome = false,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                pageProgress = MAX_PCT,
            )
        }
        persistence.persistActiveProfile()
    }

    internal fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) {
        restoredOfflineFile(tab, readingList)?.let { geckoEngine.offline.prepareOfflineFile(tab.id, it) }
    }

    internal fun restoredOfflineFile(tab: BrowserTabState, readingList: List<ReadingListEntry>): File? {
        val prepared = tab.offlineFilePath?.let(::File)?.takeIf(File::isFile)
        if (prepared != null) return prepared
        val entry = readingList.firstOrNull { it.id == tab.offlineEntryId } ?: return null
        return runCatching {
            OfflinePageFiles.prepare(File(entry.offlineHtmlPath), offlineViewerFile(entry.id), zipped = false)
        }.getOrNull()
    }

    fun openOfflineAgentModels() {
        if (!isReady()) {
            openOfflineAgentModelsOnStartup = true
            return
        }
        openOfflineAgentModelsOnStartup = false
        if (state.value.activeScreen != MBrowserScreen.MODELS) navigateScreen(MBrowserScreen.MODELS)
    }

    fun openCurrentModelDownloads() {
        if (OFFLINE_AGENT_ID in modelDownloadsActive()) openOfflineAgentModels()
        else openModelCatalogFromNotification()
    }

    fun openModelCatalogFromNotification() {
        if (!isReady()) {
            openModelCatalogOnStartup = true
            return
        }
        openModelCatalogOnStartup = false
        if (state.value.activeScreen != MBrowserScreen.TRANSLATION_SETTINGS) navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
        _modelCatalogOpenRequests.update { it + 1 }
    }

    fun consumeModelCatalogOpenRequest(request: Int) {
        _modelCatalogOpenRequests.compareAndSet(request, 0)
    }

    fun openDownloadsFromNotification() {
        if (!isReady()) {
            openDownloadsOnStartup = true
            return
        }
        openDownloadsOnStartup = false
        selectLibraryTab(LibrarySubTab.DOWNLOADS)
        navigateScreen(MBrowserScreen.LIBRARY)
    }

    fun refreshDownloadNotifications() {
        state.value.downloads.filter { !it.completed && !it.paused && it.failedMessage == null }
            .forEach(downloadNotifications::show)
    }

    fun startDownload(
        url: String,
        filenameHint: String? = null,
        sourceTab: BrowserTabState? = null,
        responseBody: java.io.InputStream? = null,
        expectedBytes: Long = -1L,
    ) {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            runCatching { responseBody?.close() }
            state.setStatus(appStr(R.string.download_enter_http_url, "Enter an HTTP or HTTPS file URL"))
            return
        }
        val fallbackName = "download_${System.currentTimeMillis()}.bin"
        val name = (filenameHint?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: fallbackName)
            .substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\p{Cntrl}:*?\"<>|]"), "_")
            .takeLast(MAX_FILENAME_CHARS).trim().takeUnless { it == "." || it == ".." }.orEmpty().ifBlank { fallbackName }
        val id = "dl-${UUID.randomUUID()}"
        val st = state.value
        val origin = sourceTab ?: st.activeTab
        val route = if (sourceTab != null) st.proxyRouting().downloadRoute(url, sourceTab)
        else st.proxyRouting().resolve(url, origin.incognito, origin.incognitoProxyEnabled)
        if (route.blocked) {
            runCatching { responseBody?.close() }
            return state.setStatus(app.mbrowser.engine.PROXY_BLOCKED_MESSAGE)
        }
        val entry = DownloadTaskEntry(
            id = id,
            filename = name,
            sourceUrl = url,
            localPath = File(File(repo.downloadsDirectory(), id), name).absolutePath,
            totalBytes = expectedBytes.coerceAtLeast(0L),
            resumable = responseBody == null,
            notificationPrivate = origin.incognito,
            requiredProxyId = route.profile?.id?.takeIf { st.proxyKillSwitch },
        )
        if (responseBody != null) {
            upsertDownload(entry)
            downloadManager.saveDirectStream(entry, responseBody, expectedBytes)
        } else {
            resumeFileDownload(entry, origin.incognitoProxyEnabled)
        }
    }

    fun retryDownload(item: DownloadTaskEntry) {
        if (item.kind == "archive") {
            val active = state.value.activeTab
            if ((active.offlineSourceUrl ?: active.url) == item.sourceUrl && active.lastLoadError == null) {
                archivePage(active, item)
            } else {
                navigateToInput(item.sourceUrl)
                state.setStatus(appStr(R.string.archive_retry_after_load, "Retry saving archive after the page finishes loading"))
            }
            return
        }
        val current = state.value.downloads.firstOrNull { it.id == item.id && !it.completed } ?: return
        resumeFileDownload(current)
    }

    private fun resumeFileDownload(item: DownloadTaskEntry, privateEnabled: Boolean = true) {
        if (downloadManager.isRunning(item.id)) return
        val reset = item.copy(
            downloadedBytes = if (item.resumable) item.downloadedBytes else 0L,
            failedMessage = null,
            paused = false,
            speedBytesPerSec = 0L,
        )
        val st = state.value
        val policy = st.proxyRouting()
        val proxy = try {
            item.requiredProxyId?.takeIf { st.proxyKillSwitch }?.let { policy.route(it).checkedProfile() }
                ?: proxyPort.resolveEffectiveProxyForUrl(
                    url = item.sourceUrl,
                    incognito = item.notificationPrivate,
                    privateProxyEnabled = privateEnabled,
                    state = st,
                )
        } catch (error: ProxyRouteBlocked) {
            upsertDownload(reset.copy(failedMessage = error.message, paused = true))
            state.setStatus(error.message)
            return
        }
        upsertDownload(reset)
        downloadManager.startOrResume(
            entry = reset,
            proxyHost = proxy?.host,
            proxyPort = proxy?.port ?: 0,
            isSocks = proxy?.protocol == ProxyProtocol.SOCKS5,
            proxyUser = proxy?.username,
            proxyPass = proxy?.password,
            userAgent = state.value.fingerprintConfig.customUserAgent,
            maxConnections = state.value.concurrencySettings.downloadConnections,
            allowMobileSegments = st.concurrencySettings.downloadOverWifiAndMobile,
            checkDestination = if (proxy != null) null else policy.checkDirectDestination(item.notificationPrivate, privateEnabled),
        )
    }

    @Synchronized
    fun removeDownload(id: String) {
        val removed = state.value.downloads.firstOrNull { it.id == id }
        val isArchive = removed?.kind == "archive" || archiveTracker.isTracked(id)
        downloadNotifications.remove(id)
        downloadCheckpointAt.remove(id)
        val cancelledJob = downloadManager.cancelAndGetJob(id)
        val handles = if (isArchive) archiveTracker.markCancelledAndTake(id) else null
        handles?.job?.cancel()
        handles?.workId?.let(::cancelArchiveWork)
        state.update { st ->
            val nextProgress = handles?.progressId?.let { pid -> st.archiveProgress - pid } ?: st.archiveProgress
            st.copy(downloads = st.downloads.filterNot { it.id == id }, archiveProgress = nextProgress)
        }
        persistence.persistActiveProfile()
        scope.launch(ioDispatcher) {
            cancelledJob?.join()
            handles?.job?.join()
            handles?.inputFile?.delete()
            if (!removed?.localPath.isNullOrBlank()) deleteDownloadFilesOnDisk(id, removed!!.localPath)
        }
    }

    private fun deleteDownloadFilesOnDisk(id: String, localPath: String) {
        deleteOwnedDownloadFiles(localPath, id, repo.downloadsDirectory(), repo.archivesDirectory())
    }

    fun toggleDownloadPause(item: DownloadTaskEntry) {
        val current = state.value.downloads.firstOrNull { it.id == item.id && !it.completed && it.kind == "file" } ?: return
        if (current.paused) resumeFileDownload(current) else downloadManager.pause(current)
    }

    fun shareDownloadedFile(item: DownloadTaskEntry) {
        val file = File(item.localPath)
        if (!file.isFile) {
            state.setStatus(appStr(R.string.file_not_found_named, "File not found: %1\$s", item.filename))
            return
        }
        geckoEngine.actions.shareLocalFile(file, mimeTypeForFilename(item.filename), item.filename)
    }

    internal fun restoreFileDownload(item: DownloadTaskEntry): DownloadTaskEntry {
        if (item.kind != "file" || item.completed || downloadManager.isRunning(item.id)) return item
        val published = File(item.localPath)
        if (published.parentFile?.name == item.id && published.isFile) {
            val bytes = published.length()
            return item.copy(downloadedBytes = bytes, totalBytes = bytes, completed = true, paused = false, failedMessage = null)
        }
        return item.copy(paused = true)
    }

    @Synchronized
    internal fun upsertDownload(entry: DownloadTaskEntry) {
        downloadNotifications.show(entry)
        val previous = state.value.downloads.firstOrNull { it.id == entry.id }
        state.update { st ->
            val exists = st.downloads.any { it.id == entry.id }
            val list = if (exists) st.downloads.map { if (it.id == entry.id) entry else it } else listOf(entry) + st.downloads
            st.copy(downloads = list)
        }
        val now = SystemClock.elapsedRealtime()
        val stateChanged = previous == null || previous.paused != entry.paused ||
            previous.completed != entry.completed
        val transition = stateChanged || previous.failedMessage != entry.failedMessage
        val running = !entry.paused && !entry.completed && entry.failedMessage == null
        if (!running) downloadCheckpointAt.remove(entry.id)
        val lastCheckpoint = downloadCheckpointAt[entry.id]
        val checkpointDue = lastCheckpoint == null || now - lastCheckpoint >= CHECKPOINT_INTERVAL_MS
        if (transition || (running && checkpointDue)) {
            if (running) downloadCheckpointAt[entry.id] = now
            persistence.persistActiveProfile()
        }
    }

    private companion object {
        const val MAX_TITLE_CHARS = 32
        const val ARCHIVE_ZIP_PROGRESS = 0.8f
        const val ARCHIVE_WRITE_PROGRESS = 0.94f
        const val READING_WRITE_PROGRESS = 0.90f
        const val ARCHIVE_DONE_DELAY_MS = 900L
        const val CAPTURE_TIMEOUT_MS = 65_000L
        const val MILLIS_PER_HOUR = 3_600_000L
        const val ASSET_FETCH_CONCURRENCY = 6
        const val MAX_ASSET_BYTES = 12 * 1024 * 1024
        const val MAX_FALLBACK_BUDGET = 48L * 1024L * 1024L
        const val EXCERPT_LIMIT = 220
        const val BYTES_PER_KB = 1024
        const val MAX_PCT = 100
        const val MAX_FILENAME_CHARS = 150
        const val CHECKPOINT_INTERVAL_MS = 15_000L
    }
}

private const val READING_EXCERPT_LIMIT = 220
private const val READING_BYTES_PER_KB = 1024

private fun buildReadingListEntry(
    snapshot: JSONObject,
    tab: BrowserTabState,
    archivesDirectory: File,
): Pair<ReadingListEntry, Int> {
    val id = "rl-${UUID.randomUUID()}"
    val file = OfflinePageFiles.write(File(archivesDirectory, "snapshot-$id.html"), snapshot.getString("htmlSnapshot"))
    val plain = snapshot.optString("excerpt")
    return ReadingListEntry(
        id = id,
        url = tab.offlineSourceUrl ?: tab.url,
        title = snapshot.optString("title").ifBlank { tab.title },
        excerpt = plain.take(READING_EXCERPT_LIMIT),
        offlineHtmlPath = file.absolutePath,
        offlineText = plain,
        offlineSizeKb = (file.length() / READING_BYTES_PER_KB).toInt().coerceAtLeast(1),
    ) to snapshot.optInt("skippedResources")
}
