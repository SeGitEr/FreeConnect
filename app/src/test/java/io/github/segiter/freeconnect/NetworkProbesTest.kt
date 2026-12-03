package io.github.segiter.freeconnect

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkProbesTest {
    @Test
    fun healthyAndDeniedHttpResponsesAreDistinguished() {
        assertEquals(ProbeResult.Reachable(204), ProbeResult.fromStatusLine("HTTP/1.1 204 No Content"))
        assertEquals(ProbeResult.Reachable(302), ProbeResult.fromStatusLine("HTTP/1.0 302 Found"))
        assertEquals(ProbeResult.HttpError(403), ProbeResult.fromStatusLine("HTTP/1.1 403 Forbidden"))
        assertEquals(ProbeResult.Failure(ProbeStage.HTTP), ProbeResult.fromStatusLine("HTTP/1.1 2000"))
        assertEquals(ProbeResult.Failure(ProbeStage.HTTP), ProbeResult.fromStatusLine("html"))
    }
}
