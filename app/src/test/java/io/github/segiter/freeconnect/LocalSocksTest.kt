package io.github.segiter.freeconnect

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSocksTest {
    @Test
    fun sendsNumericAddressAndLeavesPayloadForTls() {
        val input = ByteArrayInputStream(byteArrayOf(5, 0, 5, 0, 0, 1, 0, 0, 0, 0, 0, 0, 22))
        val output = ByteArrayOutputStream()

        LocalSocks.connect(input, output, InetAddress.getByName("192.0.2.10"), 443)

        assertArrayEquals(
            byteArrayOf(5, 1, 0, 5, 1, 0, 1, 192.toByte(), 0, 2, 10, 1, 187.toByte()),
            output.toByteArray()
        )
        assertEquals(22, input.read())
    }

    @Test
    fun sendsIpv6AndReportsTheProxyStatusOnFailure() {
        val input = ByteArrayInputStream(byteArrayOf(5, 0, 5, 4))
        val output = ByteArrayOutputStream()
        val address = InetAddress.getByName("2001:db8::1")
        var requested = false

        val failure = assertThrows(SocksReplyException::class.java) {
            LocalSocks.connect(input, output, address, 443) { requested = true }
        }

        assertTrue(requested)
        assertEquals(4, failure.code)
        assertArrayEquals(
            byteArrayOf(5, 1, 0, 5, 1, 0, 4) + address.address + byteArrayOf(1, 187.toByte()),
            output.toByteArray()
        )
    }

    @Test
    fun failedGreetingDoesNotEnterTheDestinationConnectionStage() {
        var requested = false
        assertThrows(IOException::class.java) {
            LocalSocks.connect(
                ByteArrayInputStream(byteArrayOf(5, 0xff.toByte())),
                ByteArrayOutputStream(),
                InetAddress.getByName("192.0.2.10"),
                443
            ) { requested = true }
        }
        assertFalse(requested)
    }
}
