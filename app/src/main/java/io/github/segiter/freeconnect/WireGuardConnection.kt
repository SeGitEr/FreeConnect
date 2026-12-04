package io.github.segiter.freeconnect

import android.content.Context
import android.content.Intent
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.Closeable

internal class WireGuardConnection(
    context: Context,
    onStopped: (WireGuardConnection) -> Unit
) : Closeable {
    private val appContext = context.applicationContext
    private val backend = GoBackend(appContext)
    private val tunnel = object : Tunnel {
        override fun getName() = "FreeConnect-WG"

        override fun onStateChange(newState: Tunnel.State) {
            if (newState == Tunnel.State.DOWN) onStopped(this@WireGuardConnection)
        }
    }

    fun start(config: Config) {
        check(backend.setState(tunnel, Tunnel.State.UP, config) == Tunnel.State.UP)
    }

    fun hasRecentHandshake(): Boolean {
        val stats = backend.getStatistics(tunnel)
        return stats.peers().any { key ->
            val latest = stats.peer(key)?.latestHandshakeEpochMillis() ?: 0L
            latest > 0L && System.currentTimeMillis() - latest <= 180_000L
        }
    }

    override fun close() {
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
        } finally {
            // The upstream service may also have been started during a failed setup.
            appContext.stopService(Intent(appContext, GoBackend.VpnService::class.java))
        }
    }
}
