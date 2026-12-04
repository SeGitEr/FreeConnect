package io.github.segiter.freeconnect

import android.content.Context
import android.util.AtomicFile
import com.wireguard.config.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

internal object WireGuardConfig {
    private const val maxBytes = 64 * 1024

    fun read(input: InputStream): Config {
        val content = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            require(content.size() + read <= maxBytes)
            content.write(buffer, 0, read)
        }
        val text = content.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
        require('\u0000' !in text)
        val config = text.reader().buffered().use(Config::parse)
        require(config.getInterface().addresses.isNotEmpty())
        require(config.peers.any { it.endpoint.isPresent && it.allowedIps.isNotEmpty() })
        return config
    }
}

internal class WireGuardProfile(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "wireguard.conf"))

    fun exists(): Boolean = synchronized(lock) { file.baseFile.isFile }

    fun load(): Config? = synchronized(lock) {
        try {
            file.openRead().use(WireGuardConfig::read)
        } catch (_: FileNotFoundException) {
            null
        }
    }

    fun import(input: InputStream) {
        val config = WireGuardConfig.read(input)
        synchronized(lock) {
            val output = file.startWrite()
            try {
                output.write(config.toWgQuickString().toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }
    }

    private companion object {
        val lock = Any()
    }
}
