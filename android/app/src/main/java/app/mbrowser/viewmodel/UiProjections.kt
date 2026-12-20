package app.mbrowser.viewmodel

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow

/**
 * Крупное состояние UI целиком пересоздаётся при каждом изменении любого поля. Поля ниже меняются
 * несколько раз в секунду (прогресс загрузки, стрим ответа ассистента, журнал, счётчики блокировок,
 * прогресс архива), поэтому корневой экран подписан на [withoutLiveFields], а эти значения читают
 * только листовые composable-функции через отдельные потоки ViewModel.
 */
private val liveFieldDefaults = MBrowserUiState()

internal fun MBrowserUiState.withoutLiveFields(): MBrowserUiState = copy(
    pageProgress = liveFieldDefaults.pageProgress,
    tabPageProgress = liveFieldDefaults.tabPageProgress,
    activePageLoads = liveFieldDefaults.activePageLoads,
    downloads = liveFieldDefaults.downloads,
    adBlockConfig = adBlockConfig.copy(totalBlockedCount = 0L),
    translationProgress = liveFieldDefaults.translationProgress,
    imageTranslationStatuses = liveFieldDefaults.imageTranslationStatuses,
    agentLiveReply = liveFieldDefaults.agentLiveReply,
    appLogs = liveFieldDefaults.appLogs,
    blockedEvents = liveFieldDefaults.blockedEvents,
    archiveProgress = liveFieldDefaults.archiveProgress,
)

/** Грубое состояние загрузки: меняется при старте и остановке, а не при каждом шаге прогресса. */
data class PageLoadStatus(
    /** Идёт переход с оверлеем загрузки. */
    val hasTransition: Boolean = false,
    /** Показывать «Остановить» вместо «Обновить». */
    val isLoading: Boolean = false,
)

internal fun MBrowserUiState.pageLoadStatus(): PageLoadStatus {
    val transition = activePageLoad != null
    return PageLoadStatus(hasTransition = transition, isLoading = transition || pageProgress in 1..99)
}

/**
 * Проекция [StateFlow]: `value` считается из источника синхронно, поэтому чтение сразу после обновления
 * не отстаёт, а подписчики получают только реальные изменения результата.
 */
internal fun <T, R> StateFlow<T>.mapState(transform: (T) -> R): StateFlow<R> = MappedStateFlow(this, transform)

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class MappedStateFlow<T, R>(
    private val source: StateFlow<T>,
    private val transform: (T) -> R,
) : StateFlow<R> {
    override val value: R get() = transform(source.value)

    override val replayCache: List<R> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        var hasLast = false
        var last: R? = null
        source.collect { upstream ->
            val next = transform(upstream)
            if (!hasLast || next != last) {
                hasLast = true
                last = next
                collector.emit(next)
            }
        }
    }
}
