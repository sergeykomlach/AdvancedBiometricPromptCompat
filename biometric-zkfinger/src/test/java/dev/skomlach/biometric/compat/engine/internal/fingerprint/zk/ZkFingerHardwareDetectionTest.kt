package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZkFingerHardwareDetectionTest {
    private val devices = mapOf("reader" to 0x0120)

    @Test
    fun `hardware is not detected when usb host support is missing`() {
        var queried = false
        val result = readZkUsbDevices({ false }, { queried = true; true }, { queried = true; devices })
        assertTrue(result.isEmpty())
        assertFalse(queried)
    }

    @Test
    fun `hardware is not detected when usb host exists but supported device is absent`() {
        assertTrue(readZkUsbDevices<Int>({ true }, { true }, { emptyMap() }).isEmpty())
    }

    @Test
    fun `policy takes effect immediately even if the reader remains enumerated`() {
        var enabled = true
        var reads = 0
        fun visible() = readZkUsbDevices({ true }, { enabled }, { reads++; devices })
        assertEquals(devices, visible())
        enabled = false
        assertTrue(visible().isEmpty())
        assertEquals(1, reads)
        enabled = true
        assertEquals(devices, visible())
        assertEquals(2, reads)
    }

    @Test
    fun `older devices use enumeration without requiring an existing permission grant`() {
        assertEquals(devices, readZkUsbDevices({ true }, { null }, { devices }))
    }

    @Test
    fun `denied policy or device reads never reuse a previous attachment`() {
        assertEquals(devices, readZkUsbDevices({ true }, { true }, { devices }))
        assertTrue(readZkUsbDevices({ true }, { throw SecurityException() }, { devices }).isEmpty())
        assertTrue(readZkUsbDevices<Int>({ true }, { true }, { throw SecurityException() }).isEmpty())
    }
}
