package io.github.segiter.freeconnect

import android.content.Context
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Runs upstream tpws under the app UID. Both backends listen on loopback.
 * SOCKS CONNECT goes to tpws; UDP ASSOCIATE stays on the existing relay.
 * Neither proxy terminates or decrypts TLS.
 */
internal class TpwsBridge(context: Context, private val udpPort: Int) : Closeable {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val closed = AtomicBoolean(false)
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = Executors.newCachedThreadPool()
    private val slots = Semaphore(64)
    private val listener = ServerSocket(0, 32, loopback)
    val port: Int = listener.localPort
    private val process: SocksProcess

    init {
        var started: SocksProcess? = null
        try {
            started = SocksProcess(context, "libtpws_exec.so", "Zapret TPWS", { port ->
                listOf("--socks", "--bind-addr=127.0.0.1", "--port=$port", "--split-pos=1,host+1")
            })
            process = started
            thread(name = "tpws-socks-bridge", isDaemon = true) {
                acceptLoop()
            }
        } catch (error: Exception) {
            started?.close()
            runCatching { listener.close() }
            workers.shutdownNow()
            throw IOException("Could not start upstream tpws", error)
        }
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val client = try { listener.accept() } catch (_: IOException) { break }
            if (!slots.tryAcquire()) { client.close(); continue }
            clients.add(client)
            try {
                workers.execute {
                    try { handle(client) } finally {
                        clients.remove(client)
                        runCatching { client.close() }
                        slots.release()
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                clients.remove(client)
                runCatching { client.close() }
                slots.release()
            }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 5000
            val input = DataInputStream(client.inputStream)
            val output = client.outputStream
            if (input.readUnsignedByte() != 5) return
            val methods = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            if (0.toByte() !in methods) { output.write(byteArrayOf(5, -1)); return }
            output.write(byteArrayOf(5, 0))
            output.flush()
            val header = ByteArray(4).also { input.readFully(it) }
            if (header[0] != 5.toByte() || header[2] != 0.toByte()) return
            val command = header[1].toInt()
            if (command != 1 && command != 3) {
                output.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0))
                return
            }
            val address = when (header[3].toInt()) {
                1 -> ByteArray(4).also { input.readFully(it) }
                4 -> ByteArray(16).also { input.readFully(it) }
                3 -> {
                    val length = input.readUnsignedByte()
                    byteArrayOf(length.toByte()) + ByteArray(length).also { input.readFully(it) }
                }
                else -> return
            }
            val destinationPort = ByteArray(2).also { input.readFully(it) }
            Socket().use { backend ->
                clients.add(backend)
                try {
                    val target = if (command == 3) udpPort else process.port
                    backend.connect(InetSocketAddress(loopback, target), 3000)
                    backend.soTimeout = 5000
                    val remote = DataInputStream(backend.inputStream)
                    backend.outputStream.write(byteArrayOf(5, 1, 0))
                    if (remote.readUnsignedByte() != 5 || remote.readUnsignedByte() != 0)
                        throw IOException("Backend SOCKS authentication")
                    backend.outputStream.write(header + address + destinationPort)
                    backend.outputStream.flush()
                    client.soTimeout = 0
                    backend.soTimeout = 0
                    val upload = workers.submit {
                        try {
                            input.copyTo(backend.outputStream)
                            backend.shutdownOutput()
                        } catch (_: IOException) {
                            runCatching { backend.close() }
                        }
                    }
                    try {
                        remote.copyTo(output)
                        runCatching { client.shutdownOutput() }
                    } finally {
                        runCatching { client.close() }
                        runCatching { backend.close() }
                        upload.cancel(true)
                    }
                } finally {
                    clients.remove(backend)
                }
            }
        } catch (_: Exception) {
            // Close failed connections rather than fabricating a successful reply.
        }
    }

    fun isRunning() = !closed.get() && process.isRunning() && !listener.isClosed

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        clients.forEach { runCatching { it.close() } }
        workers.shutdownNow()
        process.close()
    }
}
