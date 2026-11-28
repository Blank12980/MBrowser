package app.mbrowser.engine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@Serializable
data class ArchiveWorkInput(
    val url: String,
    val title: String,
    val htmlSnapshot: String,
    val inlineCss: String,
    val stateJson: String,
    val imageUrls: List<String>,
    val maxImageDim: Int,
    val webpQuality: Int,
    val outputPath: String,
)

/**
 * Background WorkManager worker that downloads page images, compresses them via Rust
 * intermediate WebP/JPEG encoder, and writes a full offline ZIP archive (HTML + CSS + state + assets).
 */
class PageArchiveWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val inputFile = inputData.getString(KEY_INPUT_FILE) ?: return@withContext Result.failure()
        val file = File(inputFile)
        if (!file.exists()) return@withContext Result.failure()

        val payload = runCatching {
            RustBridge.json.decodeFromString<ArchiveWorkInput>(file.readText())
        }.getOrNull() ?: return@withContext Result.failure()

        val assets = payload.imageUrls.take(24).mapIndexedNotNull { idx, imgUrl ->
            runCatching {
                val conn = URL(imgUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 8000
                val bytes = conn.inputStream.use { it.readBytes() }
                mapOf(
                    "filename" to "img_$idx",
                    "data" to bytes.map { it.toInt() and 0xFF }
                )
            }.getOrNull()
        }

        val archiveJson = """
            {
              "url": ${RustBridge.json.encodeToString(payload.url)},
              "title": ${RustBridge.json.encodeToString(payload.title)},
              "htmlSnapshot": ${RustBridge.json.encodeToString(payload.htmlSnapshot)},
              "inlineCss": ${RustBridge.json.encodeToString(payload.inlineCss)},
              "stateJson": ${RustBridge.json.encodeToString(payload.stateJson)},
              "images": ${RustBridge.json.encodeToString(assets)},
              "maxImageDim": ${payload.maxImageDim},
              "webpQuality": ${payload.webpQuality}
            }
        """.trimIndent()

        val zipBytes = RustBridge.archivePageZip(archiveJson)
        val outFile = File(payload.outputPath)
        outFile.parentFile?.mkdirs()
        if (zipBytes.isNotEmpty()) {
            outFile.writeBytes(zipBytes)
        } else {
            java.util.zip.ZipOutputStream(outFile.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("index.html"))
                zos.write(payload.htmlSnapshot.toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("styles.css"))
                zos.write(payload.inlineCss.toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("state.json"))
                zos.write(payload.stateJson.toByteArray())
                zos.closeEntry()
            }
        }
        file.delete()

        Result.success(
            Data.Builder()
                .putString(KEY_OUTPUT_PATH, outFile.absolutePath)
                .putLong(KEY_OUTPUT_BYTES, outFile.length())
                .build()
        )
    }

    companion object {
        const val KEY_INPUT_FILE = "archive_input_file"
        const val KEY_OUTPUT_PATH = "archive_output_path"
        const val KEY_OUTPUT_BYTES = "archive_output_bytes"

        fun enqueue(context: Context, input: ArchiveWorkInput): java.util.UUID {
            val tmpDir = File(context.cacheDir, "archive_jobs").apply { mkdirs() }
            val inputFile = File(tmpDir, "job_${System.currentTimeMillis()}.json")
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
