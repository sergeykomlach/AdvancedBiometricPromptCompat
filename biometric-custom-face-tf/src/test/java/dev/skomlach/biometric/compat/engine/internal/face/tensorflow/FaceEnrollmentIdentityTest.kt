package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class FaceEnrollmentIdentityTest {
    private val identity = FaceEnrollmentIdentity()

    private fun direction(degrees: Double) = FloatArray(256).also {
        val radians = Math.toRadians(degrees)
        it[0] = cos(radians).toFloat()
        it[1] = sin(radians).toFloat()
    }

    @Test
    fun changeOfPersonCannotCompleteAWindowUsingThePreviousPersonsEvidence() {
        val window = FaceAntiSpoofingWindow(6, 4, 0.085f)
        repeat(3) {
            assertTrue(identity.accepts(direction(0.0), 0.98f))
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.01f))
        }
        assertFalse(identity.accepts(direction(90.0), 0.98f))
        window.reset()
        repeat(3) {
            assertTrue(identity.accepts(direction(90.0), 0.98f))
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.01f))
        }
        assertTrue(identity.accepts(direction(90.0), 0.98f))
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.01f))
    }

    @Test
    fun matchingStaysBoundToTheFirstFrameDespiteDriftAndBufferReuse() {
        val buffer = direction(0.0)
        assertTrue(identity.accepts(buffer, 0.98f))
        direction(40.0).copyInto(buffer)
        assertTrue(identity.accepts(buffer, 0.98f))
        direction(80.0).copyInto(buffer)
        assertFalse(identity.accepts(buffer, 0.98f))
        assertTrue(identity.accepts(buffer, 0.98f))
        identity.clear()
        assertTrue(identity.accepts(direction(0.0), 0.98f))
    }

    @Test
    fun invalidInputInvalidatesTheAnchorAndDoesNotSeedTheNextAttempt() {
        for (invalid in listOf(
            FloatArray(192) { 1f }, FloatArray(256),
            direction(0.0).also { it[10] = Float.NaN },
            direction(0.0).also { it[255] = Float.POSITIVE_INFINITY }
        )) {
            identity.clear()
            assertTrue(identity.accepts(direction(0.0), 0.98f))
            assertFalse(identity.accepts(invalid, 0.98f))
            assertTrue(identity.accepts(direction(90.0), 0.98f))
        }
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, 1.01f)) {
            identity.clear()
            assertTrue(identity.accepts(direction(0.0), 0.98f))
            assertFalse(identity.accepts(direction(0.0), invalid))
            assertTrue(identity.accepts(direction(90.0), 0.98f))
        }
    }

    @Test
    fun cpuEnrollmentHonorsTheConfiguredStrictDistanceBoundary() {
        fun atDistance(distance: Double) = FloatArray(256).also {
            val cosine = 1.0 - distance * distance / 2.0
            it[0] = cosine.toFloat()
            it[1] = sqrt(1.0 - cosine * cosine).toFloat()
        }
        assertTrue(identity.accepts(direction(0.0), 0.8f))
        assertTrue(identity.accepts(atDistance(0.79995), 0.8f))
        assertFalse(identity.accepts(atDistance(0.80005), 0.8f))
        assertTrue(identity.accepts(direction(0.0), 1f))
        assertFalse(identity.accepts(atDistance(1.0), 1f))
    }
}
