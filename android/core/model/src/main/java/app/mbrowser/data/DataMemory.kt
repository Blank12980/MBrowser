package app.mbrowser.data

import app.mbrowser.rust.AiRequestTelemetryDto

/** Категории, на которые раздел «Данные и память» делит место, занятое приложением. */
enum class StorageCategoryId(
    private val enLabel: String,
    private val ruLabel: String,
    private val enDetail: String,
    private val ruDetail: String,
) {
    PROFILE_DATA(
        "Profile data",
        "Данные профиля",
        "Tabs, bookmarks, history & settings",
        "Вкладки, закладки, история и настройки",
    ),
    TAB_SESSIONS(
        "Tab states",
        "Состояния вкладок",
        "For restoring pages after unloading",
        "Для восстановления страниц после выгрузки",
    ),
    SITE_CACHE(
        "Site cache",
        "Кэш сайтов",
        "Compressed images and responses",
        "Сжатые изображения и ответы",
    ),
    ENGINE_DATA(
        "Engine data",
        "Данные движка",
        "Cookies, storage & page cache",
        "Cookie, хранилище и кэш страниц",
    ),
    OFFLINE_PAGES(
        "Offline copies",
        "Офлайн-копии",
        "Saved pages",
        "Сохранённые страницы",
    ),
    DOWNLOADS(
        "Downloads",
        "Загрузки",
        "Files downloaded in the browser",
        "Файлы, скачанные в браузере",
    ),
    MODELS(
        "Translation & OCR models",
        "Модели перевода и OCR",
        "Downloaded packs for offline use",
        "Скачанные наборы для работы без сети",
    ),
    ASSISTANT_FILES(
        "Assistant attachments",
        "Вложения ассистента",
        "Files & images from conversations",
        "Файлы и изображения из бесед",
    ),
    TEMP_FILES(
        "Temporary files",
        "Временные файлы",
        "Site uploads, snapshots & share files",
        "Загрузки на сайты, снимки и файлы для отправки",
    ),
    OTHER(
        "Other",
        "Прочее",
        "Wallpapers, service files & miscellaneous",
        "Фоны, служебные файлы и остальное",
    ),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
    val detail: String get() = biStr(enDetail, ruDetail)
}

data class StorageCategory(val id: StorageCategoryId, val bytes: Long)

/** Память процессов приложения на момент замера, все значения в байтах. */
data class MemorySnapshot(
    /** Сумма PSS всех процессов приложения. */
    val appBytes: Long = 0L,
    /** PSS основного процесса: интерфейс и ядро. */
    val interfaceBytes: Long = 0L,
    /** PSS процессов движка сайтов (GeckoView). */
    val engineBytes: Long = 0L,
    val engineProcessCount: Int = 0,
    val javaUsedBytes: Long = 0L,
    val javaMaxBytes: Long = 0L,
    val nativeHeapBytes: Long = 0L,
    val systemAvailableBytes: Long = 0L,
    val systemTotalBytes: Long = 0L,
    /** Система сообщает о нехватке памяти. */
    val systemLowMemory: Boolean = false,
) {
    /** Доля занятой управляемой кучи основного процесса, 0..1. */
    val javaHeapFraction: Float
        get() = if (javaMaxBytes <= 0L) 0f else (javaUsedBytes.toFloat() / javaMaxBytes).coerceIn(0f, 1f)

    val javaHeapNearLimit: Boolean
        get() = javaHeapFraction >= JAVA_HEAP_WARNING_FRACTION

    companion object {
        const val JAVA_HEAP_WARNING_FRACTION = 0.85f
    }
}

/**
 * Результат замера хранилища и памяти. Пока значения не измерены ([storageMeasuredAtMs] и
 * [memoryMeasuredAtMs] равны нулю), экран показывает прочерки, а не нули.
 */
data class DataMemoryReport(
    val storageMeasuredAtMs: Long = 0L,
    val deviceTotalBytes: Long = 0L,
    val deviceFreeBytes: Long = 0L,
    /** Всё, что приложение занимает в своих каталогах данных и кэша. */
    val appBytes: Long = 0L,
    val categories: List<StorageCategory> = emptyList(),
    /** Размер данных и кэша по каждому профилю (ключ — идентификатор профиля). */
    val profileBytes: Map<String, Long> = emptyMap(),
    val memoryMeasuredAtMs: Long = 0L,
    val memory: MemorySnapshot = MemorySnapshot(),
) {
    val storageMeasured: Boolean get() = storageMeasuredAtMs > 0L
    val memoryMeasured: Boolean get() = memoryMeasuredAtMs > 0L

    fun bytesOf(id: StorageCategoryId): Long = categories.firstOrNull { it.id == id }?.bytes ?: 0L
}

/** Сумма категорий, которые можно безопасно очистить без потери вкладок, закладок и моделей. */
fun reclaimableStorageBytes(report: DataMemoryReport): Long =
    report.bytesOf(StorageCategoryId.SITE_CACHE) + report.bytesOf(StorageCategoryId.TEMP_FILES)

/** Занятое место на накопителе устройства. */
fun deviceUsedBytes(report: DataMemoryReport): Long =
    (report.deviceTotalBytes - report.deviceFreeBytes).coerceAtLeast(0L)

/** Доля компонента памяти в общем объёме, 0..1. */
fun memoryShare(partBytes: Long, totalBytes: Long): Float =
    if (totalBytes <= 0L) 0f else (partBytes.toFloat() / totalBytes).coerceIn(0f, 1f)

/**
 * Собирает категории и добавляет «Прочее» как разницу между общим размером каталогов приложения и
 * измеренными категориями. Размер категории не бывает отрицательным: часть каталогов могла измениться
 * между замерами. Категории идут от больших к малым, «Прочее» остаётся последним.
 */
fun buildStorageCategories(appBytes: Long, measured: Map<StorageCategoryId, Long>): List<StorageCategory> {
    val named = measured
        .filterKeys { it != StorageCategoryId.OTHER }
        .map { (id, bytes) -> StorageCategory(id, bytes.coerceAtLeast(0L)) }
        .sortedByDescending { it.bytes }
    val other = (appBytes - named.sumOf { it.bytes }).coerceAtLeast(0L)
    return named + StorageCategory(StorageCategoryId.OTHER, other)
}

/** Доля категории в общем размере, 0..1; для пустого общего размера 0. */
fun storageShare(bytes: Long, totalBytes: Long): Float =
    if (totalBytes <= 0L) 0f else (bytes.toFloat() / totalBytes).coerceIn(0f, 1f)

data class TabMemorySummary(
    val total: Int,
    /** Вкладки, у которых сессия движка сейчас жива. */
    val live: Int,
    val sleeping: Int,
    val frozen: Int,
    val pinned: Int,
    val incognito: Int,
    /** Сколько фоновых вкладок можно выгрузить сейчас. */
    val releasable: Int,
)

/**
 * Какие вкладки можно усыпить: не активные, не закреплённые, не замороженные, не приватные (их состояние
 * нельзя восстановить после выгрузки) и открытые по сети. Если задан [idleBeforeMs], берутся только
 * вкладки, которыми не пользовались с этого момента.
 */
fun tabsToSleep(tabs: List<BrowserTabState>, activeTabId: String, idleBeforeMs: Long? = null): List<BrowserTabState> =
    tabs.filter { tab ->
        tab.id != activeTabId &&
            !tab.pinned &&
            !tab.sleeping &&
            !tab.frozen &&
            !tab.incognito &&
            (tab.url.startsWith("http://", ignoreCase = true) || tab.url.startsWith("https://", ignoreCase = true)) &&
            (idleBeforeMs == null || tab.lastActiveAtMs < idleBeforeMs)
    }

fun summarizeTabs(tabs: List<BrowserTabState>, activeTabId: String): TabMemorySummary = TabMemorySummary(
    total = tabs.size,
    live = tabs.count { !it.sleeping },
    sleeping = tabs.count { it.sleeping },
    frozen = tabs.count { it.frozen },
    pinned = tabs.count { it.pinned },
    incognito = tabs.count { it.incognito },
    releasable = tabsToSleep(tabs, activeTabId).size,
)

/** Размер base64-картинок, которые журнал ИИ держит в памяти и в файле профиля. */
fun aiLogImageBytes(logs: List<AiRequestTelemetryDto>): Long = logs.sumOf { log ->
    (log.promptImages.sumOf { it.dataUrl.length.toLong() } + log.responseImages.sumOf { it.dataUrl.length.toLong() })
}

/** Временный файл можно удалять, если к нему не обращались дольше [minAgeMs]: за это время операция уже завершилась. */
fun isStaleTemporaryFile(lastModifiedMs: Long, nowMs: Long, minAgeMs: Long): Boolean =
    lastModifiedMs > 0L && nowMs - lastModifiedMs >= minAgeMs
