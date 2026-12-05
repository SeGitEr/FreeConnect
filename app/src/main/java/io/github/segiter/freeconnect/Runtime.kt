package io.github.segiter.freeconnect

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

enum class Phase { OFF, STARTING, ACTIVE, STOPPING, ERROR }

data class ConnectionState(
    val phase: Phase = Phase.OFF,
    val network: NetworkKind = NetworkKind.OFFLINE,
    val strategy: Strategy? = null,
    val checking: Boolean = false,
    val probes: Map<ServiceTarget, ProbeResult> = emptyMap(),
    val video: VideoSample? = null,
    val error: String? = null,
    val wireGuard: Boolean = false,
    val wireGuardHandshake: Boolean? = null
)

object Runtime {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val events = ArrayDeque<String>()

    @Volatile
    var state = ConnectionState()
        private set

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun publish(next: ConnectionState) {
        state = next
        notifyListeners()
    }

    fun record(event: String) {
        synchronized(events) {
            if (events.size >= 60) events.removeFirst()
            events.addLast(event)
        }
        notifyListeners()
    }

    fun journal(): List<String> = synchronized(events) { events.reversed().toList() }

    private fun notifyListeners() {
        main.post { listeners.forEach { it() } }
    }
}
