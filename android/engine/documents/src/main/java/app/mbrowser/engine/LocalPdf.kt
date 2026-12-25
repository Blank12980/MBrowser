package app.mbrowser.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.util.LruCache
import androidx.core.content.getSystemService
import app.mbrowser.engine.documents.R
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.AbstractList
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_RENDER_HEIGHT_PX = 3200
private const val MIN_RENDER_DIM_PX = 120
private const val MIN_BOUND_WIDTH_PX = 160
private const val MAX_BOUND_WIDTH_PX = 2800
private const val MAX_BOUND_HEIGHT_PX = 3800
private const val DEFAULT_PAGE_ASPECT_RATIO = 0.707f
private const val MIN_PAGE_ASPECT_RATIO = 0.25f
private const val MAX_PAGE_ASPECT_RATIO = 4.0f
private const val MAX_PDF_FILE_BYTES = 150L * 1024L * 1024L
private const val PDF_COPY_BUF_BYTES = 32 * 1024

class PdfPasswordRequiredException(
    val wrongPassword: Boolean = false,
    cause: Throwable? = null,
) : Exception(
    if (wrongPassword) {
        docStr(R.string.doc_pdf_wrong_pw, "Wrong PDF password")
    } else {
        docStr(R.string.doc_pdf_protected, "PDF is password-protected")
    },
    cause,
)

class PdfViewerSession(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val aspectRatioCache: ConcurrentHashMap<Int, Float>,
    private val defaultAspectRatio: Float,
    val activeFile: File?,
    val effectivePassword: String?,
    private val decryptionTempFile: File?,
    private val tempFilesToDelete: List<File> = emptyList(),
) : Closeable {
    val pageCount: Int = renderer.pageCount

    val pageAspectRatios: List<Float> = object : AbstractList<Float>() {
        override val size: Int get() = pageCount
        override fun get(index: Int): Float = aspectRatioCache[index] ?: defaultAspectRatio
    }

    private val renderMutex = Mutex()
    private val textSessionMutex = Mutex()
    private val lifecycleLock = Any()
    private var inFlightRenders = 0
    private var pendingClose = false
    private var closed = false
    private var cachedTextSession: PdfTextSession? = null
    private val bitmapCache = object : LruCache<String, Bitmap>(28 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    fun getCachedPage(index: Int, targetWidthPx: Int): Bitmap? =
        bitmapCache.get("$index@$targetWidthPx")

    suspend fun getOrOpenTextSession(
        context: Context,
        source: LocalDocumentSource,
    ): PdfTextSession = textSessionMutex.withLock {
        cachedTextSession?.let { return@withLock it }
        val file = activeFile?.takeIf { it.isFile }
        val opened = if (file != null) {
            val pw = if (decryptionTempFile != null) null else effectivePassword
            PdfTextExtractor.openSessionFromFile(context, file, pw)
        } else {
            PdfTextExtractor.openSession(context, source, effectivePassword)
        }
        cachedTextSession = opened
        opened
    }

    suspend fun renderPage(index: Int, targetWidthPx: Int = 1440, cache: Boolean = true): Bitmap = withContext(Dispatchers.IO) {
        check(index in 0 until pageCount) {
            docStr(R.string.doc_pdf_bad_page, "Invalid PDF page: %1\$d", index)
        }
        val key = "$index@$targetWidthPx"
        if (cache) bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }

        val acquired = synchronized(lifecycleLock) {
            if (closed || pendingClose) {
                false
            } else {
                inFlightRenders++
                true
            }
        }
        check(acquired) { docStr(R.string.doc_pdf_open_failed, "PDF session is closed") }
        try {
            renderMutex.withLock {
                if (cache) bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withLock it }
                renderer.openPage(index).use { page ->
                    val aspect = page.width.toFloat() / page.height.coerceAtLeast(1)
                    aspectRatioCache.putIfAbsent(index, aspect.coerceIn(MIN_PAGE_ASPECT_RATIO, MAX_PAGE_ASPECT_RATIO))
                    val maxWidth = targetWidthPx.coerceIn(MIN_BOUND_WIDTH_PX, MAX_BOUND_WIDTH_PX)
                    val maxHeight = (maxWidth / aspect).roundToInt().coerceIn(MIN_BOUND_WIDTH_PX, MAX_BOUND_HEIGHT_PX)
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
        } finally {
            synchronized(lifecycleLock) {
                inFlightRenders--
                if (pendingClose && inFlightRenders == 0) closeLocked()
            }
        }
    }

    suspend fun renderThumbnail(index: Int, widthPx: Int = 220): Bitmap =
        renderPage(index, targetWidthPx = widthPx)

    override fun close() {
        synchronized(lifecycleLock) {
            if (closed) return
            if (inFlightRenders > 0) {
                pendingClose = true
            } else {
                closeLocked()
            }
        }
    }

    private fun closeLocked() {
        if (closed) return
        closed = true
        pendingClose = false
        bitmapCache.evictAll()
        runCatching { cachedTextSession?.close() }
        cachedTextSession = null
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        runCatching { decryptionTempFile?.delete() }
        tempFilesToDelete.forEach { runCatching { it.delete() } }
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

    var streamedUriTempFile: File? = null
    val sessionFile: File? = when {
        existingFile != null -> existingFile
        source.bytes == null && source.uri != null -> {
            streamedUriTempFile = copyPdfUriToTempFile(context, source.uri)
            streamedUriTempFile
        }
        else -> null
    }
    val extraTempFiles = listOfNotNull(streamedUriTempFile)

    var opened: PdfViewerSession? = null
    try {
        opened = if (password != null) {
            openEncryptedPdfSession(context, sessionFile, source.bytes, password, extraTempFiles)
        } else if (sessionFile != null) {
            createSessionFromFile(sessionFile, null, null, extraTempFiles)
        } else {
            val rawBytes = source.bytes
            checkNotNull(rawBytes) { docStr(R.string.doc_pdf_open_failed, "Failed to open PDF") }
            check(rawBytes.isNotEmpty()) { docStr(R.string.doc_pdf_empty, "PDF file is empty") }
            val pfd = openInMemoryPdfDescriptor(context, rawBytes)
            openDescriptorSession(pfd, null, effectivePassword = null, decryptionTempFile = null, extraTempFiles)
        }
        opened
    } finally {
        if (opened == null) {
            runCatching { streamedUriTempFile?.delete() }
        }
    }
}

private fun copyPdfUriToTempFile(context: Context, uri: android.net.Uri): File {
    val tmp = File(context.cacheDir, "pdf_src_${UUID.randomUUID()}.pdf")
    val stream = context.contentResolver.openInputStream(uri)
        ?: error(docStr(R.string.doc_pdf_open_failed, "Failed to open PDF"))
    var copiedBytes = 0L
    var succeeded = false
    try {
        copiedBytes = stream.use { input -> copyBoundedPdfStream(input, tmp) }
        check(copiedBytes > 0L) { docStr(R.string.doc_pdf_empty, "PDF file is empty") }
        succeeded = true
        return tmp
    } finally {
        if (!succeeded) runCatching { tmp.delete() }
    }
}

private fun copyBoundedPdfStream(input: java.io.InputStream, dest: File): Long {
    var copiedBytes = 0L
    val buf = ByteArray(PDF_COPY_BUF_BYTES)
    dest.outputStream().use { out ->
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            copiedBytes += read
            if (copiedBytes > MAX_PDF_FILE_BYTES) {
                error(docStr(R.string.doc_pdf_too_large, "PDF exceeds 150 MB limit"))
            }
            out.write(buf, 0, read)
        }
    }
    return copiedBytes
}

private fun openEncryptedPdfSession(
    context: Context,
    sourceFile: File?,
    rawBytes: ByteArray?,
    password: String,
    extraTempFiles: List<File>,
): PdfViewerSession {
    PDFBoxResourceLoader.init(context.applicationContext)
    val tmpDecrypted = File(context.cacheDir, "pdf_dec_${UUID.randomUUID()}.pdf")
    var session: PdfViewerSession? = null
    try {
        val doc = when {
            sourceFile != null -> PDDocument.load(sourceFile, password)
            rawBytes != null -> PDDocument.load(rawBytes, password)
            else -> error(docStr(R.string.doc_pdf_open_failed, "Failed to open PDF"))
        }
        doc.use {
            if (it.isEncrypted) {
                it.setAllSecurityToBeRemoved(true)
            }
            it.save(tmpDecrypted)
        }
        session = createSessionFromFile(tmpDecrypted, password, tmpDecrypted, extraTempFiles)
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
    extraTempFiles: List<File> = emptyList(),
): PdfViewerSession {
    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    return openDescriptorSession(pfd, file, effectivePassword, decryptionTempFile, extraTempFiles)
}

private fun openDescriptorSession(
    pfd: ParcelFileDescriptor,
    activeFile: File?,
    effectivePassword: String?,
    decryptionTempFile: File?,
    extraTempFiles: List<File> = emptyList(),
): PdfViewerSession {
    var session: PdfViewerSession? = null
    try {
        val renderer = PdfRenderer(pfd)
        val ratios = ConcurrentHashMap<Int, Float>()
        var defaultAspect = DEFAULT_PAGE_ASPECT_RATIO
        if (renderer.pageCount > 0) {
            renderer.openPage(0).use { page ->
                val r = (page.width.toFloat() / page.height.coerceAtLeast(1))
                    .coerceIn(MIN_PAGE_ASPECT_RATIO, MAX_PAGE_ASPECT_RATIO)
                ratios[0] = r
                defaultAspect = r
            }
        }
        session = PdfViewerSession(
            pfd = pfd,
            renderer = renderer,
            aspectRatioCache = ratios,
            defaultAspectRatio = defaultAspect,
            activeFile = activeFile,
            effectivePassword = effectivePassword,
            decryptionTempFile = decryptionTempFile,
            tempFilesToDelete = extraTempFiles,
        )
        return session
    } catch (sec: SecurityException) {
        throw PdfPasswordRequiredException(wrongPassword = effectivePassword != null, cause = sec)
    } finally {
        if (session == null) runCatching { pfd.close() }
    }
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
    )
}
