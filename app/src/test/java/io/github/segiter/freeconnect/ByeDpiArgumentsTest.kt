package io.github.segiter.freeconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ByeDpiArgumentsTest {
    @Test
    fun preservesTheScreenshotProfileAndItsOptionOrder() {
        assertEquals(
            listOf("-d1", "-s1+s", "-d3+s", "-s6+s", "-d9+s", "-s12+s", "-d15+s",
                "-s20+s", "-d25+s", "-s30+s", "-d35+s", "-a1"),
            ByeDpiArguments.parse(ByeDpiArguments.youtube)
        )
    }

    @Test
    fun acceptsQuotedValuesAndBothShortAndLongOptions() {
        assertEquals(
            listOf("--hosts", ":one.example two.example", "-NXs", "-2", "--udp-fake=1", "-l:\\x00"),
            ByeDpiArguments.parse("ciadpi --hosts ':one.example two.example' -NXs -2 --udp-fake=1 -l:\\x00")
        )
    }

    @Test
    fun cannotReplaceTheManagedListenerOrReadDeviceFiles() {
        for (command in listOf("-i0.0.0.0", "-Xp8080", "--ip=0.0.0.0", "--por 9999",
            "-P /tmp/socket", "--hosts /tmp/list", "-- -p 1234", "-a99999", "-s", "-H ':unclosed")) {
            assertThrows(command, IllegalArgumentException::class.java) { ByeDpiArguments.parse(command) }
        }
    }
}
