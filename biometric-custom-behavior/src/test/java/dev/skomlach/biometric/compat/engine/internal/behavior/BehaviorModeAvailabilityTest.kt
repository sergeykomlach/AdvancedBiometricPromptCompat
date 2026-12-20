package dev.skomlach.biometric.compat.engine.internal.behavior

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.InputDevice
import android.widget.FrameLayout
import android.widget.RadioButton
import androidx.fragment.app.Fragment
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricManagerCompat
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.SoftwareBiometricFragmentHost
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptHost
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.custom.behavior.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [CaptureInputManager::class])
class BehaviorModeAvailabilityTest {
    private val context = RuntimeEnvironment.getApplication()
    private val id = UUID.randomUUID().toString()
    private val store = BehaviorTemplateStore { context.getSharedPreferences(id, Context.MODE_PRIVATE) }
    private val manager = BehaviorBiometricManager(context, store, Runnable::run).also {
        // Keep the real manager, substituting only the Keystore-backed lockout preferences.
        it.javaClass.getDeclaredField("prefs\$delegate").apply { isAccessible = true }.set(it,
            lazy { context.getSharedPreferences("lockout_$id", Context.MODE_PRIVATE) })
    }

    private fun samples(mode: BehaviorMode) = (0..2).map { offset ->
        BehaviorSample(mode, "abcde", listOf(0L, 150L, 320L, 480L, 690L),
            listOf(65L, 220L, 390L, 565L, 775L).map { it + offset },
            (0..35).map { BehaviorPoint(3f * it, (it % 7) * 9f + offset, it * 10L) })
            .normalizedForMode()
    }

    private fun enroll(mode: BehaviorMode, source: BehaviorSource, account: String = "owner") {
        val session = store.newWorkSession()
        try {
            val records = samples(mode).mapIndexed { index, sample ->
                if (!source.external) sample else {
                    val changes = sample.keyDownTimesMs.mapIndexed { i, time -> time + i * index }
                    sample.copy(keyDownTimesMs = changes, keyUpTimesMs = changes)
                }
            }
            assertNotNull(store.save(null, records, account, source, session))
        } finally {
            session.complete()
        }
    }

    private fun keyboard() = context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD,
        InputDevice.KEYBOARD_TYPE_ALPHABETIC)

    @Test fun keyboardAloneCannotAdvertiseAnEnrolledSignature() {
        keyboard()
        enroll(BehaviorMode.SIGNATURE, BehaviorSource.FINGER)
        assertTrue(manager.isHardwareDetected())
        assertFalse(manager.hasEnrolledBiometric())
        assertEquals(1, manager.getEnrolls().size)
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        assertTrue(manager.hasEnrolledBiometric())
        context.captureDevices().removeInputDevice(SCREEN)
        assertFalse(manager.hasEnrolledBiometric())
    }

    @Test fun coreDiscoveryRechecksTheConnectedInputsWithTheSameRequest() {
        // Install this instance in the core registry to exercise the public AUTO route.
        val method = BiometricMethod.CUSTOM_BEHAVIOR
        val moduleId = BehaviorProvider().moduleId
        val key = Class.forName("dev.skomlach.biometric.compat.engine.BiometricModuleKey")
            .getDeclaredConstructor(Int::class.javaPrimitiveType, BiometricMethod::class.java)
            .newInstance(moduleId, method)
        val runtime = Class.forName("dev.skomlach.biometric.compat.custom.SoftwareBiometricRuntime")
            .declaredConstructors.single { it.parameterCount == 4 }
            .newInstance(moduleId, manager, BehaviorPromptFactory(), 0)
        val run: (Runnable) -> Unit = Runnable::run
        val module = SoftwareBiometricModule::class.java.declaredConstructors.single { it.parameterCount == 5 }
            .apply { isAccessible = true }.newInstance(method, runtime, null, run, run) as BiometricModule
        val registry = ReflectionHelpers.getStaticField<MutableMap<Any, BiometricModule>>(
            LegacyBiometric::class.java, "moduleHashMap")
        val initialized = ReflectionHelpers.getStaticField<AtomicBoolean>(
            BiometricPromptCompat::class.java, "isBiometricInit")
        val request = BiometricAuthRequest.default().withType(BiometricType.BIOMETRIC_BEHAVIOR)
            .withProvider(BiometricProviderType.SOFTWARE)
        val previous = registry.put(key, module)
        val wasInitialized = initialized.getAndSet(true)
        try {
            assertFalse(BiometricManagerCompat.isHardwareDetected(request))
            keyboard()
            assertTrue(BiometricManagerCompat.isHardwareDetected(request))
            assertTrue(BiometricManagerCompat.isBiometricReadyForEnroll(request))
            assertFalse(BiometricManagerCompat.isBiometricAvailable(request))
            enroll(BehaviorMode.SIGNATURE, BehaviorSource.FINGER)
            assertFalse(BiometricManagerCompat.isBiometricAvailable(request))
            context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
            assertTrue(BiometricManagerCompat.isBiometricAvailable(request))
            context.captureDevices().removeInputDevice(SCREEN)
            assertFalse(BiometricManagerCompat.isBiometricReadyForUsage(request))
            context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
            assertTrue(BiometricManagerCompat.isBiometricReadyForUsage(request))
        } finally {
            initialized.set(wasInitialized)
            if (previous == null) registry.remove(key) else registry[key] = previous
        }
    }

    @Test fun administrativeRecordsDoNotEnableAuthentication() {
        keyboard()
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        val typing = samples(BehaviorMode.TYPING)
        store.save(null, typing.first())
        store.saveForAccount("owner", typing)
        enroll(BehaviorMode.TYPING, BehaviorSource.TEXT)
        assertFalse(manager.hasEnrolledBiometric())
        assertEquals(3, manager.getEnrolls().size)
    }

    @Test fun supportIsIndependentOfEnrollmentAndAvailabilityIsScopedToOneAccountAndSource() {
        keyboard()
        assertTrue(manager.isHardwareSupported(BehaviorMode.TYPING))
        assertFalse(manager.isHardwareSupported(BehaviorMode.SIGNATURE))
        assertFalse(manager.isHardwareSupported(BehaviorMode.COMBINED))
        assertFalse(manager.isAvailable("owner", BehaviorMode.TYPING))
        enroll(BehaviorMode.TYPING, BehaviorSource.KEYS)
        enroll(BehaviorMode.TYPING, BehaviorSource.HARDWARE, "other")
        assertTrue(manager.hasEnrolledBiometric())
        assertFalse(manager.isAvailable("owner", BehaviorMode.TYPING))
        assertTrue(manager.isAvailable("other", BehaviorMode.TYPING))
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        assertTrue(manager.isAvailable("owner", BehaviorMode.TYPING))
        assertFalse(manager.isAvailable("owner", BehaviorMode.TYPING, touchKeys = false))
        assertFalse(manager.isAvailable("owner", BehaviorMode.COMBINED))
        assertFalse(manager.isAvailable(" ", BehaviorMode.TYPING))
        context.captureDevices().removeInputDevice(KEYBOARD)
        assertFalse(manager.isAvailable("other", BehaviorMode.TYPING))
        assertFalse(manager.isHardwareSupported(BehaviorMode.TYPING, touchKeys = false))
        assertTrue(manager.isHardwareSupported(BehaviorMode.COMBINED))
        store.removeForAccount("owner")
        assertFalse(manager.hasEnrolledBiometric())
    }

    @Test fun combinedRequiresOneCombinedProfileAndBothOfItsInputs() {
        keyboard()
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        enroll(BehaviorMode.TYPING, BehaviorSource.KEYS)
        enroll(BehaviorMode.SIGNATURE, BehaviorSource.FINGER)
        assertFalse(manager.isAvailable("owner", BehaviorMode.COMBINED))
        enroll(BehaviorMode.COMBINED, BehaviorSource.HARDWARE_FINGER)
        assertTrue(manager.isAvailable("owner", BehaviorMode.COMBINED))
        context.captureDevices().removeInputDevice(KEYBOARD)
        assertFalse(manager.isAvailable("owner", BehaviorMode.COMBINED))
        assertTrue(manager.isAvailable("owner", BehaviorMode.SIGNATURE))
        context.captureDevices().removeInputDevice(SCREEN)
        context.connectInput(42, InputDevice.SOURCE_STYLUS)
        assertFalse(manager.isAvailable("owner", BehaviorMode.SIGNATURE))
        enroll(BehaviorMode.SIGNATURE, BehaviorSource.STYLUS)
        assertTrue(manager.isAvailable("owner", BehaviorMode.SIGNATURE))
    }

    private class Host(val container: FrameLayout) :
        SoftwareBiometricPromptHost.Callbacks, SoftwareBiometricFragmentHost {
        val failures = mutableListOf<AuthenticationFailureReason?>()
        var mounts = 0
        override fun isPromptActive() = true
        override fun onFailure(result: AuthenticationResult) { failures.add(result.reason) }
        override fun onHelp(message: CharSequence) = Unit
        override fun onReady(extras: Bundle?) = fail("No capture was submitted")
        override fun mountContent(ownerTag: String, fragment: Fragment): Boolean {
            mounts++
            (fragment as BehaviorCaptureFragment).controller!!.installIn(container)
            return true
        }
        override fun unmountContent(ownerTag: String) = Unit
    }

    @Test fun explicitPromptOffersOnlyEnrolledModesAndDropsLateResults() {
        keyboard()
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        enroll(BehaviorMode.SIGNATURE, BehaviorSource.FINGER)
        enroll(BehaviorMode.TYPING, BehaviorSource.KEYS)
        enroll(BehaviorMode.COMBINED, BehaviorSource.KEYS_FINGER, "other")
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val container = FrameLayout(activity.get())
        activity.get().setContentView(container)
        val callbacks = Host(container)
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default())
        val host = SoftwareBiometricPromptHost(context, builder, false, container, callbacks)
        fun account(name: String) = builder.setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, name) })
        fun open(enroll: Boolean = false) = BehaviorPromptFactory().create(host.copy(enroll = enroll), manager)!!
            .also { it.install() }
        fun option(text: Int): RadioButton {
            val found = arrayListOf<android.view.View>()
            container.findViewsWithText(found, container.context.getString(text), android.view.View.FIND_VIEWS_WITH_TEXT)
            return found.filterIsInstance<RadioButton>().single()
        }
        try {
            account("owner")
            val canceled = open()
            assertFalse(canceled.isReadyToStartAuth())
            canceled.dispose()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, callbacks.mounts)
            val changed = open()
            account("other")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(AuthenticationFailureReason.CANCELED), callbacks.failures)
            assertEquals(0, callbacks.mounts)
            changed.dispose()
            account("owner")
            val auth = open()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, callbacks.mounts)
            assertTrue(option(R.string.biometriccompat_behavior_mode_typing).isChecked)
            assertTrue(option(R.string.biometriccompat_behavior_mode_signature).isEnabled)
            assertFalse(option(R.string.biometriccompat_behavior_mode_combined).isEnabled)
            auth.dispose()
            context.captureDevices().removeInputDevice(SCREEN)
            val unavailable = open()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(AuthenticationFailureReason.HARDWARE_UNAVAILABLE, callbacks.failures.last())
            assertEquals(1, callbacks.mounts)
            unavailable.dispose()
            account("empty")
            val missing = open()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED, callbacks.failures.last())
            assertEquals(1, callbacks.mounts)
            missing.dispose()
            val enrollment = open(enroll = true)
            assertEquals(2, callbacks.mounts)
            assertTrue(option(R.string.biometriccompat_behavior_mode_typing).isEnabled)
            enrollment.dispose()
        } finally {
            builder.release()
            activity.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }

    @Test fun timedOutProfileReadCannotMountALatePrompt() {
        keyboard()
        enroll(BehaviorMode.TYPING, BehaviorSource.HARDWARE)
        val queue = ArrayDeque<Runnable>()
        val delayedManager = BehaviorBiometricManager(context, store, queue::addLast)
        BiometricPromptCompat.apiEnabled(false)
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default())
            .setExtras(Bundle().apply { putString(BehaviorAccount.EXTRA_ID, "owner") })
        val callbacks = Host(FrameLayout(context))
        val host = SoftwareBiometricPromptHost(context, builder, false, callbacks.container, callbacks)
        val prompt = BehaviorPromptFactory().create(host, delayedManager)!!
        try {
            prompt.install()
            prompt.install()
            assertEquals(1, queue.size)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
            assertEquals(listOf(AuthenticationFailureReason.TIMEOUT), callbacks.failures)
            queue.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(prompt.isReadyToStartAuth())
            assertEquals(0, callbacks.mounts)
            assertEquals(1, callbacks.failures.size)
        } finally {
            prompt.dispose()
            builder.release()
            BiometricPromptCompat.apiEnabled(true)
        }
    }
}
