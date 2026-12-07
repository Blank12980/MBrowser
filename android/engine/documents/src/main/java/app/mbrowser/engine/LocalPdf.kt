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

private const val MAX_RENDER_HEIGHT_PX = 3200
private const val MIN_RENDER_DIM_PX = 120
private const val MIN_BOUND_WIDTH_PX = 160
private const val MAX_BOUND_WIDTH_PX = 2800
private const val MAX_BOUND_HEIGHT_PX = 3800

class PdfPasswordRequiredException(
    val wrongPassword: Boolean = false,
    cause: Throwable? = null,
) : Exception(if (wrongPassword) "Неверный пароль PDF" else "PDF защищён паролем", cause)

class PdfViewerSession(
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
                if (maxHeight > MAX_RENDER_HEIGHT_PX) {
                    val scale = MAX_RENDER_HEIGHT_PX.toFloat() / maxHeight
                    finalW = (maxWidth * scale).roundToInt().coerceAtLeast(MIN_RENDER_DIM_PX)
                    finalH = MAX_RENDER_HEIGHT_PX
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

suspend fun openPdfViewer(
    context: Context,
    source: LocalDocumentSource,
    password: String? = null,
): PdfViewerSession = withContext(Dispatchers.IO) {
    val existingFile = source.path?.let(::File)?.takeIf { it.isFile }
    if (existingFile != null && password == null) {
        try {
            return@withContext createSessionFromFile(existingFile, null, null)
        } catch (sec: SecurityException) {
            throw PdfPasswordRequiredException(wrongPassword = false, cause = sec)
        }
    }

    val rawBytes = readPdfRawBytes(context, source, existingFile)
    if (password != null) {
        return@withContext openEncryptedPdfSession(context, rawBytes, password)
    }

    val pfd = if (existingFile != null) {
        ParcelFileDescriptor.open(existingFile, ParcelFileDescriptor.MODE_READ_ONLY)
    } else {
        openInMemoryPdfDescriptor(context, rawBytes)
    }
    openDescriptorSession(pfd, existingFile, effectivePassword = null, decryptionTempFile = null)
}

private fun readPdfRawBytes(
    context: Context,
    source: LocalDocumentSource,
    existingFile: File?,
): ByteArray {
    val rawBytes: ByteArray? = when {
        existingFile != null -> existingFile.readBytes()
        source.bytes != null -> source.bytes
        source.uri != null -> context.contentResolver.openInputStream(source.uri)?.use { it.readBytes() }
        else -> null
    }
    checkNotNull(rawBytes) { "Не удалось открыть PDF" }
    check(rawBytes.isNotEmpty()) { "PDF-файл пуст" }
    return rawBytes
}

private fun openEncryptedPdfSession(
    context: Context,
    rawBytes: ByteArray,
    password: String,
): PdfViewerSession {
    PDFBoxResourceLoader.init(context.applicationContext)
    val tmpDecrypted = File(context.cacheDir, "pdf_dec_${UUID.randomUUID()}.pdf")
    var session: PdfViewerSession? = null
    try {
        PDDocument.load(rawBytes, password).use { doc ->
            if (doc.isEncrypted) {
                doc.setAllSecurityToBeRemoved(true)
            }
            doc.save(tmpDecrypted)
        }
        session = createSessionFromFile(tmpDecrypted, password, tmpDecrypted)
        return session
    } catch (invalid: InvalidPasswordException) {
        throw PdfPasswordRequiredException(wrongPassword = true, cause = invalid)
    } finally {
        if (session == null) tmpDecrypted.delete()
    }
}

private fun createSessionFromFile(
    file: File,
    effectivePassword: String?,
    decryptionTempFile: File?,
): PdfViewerSession {
    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    return openDescriptorSession(pfd, file, effectivePassword, decryptionTempFile)
}

private fun openDescriptorSession(
    pfd: ParcelFileDescriptor,
    activeFile: File?,
    effectivePassword: String?,
    decryptionTempFile: File?,
): PdfViewerSession {
    var session: PdfViewerSession? = null
    try {
        val renderer = PdfRenderer(pfd)
        val ratios = readPageAspectRatios(renderer)
        session = PdfViewerSession(pfd, renderer, ratios, activeFile, effectivePassword, decryptionTempFile)
        return session
    } catch (sec: SecurityException) {
        throw PdfPasswordRequiredException(wrongPassword = effectivePassword != null, cause = sec)
    } finally {
        if (session == null) runCatching { pfd.close() }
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
