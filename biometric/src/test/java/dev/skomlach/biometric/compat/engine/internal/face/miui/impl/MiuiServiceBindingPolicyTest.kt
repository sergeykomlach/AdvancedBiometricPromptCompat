package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiuiServiceBindingPolicyTest {

    @Test
    fun `uses reflected MIUI service package when available`() {
        assertEquals(
            "com.xiaomi.biometric",
            resolveMiuiServicePackage("com.xiaomi.biometric")
        )
    }

    @Test
    fun `looks up the default face package when reflection did not provide one`() {
        assertEquals(
            "com.miui.face",
            resolveMiuiServicePackage(null)
        )
    }

    @Test
    fun `trusts the resolved component only in the expected system package`() {
        val name = "com.example.oem.face"
        val service = "$name.FaceService"
        assertTrue(isTrustedMiuiFaceService(name, name, service, ApplicationInfo.FLAG_SYSTEM))
        assertTrue(isTrustedMiuiFaceService(name, name, service, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
        assertFalse(isTrustedMiuiFaceService(name, name, service, 0))
        assertFalse(isTrustedMiuiFaceService(name, "com.example.other", service, ApplicationInfo.FLAG_SYSTEM))
        assertFalse(isTrustedMiuiFaceService(name, null, null, 0))
        assertFalse(isTrustedMiuiFaceService(name, name, null, ApplicationInfo.FLAG_SYSTEM))
    }

    @Test
    fun `does not admit another start while a connection request owns the client`() {
        assertTrue(MiuiServiceConnectionState.IDLE.canStart)
        assertFalse(MiuiServiceConnectionState.CONNECTING.canStart)
        assertFalse(MiuiServiceConnectionState.CONNECTED.canStart)
        assertFalse(MiuiServiceConnectionState.RELEASED.canStart)
    }

    @Test
    fun `reads optional MIUI fields regardless of Android SDK or service package`() {
        assertTrue(
            shouldReadOptionalMiuiMessageFields()
        )
        assertTrue(
            shouldReadOptionalMiuiMessageFields()
        )
        assertTrue(
            shouldReadOptionalMiuiMessageFields()
        )
    }
}
