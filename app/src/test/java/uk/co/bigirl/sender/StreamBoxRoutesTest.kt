package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StreamBoxRoutesTest {
    @Test
    fun recordingsAndMonitorUseAuthenticatedWebProxyOnBothHosts() {
        assertEquals(
            "http://192.168.1.27/recordings/",
            streamBoxUrl(StreamBoxPage.RECORDINGS, streamBoxHosts[0]),
        )
        assertEquals(
            "http://100.68.249.56/recordings/",
            streamBoxUrl(StreamBoxPage.RECORDINGS, streamBoxHosts[1]),
        )
        assertEquals("http://192.168.1.27/", streamBoxUrl(StreamBoxPage.MONITOR, streamBoxHosts[0]))
    }

    @Test
    fun rejectsUnrecognisedHost() {
        assertThrows(IllegalArgumentException::class.java) {
            streamBoxUrl(StreamBoxPage.RECORDINGS, "example.com")
        }
    }
}
