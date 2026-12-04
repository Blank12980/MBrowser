package app.mbrowser.engine.translation

import ai.onnxruntime.OrtSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File

internal data class MangaOcrBundle(
    val encoder: OrtSession,
    val decoder: OrtSession,
    val vocab: List<String>,
    val start: Int,
    val end: Int,
)

/**
 * Coordinates heavy on-device ML runtimes behind a single coroutine Mutex and slot-based cache.
 *
 * Within a translation stage (e.g. comic-detect + OCR across tiles/images, MT batches, or LaMa retouching
 * across bubbles/images), already-opened sessions are reused instead of reloaded from disk per tile/image.
 * When transitioning to a different heavy stage (or under memory pressure), unrelated heavy slots are
 * closed so peak native RSS remains bounded to one stage (~200–520 MB rather than 1.3+ GB).
 */
internal object OfflineMlRuntimePool {
    private val mutex = Mutex()

    private var comicDetectorKey: String? = null
    private var comicDetectorSession: OrtSession? = null

    private var mangaOcrKey: String? = null
    private var mangaOcrBundle: MangaOcrBundle? = null

    private var translatorKey: String? = null
    private var translatorInstance: ModelTranslator? = null

    private var lamaKey: String? = null
    private var lamaSession: OrtSession? = null

    private fun closeComicDetector() {
        comicDetectorKey = null
        runCatching { comicDetectorSession?.close() }
        comicDetectorSession = null
    }

    private fun closeMangaOcr() {
        mangaOcrKey = null
        mangaOcrBundle?.let { bundle ->
            runCatching { bundle.encoder.close() }
            runCatching { bundle.decoder.close() }
        }
        mangaOcrBundle = null
    }

    private fun closeTranslator() {
        translatorKey = null
        runCatching { translatorInstance?.close() }
        translatorInstance = null
    }

    private fun closeLama() {
        lamaKey = null
        runCatching { lamaSession?.close() }
        lamaSession = null
    }

    private fun closeAllLocked() {
        closeComicDetector()
        closeMangaOcr()
        closeTranslator()
        closeLama()
    }

    suspend fun <T> withComicDetector(directory: File, block: suspend (OrtSession) -> T): T =
        mutex.withLock {
            closeTranslator()
            closeLama()
            val key = directory.absolutePath
            val session = if (comicDetectorKey == key && comicDetectorSession != null) {
                comicDetectorSession!!
            } else {
                closeComicDetector()
                ortSession(File(directory, "detector.onnx")).also {
                    comicDetectorKey = key
                    comicDetectorSession = it
                }
            }
            try {
                block(session)
            } catch (oom: OutOfMemoryError) {
                closeAllLocked()
                throw oom
            }
        }

    suspend fun <T> withMangaOcr(directory: File, block: suspend (MangaOcrBundle) -> T): T =
        mutex.withLock {
            closeTranslator()
            closeLama()
            val key = directory.absolutePath
            val bundle = if (mangaOcrKey == key && mangaOcrBundle != null) {
                mangaOcrBundle!!
            } else {
                closeMangaOcr()
                val config = JSONObject(File(directory, "generation_config.json").readText())
                val vocab = File(directory, "vocab.txt").readLines()
                val end = config.getInt("eos_token_id")
                val start = config.getInt("decoder_start_token_id")
                val encoder = ortSession(File(directory, "encoder_model.onnx"))
                val decoder = try {
                    ortSession(File(directory, "decoder_model.onnx"))
                } catch (t: Throwable) {
                    runCatching { encoder.close() }
                    throw t
                }
                MangaOcrBundle(encoder, decoder, vocab, start, end).also {
                    mangaOcrKey = key
                    mangaOcrBundle = it
                }
            }
            try {
                block(bundle)
            } catch (oom: OutOfMemoryError) {
                closeAllLocked()
                throw oom
            }
        }

    suspend fun <T> withTranslator(
        store: TranslationModelStore,
        kind: TranslationEngineKind,
        preferredId: String,
        target: String,
        block: suspend (ModelTranslator) -> T,
    ): T = mutex.withLock {
        closeComicDetector()
        closeMangaOcr()
        closeLama()
        val key = "${kind.name}|${preferredId.trim()}|${target.substringBefore('-').lowercase()}"
        val translator = if (translatorKey == key && translatorInstance != null) {
            translatorInstance!!
        } else {
            closeTranslator()
            store.installedTranslator(kind, preferredId, target).also {
                translatorKey = key
                translatorInstance = it
            }
        }
        try {
            block(translator)
        } catch (oom: OutOfMemoryError) {
            closeAllLocked()
            throw oom
        }
    }

    suspend fun <T> withLama(directory: File, block: suspend (OrtSession) -> T): T =
        mutex.withLock {
            closeComicDetector()
            closeMangaOcr()
            closeTranslator()
            val key = directory.absolutePath
            val session = if (lamaKey == key && lamaSession != null) {
                lamaSession!!
            } else {
                closeLama()
                ortSession(File(directory, "lama_fp32.onnx")).also {
                    lamaKey = key
                    lamaSession = it
                }
            }
            try {
                block(session)
            } catch (oom: OutOfMemoryError) {
                closeAllLocked()
                throw oom
            }
        }

    suspend fun evictAll() {
        mutex.withLock { closeAllLocked() }
    }

    fun tryEvictIdle() {
        if (mutex.tryLock()) {
            try {
                closeAllLocked()
            } finally {
                mutex.unlock()
            }
        }
    }

    suspend fun evictHeavyOnMemoryPressure() {
        mutex.withLock { closeAllLocked() }
    }
}
