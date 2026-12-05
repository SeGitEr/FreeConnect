package io.github.segiter.freeconnect

import android.content.Context
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class SocksProcess(
    context: Context,
    executable: String,
    private val engine: String,
    arguments: (Int) -> List<String>,
    onExit: ((Relay, Int?) -> Unit)? = null
) : Relay {
    private val closed = AtomicBoolean()
    override val port: Int = ServerSocket(0, 1, loopback).use { it.localPort }
    private val process: Process

    init {
        val binary = File(context.applicationInfo.nativeLibraryDir, executable)
        if (!binary.canExecute()) throw IOException("Файл движка $engine недоступен")
        val child = ProcessBuilder(listOf(binary.absolutePath) + arguments(port))
            .directory(context.cacheDir).redirectErrorStream(true).start()
        try {
            thread(name = "$engine-output", isDaemon = true) {
                runCatching { child.inputStream.use { stream ->
                    val buffer = ByteArray(4096)
                    while (stream.read(buffer) >= 0) Unit
                } }
            }
            awaitListener(child)
            process = child
            if (onExit != null) {
                thread(name = "$engine-monitor", isDaemon = true) {
                    val exitCode = child.waitFor()
                    if (!closed.get()) onExit(this, exitCode)
                }
            }
        } catch (error: Exception) {
            stop(child)
            throw error
        }
    }

    private fun awaitListener(child: Process) {
        repeat(40) {
            if (!child.isAlive) throw IOException("$engine завершился с кодом ${child.exitValue()}")
            val ready = runCatching {
                Socket().use { probe ->
                    probe.connect(InetSocketAddress(loopback, port), 150)
                    probe.soTimeout = 200
                    probe.outputStream.write(byteArrayOf(5, 1, 0))
                    val response = DataInputStream(probe.inputStream)
                    response.readUnsignedByte() == 5 && response.readUnsignedByte() == 0
                }
            }.getOrDefault(false)
            if (ready && child.isAlive) return
            Thread.sleep(50)
        }
        throw IOException("$engine не открыл локальный прокси")
    }

    override fun isRunning() = !closed.get() && process.isAlive

    override fun close() {
        if (closed.compareAndSet(false, true)) stop(process)
    }

    private fun stop(child: Process) {
        child.destroy()
        try {
            if (!child.waitFor(1, TimeUnit.SECONDS)) {
                child.destroyForcibly()
                child.waitFor(1, TimeUnit.SECONDS)
            }
        } catch (_: InterruptedException) {
            child.destroyForcibly()
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        private val loopback = InetAddress.getByName("127.0.0.1")

        fun byeDpi(context: Context, arguments: List<String>, onExit: ((Relay, Int?) -> Unit)? = null) =
            SocksProcess(context, "libciadpi_exec.so", "ByeDPI", { port ->
                listOf("--ip", "127.0.0.1", "--port", port.toString(), "--max-conn", "128") + arguments
            }, onExit)
    }
}
