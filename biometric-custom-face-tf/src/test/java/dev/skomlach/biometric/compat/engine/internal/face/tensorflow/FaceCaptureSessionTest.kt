package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import org.junit.Assert.*
import org.junit.Test

class FaceCaptureSessionTest {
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
        assertTrue(session.consumeDiscontinuity())
        assertFalse(session.consumeDiscontinuity())
        assertFalse(session.discontinue())
        session.releaseFrame()

        val newTicket = checkNotNull(session.acquireFrame())
        assertTrue(session.discontinue())
        assertFalse(session.owns(newTicket))
        assertTrue(session.consumeDiscontinuity())
    }
}
