package io.github.segiter.freeconnect

import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class ServiceTarget(val label: String, val host: String, val path: String) {
    YOUTUBE("YouTube", "www.youtube.com", "/generate_204"),
    DISCORD("Discord", "discord.com", "/api/v10/gateway"),
    TELEGRAM("Telegram", "web.telegram.org", "/")
}

sealed interface ProbeResult {
    sealed interface Http : ProbeResult { val code: Int }
    data class Reachable(override val code: Int) : Http
    data class HttpError(override val code: Int) : Http
    data object TimedOut : ProbeResult
    data object TlsError : ProbeResult
    data object Unreachable : ProbeResult

    companion object {
        fun fromStatusLine(line: String): ProbeResult {
            val code = Regex("""^HTTP/1\.[01] ([1-5]\d\d)(?: |$)""")
                .find(line)?.groupValues?.get(1)?.toInt() ?: return Unreachable
            return if (code in 200..399) Reachable(code) else HttpError(code)
        }
    }
}

object NetworkProbes {
    private val tls = SSLSocketFactory.getDefault() as SSLSocketFactory
    private const val timeout = 3200

    fun all(port: Int?): Map<ServiceTarget, ProbeResult> {
        val workers = Executors.newFixedThreadPool(ServiceTarget.entries.size)
        return try {
            val targets = ServiceTarget.entries
            val jobs = workers.invokeAll(targets.map { Callable { check(it, port) } }, 8, TimeUnit.SECONDS)
            targets.zip(jobs).associate { (target, job) ->
                target to if (job.isCancelled) ProbeResult.TimedOut else runCatching { job.get() }
                    .getOrDefault(ProbeResult.Unreachable)
            }
        } finally {
            workers.shutdownNow()
        }
    }

    private fun check(target: ServiceTarget, port: Int?): ProbeResult = try {
        val proxy = port?.let { Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", it)) }
        val endpoint = if (proxy == null) InetSocketAddress(target.host, 443)
            else InetSocketAddress.createUnresolved(target.host, 443)
        Socket(proxy ?: Proxy.NO_PROXY).use { socket ->
            socket.soTimeout = timeout
            socket.connect(endpoint, timeout)
            (tls.createSocket(socket, target.host, 443, true) as SSLSocket).use { secure ->
                secure.soTimeout = timeout
                secure.sslParameters = secure.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                    serverNames = listOf(SNIHostName(target.host))
                }
                secure.startHandshake()
                val request = "GET ${target.path} HTTP/1.1\r\nHost: ${target.host}\r\nConnection: close\r\n\r\n"
                secure.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                secure.outputStream.flush()

                val input = secure.inputStream
                val line = buildString {
                    repeat(256) {
                        val character = input.read()
                        if (character < 0) throw EOFException()
                        if (character.toChar() == '\n') return@buildString
                        if (character.toChar() != '\r') append(character.toChar())
                    }
                    throw IOException("Invalid status line")
                }
                ProbeResult.fromStatusLine(line)
            }
        }
    } catch (_: SocketTimeoutException) {
        ProbeResult.TimedOut
    } catch (_: SSLException) {
        ProbeResult.TlsError
    } catch (_: IOException) {
        ProbeResult.Unreachable
    }
}
