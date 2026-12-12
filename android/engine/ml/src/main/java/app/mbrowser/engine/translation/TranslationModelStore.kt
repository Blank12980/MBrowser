package app.mbrowser.engine.translation

import android.content.Context
import android.content.pm.ApplicationInfo
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.TransferRate
import app.mbrowser.engine.estimateTransferSeconds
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
import java.util.zip.ZipInputStream

enum class ModelPackageCategory(val label: String) {
    TRANSLATION("Перевод текста"),
    OCR("Распознавание OCR"),
    DETECTION("Детекция и макет"),
    INPAINT("Восстановление фона"),
    OFFLINE_AGENT("Офлайн-ассистент"),
    SPEECH("Речевой перевод"),
}

enum class ModelTransferPhase(val label: String) {
    CONNECTING("Подключение…"),
    DOWNLOADING("Скачивание"),
    EXTRACTING("Распаковка архива"),
    VERIFYING("Проверка целостности…"),
    INSTALLING("Установка…"),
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

private val RussianLangNames = mapOf(
    "ru" to "Русский",
    "en" to "Английский",
    "fr" to "Французский",
    "de" to "Немецкий",
    "it" to "Итальянский",
    "nl" to "Нидерландский",
    "ko" to "Корейский",
    "ja" to "Японский",
    "zh" to "Китайский",
    "ar" to "Арабский",
    "ca" to "Каталанский",
    "es" to "Испанский",
    "el" to "Греческий",
    "tr" to "Турецкий",
    "gl" to "Галисийский",
    "eu" to "Баскский",
    "uk" to "Украинский",
)

private fun readableLangName(code: String): String {
    val norm = code.trim().lowercase(Locale.ROOT)
    return RussianLangNames[norm] ?: Locale.forLanguageTag(norm)
        .getDisplayLanguage(Locale.forLanguageTag("ru"))
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("ru")) else it.toString() }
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
            "sts-dmitri" -> "Piper · Дмитрий"
            "sts-irina" -> "Piper · Ирина"
            "sts-silero" -> "Silero VAD · v5"
            "offline-agent-qwen35" -> "Qwen3.5-0.8B · Q4_K_M"
            "manga-ocr" -> "Manga OCR · Японский"
            "comic-detector" -> "Детектор комиксов и манги"
            "comic-detector-v4-int8" -> "Детектор RT-DETRv4 INT8 (быстрый)"
            "paddle-v6-det" -> "PaddleOCR v6 · Детектор текста"
            "paddle-v6-rec" -> "PaddleOCR v6 · Латиница и общие"
            "paddle-v6-tiny-rec" -> "PP-OCRv6 Tiny · Быстрый Crop OCR"
            "paddle-v5-ko" -> "PaddleOCR v5 · Корейский"
            "paddle-v5-cyrillic" -> "PaddleOCR v5 · Кириллица"
            "lama" -> "LaMa · Восстановление фона"
            "migan" -> "MI-GAN · Быстрая нейро-очистка"
            "hy-mt2-1.8b-q4" -> "Hy-MT2-1.8B · Q4_K_M (полировка)"
            else -> when (runtime) {
                "tflite" -> "OPUS-MT Tiny · ${readableLangName(source)} → ${readableLangName(target)}"
                "marian" -> "MarianMT · ${readableLangName(source)} → ${readableLangName(target)}"
                "nllb" -> "NLLB-200 Distilled 600M"
                else -> id
            }
        }

    val subtitle: String
        get() = when (id) {
            "sts-sensevoice" -> "Распознавание речи для гибридного и офлайн-перевода"
            "sts-dmitri", "sts-irina" -> "Русский голос для офлайн-перевода речи"
            "sts-silero" -> "Обнаружение речи во всех режимах вместо анализа громкости"
            "offline-agent-qwen35" -> "Локальный чат, работа со страницей, вкладками и библиотекой"
            "manga-ocr" -> "Распознавание вертикальных и горизонтальных реплик манги"
            "comic-detector" -> "Поиск облачков, текста и звуковых эффектов на страницах"
            "comic-detector-v4-int8" -> "Сверхбыстрый INT8-поиск баблов и реплик для Гибрида и Офлайна"
            "paddle-v6-det" -> "Локальный детектор текстовых областей на изображениях"
            "paddle-v6-rec" -> "Распознавание английского и европейских языков"
            "paddle-v6-tiny-rec" -> "Компактная быстрая OCR-модель (EN/ZH) для вырезок из баблов"
            "paddle-v5-ko" -> "Распознавание корейского текста (манхва)"
            "paddle-v5-cyrillic" -> "Распознавание кириллицы и латиницы"
            "lama" -> "Нейронная очистка исходного текста перед отрисовкой перевода"
            "migan" -> "Быстрая нейро-реставрация фона на текстурах и градиентах (26 МБ)"
            "hy-mt2-1.8b-q4" -> "Контекстная офлайн-полировка диалогов и терминов для каскада"
            else -> when (runtime) {
                "tflite" -> "Компактная нейросеть для быстрого перевода текста ($source → $target)"
                "marian" -> "Точный локальный переводчик (${readableLangName(source)} → ${readableLangName(target)})"
                "nllb" -> "Многоязычная модель перевода на 200 языков"
                else -> repository
            }
        }

    val licenseLabel: String
        get() = when (licenseId.lowercase(Locale.ROOT)) {
            "apache-2.0" -> "Apache 2.0"
            "cc-by-nc-4.0" -> "CC BY-NC 4.0"
            "mit" -> "MIT"
            "" -> "Условия автора"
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
    private val transactions by lazy { packages.associate { it.id to Mutex() } }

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
            check(pending.isDirectory || pending.mkdir()) { "Не удалось подготовить загрузку модели" }
            if (pack.archiveUrl != null) {
                val name = if (pack.archiveUrl.endsWith(".tar.bz2")) "Архив TAR.BZ2" else "Архив ZIP"
                val archive = File(pending, "package.zip")
                if (!archive.isFile) {
                    emit(ModelTransferPhase.CONNECTING, name, 1, 1, 0, 0)
                    transfer.download(pack.archiveUrl, archive, options(pack.archiveUrl)) { progress ->
                        emit(ModelTransferPhase.DOWNLOADING, name, 1, 1, progress.bytes, progress.total)
                    }
                }
                check(staging.usableSpace >= pack.bytes) { "Недостаточно места для распаковки модели" }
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

    suspend fun importZip(id: String, input: InputStream, progress: (Float) -> Unit) =
        importZipDetailed(id, input) { state -> state.fraction?.let(progress) }

    suspend fun importZipDetailed(id: String, input: InputStream, onProgress: (ModelTransferProgress) -> Unit) =
        installDetailed(id, isImport = true, onProgress = onProgress) { pack, staging, emit ->
            var extracted = 0L
            emit(ModelTransferPhase.EXTRACTING, "Архив ZIP", 1, 1, 0, pack.bytes)
            extractVerified(input, pack, staging) { delta ->
                extracted += delta
                emit(ModelTransferPhase.EXTRACTING, "Архив ZIP", 1, 1, extracted, pack.bytes)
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
        transactions.getValue(id).withLock {
            OfflineMlRuntimePool.tryEvictIdle()
            val pack = packages.first { it.id == id }
            val directory = checkNotNull(path(pack).parentFile)
            synchronized(leases) {
                check(leases.keys.none { it.parentFile == directory }) { "Дождитесь завершения перевода" }
                check(!directory.exists() || directory.deleteRecursively()) { "Не удалось удалить модель" }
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
        transactions.getValue(id).withLock {
            OfflineMlRuntimePool.tryEvictIdle()
            val pack = packages.first { it.id == id }
            val startedAtMs = System.currentTimeMillis()
            if (installed(pack)) {
                onProgress(completedProgress(pack, isImport, startedAtMs))
                return@withLock
            }
            val dest = path(pack)
            check(dest.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "Не удалось создать каталог моделей" }
            val pending = pendingPath(pack)
            val installFromPending = !isImport && pack.archiveUrl == null
            val staging = if (installFromPending) pending else File(dest.parentFile, ".staging-${UUID.randomUUID()}")
            check(installFromPending && staging.isDirectory || staging.mkdir()) { "Не удалось подготовить загрузку" }
            try {
                if (isImport) check(staging.usableSpace >= pack.bytes) { "Недостаточно места для модели" }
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
            check(dest !in leases) { "Дождитесь завершения перевода" }
            check(!dest.exists() || dest.deleteRecursively()) { "Не удалось заменить повреждённый пакет" }
            check(staging.renameTo(dest)) { "Не удалось установить пакет модели" }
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
        } ?: error("Выберите модель для выбранной языковой пары")
        val directory = path(pack)
        synchronized(leases) {
            check(installed(pack)) { "Скачайте модель «${pack.displayTitle}» в настройках перевода" }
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
            check(file != null && !entry.isDirectory && seen.add(entry.name)) { "Неожиданный файл в пакете модели" }
            copyVerified(zip, File(staging, file.name), file, update)
            zip.closeEntry()
        }
    }
    check(seen == expected.keys) { "Архив модели неполный" }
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
            check(total <= file.bytes) { "Файл модели больше заявленного размера" }
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            progress(n.toLong())
        }
    }
    check(total == file.bytes && digest.digest().joinToString("") { "%02x".format(it) } == file.sha256) {
        "Проверка целостности файла ${file.name} не пройдена"
    }
}
