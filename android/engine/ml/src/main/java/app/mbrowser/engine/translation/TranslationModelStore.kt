package app.mbrowser.engine.translation

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.annotation.StringRes
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.TransferRate
import app.mbrowser.engine.estimateTransferSeconds
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.net.Proxy
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

enum class ModelPackageCategory(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    TRANSLATION(R.string.ml_cat_translation, "Text translation"),
    OCR(R.string.ml_cat_ocr, "OCR recognition"),
    DETECTION(R.string.ml_cat_detection, "Detection & layout"),
    INPAINT(R.string.ml_cat_inpaint, "Background inpainting"),
    OFFLINE_AGENT(R.string.ml_cat_offline_agent, "Offline assistant"),
    LOCAL_LLM(R.string.ml_cat_local_llm, "Local LLMs"),
    SPEECH(R.string.ml_cat_speech, "Speech translation");

    val label: String
        get() = mlStr(labelRes, fallbackLabel)
}

enum class ModelTransferPhase(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    CONNECTING(R.string.ml_xfer_connecting, "Connecting…"),
    DOWNLOADING(R.string.ml_xfer_downloading, "Downloading"),
    EXTRACTING(R.string.ml_xfer_extracting, "Extracting archive"),
    VERIFYING(R.string.ml_xfer_verifying, "Verifying integrity…"),
    INSTALLING(R.string.ml_xfer_installing, "Installing…");

    val label: String
        get() = mlStr(labelRes, fallbackLabel)
}

data class ModelTransferProgress(
    val packageId: String,
    val label: String,
    val phase: ModelTransferPhase,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val currentFileName: String = "",
    val currentFileIndex: Int = 0,
    val totalFiles: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val isImport: Boolean = false,
    val indeterminate: Boolean = false,
    val startedAtMs: Long = System.currentTimeMillis(),
) {
    val fraction: Float?
        get() = when {
            indeterminate || totalBytes <= 0L -> null
            else -> (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    val percent: Int?
        get() = fraction?.let { (it * 100f).toInt().coerceIn(0, 100) }
}

private val langResByCode: Map<String, Pair<Int, String>> = mapOf(
    "ru" to (R.string.ml_lang_ru to "Russian"),
    "en" to (R.string.ml_lang_en to "English"),
    "fr" to (R.string.ml_lang_fr to "French"),
    "de" to (R.string.ml_lang_de to "German"),
    "it" to (R.string.ml_lang_it to "Italian"),
    "nl" to (R.string.ml_lang_nl to "Dutch"),
    "ko" to (R.string.ml_lang_ko to "Korean"),
    "ja" to (R.string.ml_lang_ja to "Japanese"),
    "zh" to (R.string.ml_lang_zh to "Chinese"),
    "ar" to (R.string.ml_lang_ar to "Arabic"),
    "ca" to (R.string.ml_lang_ca to "Catalan"),
    "es" to (R.string.ml_lang_es to "Spanish"),
    "el" to (R.string.ml_lang_el to "Greek"),
    "tr" to (R.string.ml_lang_tr to "Turkish"),
    "gl" to (R.string.ml_lang_gl to "Galician"),
    "eu" to (R.string.ml_lang_eu to "Basque"),
    "uk" to (R.string.ml_lang_uk to "Ukrainian"),
)

private fun readableLangName(code: String): String {
    val norm = code.trim().lowercase(Locale.ROOT)
    val mapped = langResByCode[norm]
    if (mapped != null) return mlStr(mapped.first, mapped.second)
    val displayLocale = AppLocaleManager.resolveEffectiveLocale()
    return Locale.forLanguageTag(norm)
        .getDisplayLanguage(displayLocale)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString() }
        .ifBlank { norm.uppercase(Locale.ROOT) }
}

@Serializable
data class TranslationModelFile(
    val name: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
)

@Serializable
data class TranslationModelPackage(
    val id: String,
    val runtime: String,
    val source: String = "",
    val target: String = "",
    val repository: String,
    val revision: String,
    @SerialName("license") val licenseId: String,
    val files: List<TranslationModelFile>,
    val archiveUrl: String? = null,
) {
    val category: ModelPackageCategory
        get() = when (runtime) {
            "speech" -> ModelPackageCategory.SPEECH
            "ocr" -> ModelPackageCategory.OCR
            "detector" -> ModelPackageCategory.DETECTION
            "inpaint" -> ModelPackageCategory.INPAINT
            "offline_agent" -> ModelPackageCategory.OFFLINE_AGENT
            "local_llm" -> ModelPackageCategory.LOCAL_LLM
            "slm_gguf" -> ModelPackageCategory.TRANSLATION
            else -> ModelPackageCategory.TRANSLATION
        }

    val label: String
        get() = when (runtime) {
            "tflite" -> "OPUS-MT Tiny · $source → $target"
            "marian" -> "MarianMT · $source → $target"
            "nllb" -> "NLLB-200 Distilled 600M"
            else -> displayTitle
        }

    val displayTitle: String
        get() = when (id) {
            "sts-sensevoice" -> "SenseVoice · INT8"
            "sts-dmitri" -> mlStr(R.string.ml_pack_dmitri, "Piper · Dmitri")
            "sts-irina" -> mlStr(R.string.ml_pack_irina, "Piper · Irina")
            "sts-silero" -> "Silero VAD · v5"
            "offline-agent-qwen35" -> "Qwen3.5-0.8B · Q4_K_M"
            "manga-ocr" -> mlStr(R.string.ml_pack_manga_ocr, "Manga OCR · Japanese")
            "comic-detector" -> mlStr(R.string.ml_pack_comic_det, "Comic & manga detector")
            "comic-detector-v4-int8" -> mlStr(R.string.ml_pack_comic_det_v4, "RT-DETRv4 INT8 detector (fast)")
            "paddle-v6-det" -> mlStr(R.string.ml_pack_paddle_det, "PaddleOCR v6 · Text detector")
            "paddle-v6-rec" -> mlStr(R.string.ml_pack_paddle_rec, "PaddleOCR v6 · Latin & general")
            "paddle-v6-tiny-rec" -> mlStr(R.string.ml_pack_paddle_tiny, "PP-OCRv6 Tiny · Fast Crop OCR")
            "paddle-v5-ko" -> mlStr(R.string.ml_pack_paddle_ko, "PaddleOCR v5 · Korean")
            "paddle-v5-cyrillic" -> mlStr(R.string.ml_pack_paddle_cyr, "PaddleOCR v5 · Cyrillic")
            "lama" -> mlStr(R.string.ml_pack_lama, "LaMa · Background inpainting")
            "migan" -> mlStr(R.string.ml_pack_migan, "MI-GAN · Fast neural cleanup")
            "hy-mt2-1.8b-q4" -> mlStr(R.string.ml_pack_hymt2, "Hy-MT2-1.8B · Q4_K_M (polish)")
            "local-llm-llama32-1b" -> "Llama 3.2 1B Instruct · Q4_K_M"
            "local-llm-gemma3-1b" -> "Gemma 3 1B IT · Q4_K_M"
            "local-llm-qwen3-1.7b" -> "Qwen3 1.7B · Q4_K_M"
            "local-llm-qwen35-2b" -> "Qwen3.5 2B · Q4_K_M"
            "local-llm-phi4-mini" -> "Phi-4 Mini Instruct · Q4_K_M"
            "local-llm-qwen3-4b" -> "Qwen3 4B · Q4_K_M"
            else -> when (runtime) {
                "tflite" -> "OPUS-MT Tiny · ${readableLangName(source)} → ${readableLangName(target)}"
                "marian" -> "MarianMT · ${readableLangName(source)} → ${readableLangName(target)}"
                "nllb" -> "NLLB-200 Distilled 600M"
                else -> id
            }
        }

    val subtitle: String
        get() = when (id) {
            "sts-sensevoice" -> mlStr(R.string.ml_sub_sensevoice, "Speech recognition for hybrid and offline translation")
            "sts-dmitri", "sts-irina" -> mlStr(R.string.ml_sub_piper_ru, "Russian voice for offline speech translation")
            "sts-silero" -> mlStr(R.string.ml_sub_silero, "Speech detection in all modes instead of volume threshold")
            "offline-agent-qwen35" -> mlStr(R.string.ml_sub_offline_agent, "Local chat, page actions, tabs, and library")
            "manga-ocr" -> mlStr(R.string.ml_sub_manga_ocr, "Vertical and horizontal manga speech recognition")
            "comic-detector" -> mlStr(R.string.ml_sub_comic_det, "Detects speech bubbles, text, and SFX on pages")
            "comic-detector-v4-int8" ->
                mlStr(R.string.ml_sub_comic_det_v4, "Ultra-fast INT8 bubble & line detection for Hybrid & Offline")
            "paddle-v6-det" -> mlStr(R.string.ml_sub_paddle_det, "Local text region detector for images")
            "paddle-v6-rec" -> mlStr(R.string.ml_sub_paddle_rec, "English and European script recognition")
            "paddle-v6-tiny-rec" -> mlStr(R.string.ml_sub_paddle_tiny, "Compact fast OCR model (EN/ZH) for bubble crops")
            "paddle-v5-ko" -> mlStr(R.string.ml_sub_paddle_ko, "Korean text recognition (manhwa)")
            "paddle-v5-cyrillic" -> mlStr(R.string.ml_sub_paddle_cyr, "Cyrillic and Latin script recognition")
            "lama" -> mlStr(R.string.ml_sub_lama, "Neural source text removal before rendering translation")
            "migan" -> mlStr(R.string.ml_sub_migan, "Fast neural background restoration on textures & gradients (26 MB)")
            "hy-mt2-1.8b-q4" -> mlStr(R.string.ml_sub_hymt2, "Context-aware offline dialogue & glossary polishing for cascade")
            "local-llm-llama32-1b" -> mlStr(R.string.ml_sub_llama32, "Lightweight Meta model for fast local chat & commands")
            "local-llm-gemma3-1b" -> mlStr(R.string.ml_sub_gemma3, "Compact Google model with low RAM footprint")
            "local-llm-qwen3-1.7b" -> mlStr(R.string.ml_sub_qwen3_17, "Balanced Qwen3 model for reasoning and browser tasks")
            "local-llm-qwen35-2b" -> mlStr(R.string.ml_sub_qwen35_2b, "Higher command & chat accuracy based on Qwen3.5")
            "local-llm-phi4-mini" -> mlStr(R.string.ml_sub_phi4_mini, "Microsoft model for text analysis and reasoning tasks")
            "local-llm-qwen3-4b" -> mlStr(R.string.ml_sub_qwen3_4b, "Advanced 4B model for devices with extra RAM")
            else -> when (runtime) {
                "tflite" -> mlStr(
                    R.string.ml_sub_tflite_pair,
                    "Compact neural net for fast text translation (%1\$s → %2\$s)",
                    source,
                    target,
                )
                "marian" -> mlStr(
                    R.string.ml_sub_marian_pair,
                    "Accurate local translator (%1\$s → %2\$s)",
                    readableLangName(source),
                    readableLangName(target),
                )
                "nllb" -> mlStr(R.string.ml_sub_nllb, "Multilingual translation model for 200 languages")
                else -> repository
            }
        }

    val licenseLabel: String
        get() = when (licenseId.lowercase(Locale.ROOT)) {
            "apache-2.0" -> "Apache 2.0"
            "cc-by-nc-4.0" -> "CC BY-NC 4.0"
            "mit" -> "MIT"
            "" -> mlStr(R.string.ml_license_author, "Author license")
            else -> licenseId.uppercase(Locale.ROOT)
        }

    val bytes: Long get() = files.sumOf { it.bytes }
}

class TranslationModelStore(
    context: Context,
    private val transfer: HttpFileTransfer = HttpFileTransfer(),
    private val includeDebugModels: Boolean =
        (context.applicationContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "translation-models")
    private val leases = mutableMapOf<File, Int>()
    val packages: List<TranslationModelPackage> by lazy {
        app.assets.open("translation-models.json").bufferedReader().use {
            RustBridge.json.decodeFromString<List<TranslationModelPackage>>(it.readText())
        }.filter { includeDebugModels || it.runtime != "nllb" }
    }

    private fun path(pack: TranslationModelPackage): File = File(File(root, pack.id), pack.revision)
    private fun pendingPath(pack: TranslationModelPackage): File = File(path(pack).parentFile, ".download-${pack.revision}")
    private val transactions = ConcurrentHashMap<String, Mutex>()
    private fun lockFor(id: String): Mutex = transactions.computeIfAbsent(id) { Mutex() }

    fun localLlmPackages(): List<TranslationModelPackage> =
        packages.filter { it.runtime == "local_llm" || it.runtime == "offline_agent" }

    fun hasPendingDownload(pack: TranslationModelPackage): Boolean =
        pendingPath(pack).list()?.any { it != ".verified" } == true

    fun installed(pack: TranslationModelPackage): Boolean {
        val dir = path(pack)
        return File(dir, ".verified").isFile && pack.files.all { file ->
            File(dir, file.name).let { it.isFile && it.length() == file.bytes }
        }
    }

    fun hasOlderVersion(pack: TranslationModelPackage): Boolean =
        path(pack).parentFile?.listFiles()?.any { old ->
            old.name != pack.revision && !old.name.startsWith('.') && File(old, ".verified").isFile
        } == true

    fun installedPath(id: String): File? =
        packages.firstOrNull { it.id == id && installed(it) }?.let(::path)

    fun leaseInstalledPath(id: String): Pair<File, () -> Unit>? {
        val pack = packages.firstOrNull { it.id == id } ?: return null
        val directory = path(pack)
        synchronized(leases) {
            if (!installed(pack)) return null
            leases[directory] = (leases[directory] ?: 0) + 1
        }
        var released = false
        return directory to {
            synchronized(leases) {
                if (released) return@synchronized
                released = true
                val count = leases[directory] ?: return@synchronized
                if (count <= 1) leases.remove(directory) else leases[directory] = count - 1
            }
        }
    }

    fun installedComicDetectorPath(): File? =
        installedPath("comic-detector-v4-int8") ?: installedPath("comic-detector")

    fun installedMiganPath(): File? = installedPath("migan")

    fun installedHyMt2ModelFile(): File? =
        installedPath("hy-mt2-1.8b-q4")?.let { dir ->
            File(dir, "Hy-MT2-1.8B-Q4_K_M.gguf").takeIf(File::isFile)
        }

    fun recommendedCorePackageIds(): List<String> =
        listOf("comic-detector-v4-int8", "migan", "paddle-v6-tiny-rec")

    /** Общий размер установленных пакетов моделей в байтах. */
    fun totalInstalledBytes(): Long = packages.filter(::installed).sumOf { it.bytes }

    suspend fun download(id: String, proxy: Proxy, progress: (Float) -> Unit) =
        downloadDetailed(id, proxy) { state -> state.fraction?.let(progress) }

    suspend fun downloadDetailed(
        id: String,
        proxy: Proxy,
        onProgress: (ModelTransferProgress) -> Unit,
    ) = downloadDetailed(id, { HttpFileTransfer.Options(proxy = proxy, routeKey = proxy.toString()) }, onProgress)

    suspend fun downloadDetailed(
        id: String,
        options: (String) -> HttpFileTransfer.Options,
        onProgress: (ModelTransferProgress) -> Unit,
    ) =
        installDetailed(id, isImport = false, onProgress = onProgress) { pack, staging, emit ->
            val pending = pendingPath(pack)
            check(pending.isDirectory || pending.mkdir()) {
                mlStr(R.string.ml_store_prep_err, "Failed to prepare model download")
            }
            if (pack.archiveUrl != null) {
                downloadArchivePackage(pack, pending, staging, options, emit)
                return@installDetailed
            }
            var verifiedBytes = 0L
            pack.files.forEachIndexed { idx, file ->
                currentCoroutineContext().ensureActive()
                val fileNum = idx + 1
                val artifact = File(pending, file.name)
                if (!artifact.isFile) {
                    emit(ModelTransferPhase.CONNECTING, file.name, fileNum, pack.files.size, verifiedBytes, pack.bytes)
                    transfer.download(file.url, artifact, options(file.url), expectedBytes = file.bytes) { progress ->
                        emit(ModelTransferPhase.DOWNLOADING, file.name, fileNum, pack.files.size,
                            verifiedBytes + progress.bytes, pack.bytes)
                    }
                }
                emit(ModelTransferPhase.VERIFYING, file.name, fileNum, pack.files.size, verifiedBytes + file.bytes, pack.bytes)
                try {
                    artifact.inputStream().buffered().use { copyVerified(it, null, file) {} }
                } catch (failure: IllegalStateException) {
                    artifact.delete()
                    throw failure
                }
                verifiedBytes += file.bytes
            }
        }

    private suspend fun downloadArchivePackage(
        pack: TranslationModelPackage,
        pending: File,
        staging: File,
        options: (String) -> HttpFileTransfer.Options,
        emit: (ModelTransferPhase, String, Int, Int, Long, Long) -> Unit,
    ) {
        val archiveUrl = checkNotNull(pack.archiveUrl)
        val name = if (archiveUrl.endsWith(".tar.bz2")) {
            mlStr(R.string.ml_archive_tarbz2, "TAR.BZ2 archive")
        } else {
            mlStr(R.string.ml_archive_zip, "ZIP archive")
        }
        val archive = File(pending, "package.zip")
        if (!archive.isFile) {
            emit(ModelTransferPhase.CONNECTING, name, 1, 1, 0, 0)
            transfer.download(archiveUrl, archive, options(archiveUrl)) { progress ->
                emit(ModelTransferPhase.DOWNLOADING, name, 1, 1, progress.bytes, progress.total)
            }
        }
        check(staging.usableSpace >= pack.bytes) {
            mlStr(R.string.ml_store_no_space_extract, "Not enough free space to extract model")
        }
        var archiveExtracted = false
        try {
            var extracted = 0L
            emit(ModelTransferPhase.EXTRACTING, name, 1, 1, 0, pack.bytes)
            archive.inputStream().buffered().use { input ->
                extractVerified(input, pack, staging) { delta ->
                    extracted += delta
                    emit(ModelTransferPhase.EXTRACTING, name, 1, 1, extracted, pack.bytes)
                }
            }
            archiveExtracted = true
        } catch (cancelled: CancellationException) {
            archiveExtracted = true
            throw cancelled
        } finally {
            if (!archiveExtracted) archive.delete()
        }
    }

    suspend fun importZip(id: String, input: InputStream, progress: (Float) -> Unit) =
        importZipDetailed(id, input) { state -> state.fraction?.let(progress) }

    suspend fun importZipDetailed(id: String, input: InputStream, onProgress: (ModelTransferProgress) -> Unit) =
        installDetailed(id, isImport = true, onProgress = onProgress) { pack, staging, emit ->
            var extracted = 0L
            val zipLabel = mlStr(R.string.ml_archive_zip, "ZIP archive")
            emit(ModelTransferPhase.EXTRACTING, zipLabel, 1, 1, 0, pack.bytes)
            extractVerified(input, pack, staging) { delta ->
                extracted += delta
                emit(ModelTransferPhase.EXTRACTING, zipLabel, 1, 1, extracted, pack.bytes)
            }
        }

    suspend fun importSingleFileDetailed(id: String, input: InputStream, onProgress: (ModelTransferProgress) -> Unit) =
        installDetailed(id, isImport = true, onProgress = onProgress) { pack, staging, emit ->
            val artifact = pack.files.single()
            var copied = 0L
            emit(ModelTransferPhase.VERIFYING, artifact.name, 1, 1, copied, artifact.bytes)
            copyVerified(input, File(staging, artifact.name), artifact) { delta ->
                copied += delta
                emit(ModelTransferPhase.VERIFYING, artifact.name, 1, 1, copied, artifact.bytes)
            }
        }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        lockFor(id).withLock {
            OfflineMlRuntimePool.tryEvictIdle()
            val pack = packages.first { it.id == id }
            val directory = checkNotNull(path(pack).parentFile)
            synchronized(leases) {
                check(leases.keys.none { it.parentFile == directory }) {
                    mlStr(R.string.ml_store_wait_tr, "Wait for translation to finish")
                }
                check(!directory.exists() || directory.deleteRecursively()) {
                    mlStr(R.string.ml_store_delete_err, "Failed to delete model")
                }
            }
        }
    }

    private suspend fun installDetailed(
        id: String,
        isImport: Boolean,
        onProgress: (ModelTransferProgress) -> Unit,
        copy: suspend (
            TranslationModelPackage,
            File,
            emit: (phase: ModelTransferPhase, fileName: String, fileIndex: Int, totalFiles: Int, bytes: Long, total: Long) -> Unit,
        ) -> Unit,
    ) = withContext(Dispatchers.IO) {
        lockFor(id).withLock {
            OfflineMlRuntimePool.tryEvictIdle()
            val pack = packages.first { it.id == id }
            val startedAtMs = System.currentTimeMillis()
            if (installed(pack)) {
                onProgress(completedProgress(pack, isImport, startedAtMs))
                return@withLock
            }
            val dest = path(pack)
            check(dest.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
                mlStr(R.string.ml_store_mkdir_err, "Failed to create models directory")
            }
            val pending = pendingPath(pack)
            val installFromPending = !isImport && pack.archiveUrl == null
            val staging = if (installFromPending) pending else File(dest.parentFile, ".staging-${UUID.randomUUID()}")
            check(installFromPending && staging.isDirectory || staging.mkdir()) {
                mlStr(R.string.ml_store_dl_prep_err, "Failed to prepare download")
            }
            try {
                if (isImport) {
                    check(staging.usableSpace >= pack.bytes) {
                        mlStr(R.string.ml_store_no_space_model, "Not enough free space for model")
                    }
                }
                val emit = buildProgressEmitter(pack, isImport, startedAtMs, onProgress)
                copy(pack, staging, emit)
                currentCoroutineContext().ensureActive()
                onProgress(
                    completedProgress(pack, isImport, startedAtMs).copy(currentFileIndex = pack.files.size)
                )
                commitStagingDirectory(dest, staging)
                pending.deleteRecursively()
            } finally {
                if (!installFromPending) staging.deleteRecursively()
            }
        }
    }

    private fun completedProgress(
        pack: TranslationModelPackage,
        isImport: Boolean,
        startedAtMs: Long,
    ): ModelTransferProgress = ModelTransferProgress(
        packageId = pack.id,
        label = pack.displayTitle,
        phase = ModelTransferPhase.INSTALLING,
        downloadedBytes = pack.bytes,
        totalBytes = pack.bytes,
        totalFiles = pack.files.size,
        isImport = isImport,
        startedAtMs = startedAtMs,
    )

    private fun buildProgressEmitter(
        pack: TranslationModelPackage,
        isImport: Boolean,
        startedAtMs: Long,
        onProgress: (ModelTransferProgress) -> Unit,
    ): (ModelTransferPhase, String, Int, Int, Long, Long) -> Unit {
        var lastEmitMs = 0L
        // Downloaded bytes grow across the files of a package, so one ten-second window
        // covers file boundaries. A restart from zero clears it inside TransferRate.
        val rate = TransferRate()
        var lastPhase: ModelTransferPhase? = null
        var lastFile = ""
        return { phase, fileName, fileIndex, totalFiles, copied, total ->
            val now = System.nanoTime() / NANOS_PER_MS
            val phaseOrFileChanged = phase != lastPhase || fileName != lastFile
            val finished = copied >= total && total > 0L
            if (phaseOrFileChanged || finished || now - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS) {
                lastEmitMs = now
                lastPhase = phase
                lastFile = fileName
                val speed = if (phase == ModelTransferPhase.DOWNLOADING) rate.update(now, copied) else 0L
                val eta = estimateTransferSeconds(total - copied, speed)
                onProgress(
                    ModelTransferProgress(
                        packageId = pack.id,
                        label = pack.displayTitle,
                        phase = phase,
                        downloadedBytes = copied,
                        totalBytes = total,
                        currentFileName = fileName,
                        currentFileIndex = fileIndex,
                        totalFiles = totalFiles,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        isImport = isImport,
                        indeterminate = total <= 0,
                        startedAtMs = startedAtMs,
                    )
                )
            }
        }
    }

    private fun commitStagingDirectory(dest: File, staging: File) {
        File(staging, ".verified").createNewFile()
        OfflineMlRuntimePool.tryEvictIdle()
        synchronized(leases) {
            check(dest !in leases) { mlStr(R.string.ml_store_wait_tr, "Wait for translation to finish") }
            check(!dest.exists() || dest.deleteRecursively()) {
                mlStr(R.string.ml_store_replace_err, "Failed to replace corrupted package")
            }
            check(staging.renameTo(dest)) { mlStr(R.string.ml_store_install_err, "Failed to install model package") }
        }
    }

    fun installedTranslator(kind: TranslationEngineKind, id: String, target: String): ModelTranslator {
        val pack = packages.firstOrNull {
            when (kind) {
                TranslationEngineKind.NLLB -> it.runtime == "nllb"
                TranslationEngineKind.MARIAN -> it.runtime in setOf("tflite", "marian") &&
                    it.id == id && it.target == target.substringBefore('-')
                else -> false
            }
        } ?: error(mlStr(R.string.ml_store_select_pair, "Select a model for the chosen language pair"))
        val directory = path(pack)
        synchronized(leases) {
            check(installed(pack)) {
                mlStr(
                    R.string.ml_store_download_prompt,
                    "Download \"%1\$s\" in translation settings",
                    pack.displayTitle,
                )
            }
            leases[directory] = (leases[directory] ?: 0) + 1
        }
        val release = {
            synchronized(leases) {
                val count = leases.getValue(directory)
                if (count == 1) leases.remove(directory) else leases[directory] = count - 1
            }
            Unit
        }
        var opened: ModelTranslator? = null
        return try {
            ModelTranslator.open(pack, directory, release).also { opened = it }
        } finally {
            if (opened == null) release()
        }
    }
}

private suspend fun extractVerified(
    input: InputStream,
    pack: TranslationModelPackage,
    staging: File,
    update: (Long) -> Unit,
) {
    if (pack.archiveUrl?.endsWith(".tar.bz2") == true) {
        val stream = input.buffered()
        stream.mark(1)
        val bzip = stream.read() == 'B'.code
        stream.reset()
        if (bzip) {
            extractSpeechArchive(stream, pack) { entry, data ->
                copyVerified(data, File(staging, entry.name), entry, update)
            }
        } else {
            extractZipVerified(stream, pack, staging, update)
        }
    } else {
        extractZipVerified(input, pack, staging, update)
    }
}

private suspend fun extractZipVerified(
    input: InputStream,
    pack: TranslationModelPackage,
    staging: File,
    update: (Long) -> Unit,
) {
    val expected = pack.files.associateBy { it.name }
    val seen = mutableSetOf<String>()
    ZipInputStream(input).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val file = expected[entry.name]
            check(file != null && !entry.isDirectory && seen.add(entry.name)) {
                mlStr(R.string.ml_store_unexpected_file, "Unexpected file in model package")
            }
            copyVerified(zip, File(staging, file.name), file, update)
            zip.closeEntry()
        }
    }
    check(seen == expected.keys) { mlStr(R.string.ml_store_incomplete_zip, "Model archive is incomplete") }
}

private const val NANOS_PER_MS = 1_000_000L
private const val PROGRESS_EMIT_INTERVAL_MS = 100L

private suspend fun copyVerified(
    input: InputStream,
    destination: File?,
    file: TranslationModelFile,
    progress: (Long) -> Unit,
) {
    destination?.parentFile?.mkdirs()
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    destination?.outputStream()?.buffered().use { output ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n == -1) break
            total += n
            check(total <= file.bytes) { mlStr(R.string.ml_store_oversized, "Model file exceeds declared size") }
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            progress(n.toLong())
        }
    }
    check(total == file.bytes && digest.digest().joinToString("") { "%02x".format(it) } == file.sha256) {
        mlStr(R.string.ml_store_sha_failed, "Integrity check failed for %1\$s", file.name)
    }
}
