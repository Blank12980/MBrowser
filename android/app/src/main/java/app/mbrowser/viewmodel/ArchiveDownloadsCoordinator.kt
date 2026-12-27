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

    internal fun activeArchiveDownloadIds(): Set<String> = synchronized(this) {
        state.value.downloads.filter { it.kind == "archive" && archiveTracker.isTracked(it.id) }.mapTo(HashSet()) { it.id }
    }

    internal fun isArchiveInProgress(id: String): Boolean = archiveTracker.isTracked(id)

    private fun archivePage(tab: BrowserTabState, retry: DownloadTaskEntry? = null) {
        val progress = beginArchive(tab)
        val safeTitle = tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(MAX_TITLE_CHARS).ifBlank { "page" }
        val filename = "${safeTitle}_${System.currentTimeMillis()}.zip"
        val archivingMsg = appStr(R.string.archive_bg_phase, "Archiving page in background…")
        val targetDir = if (tab.incognito) {
            File(appContext.cacheDir, "incognito_archives").apply { mkdirs() }
        } else {
            repo.archivesDirectory()
        }
        val pending = retry?.copy(failedMessage = null, paused = false, summary = archivingMsg, notificationPrivate = tab.incognito)
            ?: DownloadTaskEntry(
                id = "arch-${UUID.randomUUID()}",
                filename = filename,
                sourceUrl = tab.offlineSourceUrl ?: tab.url,
                localPath = File(targetDir, filename).absolutePath,
                kind = "archive",
                summary = archivingMsg,
                notificationPrivate = tab.incognito,
            )
        archiveTracker.markStarted(pending.id, progress.id)
        state.update { it.copy(downloads = listOf(pending) + it.downloads.filterNot { entry -> entry.id == pending.id }) }
        if (!tab.incognito) persistence.persistActiveProfile()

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
        } catch (e: IllegalArgumentException) {
            failArchive(tab, pending, e.message)
        } catch (e: SecurityException) {
            failArchive(tab, pending, e.message)
        } catch (e: org.json.JSONException) {
            failArchive(tab, pending, e.message)
        } catch (e: java.io.IOException) {
            failArchive(tab, pending, e.message)
        } catch (e: kotlinx.serialization.SerializationException) {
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
    ) = ArchiveSnapshotHelper.resolvePendingSnapshotAssets(
        state.value, proxyPort, ioDispatcher, tab, snapshot, pending, extractImagesSeparately,
    )

    fun saveActivePageToReadingList() {
        val tab = state.value.activeTab
        if (tab.incognito) {
            state.setStatus(
                appStr(R.string.archive_incognito_blocked, "Incognito pages cannot be saved to Offline Reading List"),
            )
            return
        }
        val progress = beginArchive(tab)
        scope.launch {
            try {
                val (item, skipped) = withContext(ioDispatcher) {
                    val snapshot = captureOfflinePage(tab, progress.id)
                    updateArchive(progress, appStr(R.string.archive_writing_offline_copy, "Writing offline copy"), READING_WRITE_PROGRESS)
                    buildReadingListEntry(snapshot, tab, repo.archivesDirectory())
                }
                if (state.value.activeProfileId != tab.profileId) {
                    withContext(ioDispatcher) { File(item.offlineHtmlPath).delete() }
                    return@launch
                }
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
            val clearPrivateContext = st.activeTab.incognito
            st.copy(
                tabs = listOf(tab) + updated,
                activeTabId = tabId,
                activeTabsCollection = 0,
                agentPendingAttachments = if (clearPrivateContext) emptyList() else st.agentPendingAttachments,
                pendingQuote = if (clearPrivateContext) null else st.pendingQuote,
                pendingAttachment = if (clearPrivateContext) null else st.pendingAttachment,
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

    internal var downloadInterceptHook: ((String, String, String, Boolean) -> PluginDownloadResult)? = null

    fun startDownload(
        url: String,
        filenameHint: String? = null,
        sourceTab: BrowserTabState? = null,
        responseBody: java.io.InputStream? = null,
        expectedBytes: Long = -1L,
    ) {
        val originHint = sourceTab ?: state.value.activeTab
        val hookRes = downloadInterceptHook?.invoke(url, filenameHint.orEmpty(), originHint.url, originHint.incognito)
        if (hookRes?.blocked == true) {
            runCatching { responseBody?.close() }
            state.setStatus(hookRes.reason ?: "Download blocked by plugin")
            return
        }
        val effectiveUrl = hookRes?.url ?: url
        val effectiveHint = hookRes?.filename ?: filenameHint
        prepareAndDispatchDownload(
            args = DownloadStartArgs(effectiveUrl, effectiveHint, responseBody, expectedBytes, sourceTab),
            state = state,
            downloadsDirectory = repo.downloadsDirectory(),
            downloadManager = downloadManager,
            onUpsertDownload = ::upsertDownload,
            onResumeDownload = ::resumeFileDownload,
            onValidateUrl = { candidate ->
                val uri = Uri.parse(candidate)
                uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && !uri.host.isNullOrBlank()
            },
        )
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

    private fun resumeFileDownload(item: DownloadTaskEntry, privateEnabled: Boolean = false) =
        resumeFileDownloadHelper(item, privateEnabled, state, proxyPort, downloadManager, ::upsertDownload)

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

    internal fun restoreFileDownload(item: DownloadTaskEntry): DownloadTaskEntry =
        restoreFileDownloadHelper(item, downloadManager)

    @Synchronized
    internal fun upsertDownload(entry: DownloadTaskEntry) =
        upsertDownloadHelper(entry, state, downloadCheckpointAt, downloadNotifications::show, persistence::persistActiveProfile)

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
    }
}

internal const val READING_EXCERPT_LIMIT = 220
internal const val READING_BYTES_PER_KB = 1024
