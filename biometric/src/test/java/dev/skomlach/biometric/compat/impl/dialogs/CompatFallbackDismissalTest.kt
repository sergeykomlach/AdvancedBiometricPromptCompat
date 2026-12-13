package dev.skomlach.biometric.compat.impl.dialogs

import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.AuthFlowRouteCache
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SelectedBiometricRoute
import dev.skomlach.biometric.compat.impl.AuthResult
import dev.skomlach.biometric.compat.impl.BiometricPromptApi28Impl
import dev.skomlach.biometric.compat.utils.notification.BiometricNotificationManager
import dev.skomlach.biometric.compat.utils.notification.BiometricNotificationSchedule
import dev.skomlach.common.device.DeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class CompatFallbackDismissalTest {
    @Test
    @Config(sdk = [35])
    fun nativeFeedbackStillDismissesFinishedFingerprintWhileAnotherFactorRemains() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
            .setEnabledNotification(true)
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val face = BiometricType.BIOMETRIC_FACE
        val pending = setOf(fingerprint, face)
        val main = shadowOf(Looper.getMainLooper())
        val posted = mutableListOf<BiometricType>()
        val schedule = ReflectionHelpers.getStaticField<BiometricNotificationSchedule>(
            BiometricNotificationManager::class.java, "schedule"
        )
        try {
            builder.beginAuthFlow(1L) {}
            val types = ReflectionHelpers.getField<AuthFlowRouteCache<Boolean, Set<BiometricType>>>(
                builder, "filteredTypeCache"
            )
            types.setPrepared(true, emptySet())
            types.setPrepared(false, emptySet())
            val backend = BiometricPromptApi28Impl(builder)
            ReflectionHelpers.setField(backend, "nativePrimaryTypes", setOf(fingerprint))
            ReflectionHelpers.setField(backend, "availableTypesAtStart", pending)
            backend.onUiOpened()
            schedule.start(pending, 500L, { true }) { posted.add(it) }
            main.idle()
            assertEquals(listOf(fingerprint, face), posted)
            BiometricPromptApi28Impl::class.java.getDeclaredMethod(
                "checkAuthResult", AuthResult.AuthResultState::class.java,
                AuthenticationResult::class.java, Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(
                backend, AuthResult.AuthResultState.FATAL_ERROR,
                AuthenticationResult(BiometricType.BIOMETRIC_ANY, reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE),
                true
            )
            main.idleFor(500, TimeUnit.MILLISECONDS)
            assertEquals(listOf(fingerprint, face, face), posted)
        } finally {
            schedule.cancelAll()
            builder.endAuthFlow(1L)
            host.pause().stop().destroy()
        }
    }

    @Test
    fun immediateReplacementRetiresThePreviousDialogWithoutItsDismissCallback() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        try {
            val manager = host.get().supportFragmentManager
            val previous = BiometricPromptCompatDialog.getFragment(false)
            var previousDismissed = 0
            previous.setOnDismissListener { previousDismissed++ }
            assertTrue(previous.showReplacingPrevious(manager))

            val replacement = BiometricPromptCompatDialog.getFragment(false)
            var replacementDismissed = 0
            replacement.setOnDismissListener { replacementDismissed++ }
            assertTrue(replacement.showReplacingPrevious(manager))
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(1, TimeUnit.SECONDS)

            assertFalse(previous.isAdded)
            assertEquals(0, previousDismissed)
            assertSame(replacement, manager.findFragmentByTag(BiometricPromptCompatDialog.TAG))
            assertTrue(replacement.isShowing)
            replacement.dismissForStageHandoff()
            main.idle()
            assertEquals(1, replacementDismissed)
            assertFalse(replacement.isAdded)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun nativeStageAfterBehaviorPreparesOnePlusCryptoVerification() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default().withType(fingerprint), host.get())
        val originalSdk = Build.VERSION.SDK_INT
        val originalDevice = BiometricPromptCompat.deviceInfo
        try {
            builder.beginAuthFlow(1L) {}
            val types = ReflectionHelpers.getField<AuthFlowRouteCache<Boolean, Set<BiometricType>>>(
                builder, "filteredTypeCache"
            )
            types.setPrepared(true, setOf(fingerprint))
            types.setPrepared(false, emptySet())
            val routes = ReflectionHelpers.getField<AuthFlowRouteCache<BiometricType, SelectedBiometricRoute?>>(
                builder, "selectedRouteCache"
            )
            routes.setPrepared(fingerprint, SelectedBiometricRoute(
                fingerprint, BiometricProviderType.HARDWARE, true, emptyList(), BiometricApi.BIOMETRIC_API
            ))
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.S)
            BiometricPromptCompat.deviceInfo = DeviceInfo("OnePlus 9", "OnePlus 9", emptySet(), 0L)

            builder.authenticationStageTypes = setOf(BiometricType.BIOMETRIC_BEHAVIOR)
            assertFalse(builder.shouldVerifyAutomaticCrypto())
            builder.authenticationStageTypes = setOf(fingerprint)
            var failure: AuthenticationFailureReason? = null
            BiometricPromptApi28Impl(builder).authenticate(object : BiometricPromptCompat.AuthenticationCallback() {
                override fun onFailed(failed: Set<AuthenticationResult>) {
                    failure = failed.single().reason
                }
            })

            // An explicit modality ends the test before creating the native prompt.
            assertEquals(AuthenticationFailureReason.UNSUPPORTED_AUTHENTICATION_TYPE, failure)
            assertEquals(BiometricCryptographyPurpose.ENCRYPT, builder.getAuthenticationCryptographyPurpose()?.purpose)
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdk)
            BiometricPromptCompat.deviceInfo = originalDevice
            builder.endAuthFlow(1L)
            host.pause().stop().destroy()
        }
    }

    @Test
    fun fallbackSelectionClosesOnceEvenWhenTheFragmentStateIsSaved() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        try {
            val manager = host.get().supportFragmentManager
            val dialog = BiometricPromptCompatDialog.getFragment(false)
            dialog.showNow(manager, "compat")
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            assertTrue(dialog.isActive)

            var selected = 0
            dialog.dismissAfterFallbackSelection {
                host.saveInstanceState(Bundle())
                assertTrue(manager.isStateSaved)
                selected++
            }
            main.idleFor(1, TimeUnit.SECONDS)
            manager.executePendingTransactions()

            assertEquals(1, selected)
            assertFalse(dialog.isAdded)
            assertFalse(dialog.isShowing)
        } finally {
            host.pause().stop().destroy()
        }
    }
}

class CompatFallbackHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(androidx.appcompat.R.style.Theme_AppCompat)
        super.onCreate(savedInstanceState)
    }
}
