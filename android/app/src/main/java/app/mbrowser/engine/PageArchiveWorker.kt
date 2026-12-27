package app.mbrowser.engine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.core.util.AtomicFile
import app.mbrowser.R
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val UNSAFE_ASSET_CHARS = Regex("""[/\\:*?"<>|]""")

private fun assetExtensionForMime(mime: String?): String = when (mime) {
    "image/webp" -> "webp"
    "image/png" -> "png"
    "image/jpeg" -> "jpg"
    "image/gif" -> "gif"
    "image/svg+xml" -> "svg"
    "image/avif" -> "avif"
    "image/x-icon" -> "ico"
    else -> "asset"
}

internal fun writeFallbackArchiveZip(
    outFile: File,
    payload: ArchiveWorkInput,
    isStoppedCheck: () -> Boolean = { false },
): Int {
    val images = runCatching { JSONArray(payload.imagesJson) }.getOrNull()
    val rawParseFailed = payload.imagesJson.isNotBlank() && images == null
    val initialSkipped = if (rawParseFailed) 1 else 0
    val (imageEntries, htmlOut, skipped) = collectFallbackArchiveImages(images, payload.htmlSnapshot, initialSkipped)
    writeFallbackZipEntries(outFile, imageEntries, htmlOut, payload, isStoppedCheck)
    return skipped
}

private fun collectFallbackArchiveImages(
    images: JSONArray?,
    initialHtml: String,
    initialSkipped: Int,
): Triple<List<Pair<String, ByteArray>>, String, Int> {
    if (images == null) return Triple(emptyList(), initialHtml, initialSkipped)
    var skipped = initialSkipped
    var htmlOut = initialHtml
    val imageEntries = mutableListOf<Pair<String, ByteArray>>()
    val writtenPaths = HashSet<String>()
    for (i in 0 until images.length()) {
        val decoded = decodeFallbackImageItem(images.optJSONObject(i))
        if (decoded == null) {
            skipped++
        } else {
            val (safeName, bytes) = decoded
            val ext = assetExtensionForMime(OfflinePageFiles.detectOfflineImageMime(bytes))
            val entryPath = "assets/$safeName.$ext"
            if (writtenPaths.add(entryPath)) {
                imageEntries.add(entryPath to bytes)
                htmlOut = htmlOut
                    .replace("assets/$safeName.asset", entryPath)
                    .replace("assets/$safeName\"", "$entryPath\"")
                    .replace("assets/$safeName'", "$entryPath'")
            }
        }
    }
    return Triple(imageEntries, htmlOut, skipped)
}

private fun decodeFallbackImageItem(obj: JSONObject?): Pair<String, ByteArray>? {
    if (obj == null) return null
    val rawName = obj.optString("filename")
    val rawB64 = obj.optString("data").ifBlank { obj.optString("dataBase64") }
    val safeName = rawName.replace("..", "").replace(UNSAFE_ASSET_CHARS, "_").trim()
    if (safeName.isBlank() || rawB64.isBlank()) return null
    val bytes = runCatching { Base64.getDecoder().decode(rawB64.trim()) }.getOrNull() ?: return null
    return if (bytes.isEmpty()) null else safeName to bytes
}

private fun writeFallbackZipEntries(
    outFile: File,
    imageEntries: List<Pair<String, ByteArray>>,
    htmlOut: String,
    payload: ArchiveWorkInput,
    isStoppedCheck: () -> Boolean,
) {
    val archive = AtomicFile(outFile)
    val stream = archive.startWrite()
    runCatching {
        ZipOutputStream(stream).use { zip ->
            for ((path, data) in imageEntries) {
                if (isStoppedCheck()) throw kotlinx.coroutines.CancellationException("Archive worker stopped")
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("index.html"))
            zip.write(htmlOut.toByteArray())
            zip.closeEntry()
            if (payload.inlineCss.isNotBlank()) {
                zip.putNextEntry(ZipEntry("styles.css"))
                zip.write(payload.inlineCss.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("state.json"))
            zip.write(payload.stateJson.toByteArray())
            zip.closeEntry()
            zip.finish()
            if (isStoppedCheck()) throw kotlinx.coroutines.CancellationException("Archive worker stopped")
            archive.finishWrite(stream)
        }
    }.onFailure { err ->
        archive.failWrite(stream)
        throw err
    }
}

@Serializable
data class ArchiveWorkInput(
    val htmlSnapshot: String,
    val stateJson: String,
    val outputPath: String,
    val inlineCss: String = "",
    val url: String = "",
    val title: String = "",
    val imagesJson: String = "[]",
)

/** Writes the browser's self-contained snapshot as a portable ZIP in the background. */
class PageArchiveWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val outcome = runCatching { writeArchiveFromInput() }
        outcome.fold(
            onSuccess = { result -> result ?: Result.failure() },
            onFailure = { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                Result.failure(
                    Data.Builder()
                        .putString("error", err.message ?: appStr(R.string.archive_worker_error, "Archiving error"))
                        .build(),
                )
            },
        )
    }

    private suspend fun writeArchiveFromInput(): Result? {
        val inputFile = inputData.getString(KEY_INPUT_FILE) ?: return null
        val file = File(inputFile)
        if (!file.exists()) return null
        var outFile: File? = null
        try {
            val payload = runCatching {
                RustBridge.json.decodeFromString<ArchiveWorkInput>(file.readText())
            }.getOrNull() ?: return null

            val target = File(payload.outputPath)
            outFile = target
            target.parentFile?.mkdirs()
            setProgress(Data.Builder().putInt(KEY_PHASE, 1).build())
            val skipped = writeAtomicZip(target, payload)
            return Result.success(
                Data.Builder()
                    .putString(KEY_OUTPUT_PATH, target.absolutePath)
                    .putLong(KEY_OUTPUT_BYTES, target.length())
                    .putInt(KEY_SKIPPED_ASSETS, skipped)
                    .build(),
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            outFile?.let { target ->
                File(target.parentFile, "${target.name}.stream_tmp").delete()
                File(target.parentFile, "${target.name}.stream_tmp.tmp").delete()
                target.delete()
            }
            throw ce
        } finally {
            file.delete()
        }
    }

    private fun writeAtomicZip(outFile: File, payload: ArchiveWorkInput): Int {
        val streamTmp = File(outFile.parentFile, "${outFile.name}.${UUID.randomUUID()}.stream_tmp")
        try {
            val streamedSize = if (RustBridge.isNativeLoaded) {
                RustBridge.MediaOps.archivePageZipToFile(buildArchiveJsonPayload(payload), streamTmp.absolutePath)
            } else {
                -1L
            }
            if (isStopped) {
                throw kotlinx.coroutines.CancellationException("Archive worker stopped")
            }
            if (streamedSize > 0L && streamTmp.isFile) {
                if (!streamTmp.renameTo(outFile)) {
                    val archive = AtomicFile(outFile)
                    val out = archive.startWrite()
                    runCatching {
                        streamTmp.inputStream().use { input -> input.copyTo(out) }
                        archive.finishWrite(out)
                    }.onFailure { err ->
                        archive.failWrite(out)
                        throw err
                    }
                }
                return 0
            }
            return writeFallbackArchiveZip(outFile, payload, isStoppedCheck = { isStopped })
        } finally {
            streamTmp.delete()
            File(outFile.parentFile, "${streamTmp.name}.tmp").delete()
        }
    }

    private fun buildArchiveJsonPayload(payload: ArchiveWorkInput): String = JSONObject().apply {
        put("url", payload.url)
        put("title", payload.title)
        put("htmlSnapshot", payload.htmlSnapshot)
        put("inlineCss", payload.inlineCss)
        put("stateJson", payload.stateJson)
        put("images", runCatching { JSONArray(payload.imagesJson) }.getOrElse { JSONArray() })
        put("maxImageDim", 0)
        put("webpQuality", ARCHIVE_WEBP_QUALITY)
    }.toString()

    companion object {
        private const val ARCHIVE_WEBP_QUALITY = 95
        const val KEY_PHASE = "archive_phase"
        const val KEY_INPUT_FILE = "archive_input_file"
        const val KEY_OUTPUT_PATH = "archive_output_path"
        const val KEY_OUTPUT_BYTES = "archive_output_bytes"
        const val KEY_SKIPPED_ASSETS = "archive_skipped_assets"

        fun enqueue(context: Context, input: ArchiveWorkInput): java.util.UUID =
            enqueueWork(context, input).first

        internal fun enqueueWork(context: Context, input: ArchiveWorkInput): Pair<java.util.UUID, File> {
            val tmpDir = File(context.cacheDir, "archive_jobs").apply { mkdirs() }
            val inputFile = File(tmpDir, "job_${UUID.randomUUID()}.json")
            inputFile.writeText(RustBridge.json.encodeToString(input))

            val work = OneTimeWorkRequestBuilder<PageArchiveWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_INPUT_FILE, inputFile.absolutePath)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueue(work)
            return work.id to inputFile
        }
    }
}
