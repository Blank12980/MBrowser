package app.mbrowser.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import android.util.LruCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val MAX_MEMORY_BYTES = 16 * 1024 * 1024
private const val TARGET_PREVIEW_WIDTH_PX = 320
private const val JPEG_QUALITY = 78

/**
 * Bounded in-memory LRU + opt-in disk cache for tab preview thumbnails.
 * Incognito previews live strictly in RAM and are never persisted to disk.
 */
class TabPreviewStore(
    private val cacheRootDir: File,
) {
    private val memoryCache = object : LruCache<String, Bitmap>(MAX_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private val diskExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mb-tab-preview").apply { isDaemon = true }
    }

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val previewDir: File
        get() = File(cacheRootDir, "tab_previews").apply { mkdirs() }

    fun put(tabId: String, rawBitmap: Bitmap, incognito: Boolean) {
        if (tabId.isBlank() || rawBitmap.width <= 0 || rawBitmap.height <= 0) return
        val thumb = downscalePreview(rawBitmap)
        memoryCache.put(tabId, thumb)
        if (!incognito) {
            scheduleDiskWrite(tabId, thumb)
        } else {
            runDiskTask { previewFile(tabId).delete() }
        }
        _revision.value += 1
    }

    fun get(tabId: String, incognito: Boolean): Bitmap? {
        if (tabId.isBlank()) return null
        val cached = memoryCache.get(tabId)?.takeUnless { it.isRecycled }
        val result = when {
            cached != null -> cached
            incognito -> null
            else -> {
                val file = previewFile(tabId)
                if (file.isFile) {
                    runCatching { BitmapFactory.decodeFile(file.absolutePath) }
                        .getOrNull()
                        ?.also { memoryCache.put(tabId, it) }
                } else null
            }
        }
        return result
    }

    fun evict(tabId: String) {
        if (tabId.isBlank()) return
        memoryCache.remove(tabId)
        previewFile(tabId).delete()
        _revision.value += 1
    }

    fun clearIncognito(incognitoTabIds: Collection<String>) {
        incognitoTabIds.forEach { id ->
            memoryCache.remove(id)
            previewFile(id).delete()
        }
        _revision.value += 1
    }

    internal fun flushDiskWritesForTest() {
        runCatching { diskExecutor.submit {}.get() }
    }

    private fun scheduleDiskWrite(tabId: String, bitmap: Bitmap) {
        runDiskTask { writeDiskPreview(tabId, bitmap) }
    }

    private fun runDiskTask(task: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { diskExecutor.execute(task) }
        } else {
            task()
        }
    }

    private fun downscalePreview(src: Bitmap): Bitmap {
        val targetW = src.width.coerceAtMost(TARGET_PREVIEW_WIDTH_PX)
        val scale = targetW.toFloat() / src.width.toFloat()
        val targetH = (src.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (src.width == targetW && src.height == targetH) {
            src
        } else {
            Bitmap.createScaledBitmap(src, targetW, targetH, true)
        }
        val rgb565 = scaled.copy(Bitmap.Config.RGB_565, false) ?: scaled
        if (scaled !== src && scaled !== rgb565) scaled.recycle()
        return rgb565
    }

    private fun previewFile(tabId: String): File {
        val safeId = tabId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(previewDir, "$safeId.jpg")
    }

    private fun writeDiskPreview(tabId: String, bitmap: Bitmap) {
        val target = previewFile(tabId)
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        val ok = runCatching {
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.fd.sync()
            }
            tmp.renameTo(target)
        }.getOrDefault(false)
        if (!ok) tmp.delete()
    }
}
