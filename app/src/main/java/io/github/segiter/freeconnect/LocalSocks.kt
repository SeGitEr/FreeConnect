package io.github.segiter.freeconnect

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress

internal class SocksReplyException(val code: Int) : IOException("SOCKS5 reply $code")

internal object LocalSocks {
    fun connect(
        input: InputStream,
        output: OutputStream,
        address: InetAddress,
        port: Int,
        onConnectRequest: () -> Unit = {}
    ) {
        val reply = DataInputStream(input)
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        if (reply.readUnsignedByte() != 5 || reply.readUnsignedByte() != 0) {
            throw IOException("SOCKS5 authentication method")
        }

        onConnectRequest()
        val destination = address.address
        val type: Byte = if (destination.size == 4) 1 else 4
        output.write(
            byteArrayOf(5, 1, 0, type) + destination +
                byteArrayOf((port ushr 8).toByte(), port.toByte())
        )
        output.flush()
        if (reply.readUnsignedByte() != 5) throw IOException("SOCKS5 response version")
        val code = reply.readUnsignedByte()
        if (code != 0) throw SocksReplyException(code)
        if (reply.readUnsignedByte() != 0) throw IOException("SOCKS5 reserved byte")
        val size = when (reply.readUnsignedByte()) {
            1 -> 4
            4 -> 16
            3 -> reply.readUnsignedByte()
            else -> throw IOException("SOCKS5 response address type")
        }
        reply.readFully(ByteArray(size + 2))
    }
}
