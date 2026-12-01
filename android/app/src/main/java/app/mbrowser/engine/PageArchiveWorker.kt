package app.mbrowser.engine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.core.util.AtomicFile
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
        try {
            val inputFile = inputData.getString(KEY_INPUT_FILE) ?: return@withContext Result.failure()
            val file = File(inputFile)
            if (!file.exists()) return@withContext Result.failure()

            val payload = runCatching {
                RustBridge.json.decodeFromString<ArchiveWorkInput>(file.readText())
            }.getOrNull() ?: return@withContext Result.failure()

            val outFile = File(payload.outputPath)
            outFile.parentFile?.mkdirs()
            setProgress(Data.Builder().putInt(KEY_PHASE, 1).build())
            val archive = AtomicFile(outFile)
            val stream = archive.startWrite()
            try {
                val rustZipBytes = if (RustBridge.isNativeLoaded) {
                    val archiveJson = JSONObject().apply {
                        put("url", payload.url)
                        put("title", payload.title)
                        put("htmlSnapshot", payload.htmlSnapshot)
                        put("inlineCss", payload.inlineCss)
                        put("stateJson", payload.stateJson)
                        put("images", runCatching { JSONArray(payload.imagesJson) }.getOrElse { JSONArray() })
                        put("maxImageDim", 0)
                        put("webpQuality", 95)
                    }.toString()
                    RustBridge.archivePageZip(archiveJson)
                } else {
                    ByteArray(0)
                }
                if (rustZipBytes.isNotEmpty()) {
                    stream.write(rustZipBytes)
                    archive.finishWrite(stream)
                    stream.close()
                } else {
                    val zip = ZipOutputStream(stream)
                    zip.putNextEntry(ZipEntry("index.html"))
                    zip.write(payload.htmlSnapshot.toByteArray())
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
                    archive.finishWrite(stream)
                    zip.close()
                }
            } catch (e: Exception) {
                archive.failWrite(stream)
                throw e
            }
            file.delete()

            Result.success(
                Data.Builder()
                    .putString(KEY_OUTPUT_PATH, outFile.absolutePath)
                    .putLong(KEY_OUTPUT_BYTES, outFile.length())
                    .build()
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(
                Data.Builder()
                    .putString("error", e.message ?: "Ошибка архивации")
                    .build()
            )
        }
    }

    companion object {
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
