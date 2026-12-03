package io.github.segiter.freeconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZapretImportTest {
    private val compatible =
        "--filter-tcp=443 --dpi-desync=multisplit --dpi-desync-split-pos=23"

    @Test
    fun acceptsOnlyTheBoundedPlainMultisplitSubset() {
        assertEquals(ImportResult.Compatible(23), ZapretImport.parse("\uFEFF# comment\n$compatible"))
        assertTrue(ZapretImport.parse(compatible.replace("=23", "=513")) is ImportResult.Reference)
        assertTrue(ZapretImport.parse("$compatible --dpi-desync-split-pos=25") is ImportResult.Reference)
    }

    @Test
    fun windowsBatchWithExtraRulesCanOnlyBeInspected() {
        val batch = """
            @echo off
            call service.bat
            start "" "%BIN%winws.exe" $compatible --new ^
            --filter-udp=443 --dpi-desync=fake --dpi-desync-fake-quic="%BIN%payload.bin"
        """.trimIndent()
        val result = ZapretImport.parse(batch) as ImportResult.Reference
        assertEquals(2, result.ruleCount)
        assertTrue("dpi-desync-fake-quic" in result.options)
        assertTrue(ZapretImport.parse("echo dangerous && $compatible") is ImportResult.Reference)
    }

    @Test
    fun inputLimitAndBinaryFilesAreRejected() {
        val oversized = (compatible + " ".repeat(65_536)).byteInputStream()
        assertEquals(ImportResult.Invalid, ZapretImport.read(oversized))
        assertEquals(ImportResult.Invalid, ZapretImport.parse("$compatible\u0000"))
    }
}
