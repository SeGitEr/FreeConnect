package io.github.segiter.freeconnect

import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class VideoSampleTest {
    @Test
    fun reportsBodyStageOnlyAfterTheServerConfirmsTheRange() {
        var readingBody = false
        assertThrows(IOException::class.java) {
            PartialVideoResponse.read(response("206 Partial Content", "bytes 0-3/16", "data"), 8, 4) {
                readingBody = true
            }
        }
        assertFalse(readingBody)
        assertThrows(IOException::class.java) {
            PartialVideoResponse.read(response("206 Partial Content", "bytes 8-11/16", "da"), 8, 4) {
                readingBody = true
            }
        }
        assertTrue(readingBody)
    }

    @Test
    fun readsTheEntireRequestedRange() {
        PartialVideoResponse.read(response("206 Partial Content", "bytes 8-11/16", "data"), 8, 4)
    }

    @Test
    fun rejectsSuccessfulStatusWithWrongRangeOrIncompleteBody() {
        for (input in listOf(
            response("200 OK", "bytes 8-11/16", "data"),
            response("206 Partial Content", "bytes 0-3/16", "data"),
            response("206 Partial Content", "bytes 8-11/16", "da")
        )) {
            assertThrows(IOException::class.java) { PartialVideoResponse.read(input, 8, 4) }
        }
    }

    private fun response(status: String, range: String, body: String) =
        ("HTTP/1.1 $status\r\nContent-Type: video/mp4\r\nContent-Range: $range\r\n" +
            "Content-Length: 4\r\n\r\n$body").byteInputStream()
}
