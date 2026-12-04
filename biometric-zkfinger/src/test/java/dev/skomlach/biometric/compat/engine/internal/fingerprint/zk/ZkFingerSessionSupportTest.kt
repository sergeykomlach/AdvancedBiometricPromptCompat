package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class ZkFingerSessionSupportTest {
    @org.junit.Test
    fun detachmentDoesNotReadOrReportAProviderLockout() {
        assertNull(readConnectedZkLockout(false) { error("Detached scanner has no active lockout state") })
        assertEquals(9, readConnectedZkLockout(true) { 9 })
    }


    @Test
    fun `sanitizeZkEnrollmentTag rejects blank input`() {
        assertNull(sanitizeZkEnrollmentTag(null))
        assertNull(sanitizeZkEnrollmentTag("   "))
    }

    @Test
    fun `sanitizeZkEnrollmentTag normalizes illegal characters`() {
        assertEquals(
            "zkfinger_bad_tag_name",
            sanitizeZkEnrollmentTag("  zkfinger/bad:tag name  ")
        )
    }

    @Test
    fun `each USB request uses a separate package-scoped broadcast action`() {
        val first = UUID(0, 1)
        val second = UUID(0, 2)
        assertEquals(
            "dev.skomlach.sample.dev.skomlach.biometric.zkfinger.USB_PERMISSION.$first",
            resolveZkPermissionAction("dev.skomlach.sample", first)
        )
        assertNotEquals(
            resolveZkPermissionAction("dev.skomlach.sample", first),
            resolveZkPermissionAction("dev.skomlach.sample", second)
        )
    }

    @Test
    fun `device index selects among attachments of the first supported model`() {
        val firstReader = 0x0120 to "usb-1"
        val anotherModel = 0x0124 to "usb-2"
        val secondReader = 0x0120 to "usb-3"
        val attachments = sequenceOf(firstReader, anotherModel, secondReader)

        assertEquals(firstReader, selectZkFingerAttachment(attachments, 0) { it.first })
        assertEquals(secondReader, selectZkFingerAttachment(attachments, 1) { it.first })
        assertNull(selectZkFingerAttachment(attachments, 2) { it.first })
        assertNull(selectZkFingerAttachment(attachments, -1) { it.first })
    }
}
