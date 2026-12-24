package uk.co.bigirl.sender

import com.pedro.common.frame.MediaFrame
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpegTsBufferTest {

    @Test
    fun copiesDirectEncodedFrameRangeIntoHeapBuffer() {
        val source = ByteBuffer.allocateDirect(8)
        source.put(byteArrayOf(9, 1, 2, 3, 4, 8, 7, 6))
        source.position(1)
        source.limit(6)
        val info = MediaFrame.Info(
            offset = 2,
            size = 3,
            timestamp = 42,
            isKeyFrame = true,
        )

        val frame = copyMediaFrameToHeap(source, info, MediaFrame.Type.VIDEO)

        assertTrue(frame.data.hasArray())
        assertArrayEquals(byteArrayOf(2, 3, 4), frame.data.array())
        assertEquals(0, frame.info.offset)
        assertEquals(3, frame.info.size)
        assertEquals(42, frame.info.timestamp)
        assertTrue(frame.info.isKeyFrame)
        assertFalse(source.hasArray())
        assertEquals(1, source.position())
        assertEquals(6, source.limit())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEncodedFrameRangeOutsideBufferLimit() {
        copyMediaFrameToHeap(
            ByteBuffer.allocateDirect(4),
            MediaFrame.Info(
                offset = 3,
                size = 2,
                timestamp = 0,
                isKeyFrame = false,
            ),
            MediaFrame.Type.VIDEO,
        )
    }
}
