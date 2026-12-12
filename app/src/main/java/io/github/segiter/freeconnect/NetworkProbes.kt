package io.github.segiter.freeconnect

import android.net.Network
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class ServiceTarget(val label: String, val host: String, val path: String) {
    YOUTUBE("YouTube", "www.youtube.com", "/generate_204"),
    DISCORD("Discord", "discord.com", "/api/v10/gateway"),
    TELEGRAM("Telegram", "web.telegram.org", "/")
}

enum class ProbeStage(val label: String) {
    DNS("DNS"), ROUTE("Маршрут"), TCP("TCP"), PROXY("Прокси"), SOCKS("SOCKS5"),
    UPSTREAM("TCP через прокси"), TLS("TLS"), HTTP("HTTP"), DATA("Данные"), CHECK("Проверка")
}

sealed interface ProbeResult {
    val detail: String

    data class Reachable(val code: Int) : ProbeResult {
        override val detail get() = "HTTP $code"
    }

    data class HttpError(val code: Int) : ProbeResult {
        override val detail get() = "HTTP $code"
    }

    data class Failure(val stage: ProbeStage, val timeout: Boolean = false, val socksCode: Int? = null) : ProbeResult {
        override val detail get() = when {
            timeout -> "${stage.label} · тайм-аут"
            socksCode == 4 -> "${stage.label} · SOCKS 4: узел недоступен"
            socksCode != null -> "${stage.label} · SOCKS $socksCode"
            else -> "${stage.label} · ошибка"
        }
    }

    companion object {
        fun fromStatusLine(line: String): ProbeResult {
            val code = Regex("""^HTTP/1\.[01] ([1-5]\d\d)(?: |$)""")
                .find(line)?.groupValues?.get(1)?.toInt() ?: return Failure(ProbeStage.HTTP)
            return if (code in 200..399) Reachable(code) else HttpError(code)
        }
    }
}

internal data class NetworkDiagnostics(
    val services: Map<ServiceTarget, ProbeResult>,
    val videoServers: Map<String, ProbeResult> = emptyMap()
) {
    val videoSummary get() = videoServers.entries.joinToString(", ") { (host, result) ->
        "$host ${result.detail}"
    }
}

object NetworkProbes {
    private val tls = SSLSocketFactory.getDefault() as SSLSocketFactory
    private const val attemptTimeout = 3200
    private const val totalTimeout = 9L

    private class Progress {
        @Volatile
        var stage = ProbeStage.DNS
    }

    fun all(
        network: Network,
        port: Int?,
        quick: Boolean = false,
        routed: (InetAddress) -> Boolean = { true }
    ): Map<ServiceTarget, ProbeResult> = diagnostics(network, port, quick, routed = routed).services

    internal fun diagnostics(
        network: Network,
        port: Int?,
        quick: Boolean = false,
        includeVideoServers: Boolean = false,
        routed: (InetAddress) -> Boolean = { true }
    ): NetworkDiagnostics {
        val endpoints = ServiceTarget.entries.associate { it.host to it.path }.toMutableMap()
        val mediaHosts = if (includeVideoServers) {
            listOf("redirector.googlevideo.com", "manifest.googlevideo.com")
        } else emptyList()
        for (host in mediaHosts) endpoints[host] = "/"
        val workers = Executors.newFixedThreadPool(endpoints.size)
        return try {
            val targets = endpoints.keys.associateWith { Progress() }
            val jobs = workers.invokeAll(
                targets.map { (host, progress) ->
                    Callable { check(host, endpoints.getValue(host), network, port, progress, routed, quick) }
                },
                if (quick) 5L else totalTimeout,
                TimeUnit.SECONDS
            )
            val results = targets.entries.zip(jobs).associate { (entry, job) ->
                entry.key to if (job.isCancelled) ProbeResult.Failure(entry.value.stage, timeout = true)
                    else runCatching { job.get() }.getOrDefault(ProbeResult.Failure(ProbeStage.CHECK))
            }
            NetworkDiagnostics(
                ServiceTarget.entries.associateWith { results.getValue(it.host) },
                mediaHosts.associateWith { results.getValue(it) }
            )
        } finally {
            workers.shutdownNow()
        }
    }

    fun summary(results: Map<ServiceTarget, ProbeResult>): String {
        val count = results.values.count { it is ProbeResult.Reachable }
        val points = results.entries.joinToString(", ") { (target, result) ->
            "${target.label} ${result.detail}"
        }
        return "HTTPS $count/${ServiceTarget.entries.size} · $points"
    }

    fun videoSample(network: Network, port: Int?): VideoSample {
        // Public Android Media3 test video.
        val host = "storage.googleapis.com"
        val path = "/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"
        val size = 64 * 1024
        val started = System.nanoTime()
        val worker = Executors.newSingleThreadExecutor()
        val result = AtomicReference(VideoSample(0, 0))
        val progress = Progress()
        return try {
            val check = worker.submit {
                var parts = 0
                try {
                    val addresses = network.getAllByName(host)
                    val address = addresses.firstOrNull { it is Inet4Address }
                        ?: addresses.firstOrNull() ?: throw IOException("DNS")
                    for (start in listOf(0, size)) {
                        response(host, path, network, address, port, progress, 3000,
                            "bytes=$start-${start + size - 1}") { input ->
                            PartialVideoResponse.read(input, start, size) { progress.stage = ProbeStage.DATA }
                        }
                        parts++
                        result.set(VideoSample(parts, elapsedSince(started)))
                    }
                } catch (_: SocketTimeoutException) {
                    result.set(VideoSample(parts, elapsedSince(started), "${progress.stage.label} · тайм-аут"))
                } catch (_: IOException) {
                    result.set(VideoSample(parts, elapsedSince(started), "${progress.stage.label} · ошибка"))
                }
            }
            check.get(7, TimeUnit.SECONDS)
            result.get()
        } catch (_: TimeoutException) {
            result.get().copy(elapsedMillis = elapsedSince(started), issue = "${progress.stage.label} · тайм-аут")
        } catch (_: ExecutionException) {
            result.get().copy(elapsedMillis = elapsedSince(started), issue = "данные недоступны")
        } finally {
            worker.shutdownNow()
        }
    }

    private fun elapsedSince(start: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    private fun check(
        host: String,
        path: String,
        network: Network,
        port: Int?,
        progress: Progress,
        routed: (InetAddress) -> Boolean,
        quick: Boolean
    ): ProbeResult {
        val resolved = try {
            network.getAllByName(host).toList().distinct()
        } catch (_: IOException) {
            return ProbeResult.Failure(ProbeStage.DNS)
        }
        if (resolved.isEmpty()) return ProbeResult.Failure(ProbeStage.DNS)
        val addresses = resolved.filter(routed)
        val first = addresses.firstOrNull() ?: return ProbeResult.Failure(ProbeStage.ROUTE)
        val alternateFamily = addresses.firstOrNull { it.javaClass != first.javaClass }
        val candidates = (listOfNotNull(first, alternateFamily) + addresses).distinct().take(if (quick) 2 else 3)
        var failure: ProbeResult.Failure? = null
        for (address in candidates) {
            if (Thread.currentThread().isInterrupted) break
            val result = checkAddress(host, path, network, address, port, progress, if (quick) 2000 else attemptTimeout)
            if (result !is ProbeResult.Failure) return result
            if (failure == null || result.stage >= failure.stage) failure = result
        }
        return failure ?: ProbeResult.Failure(ProbeStage.CHECK, timeout = true)
    }

    private fun checkAddress(
        host: String, path: String, network: Network, address: InetAddress, port: Int?,
        progress: Progress, timeout: Int
    ): ProbeResult {
        return try {
            response(host, path, network, address, port, progress, timeout) { input ->
                ProbeResult.fromStatusLine(readLine(input, 256))
            }
        } catch (_: SocketTimeoutException) {
            ProbeResult.Failure(progress.stage, timeout = true)
        } catch (error: SocksReplyException) {
            ProbeResult.Failure(progress.stage, socksCode = error.code)
        } catch (_: IOException) {
            ProbeResult.Failure(progress.stage)
        }
    }

    private fun <T> response(
        host: String, path: String, network: Network, address: InetAddress,
        port: Int?, progress: Progress, timeout: Int, range: String? = null,
        read: (InputStream) -> T
    ): T {
        progress.stage = if (port == null) ProbeStage.TCP else ProbeStage.PROXY
        return Socket(Proxy.NO_PROXY).use { socket ->
            socket.soTimeout = timeout
            if (port == null) {
                network.bindSocket(socket)
                socket.connect(InetSocketAddress(address, 443), timeout)
            } else {
                socket.connect(InetSocketAddress("127.0.0.1", port), timeout)
                progress.stage = ProbeStage.SOCKS
                LocalSocks.connect(socket.inputStream, socket.outputStream, address, 443) {
                    progress.stage = ProbeStage.UPSTREAM
                }
            }
            progress.stage = ProbeStage.TLS
            (tls.createSocket(socket, host, 443, true) as SSLSocket).use { secure ->
                secure.soTimeout = timeout
                secure.sslParameters = secure.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                    serverNames = listOf(SNIHostName(host))
                }
                secure.startHandshake()
                progress.stage = ProbeStage.HTTP
                val request = buildString {
                    append("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n")
                    if (range != null) append("Range: $range\r\n")
                    append("\r\n")
                }
                secure.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                secure.outputStream.flush()
                read(BufferedInputStream(secure.inputStream))
            }
        }
    }
}
