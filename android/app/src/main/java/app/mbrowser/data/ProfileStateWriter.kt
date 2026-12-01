package app.mbrowser.data

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Coalesces bursts of session updates and keeps serialization and fsync off the browser thread. */
internal class ProfileStateWriter(private val write: (String, PersistedProfileState) -> Unit) : AutoCloseable {
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "MBrowser profile writer")
    }
    private val pending = linkedMapOf<String, PersistedProfileState>()
    private var inFlight: Pair<String, PersistedProfileState>? = null
    private var scheduled = false
    private var closed = false

    @Synchronized
    fun enqueue(profileId: String, snapshot: PersistedProfileState) {
        if (closed) return
        pending[profileId] = snapshot
        if (!scheduled) {
            scheduled = true
            executor.schedule(::drain, 150, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized
    fun flushNow(profileId: String? = null, snapshot: PersistedProfileState? = null) {
        if (closed) return
        if (profileId != null && snapshot != null) {
            pending[profileId] = snapshot
        }
        if (pending.isNotEmpty() && !executor.isShutdown) {
            executor.execute(::drain)
        }
    }

    @Synchronized
    fun latest(profileId: String): PersistedProfileState? =
        pending[profileId] ?: inFlight?.takeIf { it.first == profileId }?.second

    private fun drain() {
        while (true) {
            val next = synchronized(this) {
                val first = pending.entries.firstOrNull()
                if (first == null) {
                    scheduled = false
                    return
                }
                (first.key to first.value).also {
                    pending.remove(it.first)
                    inFlight = it
                }
            }
            try {
                write(next.first, next.second)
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
