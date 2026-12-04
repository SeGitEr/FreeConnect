package io.github.segiter.freeconnect

import com.wireguard.config.BadConfigException
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WireGuardConfigTest {
    private val privateKey = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
    private val peerKey = Base64.getEncoder().encodeToString(ByteArray(32) { 11 })
    private val client = """
        [Interface]
        PrivateKey = $privateKey
        Address = 192.0.2.2/32

        [Peer]
        PublicKey = $peerKey
        Endpoint = 198.51.100.1:51820
        AllowedIPs = 0.0.0.0/0, ::/0
    """.trimIndent()

    @Test
    fun acceptsClientProfileAndPreservesRoutes() {
        val config = WireGuardConfig.read(("\uFEFF" + client.replace("\n", "\r\n")).byteInputStream())
        val peer = config.peers.single()
        assertEquals(2, peer.allowedIps.size)
        assertEquals(51820, peer.endpoint.get().port)
        val saved = config.toWgQuickString()
        assertTrue(saved == WireGuardConfig.read(saved.byteInputStream()).toWgQuickString())
    }

    @Test
    fun rejectsCommandsAndProfilesWithoutAClientEndpoint() {
        assertThrows(BadConfigException::class.java) {
            WireGuardConfig.read(client.replace("[Peer]", "PostUp = unused\n[Peer]").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            WireGuardConfig.read(client.lineSequence().filterNot { it.startsWith("Endpoint") }
                .joinToString("\n").byteInputStream())
        }
    }

    @Test
    fun rejectsOversizedInputBeforeParsing() {
        assertThrows(IllegalArgumentException::class.java) {
            WireGuardConfig.read(ByteArray(64 * 1024 + 1).inputStream())
        }
    }
}
