package app.mbrowser.engine

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import app.mbrowser.R
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.lang.ref.WeakReference

private const val COPY_BUFFER_BYTES = 16_384
private const val MAX_PRINT_PDF_BYTES = 128L * 1024L * 1024L

/**
 * Handles [GeckoSession.PrintDelegate] printing via Android [PrintManager]
 * and saving rendered web pages / PDFs to local files.
 */
internal class GeckoPrintBridge(
    private val context: Context,
    private val activityProvider: () -> Activity?,
) {
    fun buildDelegate(jobTitleProvider: () -> String): GeckoSession.PrintDelegate =
        object : GeckoSession.PrintDelegate {
            override fun onPrint(session: GeckoSession) {
                session.saveAsPdf().accept(
                    { stream ->
                        if (stream != null) {
                            printInputStream(stream, jobTitleProvider())
                        }
                    },
                    {},
                )
            }

            override fun onPrint(pdfStream: InputStream) {
                printInputStream(pdfStream, jobTitleProvider())
            }

            override fun onPrintWithStatus(pdfStream: InputStream): GeckoResult<Boolean> {
                val ok = printInputStream(pdfStream, jobTitleProvider())
                return GeckoResult.fromValue(ok)
            }
        }

    fun printInputStream(pdfStream: InputStream, rawTitle: String): Boolean {
        val activity = activityProvider() ?: run {
            runCatching { pdfStream.close() }
            return false
        }
        val printDir = File(context.cacheDir, "print").apply { mkdirs() }
        val tempPdf = File.createTempFile("mb_print_", ".pdf", printDir)
        val copied = runCatching {
            pdfStream.use { input ->
                FileOutputStream(tempPdf).use { out ->
                    copyBounded(input, out, MAX_PRINT_PDF_BYTES)
                }
            }
        }.isSuccess
        if (!copied || !tempPdf.isFile || tempPdf.length() <= 0L) {
            tempPdf.delete()
            return false
        }
        val manager = activity.getSystemService(PrintManager::class.java) ?: run {
            tempPdf.delete()
            return false
        }
        val jobName = sanitizePrintJobName(rawTitle)
        manager.print(jobName, PdfFilePrintDocumentAdapter(tempPdf, jobName), null)
        return true
    }

    fun saveSessionPdfToFile(
        session: GeckoSession,
        targetFile: File,
        onComplete: (Result<File>) -> Unit,
    ) {
        session.saveAsPdf().accept(
            { stream ->
                if (stream == null) {
                    onComplete(
                        Result.failure(
                            IllegalStateException(
                                appStr(R.string.print_no_pdf_stream, "Engine did not return a PDF stream"),
                            ),
                        ),
                    )
                    return@accept
                }
                val result = runCatching {
                    targetFile.parentFile?.mkdirs()
                    stream.use { input ->
                        FileOutputStream(targetFile).use { out ->
                            val bytes = copyBounded(input, out, MAX_PRINT_PDF_BYTES)
                            check(bytes > 0L) {
                                appStr(R.string.print_empty_pdf_file, "Created PDF file is empty")
                            }
                            out.fd.sync()
                        }
                    }
                    targetFile
                }
                if (result.isFailure) targetFile.delete()
                onComplete(result)
            },
            { error ->
                onComplete(
                    Result.failure(
                        error ?: IllegalStateException(
                            appStr(R.string.print_save_pdf_error, "Error saving PDF"),
                        ),
                    ),
                )
            },
        )
    }

    private fun copyBounded(input: InputStream, out: FileOutputStream, maxBytes: Long): Long {
        val buf = ByteArray(COPY_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            check(total <= maxBytes) {
                appStr(R.string.print_pdf_too_large, "PDF exceeds maximum allowed size")
            }
            out.write(buf, 0, read)
        }
        out.flush()
        return total
    }

    private fun sanitizePrintJobName(raw: String): String {
        val clean = raw.trim().replace(Regex("""[\\/:*?"<>|\p{Cntrl}]+"""), " ").take(64).trim()
        return if (clean.isNotEmpty()) {
            "$clean — MBrowser"
        } else {
            appStr(R.string.print_default_job_name, "MBrowser Page")
        }
    }
}

private class PdfFilePrintDocumentAdapter(
    private val tempPdf: File,
    private val documentName: String,
) : PrintDocumentAdapter() {
    private val fileRef = WeakReference(tempPdf)

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder("$documentName.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .build()
        callback.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        val file = fileRef.get()
        if (file == null || !file.isFile) {
            callback.onWriteFailed(
                appStr(R.string.print_temp_pdf_unavailable, "Temporary PDF for printing is unavailable"),
            )
            return
        }
        runCatching {
            FileInputStream(file).use { input ->
                FileOutputStream(destination.fileDescriptor).use { out ->
                    val buf = ByteArray(COPY_BUFFER_BYTES)
                    while (cancellationSignal?.isCanceled != true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
        }.onSuccess {
            if (cancellationSignal?.isCanceled == true) {
                callback.onWriteCancelled()
            } else {
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            }
        }.onFailure { err ->
            callback.onWriteFailed(
                err.message ?: appStr(R.string.print_write_job_error, "Error writing print job"),
            )
        }
    }

    override fun onFinish() {
        tempPdf.delete()
    }
}
