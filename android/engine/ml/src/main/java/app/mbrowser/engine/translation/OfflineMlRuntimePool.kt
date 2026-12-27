package app.mbrowser.engine.translation

import ai.onnxruntime.OrtSession
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.engine.agent.OfflineAgentNative
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class MangaOcrBundle(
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
object OfflineMlRuntimePool {
    private val mutex = Mutex()
    private val activeDirLock = Any()
    private val activeDirCounts = mutableMapOf<String, Int>()

    private var comicDetectorKey: String? = null
    private var comicDetectorDir: File? = null
    private var comicDetectorSession: OrtSession? = null

    private var mangaOcrKey: String? = null
    private var mangaOcrDir: File? = null
    private var mangaOcrBundle: MangaOcrBundle? = null

    private var translatorKey: String? = null
    private var translatorInstance: ModelTranslator? = null

    private var lamaKey: String? = null
    private var lamaDir: File? = null
    private var lamaSession: OrtSession? = null

    private var miganKey: String? = null
    private var miganDir: File? = null
    private var miganSession: OrtSession? = null

    @Volatile
    private var slmKey: String? = null
    @Volatile
    private var slmDir: File? = null
    @Volatile
    private var slmFile: File? = null
    @Volatile
    private var slmHandle: Long = 0L

    val activeLocalLlmPath: String?
        get() = slmKey?.substringBefore('|')

    private fun canonicalDirPath(dir: File): String =
        runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)

    private fun markDirActive(dir: File?) {
        if (dir == null) return
        val path = canonicalDirPath(dir)
        synchronized(activeDirLock) {
            activeDirCounts[path] = (activeDirCounts[path] ?: 0) + 1
        }
    }

    private fun markDirInactive(dir: File?) {
        if (dir == null) return
        val path = canonicalDirPath(dir)
        synchronized(activeDirLock) {
            val count = activeDirCounts[path] ?: return
            if (count <= 1) activeDirCounts.remove(path) else activeDirCounts[path] = count - 1
        }
    }

    fun isDirectoryInUse(directory: File): Boolean {
        val target = canonicalDirPath(directory)
        val prefix = target + File.separator
        return synchronized(activeDirLock) {
            activeDirCounts.keys.any { active -> active == target || active.startsWith(prefix) }
        }
    }

    fun isFileInUse(file: File): Boolean {
        val target = canonicalDirPath(file)
        val activeFile = slmFile?.let(::canonicalDirPath)
        return activeFile == target
    }

    private fun closeComicDetector() {
        comicDetectorKey = null
        runCatching { comicDetectorSession?.close() }
        comicDetectorSession = null
        markDirInactive(comicDetectorDir)
        comicDetectorDir = null
    }

    private fun closeMangaOcr() {
        mangaOcrKey = null
        mangaOcrBundle?.let { bundle ->
            runCatching { bundle.encoder.close() }
            runCatching { bundle.decoder.close() }
        }
        mangaOcrBundle = null
        markDirInactive(mangaOcrDir)
        mangaOcrDir = null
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
        markDirInactive(lamaDir)
        lamaDir = null
    }

    private fun closeMigan() {
        miganKey = null
        runCatching { miganSession?.close() }
        miganSession = null
        markDirInactive(miganDir)
        miganDir = null
    }

    private fun closeSlm() {
        slmKey = null
        if (slmHandle != 0L) {
            runCatching { OfflineAgentNative.close(slmHandle) }
            slmHandle = 0L
        }
        markDirInactive(slmDir)
        slmDir = null
        slmFile = null
    }

    suspend fun clearLocalSlm() {
        mutex.withLock {
            closeSlm()
        }
    }

    private fun closeAllLocked() {
        closeComicDetector()
        closeMangaOcr()
        closeTranslator()
        closeLama()
        closeMigan()
        closeSlm()
    }

    suspend fun <T> withComicDetector(directory: File, block: suspend (OrtSession) -> T): T =
        mutex.withLock {
            closeTranslator()
            closeLama()
            closeMigan()
            closeSlm()
            val key = directory.absolutePath
            val modelFile = File(directory, "detector-v4-s_int8.onnx").takeIf(File::isFile)
                ?: File(directory, "detector.onnx")
            val session = if (comicDetectorKey == key && comicDetectorSession != null) {
                comicDetectorSession!!
            } else {
                closeComicDetector()
                ortSession(modelFile).also {
                    comicDetectorKey = key
                    comicDetectorDir = directory
                    markDirActive(directory)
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
            closeMigan()
            closeSlm()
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
                var decoder: OrtSession? = null
                try {
                    decoder = ortSession(File(directory, "decoder_model.onnx"))
                } finally {
                    if (decoder == null) runCatching { encoder.close() }
                }
                MangaOcrBundle(encoder, decoder, vocab, start, end).also {
                    mangaOcrKey = key
                    mangaOcrDir = directory
                    markDirActive(directory)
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
        closeMigan()
        closeSlm()
        val targetBase = target.substringBefore('-').lowercase(Locale.ROOT)
        val revision = store.packages.firstOrNull {
            when (kind) {
                TranslationEngineKind.NLLB -> it.runtime == "nllb"
                TranslationEngineKind.MARIAN -> it.runtime in setOf("tflite", "marian") &&
                    it.id == preferredId.trim() && it.target == targetBase
                else -> false
            }
        }?.revision.orEmpty()
        val key = "${kind.name}|${preferredId.trim()}|$targetBase|$revision"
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
            closeMigan()
            closeSlm()
            val key = directory.absolutePath
            val session = if (lamaKey == key && lamaSession != null) {
                lamaSession!!
            } else {
                closeLama()
                ortSession(File(directory, "lama_fp32.onnx")).also {
                    lamaKey = key
                    lamaDir = directory
                    markDirActive(directory)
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

    suspend fun <T> withMigan(directory: File, block: suspend (OrtSession) -> T): T =
        mutex.withLock {
            closeComicDetector()
            closeMangaOcr()
            closeTranslator()
            closeLama()
            closeSlm()
            val key = directory.absolutePath
            val file = File(directory, "migan_pipeline_v2.onnx").takeIf(File::isFile)
                ?: error(mlStr(R.string.ml_pool_missing_migan, "Missing migan_pipeline_v2.onnx in %1\$s", directory.name))
            val session = if (miganKey == key && miganSession != null) {
                miganSession!!
            } else {
                closeMigan()
                ortSession(file).also {
                    miganKey = key
                    miganDir = directory
                    markDirActive(directory)
                    miganSession = it
                }
            }
            try {
                block(session)
            } catch (oom: OutOfMemoryError) {
                closeAllLocked()
                throw oom
            }
        }

    suspend fun clearLocalSlmMemory() {
        mutex.withLock {
            if (slmHandle != 0L) {
                runCatching { OfflineAgentNative.clearMemory(slmHandle) }
            }
        }
    }

    suspend fun <T> withLocalSlm(
        modelFile: File,
        cancellation: OfflineAgentNative.Cancellation,
        config: LocalLlmConfig = LocalLlmConfig(),
        block: suspend (Long) -> T,
    ): T = mutex.withLock {
        closeComicDetector()
        closeMangaOcr()
        closeTranslator()
        closeLama()
        closeMigan()
        val threads = if (config.threads > 0) {
            config.threads.coerceIn(1, MAX_SLM_THREADS)
        } else {
            Runtime.getRuntime().availableProcessors().coerceIn(DEFAULT_MIN_THREADS, DEFAULT_MAX_THREADS)
        }
        val key = "${modelFile.absolutePath}|${modelFile.lastModified()}|${config.ctxSize}|$threads|${config.kvQuantized}"
        val handle = if (slmKey == key && slmHandle != 0L) {
            slmHandle
        } else {
            closeSlm()
            val opened = OfflineAgentNative.openEx(
                path = modelFile.absolutePath,
                intParams = intArrayOf(threads, config.ctxSize, SLM_BATCH_SIZE),
                kvQuantized = config.kvQuantized,
                cancellation = cancellation,
            )
            if (opened == 0L && !cancellation.active()) {
                throw CancellationException("Local model load cancelled")
            }
            check(opened != 0L) {
                mlStr(R.string.ml_pool_slm_start_err, "Failed to start local model %1\$s", modelFile.name)
            }
            slmKey = key
            slmDir = modelFile.parentFile
            slmFile = modelFile
            markDirActive(slmDir)
            slmHandle = opened
            opened
        }
        try {
            block(handle)
        } catch (oom: OutOfMemoryError) {
            closeAllLocked()
            throw oom
        }
    }

    private const val MAX_SLM_THREADS = 16
    private const val DEFAULT_MIN_THREADS = 2
    private const val DEFAULT_MAX_THREADS = 4
    private const val SLM_BATCH_SIZE = 512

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
