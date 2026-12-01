package app.mbrowser.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.LruCache
import androidx.core.content.getSystemService
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

class PdfPasswordRequiredException(
    val wrongPassword: Boolean = false,
) : Exception(if (wrongPassword) "Неверный пароль PDF" else "PDF защищён паролем")

internal class PdfViewerSession(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    val pageAspectRatios: List<Float>,
    val activeFile: File?,
    val effectivePassword: String?,
    private val decryptionTempFile: File?,
) : Closeable {
    val pageCount: Int = renderer.pageCount

    private val renderMutex = Mutex()
    private val bitmapCache = object : LruCache<String, Bitmap>(28 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    fun getCachedPage(index: Int, targetWidthPx: Int): Bitmap? =
        bitmapCache.get("$index@$targetWidthPx")

    suspend fun renderPage(index: Int, targetWidthPx: Int = 1440, cache: Boolean = true): Bitmap = withContext(Dispatchers.IO) {
        check(index in 0 until pageCount) { "Некорректная страница PDF: $index" }
        val key = "$index@$targetWidthPx"
        if (cache) bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }

        renderMutex.withLock {
            if (cache) bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withLock it }
            renderer.openPage(index).use { page ->
                val aspect = page.width.toFloat() / page.height.coerceAtLeast(1)
                val maxWidth = targetWidthPx.coerceIn(160, 2800)
                val maxHeight = (maxWidth / aspect).roundToInt().coerceIn(160, 3800)
                val finalW: Int
                val finalH: Int
                if (maxHeight > 3200) {
                    val scale = 3200f / maxHeight
                    finalW = (maxWidth * scale).roundToInt().coerceAtLeast(120)
                    finalH = 3200
                } else {
                    finalW = maxWidth
                    finalH = maxHeight
                }
                val bmp = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                if (cache) bitmapCache.put(key, bmp)
                bmp
            }
        }
    }

    suspend fun renderThumbnail(index: Int, widthPx: Int = 220): Bitmap =
        renderPage(index, targetWidthPx = widthPx)

    override fun close() {
        bitmapCache.evictAll()
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        runCatching { decryptionTempFile?.delete() }
    }
}

internal suspend fun openPdfViewer(
    context: Context,
    source: LocalDocumentSource,
    password: String? = null,
): PdfViewerSession = withContext(Dispatchers.IO) {
    val existingFile = source.path?.let(::File)?.takeIf { it.isFile }
    if (existingFile != null && password == null) {
        try {
            return@withContext createSessionFromFile(existingFile, null, null)
        } catch (sec: SecurityException) {
            throw PdfPasswordRequiredException(wrongPassword = false)
        }
    }

    val rawBytes: ByteArray? = when {
        existingFile != null -> existingFile.readBytes()
        source.bytes != null -> source.bytes
        source.uri != null -> context.contentResolver.openInputStream(source.uri)?.use { it.readBytes() }
        else -> null
    }
    checkNotNull(rawBytes) { "Не удалось открыть PDF" }
    check(rawBytes.isNotEmpty()) { "PDF-файл пуст" }

    // If password supplied (or small/URI-backed encrypted check), decrypt via PDFBox if needed
    if (password != null || existingFile == null) {
        if (password != null) {
            PDFBoxResourceLoader.init(context.applicationContext)
            val tmpDecrypted = File(context.cacheDir, "pdf_dec_${UUID.randomUUID()}.pdf")
            try {
                PDDocument.load(rawBytes, password).use { doc ->
                    if (doc.isEncrypted) {
                        doc.setAllSecurityToBeRemoved(true)
                    }
                    doc.save(tmpDecrypted)
                }
                return@withContext createSessionFromFile(tmpDecrypted, password, tmpDecrypted)
            } catch (_: InvalidPasswordException) {
                tmpDecrypted.delete()
                throw PdfPasswordRequiredException(wrongPassword = true)
            } catch (e: Throwable) {
                tmpDecrypted.delete()
                throw e
            }
        }
    }

    val pfd = if (existingFile != null) {
        ParcelFileDescriptor.open(existingFile, ParcelFileDescriptor.MODE_READ_ONLY)
    } else {
        openInMemoryPdfDescriptor(context, rawBytes)
    }
    try {
        val renderer = PdfRenderer(pfd)
        val ratios = readPageAspectRatios(renderer)
        PdfViewerSession(pfd, renderer, ratios, existingFile, null, null)
    } catch (_: SecurityException) {
        runCatching { pfd.close() }
        throw PdfPasswordRequiredException(wrongPassword = false)
    } catch (e: Throwable) {
        runCatching { pfd.close() }
        throw e
    }
}

private fun createSessionFromFile(
    file: File,
    effectivePassword: String?,
    decryptionTempFile: File?,
): PdfViewerSession {
    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    return try {
        val renderer = PdfRenderer(pfd)
        val ratios = readPageAspectRatios(renderer)
        PdfViewerSession(pfd, renderer, ratios, file, effectivePassword, decryptionTempFile)
    } catch (sec: SecurityException) {
        runCatching { pfd.close() }
        throw PdfPasswordRequiredException(wrongPassword = effectivePassword != null)
    } catch (e: Throwable) {
        runCatching { pfd.close() }
        throw e
    }
}

private fun readPageAspectRatios(renderer: PdfRenderer): List<Float> {
    val count = renderer.pageCount
    val ratios = ArrayList<Float>(count)
    for (i in 0 until count) {
        renderer.openPage(i).use { page ->
            val r = (page.width.toFloat() / page.height.coerceAtLeast(1)).coerceIn(0.25f, 4.0f)
            ratios += r
        }
    }
    return ratios
}

private fun openInMemoryPdfDescriptor(context: Context, bytes: ByteArray): ParcelFileDescriptor {
    val storage = checkNotNull(context.getSystemService<StorageManager>()) { "StorageManager unavailable" }
    return storage.openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY,
        object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = bytes.size.toLong()
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                if (offset < 0 || offset >= bytes.size) return 0
                val n = min(size, bytes.size - offset.toInt())
                bytes.copyInto(data, 0, offset.toInt(), offset.toInt() + n)
                return n
            }
            override fun onRelease() {}
        },
        android.os.Handler(android.os.Looper.getMainLooper()),
    ) ?: throw ErrnoException("openProxyFileDescriptor", OsConstants.EIO)
}
