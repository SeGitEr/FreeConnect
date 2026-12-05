package io.github.segiter.freeconnect

import android.os.ParcelFileDescriptor
import android.content.Context
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class NativeEngine(private val ready: () -> Unit = {}) {
    companion object {
        init { System.loadLibrary("freeconnect") }
    }

    external fun openProxy(mode: Int, position: Int): Long
    external fun runProxy(descriptor: Int): Int
    external fun stopProxy(descriptor: Int)
    external fun closeProxy(descriptor: Int)
    external fun runTunnel(fd: Int, config: String): Int
    external fun stopTunnel()

    @Suppress("unused") // Invoked by the tunnel after its native initialization.
    fun onTunnelReady() = ready()
}

internal interface Relay : Closeable {
    val port: Int
    fun isRunning(): Boolean

    companion object {
        fun open(context: Context, strategy: Strategy, onExit: (Relay, Int?) -> Unit): Relay =
            strategy.arguments?.let { SocksProcess.byeDpi(context, ByeDpiArguments.parse(it), onExit) }
                ?: NativeRelay(context, strategy, onExit)
    }
}

private class NativeRelay(context: Context, strategy: Strategy, onExit: (Relay, Int?) -> Unit) : Relay {
    private val engine = NativeEngine()
    private val guard = Any()
    private var running = true
    private var stopping = false
    private val descriptor: Int
    private val nativePort: Int
    @Volatile private var bridge: TpwsBridge? = null
    override val port: Int get() = bridge?.port ?: nativePort
    private val worker: Thread

    init {
        check(inUse.compareAndSet(false, true)) { "Relay is still stopping" }
        val opened = engine.openProxy(strategy.preset.nativeMode, strategy.position)
        if (opened < 0) {
            inUse.set(false)
            throw IOException("Could not start local relay")
        }
        descriptor = (opened shr 16).toInt()
        nativePort = (opened and 0xffff).toInt()
        worker = thread(name = "freeconnect-relay") {
            var exitCode: Int? = null
            try {
                exitCode = engine.runProxy(descriptor)
            } finally {
                val unexpected = synchronized(guard) {
                    engine.closeProxy(descriptor)
                    running = false
                    inUse.set(false)
                    !stopping
                }
                bridge?.close()
                if (unexpected) onExit(this, exitCode)
            }
        }
        if (strategy.preset == AndroidPreset.TPWS) {
            try {
                bridge = TpwsBridge(context, nativePort)
                if (!isRunning()) throw IOException("tpws relay stopped during startup")
            } catch (error: Exception) {
                close()
                throw IOException("tpws startup failed", error)
            }
        }
    }

    override fun close() {
        bridge?.close()
        synchronized(guard) {
            stopping = true
            if (running) engine.stopProxy(descriptor)
        }
        worker.join(3000)
    }

    override fun isRunning(): Boolean = synchronized(guard) { running && (bridge?.isRunning() != false) }

    private companion object {
        val inUse = AtomicBoolean()
    }
}

internal class Tunnel(
    private val descriptor: ParcelFileDescriptor,
    relayPort: Int,
    onExit: (Tunnel) -> Unit
) : Closeable {
    private val ready = CountDownLatch(1)
    private val stopping = AtomicBoolean()
    private val initialized = AtomicBoolean()
    private val ended = AtomicBoolean()
    private val engine = NativeEngine {
        initialized.set(true)
        ready.countDown()
        if (stopping.get()) nativeStop()
    }

    private val config = """
        tunnel:
          mtu: 1500
        socks5:
          address: 127.0.0.1
          port: $relayPort
          udp: udp
        misc:
          log-level: error
          task-stack-size: 81920
    """.trimIndent()

    private val worker: Thread

    init {
        check(inUse.compareAndSet(false, true)) { "Tunnel is still stopping" }
        worker = thread(name = "freeconnect-tunnel") {
            try {
                engine.runTunnel(descriptor.fd, config)
            } finally {
                ended.set(true)
                runCatching { descriptor.close() }
                inUse.set(false)
                ready.countDown()
                if (!stopping.get()) onExit(this)
            }
        }
    }

    fun awaitReady(): Boolean =
        ready.await(4, TimeUnit.SECONDS) && initialized.get() && !ended.get()

    fun requestStop() {
        if (stopping.compareAndSet(false, true)) nativeStop()
    }

    override fun close() {
        requestStop()
        worker.join()
    }

    private fun nativeStop() {
        if (!ended.get()) engine.stopTunnel()
    }

    private companion object {
        val inUse = AtomicBoolean()
    }
}
