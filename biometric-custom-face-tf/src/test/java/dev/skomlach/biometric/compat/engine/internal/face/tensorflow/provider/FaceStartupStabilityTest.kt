package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FaceStartupStabilityTest {
    private val face = Rect(20, 40, 420, 540)
    private val gate = FaceStartupStability()
    private val camera = FaceCameraWarmup(stability = gate)

    private fun result(ns: Long, af: Int = CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
                       ae: Int = CaptureResult.CONTROL_AE_STATE_CONVERGED, moving: Boolean = false) {
        camera.update(ae, CaptureResult.CONTROL_AWB_STATE_CONVERGED, ns, af, moving)
    }

    @Test fun mlKitCanMeterWhileLensScansAndStuckMetadataCannotExtendTheTotalBudget() {
        for (ms in listOf(0L, 500L, 700L, 900L, 1100L, 1499L, 1500L)) {
            val ns = 50_000_000L + ms * 1_000_000
            result(ns, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN)
            assertEquals(ms >= 500, camera.acceptsFrame(ns, 10_000 + ms))
            if (ms >= 500) assertEquals(ms >= 1500, gate.accepts(ns, 10_000 + ms, face, 100))
        }
    }

    @Test fun stableEarlyFramesStartOnceAndLaterHuntingCannotSuppressVotes() {
        for (i in 1L..3L) {
            result(i)
            assertTrue(camera.acceptsFrame(i, i * 140))
            assertEquals(i == 3L, gate.accepts(i, i * 140, face, 108 + i.toInt()))
        }
        result(4, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN)
        assertTrue(gate.accepts(4, 600, Rect(0, 0, 300, 300), 200))
    }

    @Test fun exposureScaleAndLensMotionEachBreakTheStartupSequence() {
        for (i in 1L..10L) {
            if (i == 2L) result(i, ae = CaptureResult.CONTROL_AE_STATE_SEARCHING)
            else result(i, moving = i == 4L)
            val time = i * 140
            assertTrue(camera.acceptsFrame(i, time))
            val box = if (i < 8) face else Rect(20, 40, 370, 460)
            assertEquals(i == 10L, gate.accepts(i, time, box, if (i < 6) 105 else 146))
        }
    }

    @Test fun delayedDetectorCannotBorrowFocusFromAnotherImageOrCarrySamplesAcrossGaps() {
        for (i in 1L..7L) {
            result(i, moving = i == 3L)
            camera.acceptsFrame(i, 200 * i)
        }
        assertFalse(gate.accepts(1, 200, face, 100))
        assertFalse(gate.accepts(2, 400, face, 100))
        assertFalse(gate.accepts(3, 600, face, 100))
        assertFalse(gate.accepts(4, 800, face, 100))
        gate.interrupt()
        assertFalse(gate.accepts(5, 1000, face, 100))
        assertFalse(gate.accepts(6, 1200, face, 100))
        assertTrue(gate.accepts(7, 1400, face, 100))
    }

    @Test fun intermittentMultipleFacesCannotStartTheHintTimerAcrossWithheldSingleFrames() {
        gate.start(0)
        assertFalse(gate.accepts(1, 500, null, null))
        result(2)
        assertFalse(gate.accepts(2, 650, face, 100))
        assertFalse(gate.accepts(3, 800, null, null))
        assertTrue(gate.accepts(4, 1500, null, null))
        assertTrue(gate.accepts(5, 1510, face, 100))
    }

    @Test fun missingOrRepeatedTimestampsCannotSupplyStabilityOrBlockTheSession() {
        gate.start(0)
        result(1)
        assertFalse(gate.accepts(1, 200, face, 100))
        assertFalse(gate.accepts(1, 400, face, 100))
        assertFalse(gate.accepts(1, 600, face, 100))
        assertFalse(gate.accepts(2, 800, face, 100))
        assertFalse(gate.accepts(3, 1000, face, 100))
        assertFalse(gate.accepts(4, 1200, face, 100))
        gate.interrupt()
        assertTrue(gate.accepts(5, 1500, face, null))
    }

    @Test fun lumaSamplingRespectsStrideUnsignedValuesAndBufferPosition() {
        val buffer = ByteBuffer.allocate(3 + 12 * 18)
        buffer.position(3)
        for (y in 3 until 9) for (x in 4 until 12) buffer.put(3 + y * 18 + x, 190.toByte())
        assertEquals(190, sampleFaceLuma(buffer, 18, Rect(0, 0, 16, 12)))
        assertEquals(3, buffer.position())
        assertEquals(null, sampleFaceLuma(buffer, 18, Rect(0, 0, 16, 15)))
        assertEquals(null, sampleFaceLuma(buffer, 14, Rect(0, 0, 16, 12)))
    }
}
