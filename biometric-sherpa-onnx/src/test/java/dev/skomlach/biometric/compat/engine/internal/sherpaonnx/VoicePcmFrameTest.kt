package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VoicePcmFrameTest {
    @Test
    fun partialReadsPreserveFixedWindowBoundariesAndEveryPcmSample() {
        val source = ShortArray(640) { it.toShort() }
        val window = ShortArray(320)
        var cursor = 0
        val read: (ShortArray, Int, Int) -> Int = { output, offset, length ->
            val count = minOf(length, 73)
            source.copyInto(output, offset, cursor, cursor + count)
            cursor += count
            count
        }

        repeat(2) { frame ->
            assertEquals(VoicePcmFrameResult.COMPLETE, readVoicePcmFrame(window, { true }, read))
            assertArrayEquals(source.copyOfRange(frame * 320, (frame + 1) * 320), window)
        }
        assertEquals(source.size, cursor)
    }

    @Test
    fun stopsBetweenPartialReadsWithoutPublishingAnIncompleteWindow() {
        val window = ShortArray(320)
        var reads = 0
        val result = readVoicePcmFrame(window, { reads == 0 }) { _, _, _ ->
            reads++
            73
        }

        assertEquals(VoicePcmFrameResult.STOPPED, result)
        assertEquals(1, reads)
        assertEquals(VoicePcmFrameResult.FAILED, readVoicePcmFrame(window, { true }) { _, _, _ -> -1 })
    }
}
