package app.mbrowser.engine.translation

import android.content.Context
import app.mbrowser.BuildConfig
import app.mbrowser.rust.RustBridge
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
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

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
    val label: String
        get() = when (runtime) {
            "tflite" -> "OPUS-MT Tiny · $source → $target"
            "marian" -> "MarianMT · $source → $target"
            "nllb" -> "NLLB-200 Distilled 600M"
            else -> id
        }
    val bytes: Long get() = files.sumOf { it.bytes }
}

class TranslationModelStore(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "translation-models")
    private val transaction = Mutex()
    private val leases = mutableMapOf<File, Int>()
    val packages: List<TranslationModelPackage> by lazy {
        app.assets.open("translation-models.json").bufferedReader().use {
            RustBridge.json.decodeFromString<List<TranslationModelPackage>>(it.readText())
        }.filter { BuildConfig.DEBUG || it.runtime != "nllb" }
    }

    private fun path(pack: TranslationModelPackage): File = File(File(root, pack.id), pack.revision)

    fun installed(pack: TranslationModelPackage): Boolean {
        val dir = path(pack)
        return File(dir, ".verified").isFile && pack.files.all { file ->
            File(dir, file.name).let { it.isFile && it.length() == file.bytes }
        }
    }

    fun hasOlderVersion(pack: TranslationModelPackage): Boolean =
        path(pack).parentFile?.listFiles()?.any { old ->
            old.name != pack.revision && File(old, ".verified").isFile
        } == true

    internal fun installedPath(id: String): File? =
        packages.firstOrNull { it.id == id && installed(it) }?.let(::path)

    suspend fun download(id: String, proxy: Proxy, progress: (Float) -> Unit) =
        install(id, progress) { pack, staging, update ->
            if (pack.archiveUrl != null) {
                openDownload(pack.archiveUrl, proxy) { input -> extractVerified(input, pack, staging, update) }
                return@install
            }
            for (file in pack.files) {
                currentCoroutineContext().ensureActive()
                openDownload(file.url, proxy) { input ->
                    copyVerified(input, File(staging, file.name), file, update)
                }
            }
        }

    suspend fun importZip(id: String, input: InputStream, progress: (Float) -> Unit) =
        install(id, progress) { pack, staging, update ->
            extractVerified(input, pack, staging, update)
        }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        transaction.withLock {
            val pack = packages.first { it.id == id }
            val directory = checkNotNull(path(pack).parentFile)
            synchronized(leases) {
                check(leases.keys.none { it.parentFile == directory }) { "Дождитесь завершения перевода" }
                check(!directory.exists() || directory.deleteRecursively()) { "Не удалось удалить модель" }
            }
        }
    }

    private suspend fun install(
        id: String,
        progress: (Float) -> Unit,
        copy: suspend (TranslationModelPackage, File, (Long) -> Unit) -> Unit,
    ) = withContext(Dispatchers.IO) {
        transaction.withLock {
            val pack = packages.first { it.id == id }
            if (installed(pack)) {
                progress(1f)
                return@withLock
            }
            val dest = path(pack)
            check(dest.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "Не удалось создать каталог моделей" }
            val staging = File(dest.parentFile, ".staging-${UUID.randomUUID()}")
            check(staging.mkdir()) { "Не удалось подготовить загрузку" }
            try {
                check(staging.usableSpace >= pack.bytes) { "Недостаточно места для модели" }
                var copied = 0L
                copy(pack, staging) { count ->
                    copied += count
                    progress((copied.toDouble() / pack.bytes).toFloat().coerceIn(0f, 1f))
                }
                currentCoroutineContext().ensureActive()
                File(staging, ".verified").createNewFile()
                synchronized(leases) {
                    check(dest !in leases) { "Дождитесь завершения перевода" }
                    check(!dest.exists() || dest.deleteRecursively()) { "Не удалось заменить повреждённый пакет" }
                    check(staging.renameTo(dest)) { "Не удалось установить пакет модели" }
                }
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    internal fun installedTranslator(kind: TranslationEngineKind, id: String, target: String): ModelTranslator {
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
            check(installed(pack)) { "Скачайте модель «${pack.label}» в настройках перевода" }
            leases[directory] = (leases[directory] ?: 0) + 1
        }
        val release = {
            synchronized(leases) {
                val count = leases.getValue(directory)
                if (count == 1) leases.remove(directory) else leases[directory] = count - 1
            }
            Unit
        }
        return try {
            ModelTranslator.open(pack, directory, release)
        } catch (e: Throwable) {
            release()
            throw e
        }
    }
}

private suspend fun openDownload(url: String, proxy: Proxy, consume: suspend (InputStream) -> Unit) {
    val conn = URL(url).openConnection(proxy) as HttpURLConnection
    try {
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept-Encoding", "identity")
        check(conn.responseCode in 200..299) { "Сервер модели вернул HTTP ${conn.responseCode}" }
        conn.inputStream.use { consume(it) }
    } finally {
        conn.disconnect()
    }
}

private suspend fun extractVerified(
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

private suspend fun copyVerified(
    input: InputStream,
    destination: File,
    file: TranslationModelFile,
    progress: (Long) -> Unit,
) {
    destination.parentFile?.mkdirs()
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    destination.outputStream().buffered().use { output ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n == -1) break
            total += n
            check(total <= file.bytes) { "Файл модели больше заявленного размера" }
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
            progress(n.toLong())
        }
    }
    check(total == file.bytes && digest.digest().joinToString("") { "%02x".format(it) } == file.sha256) {
        "Проверка целостности файла ${file.name} не пройдена"
    }
}
