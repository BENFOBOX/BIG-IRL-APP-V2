package uk.co.bigirl.sender

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedTailnetProbeTest {
    private fun throughFakeProxy(
        denyAuth: Boolean = false,
        httpStatus: Int = 200,
        declaredLength: Int? = null,
        body: String = "{}",
        method: String = "GET",
        path: String = "/status",
        action: (Int) -> Boolean,
    ): Boolean {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val responseCount = if (
                    method == "POST" && path == "/session/stop" &&
                    body.contains("\"recording_open\":true")
                ) 2 else 1
                val peer = executor.submit {
                    repeat(responseCount) {
                        server.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val input = DataInputStream(socket.getInputStream())
                            val output = socket.getOutputStream()
                            fun expect(vararg bytes: Int) = bytes.forEach {
                                check(input.readUnsignedByte() == it)
                            }
                            expect(5, 1, 2)
                            output.write(byteArrayOf(5, 2))
                            output.flush()
                            expect(1)
                            val user = ByteArray(input.readUnsignedByte()).also(input::readFully)
                            val password = ByteArray(input.readUnsignedByte()).also(input::readFully)
                            check(String(user) == "bigirl" && String(password) == "test-secret")
                            output.write(byteArrayOf(1, if (denyAuth) 1 else 0))
                            output.flush()
                            if (!denyAuth) {
                                expect(5, 1, 0, 1, 100, 68, 249, 56, 31, 146)
                                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 1))
                                output.flush()
                                val request = StringBuilder()
                                while (!request.endsWith("\r\n\r\n")) {
                                    val next = input.read()
                                    check(next >= 0 && request.length < 1_024)
                                    request.append(next.toChar())
                                }
                                check(request.startsWith("$method $path HTTP/1.1\r\n"))
                                val actualLength = declaredLength ?: body.toByteArray().size
                                output.write(
                                    "HTTP/1.1 $httpStatus test\r\nContent-Length: $actualLength\r\n\r\n$body"
                                        .toByteArray(),
                                )
                                output.flush()
                            }
                        }
                    }
                }
                val result = action(server.localPort)
                peer.get(10, TimeUnit.SECONDS)
                return result
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun connectsOnlyThroughAuthenticatedProxyToNano() {
        assertTrue(throughFakeProxy { readNanoStatus(it, "test-secret") == "{}" })
        assertFalse(throughFakeProxy(httpStatus = 503) {
            runCatching { readNanoStatus(it, "test-secret") }.isSuccess
        })
        assertFalse(throughFakeProxy(denyAuth = true) {
            runCatching { readNanoStatus(it, "test-secret") }.isSuccess
        })
        assertFalse(throughFakeProxy(declaredLength = 65_537) {
            runCatching { readNanoStatus(it, "test-secret") }.isSuccess
        })
        assertFalse(throughFakeProxy(declaredLength = 3) {
            runCatching { readNanoStatus(it, "test-secret") }.isSuccess
        })
    }

    @Test
    fun sessionCommandsUsePrivateProxyAndConfirmRecorderState() {
        val stopped =
            """{"ok":true,"result":"already_stopped","session":{"session_active":false,"recording_open":false}}"""
        assertTrue(
            throughFakeProxy(
                body = stopped,
                method = "POST",
                path = "/session/stop",
            ) { sendNanoSessionCommand(it, "test-secret", "stop") },
        )
        val stillRecording =
            """{"ok":true,"result":"stopped","session":{"session_active":false,"recording_open":true}}"""
        assertFalse(
            throughFakeProxy(
                body = stillRecording,
                method = "POST",
                path = "/session/stop",
            ) { sendNanoSessionCommand(it, "test-secret", "stop") },
        )
    }

    @Test
    fun sessionCommandResponsesMustConfirmRecorderState() {
        assertTrue(
            confirmsNanoSessionCommand(
                "start",
                """{"ok":true,"result":"started","session":{"session_active":true}}""",
            ),
        )
        assertFalse(
            confirmsNanoSessionCommand(
                "start",
                """{"ok":true,"result":"started","session":{"session_active":false}}""",
            ),
        )
        assertTrue(
            confirmsNanoSessionCommand(
                "stop",
                """{"ok":true,"result":"stopped","session":{"session_active":false,"recording_open":false}}""",
            ),
        )
        assertFalse(
            confirmsNanoSessionCommand(
                "stop",
                """{"ok":true,"result":"stopped","session":{"session_active":false,"recording_open":true}}""",
            ),
        )
        assertFalse(
            confirmsNanoSessionCommand(
                "stop",
                """{"ok":true,"result":"stopped","session":{}}""",
            ),
        )
        assertFalse(
            confirmsNanoSessionCommand(
                "stop",
                """{"ok":true,"result":"stopped","session":{"session_active":false}}""",
            ),
        )
    }

    @Test
    fun stopMessageDoesNotHideUnconfirmedRecordingOrRepeatedStop() {
        assertNull(streamStopMessage(false, false, false, true))
        assertEquals("Stream stopped", streamStopMessage(true, false, false, true))
        assertEquals(
            "Stream stopped | recording finalise request failed",
            streamStopMessage(true, true, true, false),
        )
        assertEquals(
            "Stream stopped | recording start was not confirmed",
            streamStopMessage(true, true, false, true),
        )
        assertEquals(
            "Stream stopped | recording finalised",
            streamStopMessage(true, true, true, true),
        )
    }
}
