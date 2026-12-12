package io.github.segiter.freeconnect

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

data class VideoSample(val parts: Int, val elapsedMillis: Long, val issue: String? = null) {
    val complete get() = parts == 2
    val detail get() = if (complete) "2/2 · 128 КиБ · ${elapsedMillis} мс"
        else "$parts/2 · ${issue ?: "ответ неполный"}"
}

internal object PartialVideoResponse {
    fun read(input: InputStream, start: Int, size: Int, onBody: () -> Unit = {}) {
        if (ProbeResult.fromStatusLine(readLine(input)) != ProbeResult.Reachable(206)) {
            throw IOException("Сервер не вернул диапазон видео")
        }
        val headers = mutableMapOf<String, String>()
        repeat(64) {
            val line = readLine(input)
            if (line.isEmpty()) {
                readBody(input, headers, start, size, onBody)
                return
            }
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        throw IOException("Слишком много заголовков")
    }

    private fun readBody(
        input: InputStream, headers: Map<String, String>, start: Int, size: Int, onBody: () -> Unit
    ) {
        val end = start + size - 1
        val prefix = "bytes $start-$end/"
        val range = headers["content-range"].orEmpty()
        val length = range.removePrefix(prefix).toLongOrNull() ?: 0L
        if (!range.startsWith(prefix) || length <= end ||
            headers["content-length"]?.toIntOrNull() != size ||
            headers["content-type"]?.startsWith("video/", ignoreCase = true) != true
        ) {
            throw IOException("Неожиданный диапазон видео")
        }
        onBody()
        val buffer = ByteArray(8192)
        var remaining = size
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted) throw IOException("Проверка прервана")
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) throw EOFException("Данные видео закончились раньше времени")
            remaining -= read
        }
    }
}

internal fun readLine(input: InputStream, limit: Int = 1024): String = buildString {
    repeat(limit) {
        val character = input.read()
        if (character < 0) throw EOFException()
        if (character == '\n'.code) return@buildString
        if (character != '\r'.code) append(character.toChar())
    }
    throw IOException("Invalid HTTP line")
}
