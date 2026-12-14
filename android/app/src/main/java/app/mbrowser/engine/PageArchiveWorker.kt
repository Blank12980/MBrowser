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
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        val payload = runCatching {
            RustBridge.json.decodeFromString<ArchiveWorkInput>(file.readText())
        }.getOrNull() ?: return null

        val outFile = File(payload.outputPath)
        outFile.parentFile?.mkdirs()
        setProgress(Data.Builder().putInt(KEY_PHASE, 1).build())
        writeAtomicZip(outFile, payload)
        file.delete()
        return Result.success(
            Data.Builder()
                .putString(KEY_OUTPUT_PATH, outFile.absolutePath)
                .putLong(KEY_OUTPUT_BYTES, outFile.length())
                .build(),
        )
    }

    private fun writeAtomicZip(outFile: File, payload: ArchiveWorkInput) {
        val streamTmp = File(outFile.parentFile, "${outFile.name}.stream_tmp")
        val streamedSize = if (RustBridge.isNativeLoaded) {
            RustBridge.MediaOps.archivePageZipToFile(buildArchiveJsonPayload(payload), streamTmp.absolutePath)
        } else {
            -1L
        }
        if (streamedSize > 0L && streamTmp.isFile) {
            if (outFile.exists()) outFile.delete()
            if (!streamTmp.renameTo(outFile)) {
                streamTmp.copyTo(outFile, overwrite = true)
                streamTmp.delete()
            }
            return
        }
        streamTmp.delete()
        val archive = AtomicFile(outFile)
        val stream = archive.startWrite()
        runCatching {
            ZipOutputStream(stream).use { zip ->
                writeZipEntry(zip, "index.html", payload.htmlSnapshot.toByteArray())
                if (payload.inlineCss.isNotBlank()) {
                    writeZipEntry(zip, "styles.css", payload.inlineCss.toByteArray())
                }
                writeZipEntry(zip, "state.json", payload.stateJson.toByteArray())
                zip.finish()
                archive.finishWrite(stream)
            }
        }.onFailure { err ->
            archive.failWrite(stream)
            throw err
        }
    }

    private fun writeZipEntry(zip: ZipOutputStream, name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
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

        fun enqueue(context: Context, input: ArchiveWorkInput): java.util.UUID {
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
            return work.id
        }
    }
}
