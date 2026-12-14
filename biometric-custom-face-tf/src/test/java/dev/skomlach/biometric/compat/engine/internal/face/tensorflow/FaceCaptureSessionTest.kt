package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import org.junit.Assert.*
import org.junit.Test

class FaceCaptureSessionTest {
    @Test fun aSecondFaceInvalidatesBothBusyAndReservedChallengeFramesOnlyWhenRequired() {
        for (singleFaceRequired in listOf(true, false)) {
            for (reserved in listOf(true, false)) {
                val session = FaceCaptureSession(SoftwareBiometricWorkSession())
                val ticket = checkNotNull(session.acquireFrame())
                if (reserved) {
                    assertTrue(session.reserveAuthentication(ticket))
                    session.releaseFrame()
                }
                var reset = false
                assertFalse(session.enqueueDetectedFrame(2, singleFaceRequired, 100L, { reset = true }) {
                    fail("A pending frame cannot be replaced")
                })
                assertEquals(singleFaceRequired, reset)
                assertEquals(!singleFaceRequired, session.owns(ticket))
                if (reserved) assertEquals(!singleFaceRequired, session.completeAuthentication(ticket))
            }
        }
    }

    @Test fun aRunningOldFrameCannotCommitIntoTheReplacementAttempt() {
        val operation = SoftwareBiometricWorkSession()
        val old = FaceCaptureSession(operation)
        val ticket = old.acquireFrame()!!
        operation.cancel()
        val next = FaceCaptureSession(SoftwareBiometricWorkSession())
        var accepted = false
        assertNull(old.commit(ticket) { accepted = true })
        assertFalse(accepted)
        assertNotNull(next.acquireFrame())
        assertNull(old.acquireFrame())
    }

    @Test fun aCaptureGapInvalidatesEvenAnAlreadyRunningInference() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        val oldTicket = session.acquireFrame()!!
        session.discontinue()
        assertNull(session.commit(oldTicket) { "stale enrollment" })
        session.releaseFrame()
        val newTicket = session.acquireFrame()!!
        assertNotEquals(oldTicket, newTicket)
        assertEquals("fresh frame", session.commit(newTicket) { "fresh frame" })
    }

    @Test fun aBusyWorkerCannotDropTheNoFaceDiscontinuity() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        val ticket = session.acquireFrame()!!
        assertNull(session.acquireFrame())
        session.discontinue()
        assertFalse(session.owns(ticket))
        session.releaseFrame()
        assertNotNull(session.acquireFrame())
    }

    @Test fun aBusyOrCancelledCaptureNeverBuildsAnotherFrame() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        assertTrue(session.enqueueFrame { })
        assertFalse(session.enqueueFrame { error("busy capture converted a frame") })
        session.releaseFrame()
        session.operation.cancel()
        assertFalse(session.enqueueFrame { error("retired capture converted a frame") })
    }

    @Test fun failedConversionReleasesTheSlotForAnotherFrame() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        assertThrows(IllegalStateException::class.java) {
            session.enqueueFrame { error("conversion failed") }
        }
        assertTrue(session.enqueueFrame { })
    }

    @Test fun aGapBeforeResultDeliveryRejectsTheOldSuccessAndAllowsAnotherFrame() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        val oldTicket = checkNotNull(session.acquireFrame())
        assertTrue(session.reserveAuthentication(oldTicket))
        session.releaseFrame()
        assertNull(session.acquireFrame())

        session.discontinue()
        assertFalse(session.completeAuthentication(oldTicket))
        assertTrue(session.operation.isActive)

        val newTicket = checkNotNull(session.acquireFrame())
        assertTrue(session.reserveAuthentication(newTicket))
        assertTrue(session.completeAuthentication(newTicket))
        assertFalse(session.completeAuthentication(newTicket))
    }

    @Test fun consecutiveMissingFramesScheduleOneResetUntilAFrameIsAdmitted() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        val oldTicket = checkNotNull(session.acquireFrame())
        assertTrue(session.discontinue())
        assertFalse(session.owns(oldTicket))
        assertFalse(session.discontinue())
        assertEquals(FaceCaptureGap.NO_FACE, session.consumeDiscontinuity())
        assertNull(session.consumeDiscontinuity())
        assertFalse(session.discontinue())
        session.releaseFrame()

        val newTicket = checkNotNull(session.acquireFrame())
        assertTrue(session.discontinue())
        assertFalse(session.owns(newTicket))
        assertEquals(FaceCaptureGap.NO_FACE, session.consumeDiscontinuity())
    }

    @Test fun aTransientSecondEnrollmentDetectionDropsTheFrameAndInvalidatesEarlierEvidence() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        val oldTicket = checkNotNull(session.acquireFrame())
        var resetsScheduled = 0

        assertFalse(session.enqueueDetectedFrame(2, true, 1_000, { resetsScheduled++ }) {
            error("An ambiguous enrollment frame must never be submitted")
        })
        assertFalse(session.owns(oldTicket))
        assertNull(session.commit(oldTicket) { "stale enrollment" })
        assertEquals(1, resetsScheduled)
        assertEquals(FaceCaptureGap.AMBIGUOUS_FACES, session.consumeDiscontinuity())
        session.releaseFrame()

        assertTrue(session.enqueueDetectedFrame(1, true, 1_100, { error("A clear frame scheduled a reset") }) {
            assertNotEquals(oldTicket, it)
            assertTrue(session.owns(it))
        })
        assertTrue(session.operation.isActive)
    }

    @Test fun persistentMultipleEnrollmentDetectionsGiveOneHintWithoutEndingCapture() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        var resetsScheduled = 0

        fun multipleAt(nowMs: Long) {
            assertFalse(session.enqueueDetectedFrame(2, true, nowMs, { resetsScheduled++ }) {
                error("Multiple enrollment faces must never be submitted")
            })
        }

        multipleAt(1_000)
        assertEquals(FaceCaptureGap.AMBIGUOUS_FACES, session.consumeDiscontinuity())
        multipleAt(1_249)
        assertNull(session.consumeDiscontinuity())
        multipleAt(1_250)
        assertEquals(FaceCaptureGap.MULTIPLE_FACES, session.consumeDiscontinuity())
        multipleAt(1_500)
        assertNull(session.consumeDiscontinuity())
        assertEquals(2, resetsScheduled)
        assertTrue(session.operation.isActive)
    }

    @Test fun aSingleFaceInterruptsTheWarningStreakEvenWhileTheWorkerIsBusy() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        checkNotNull(session.acquireFrame())
        fun observe(count: Int, nowMs: Long) =
            session.enqueueDetectedFrame(count, true, nowMs, {}) { error("The previous frame is still in progress") }

        assertFalse(observe(2, 1_000))
        assertEquals(FaceCaptureGap.AMBIGUOUS_FACES, session.consumeDiscontinuity())
        assertFalse(observe(1, 1_200))
        assertFalse(observe(2, 1_300))
        assertNull(session.consumeDiscontinuity())
        assertFalse(observe(2, 1_549))
        assertNull(session.consumeDiscontinuity())
        assertFalse(observe(2, 1_550))
        assertEquals(FaceCaptureGap.MULTIPLE_FACES, session.consumeDiscontinuity())
    }

    @Test fun aSingleFaceSuppressesAQueuedMultipleFaceHintWithoutSkippingTheReset() {
        val session = FaceCaptureSession(SoftwareBiometricWorkSession())
        val oldTicket = checkNotNull(session.acquireFrame())
        var resetsScheduled = 0
        fun observe(count: Int, nowMs: Long) =
            session.enqueueDetectedFrame(count, true, nowMs, { resetsScheduled++ }) {
                error("The previous frame is still in progress")
            }

        assertFalse(observe(2, 1_000))
        assertFalse(observe(2, 1_250))
        assertFalse(observe(1, 1_300))

        assertEquals(1, resetsScheduled)
        assertEquals(FaceCaptureGap.AMBIGUOUS_FACES, session.consumeDiscontinuity())
        assertFalse(session.owns(oldTicket))
        session.releaseFrame()
        assertNotEquals(oldTicket, checkNotNull(session.acquireFrame()))
    }
}
