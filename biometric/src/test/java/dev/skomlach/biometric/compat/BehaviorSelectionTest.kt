package dev.skomlach.biometric.compat

import android.app.Application
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class BehaviorSelectionTest {
    @Test fun temporaryCaptureDoesNotTurnTheDefaultIntoAnExplicitRequest() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
        try {
            val input = android.widget.EditText(host.get())
            builder.setBehaviorTypingView(input)
            builder.acquirePassiveBehaviorCapture().use {
                assertEquals(BehaviorAuthMode.PASSIVE, builder.getBehaviorAuthMode())
                assertThrows(IllegalStateException::class.java) { builder.acquirePassiveBehaviorCapture() }
            }
            builder.setBehaviorTypingView(null)
            assertEquals(BehaviorAuthMode.EXPLICIT, builder.getBehaviorAuthMode())
            assertFalse(builder.includesBehavior())

            builder.setBehaviorAuthMode(BehaviorAuthMode.EXPLICIT)
            builder.acquirePassiveBehaviorCapture().close()
            assertTrue(builder.includesBehavior())
            val pending = builder.acquirePassiveBehaviorCapture()
            builder.setBehaviorAuthMode(BehaviorAuthMode.EXPLICIT)
            assertEquals(BehaviorAuthMode.PASSIVE, builder.getBehaviorAuthMode())
            assertThrows(IllegalStateException::class.java) { builder.acquirePassiveBehaviorCapture() }
            builder.setBehaviorAuthMode(BehaviorAuthMode.PASSIVE)
            pending.close()
            assertEquals(BehaviorAuthMode.PASSIVE, builder.getBehaviorAuthMode())
        } finally {
            builder.release()
            host.pause().stop().destroy()
        }
    }

    @Test fun defaultDiscoveryRetainsEveryOtherModalityAndLegacyCacheCannotAuthorizeBehavior() {
        val behavior = BiometricType.BIOMETRIC_BEHAVIOR
        val expected = BiometricType.entries.toSet() - behavior - BiometricType.BIOMETRIC_ANY
        for (provider in BiometricProviderType.entries) for (api in BiometricApi.entries) {
            val request = BiometricAuthRequest.default().withApi(api).withProvider(provider)
            assertEquals(expected, request.expandedTypes().toSet())
            assertEquals(expected + behavior, request.expandedTypes(includeBehavior = true).toSet())
            assertEquals(listOf(behavior), request.withType(behavior).expandedTypes())
            if (provider != BiometricProviderType.HARDWARE && api != BiometricApi.BIOMETRIC_API) {
                assertNotEquals("hasEnrolled-$api-BIOMETRIC_ANY-$provider", request.stateCacheKey("hasEnrolled"))
            }
        }
    }

    @Test fun explicitOptInIsBoundToTheRequestAndCannotLeakFromThePreviousFlow() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
            val behavior = BiometricType.BIOMETRIC_BEHAVIOR
            builder.setExtras(Bundle().apply { putString("unrelated", "value") })
            builder.beginAuthFlow(1L) {}
            assertFalse(behavior in builder.requestedTypes())
            builder.setExtras(Bundle().apply { putString("behavior.account_id", "local") })
            assertFalse(behavior in builder.requestedTypes())
            builder.endAuthFlow(1L)
            builder.beginAuthFlow(2L) {}
            assertTrue(behavior in builder.requestedTypes())
            builder.setExtras(null)
            assertTrue(behavior in builder.requestedTypes())
            builder.endAuthFlow(2L)
            assertFalse(behavior in builder.requestedTypes())
            builder.setBehaviorAuthMode(BehaviorAuthMode.EXPLICIT)
            assertTrue(behavior in builder.requestedTypes())
        } finally {
            host.pause().stop().destroy()
        }
    }
}
