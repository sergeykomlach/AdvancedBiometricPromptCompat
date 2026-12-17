package dev.skomlach.biometric.compat.utils.hardware

import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.BiometricModuleKey
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LegacyDiscoveryTest {
    private val modules = ReflectionHelpers.getStaticField<MutableMap<BiometricModuleKey, BiometricModule>>(
        LegacyBiometric::class.java, "moduleHashMap"
    )
    private val original = modules.toMap()
    private val initialized = ReflectionHelpers.getStaticField<AtomicBoolean>(
        BiometricPromptCompat::class.java, "isBiometricInit"
    )
    private val wasInitialized = initialized.get()
    private val candidates = BiometricPromptCompat::class.java.getDeclaredField("availableAuthRequests")
        .apply { isAccessible = true }
    private val previousCandidates = candidates.get(null)

    @Before fun prepare() {
        modules.clear()
        initialized.set(true)
        BiometricPromptCompat.invalidateAvailableAuthRequests()
    }

    @After fun restore() {
        modules.clear()
        modules.putAll(original)
        initialized.set(wasInitialized)
        candidates.set(null, previousCandidates)
    }

    private fun register(method: BiometricMethod) = CountingModule(method).also {
        modules[BiometricModuleKey.hardware(method)] = it
    }

    @Test fun discoveryReadsEachOemSensorAndEnrollmentOnce() {
        val fingerprint = register(BiometricMethod.FINGERPRINT_SOTERAPI)
        val face = register(BiometricMethod.FACE_HUAWEI)
        val iris = register(BiometricMethod.IRIS_SAMSUNG)
        val requests = BiometricPromptCompat.getAvailableAuthRequests()
        for (module in listOf(fingerprint, face, iris)) {
            val method = module.biometricMethod
            assertTrue(method.name, requests.any { it.type == method.biometricType })
        }
        assertEquals(listOf(1, 1, 1), listOf(fingerprint, face, iris).map { it.hardwareReads })
        assertEquals(listOf(1, 1, 1), listOf(fingerprint, face, iris).map { it.enrollmentReads })
    }

    @Test fun selectingTheFirstUsableManagerSkipsLowerPriorityManagers() {
        val first = register(BiometricMethod.FACE_SAMSUNG)
        val other = register(BiometricMethod.FACE_OPPO)
        fun selected(enroll: Boolean) = LegacyBiometric.getSelectedBiometricModule(
            BiometricType.BIOMETRIC_FACE, BiometricProviderType.HARDWARE, enroll
        )
        assertSame(first, selected(false))
        assertSame(first, selected(true))
        assertEquals(0, other.hardwareReads)
        first.locked = true
        assertSame(other, selected(false))
        first.enrolled = false
        other.locked = true
        assertSame(other, selected(false))
        other.enrolled = false
        assertSame(first, selected(false))
    }

    @Test fun autoSnapshotDoesNotReselectForAnAlreadyEnrolledIris() {
        val iris = register(BiometricMethod.IRIS_SAMSUNG)
        val request = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_IRIS)
        assertTrue(BiometricManagerCompat.getAuthSnapshot(request).state.enrolled)
        assertEquals(1, iris.hardwareReads)
        assertEquals(1, iris.enrollmentReads)
    }

    @Test fun lockoutStaysLiveAndReplacementsNeverReuseAnOldManagersEvidence() {
        val method = BiometricMethod.FACE_HIHONOR3D
        val first = register(method)
        val hardware = LegacyHardware(BiometricAuthRequest.default().withType(method.biometricType))
        withBiometricDiscovery {
            assertTrue(hardware.getAuthState().available)
            first.locked = true
            assertTrue(hardware.getAuthState().lockedOut)
            assertEquals(1, first.enrollmentReads)
            val replacement = register(method)
            replacement.enrolled = false
            assertFalse(hardware.getAuthState().enrolled)
            assertEquals(1, replacement.enrollmentReads)
            replacement.enrolled = true
        }
        withBiometricDiscovery { assertTrue(hardware.getAuthState().enrolled) }
    }

    @Test fun policyDependentAndAbsentSensorsDoNotExposeStaleEnrollments() {
        val face = register(BiometricMethod.FACEUNLOCK_LAVA)
        val hardware = LegacyHardware(BiometricAuthRequest.default().withType(face.biometricMethod.biometricType))
        withBiometricDiscovery {
            assertTrue(hardware.getAuthState().hardwareDetected)
            face.present = false
            assertFalse(hardware.getAuthState().hardwareDetected)
        }
        modules.clear()
        val absent = register(BiometricMethod.FACE_SOTERAPI)
        absent.present = false
        withBiometricDiscovery {
            assertFalse(hardware.getAuthState().hardwareDetected)
            assertFalse(hardware.getAuthState().enrolled)
        }
        assertEquals(1, absent.hardwareReads)
        assertEquals(0, absent.enrollmentReads)
        absent.present = true
        assertTrue(hardware.getAuthState().enrolled)
    }

    @Test fun losingManagerAccessInvalidatesOnlyThatInstance() {
        val module = register(BiometricMethod.FACE_OPPO)
        withBiometricDiscovery {
            assertTrue(module.getModuleState().enrolled)
            module.isManagerAccessible = false
            assertFalse(module.getModuleState().hardwarePresent)
            assertEquals(1, module.hardwareReads)
            module.enrolled = false
            module.isManagerAccessible = true
            assertFalse(module.getModuleState().enrolled)
            assertEquals(2, module.enrollmentReads)
        }
    }

    private class CountingModule(method: BiometricMethod) : AbstractBiometricModule(method) {
        var hardwareReads = 0
        var enrollmentReads = 0
        var present = true
        var enrolled = true
        var locked = false
        override var isManagerAccessible = true
        override val isHardwarePresent: Boolean get() {
            hardwareReads++
            return present
        }
        override val hasEnrolled: Boolean get() {
            enrollmentReads++
            return enrolled
        }
        override val isLockOut get() = locked
        override fun getManagers() = emptySet<Any>()
        override fun authenticate(
            biometricCryptoObject: BiometricCryptoObject?,
            cancellationSignal: CancellationSignal?,
            listener: AuthenticationListener?,
            restartPredicate: RestartPredicate?
        ) = Unit
    }
}
