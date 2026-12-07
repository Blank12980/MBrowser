package app.mbrowser.data

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Coalesces bursts of session updates and keeps serialization and fsync off the browser thread.
 *
 * Отложенная запись пропускается, если снимок равен последнему записанному: навигация и обновление
 * заголовков часто не меняют сохраняемое состояние, а запись переписывает файл профиля целиком.
 * [flushNow] (уход в фон) пишет всегда.
 */
class ProfileStateWriter(private val write: (String, PersistedProfileState) -> Unit) : AutoCloseable {
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "MBrowser profile writer")
    }
    private val pending = linkedMapOf<String, PersistedProfileState>()
    private val forced = mutableSetOf<String>()
    private val lastWritten = mutableMapOf<String, PersistedProfileState>()
    private var inFlight: Pair<String, PersistedProfileState>? = null
    private var scheduled = false
    private var closed = false

    @Synchronized
    fun enqueue(profileId: String, snapshot: PersistedProfileState) {
        if (closed) return
        pending[profileId] = snapshot
        if (!scheduled) {
            scheduled = true
            executor.schedule(::drain, COALESCE_DELAY_MS, TimeUnit.MILLISECONDS)
        }
    }

    private companion object {
        const val COALESCE_DELAY_MS = 150L
    }

    @Synchronized
    fun flushNow(profileId: String? = null, snapshot: PersistedProfileState? = null) {
        if (closed) return
        if (profileId != null && snapshot != null) {
            pending[profileId] = snapshot
        }
        forced += pending.keys
        if (pending.isNotEmpty() && !executor.isShutdown) {
            executor.execute(::drain)
        }
    }

    @Synchronized
    fun latest(profileId: String): PersistedProfileState? =
        pending[profileId] ?: inFlight?.takeIf { it.first == profileId }?.second

    private fun drain() {
        while (true) {
            var force = false
            var unchanged = false
            val next = synchronized(this) {
                val first = pending.entries.firstOrNull()
                if (first == null) {
                    scheduled = false
                    return
                }
                (first.key to first.value).also {
                    pending.remove(it.first)
                    force = forced.remove(it.first)
                    unchanged = !force && lastWritten[it.first] == it.second
                    inFlight = it
                }
            }
            try {
                if (!unchanged) {
                    // Сбой записи не должен останавливать очередь: снимок не помечается записанным и уйдёт снова.
                    val ok = runCatching { write(next.first, next.second) }.isSuccess
                    synchronized(this) { if (ok) lastWritten[next.first] = next.second else lastWritten.remove(next.first) }
                }
            } finally {
                synchronized(this) { inFlight = null }
            }
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        executor.shutdown()
    }
}
