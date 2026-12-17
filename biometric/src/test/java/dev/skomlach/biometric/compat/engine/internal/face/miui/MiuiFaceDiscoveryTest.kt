package dev.skomlach.biometric.compat.engine.internal.face.miui

import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.IMiuiFaceManager
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.Miui3DFaceManagerImpl
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiFaceFactory
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiFaceManagerImpl
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.wrapper.MiuiBuild
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MiuiFaceDiscoveryTest {
    @Test fun defaultSelectionProbesEachCandidateOnceAndKeepsLiveHardwareChecks() {
        val face2d = Probe()
        val face3d = Probe()
        val slots = listOf(MiuiFaceManagerImpl::class.java, Miui3DFaceManagerImpl::class.java).map {
            ReflectionHelpers.getStaticField<AtomicReference<IMiuiFaceManager?>>(it, "INSTANCE")
        }
        val previous2d = slots[0].getAndSet(face2d.manager)
        val previous3d = slots[1].getAndSet(face3d.manager)
        val originalDevice = MiuiBuild.DEVICE
        val global = MiuiBuild.IS_INTERNATIONAL_BUILD
        val authType = MiuiFaceFactory.sCurrentAuthType
        try {
            MiuiBuild.DEVICE = "ursa"
            MiuiBuild.IS_INTERNATIONAL_BUILD = false
            val module = MiuiFaceUnlockModule(null)
            assertTrue(module.isManagerAccessible)
            assertEquals(MiuiFaceFactory.TYPE_3D, MiuiFaceFactory.sCurrentAuthType)
            assertEquals(1, face3d.supportReads)
            assertEquals(1, face3d.releaseReads)
            assertEquals(0, face2d.supportReads)

            face3d.supported = false
            assertFalse(module.isHardwarePresent)
            assertSame(face2d.manager, MiuiFaceFactory.getFaceManager(MiuiFaceFactory.TYPE_DEFAULT))
            assertEquals(MiuiFaceFactory.TYPE_2D, MiuiFaceFactory.sCurrentAuthType)
            assertEquals(1, face2d.supportReads)
            assertEquals(1, face2d.releaseReads)
            face2d.supported = false
            assertFalse(MiuiFaceUnlockModule(null).isManagerAccessible)
            assertEquals(MiuiFaceFactory.TYPE_DEFAULT, MiuiFaceFactory.getCurrentAuthType())
            assertSame(face2d.manager, MiuiFaceFactory.getFaceManager(MiuiFaceFactory.TYPE_2D))
        } finally {
            slots[0].set(previous2d)
            slots[1].set(previous3d)
            MiuiBuild.DEVICE = originalDevice
            MiuiBuild.IS_INTERNATIONAL_BUILD = global
            MiuiFaceFactory.sCurrentAuthType = authType
        }
    }

    private class Probe {
        var supported = true
        var supportReads = 0
        var releaseReads = 0
        val manager = Proxy.newProxyInstance(
            IMiuiFaceManager::class.java.classLoader, arrayOf(IMiuiFaceManager::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isFaceFeatureSupport" -> {
                    supportReads++
                    supported
                }
                "isReleased" -> {
                    releaseReads++
                    false
                }
                else -> error("Unexpected manager call ${method.name}")
            }
        } as IMiuiFaceManager
    }
}
