package app.mbrowser.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.MemorySnapshot
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.buildStorageCategories
import app.mbrowser.data.isStaleTemporaryFile
import java.io.File
import java.nio.file.Files

/**
 * Замеры для раздела «Данные и память»: размер каталогов приложения и память его процессов.
 * Хранилище считается от каталогов, а не от оценок, поэтому значения совпадают с настройками Android.
 */
object DataMemoryMeter {
    /** Файлы моложе этого возраста может использовать незавершённая операция: отправка файла, поделиться. */
    const val TEMP_MIN_AGE_MS = 60L * 60L * 1000L

    /** Каталоги в cacheDir, куда приложение кладёт файлы на время одной операции. */
    private val TEMP_DIRECTORIES = listOf(
        "web_uploads",
        "picker_staged",
        "camera_captures",
        "edited_media",
        "shared",
        "qr_share",
        "share_docs",
        "web_pdfs",
        "incognito_pdf",
        "archive_jobs",
        "translation-documents",
        "dubbing",
        "app_updates",
    )
    private val STALE_SWEEP_DIRECTORIES = TEMP_DIRECTORIES.filterNot { it == APP_UPDATES_CACHE_DIR }
    private const val MLKIT_MODELS_DIR = "com.google.mlkit.translate.models"

    fun directorySize(file: File): Long {
        if (!file.exists() || Files.isSymbolicLink(file.toPath())) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.walkTopDown()
            .onEnter { !Files.isSymbolicLink(it.toPath()) }
            .onFail { _, _ -> }
            .forEach { if (!Files.isSymbolicLink(it.toPath()) && it.isFile) total += it.length() }
        return total
    }

    /**
     * @param filesDir каталог `filesDir` приложения
     * @param cacheDir каталог `cacheDir` приложения
     * @param noBackupDir необязательный каталог `noBackupFilesDir` для учёта ML Kit моделей
     */
    fun measureStorage(
        filesDir: File,
        cacheDir: File,
        deviceTotalBytes: Long,
        deviceFreeBytes: Long,
        nowMs: Long = System.currentTimeMillis(),
        previous: DataMemoryReport = DataMemoryReport(),
        noBackupDir: File? = null,
    ): DataMemoryReport {
        val profilesRoot = File(filesDir, "profiles")
        val profileDirs = profilesRoot.listFiles().orEmpty().filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
        val sessionBytes = profileDirs.sumOf { directorySize(File(it, "session_states")) }
        val perProfile = profileDirs.associate { profileDir ->
            val profileId = profileDir.name
            val bytes = directorySize(profileDir) + directorySize(File(cacheDir, "mbrowser_rust_cache/$profileId"))
            profileId to bytes
        }
        val profileBytes = (directorySize(profilesRoot) - sessionBytes).coerceAtLeast(0L) +
            directorySize(File(filesDir, "profiles_registry.json"))
        val mlkitBytes = noBackupDir?.let { directorySize(File(it, MLKIT_MODELS_DIR)) } ?: 0L
        val measured = mapOf(
            StorageCategoryId.PROFILE_DATA to profileBytes,
            StorageCategoryId.TAB_SESSIONS to sessionBytes,
            StorageCategoryId.SITE_CACHE to directorySize(File(cacheDir, "mbrowser_rust_cache")),
            StorageCategoryId.ENGINE_DATA to directorySize(File(filesDir, "mozilla")) + directorySize(File(cacheDir, "mozilla")),
            StorageCategoryId.OFFLINE_PAGES to directorySize(File(filesDir, "archives")),
            StorageCategoryId.DOWNLOADS to directorySize(File(filesDir, "downloads")),
            StorageCategoryId.MODELS to directorySize(File(filesDir, "ocr_models")) +
                directorySize(File(filesDir, "translation-models")) + mlkitBytes,
            StorageCategoryId.ASSISTANT_FILES to directorySize(File(filesDir, "agent_attachments")),
            StorageCategoryId.TEMP_FILES to TEMP_DIRECTORIES.sumOf { directorySize(File(cacheDir, it)) },
        )
        val appBytes = directorySize(filesDir) + directorySize(cacheDir) + mlkitBytes
        return previous.copy(
            storageMeasuredAtMs = nowMs,
            deviceTotalBytes = deviceTotalBytes,
            deviceFreeBytes = deviceFreeBytes,
            appBytes = appBytes,
            categories = buildStorageCategories(appBytes, measured),
            profileBytes = perProfile,
        )
    }

    /** Удаляет файлы старше [minAgeMs] из каталогов разовых операций. Возвращает освобождённые байты. */
    fun deleteStaleTemporaryFiles(cacheDir: File, nowMs: Long, minAgeMs: Long = TEMP_MIN_AGE_MS): Long {
        var freed = 0L
        for (name in STALE_SWEEP_DIRECTORIES) {
            val root = File(cacheDir, name)
            if (!root.isDirectory || Files.isSymbolicLink(root.toPath())) continue
            root.walkBottomUp()
                .onEnter { !Files.isSymbolicLink(it.toPath()) }
                .onFail { _, _ -> }
                .forEach { entry ->
                    if (Files.isSymbolicLink(entry.toPath())) return@forEach
                    if (entry.isFile && isStaleTemporaryFile(entry.lastModified(), nowMs, minAgeMs)) {
                        val size = entry.length()
                        if (entry.delete()) freed += size
                    } else if (entry != root && entry.isDirectory && entry.list().isNullOrEmpty()) {
                        entry.delete()
                    }
                }
        }
        return freed
    }

    /** Память основного процесса и процессов движка сайтов. PSS из системы приходит в КБ. */
    fun measureMemory(context: Context): MemorySnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val system = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        val ownPid = Process.myPid()
        val pids = (activityManager.runningAppProcesses.orEmpty().map { it.pid } + ownPid).distinct().toIntArray()
        val infos = runCatching { activityManager.getProcessMemoryInfo(pids) }.getOrNull()

        var interfaceKb = 0L
        var engineKb = 0L
        var engineProcesses = 0
        pids.forEachIndexed { index, pid ->
            val pssKb = infos?.getOrNull(index)?.totalPss?.toLong() ?: 0L
            if (pid == ownPid) interfaceKb += pssKb else {
                engineKb += pssKb
                engineProcesses++
            }
        }
        if (interfaceKb == 0L) {
            interfaceKb = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss.toLong()
        }

        val runtime = Runtime.getRuntime()
        return MemorySnapshot(
            appBytes = (interfaceKb + engineKb) * 1024L,
            interfaceBytes = interfaceKb * 1024L,
            engineBytes = engineKb * 1024L,
            engineProcessCount = engineProcesses,
            javaUsedBytes = runtime.totalMemory() - runtime.freeMemory(),
            javaMaxBytes = runtime.maxMemory(),
            nativeHeapBytes = Debug.getNativeHeapAllocatedSize(),
            systemAvailableBytes = system.availMem,
            systemTotalBytes = system.totalMem,
            systemLowMemory = system.lowMemory,
        )
    }
}
