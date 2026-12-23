package app.mbrowser.viewmodel

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.ArchiveWorkInput
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.PageArchiveWorker
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal suspend fun awaitWorkManagerArchive(
    appContext: Context,
    workId: UUID,
    onWritingPhase: () -> Unit,
): ArchiveWorkOutcome {
    val info = WorkManager.getInstance(appContext).getWorkInfoByIdFlow(workId)
        .onEach { wi ->
            if (wi?.progress?.getInt(PageArchiveWorker.KEY_PHASE, 0) == 1) onWritingPhase()
        }
        .first { it?.state?.isFinished == true }
    return ArchiveWorkOutcome(
        succeeded = info?.state == WorkInfo.State.SUCCEEDED,
        error = info?.outputData?.getString("error"),
        skippedAssets = info?.outputData?.getInt(PageArchiveWorker.KEY_SKIPPED_ASSETS, 0) ?: 0,
    )
}

internal fun resolveOfflineReadingFile(item: ReadingListEntry, viewerFile: File): File? = runCatching {
    if (item.offlineHtmlPath.isBlank()) return@runCatching null
    val source = File(item.offlineHtmlPath)
    if (source.name.startsWith("snapshot-") && source.isFile) source
    else OfflinePageFiles.prepare(source, viewerFile, zipped = false)
}.getOrNull()

internal suspend fun cleanupCancelledArchiveRun(
    tracker: ActiveArchiveTracker,
    pending: DownloadTaskEntry,
    repo: MBrowserRepository,
    ioDispatcher: CoroutineDispatcher,
    cancelWork: (UUID) -> Unit,
) {
    if (tracker.isCancelled(pending.id)) {
        withContext(NonCancellable + ioDispatcher) {
            tracker.workIdFor(pending.id)?.let(cancelWork)
            tracker.inputFileFor(pending.id)?.delete()
            deleteOwnedDownloadFiles(pending.localPath, pending.id, repo.downloadsDirectory(), repo.archivesDirectory())
        }
    }
    tracker.clearFinished(pending.id)
}

internal data class ArchiveWorkOutcome(
    val succeeded: Boolean,
    val error: String?,
    val skippedAssets: Int = 0,
)

internal data class ArchiveWorkTestHooks(
    val enqueueWork: ((Context, ArchiveWorkInput) -> Pair<UUID, File>)? = null,
    val cancelWork: ((UUID) -> Unit)? = null,
    val awaitWork: (suspend (UUID, ArchiveProgress) -> ArchiveWorkOutcome?)? = null,
    val captureSnapshot: (suspend (BrowserTabState, String) -> JSONObject)? = null,
)

internal fun formatArchiveSummary(missed: Int): String = if (missed == 0) {
    appStr(R.string.archive_offline_subtitle, "Offline page · HTML & resources")
} else {
    appStr(R.string.archive_offline_subtitle_missed, "Offline page · skipped resources: %1\$d", missed)
}

internal fun formatArchiveSavedBanner(missed: Int): String = if (missed == 0) {
    appStr(R.string.archive_saved, "Archive saved")
} else {
    appStr(R.string.archive_saved_missed, "Archive saved · skipped resources: %1\$d", missed)
}

internal fun buildArchiveWorkInput(
    snapshot: JSONObject,
    tab: BrowserTabState,
    outputPath: String,
): ArchiveWorkInput = ArchiveWorkInput(
    htmlSnapshot = snapshot.getString("htmlSnapshot"),
    stateJson = snapshot.optString("stateJson", "{}"),
    outputPath = outputPath,
    url = snapshot.optString("url", tab.url),
    title = snapshot.optString("title", tab.title),
    imagesJson = snapshot.optJSONArray("images")?.toString() ?: "[]",
)

private val VIEW_ID_SANITIZE_REGEX = Regex("[^a-zA-Z0-9_-]")

/** Tracks in-flight page archive jobs so deleted archives cannot resurrect on completion or error. */
internal class ActiveArchiveTracker {
    private val jobs = ConcurrentHashMap<String, Job>()
    private val workIds = ConcurrentHashMap<String, UUID>()
    private val progressIds = ConcurrentHashMap<String, String>()
    private val inputFiles = ConcurrentHashMap<String, File>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

    fun markStarted(id: String, progressId: String) {
        cancelledIds.remove(id)
        progressIds[id] = progressId
    }

    fun registerJob(id: String, job: Job) {
        jobs[id] = job
    }

    fun registerWork(id: String, workId: UUID, inputFile: File?) {
        workIds[id] = workId
        if (inputFile != null) inputFiles[id] = inputFile
    }

    fun isCancelled(id: String): Boolean = cancelledIds.contains(id)

    fun workIdFor(id: String): UUID? = workIds[id]

    fun inputFileFor(id: String): File? = inputFiles[id]

    fun isTracked(id: String): Boolean =
        jobs.containsKey(id) || workIds.containsKey(id) || cancelledIds.contains(id)

    fun markCancelledAndTake(id: String): CancelledArchiveHandles {
        cancelledIds.add(id)
        val job = jobs.remove(id)
        val workId = workIds.remove(id)
        val progressId = progressIds.remove(id)
        val inputFile = inputFiles.remove(id)
        return CancelledArchiveHandles(job, workId, progressId, inputFile)
    }

    fun clearFinished(id: String, expectedJob: Job? = null) {
        if (expectedJob != null) jobs.remove(id, expectedJob) else jobs.remove(id)
        workIds.remove(id)
        progressIds.remove(id)
        inputFiles.remove(id)
    }
}

internal data class CancelledArchiveHandles(
    val job: Job?,
    val workId: UUID?,
    val progressId: String?,
    val inputFile: File?,
)

/**
 * Deletes an archive or file download together with its worker/transfer sidecar files
 * inside [downloadsDir] or [archivesDir], never touching sibling exports or reading snapshots.
 */
internal fun deleteOwnedDownloadFiles(
    localPath: String,
    id: String,
    downloadsDir: File,
    archivesDir: File,
) {
    if (localPath.isBlank()) return
    val target = runCatching { File(localPath).canonicalFile }.getOrNull() ?: return
    val downloadsRoot = runCatching { downloadsDir.canonicalFile }.getOrNull()
    val archivesRoot = runCatching { archivesDir.canonicalFile }.getOrNull()
    val inDownloads = downloadsRoot != null && isStrictlyInsideDirectory(target, downloadsRoot)
    val inArchives = archivesRoot != null && isStrictlyInsideDirectory(target, archivesRoot)
    if (!inDownloads && !inArchives) return
    if (inDownloads && downloadsRoot != null) {
        deleteFileDownloadArtifacts(target, downloadsRoot)
    }
    if (inArchives && archivesRoot != null) {
        deleteArchiveArtifacts(target, id, archivesRoot)
    }
}

private fun isStrictlyInsideDirectory(candidate: File, root: File): Boolean {
    val rootPrefix = root.path.trimEnd(File.separatorChar) + File.separatorChar
    return candidate.path != root.path && candidate.path.startsWith(rootPrefix)
}

private fun deleteFileDownloadArtifacts(target: File, downloadsRoot: File) {
    if (target.isFile) target.delete()
    File("${target.path}.mbrowser-part").delete()
    File("${target.path}.mbrowser-part.ranges").delete()
    File("${target.path}.mbrowser-part.ranges.new").delete()
    File("${target.path}.ranges").delete()
    val parent = target.parentFile
    if (parent != null && isStrictlyInsideDirectory(parent, downloadsRoot) && parent.listFiles()?.isEmpty() == true) {
        parent.delete()
    }
}

private fun deleteArchiveArtifacts(target: File, id: String, archivesRoot: File) {
    val name = target.name
    if (name.startsWith("snapshot-") && name.endsWith(".html")) return
    if (target.isFile) target.delete()
    File("${target.path}.stream_tmp").delete()
    File("${target.path}.stream_tmp.tmp").delete()
    File("${target.path}.bak").delete()
    val safeViewId = VIEW_ID_SANITIZE_REGEX.replace(id, "_")
    val viewFile = File(archivesRoot, "view_$safeViewId.html")
    if (viewFile.isFile) viewFile.delete()
}
