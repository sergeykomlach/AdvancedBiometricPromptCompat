package dev.skomlach.biometric.bridge

import androidx.activity.ComponentActivity
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class HostBridgeTest {
    class SecureHost : ComponentActivity(), BiometricEnrollmentAuthorizer {
        var grant = false
        var onConsume: () -> Unit = {}
        override fun authorizeBiometricEnrollment(request: BiometricAuthRequest): Boolean {
            if (!grant || request.type != BiometricType.BIOMETRIC_FACE) return false
            grant = false
            onConsume()
            return true
        }
    }

    @Test fun invalidPhraseCannotConsumeTheHostGrant() {
        val owner = Robolectric.buildActivity(SecureHost::class.java).setup()
        val bridge = BiometricBridge()
        val host = owner.get()
        val replies = mutableListOf<Any>()
        try {
            host.grant = true
            for (method in listOf("setupAuthorized", "setup")) {
                bridge.call(host, method, mapOf("type" to "BIOMETRIC_FACE", "voicePhrase" to "x".repeat(257))) {
                    replies += it.getValue("status")
                }
            }
            assertEquals(List(2) { "invalidRequest" }, replies)
            assertTrue(host.grant)
            assertNull(shadowOf(host).nextStartedActivity)
            BridgeRequest.parse(mapOf("voicePhrase" to " " + "x".repeat(256)))
        } finally {
            bridge.close()
            owner.pause().stop().destroy()
        }
    }

    @Test fun pausedHostPreservesItsGrantAndRechecksAfterAuthorization() {
        val owner = Robolectric.buildActivity(SecureHost::class.java).setup()
        val bridge = BiometricBridge()
        val activity = owner.get()
        val replies = mutableListOf<Any>()
        var consumed = 0
        fun setup(method: String) = bridge.call(activity, method, mapOf("type" to "BIOMETRIC_FACE")) {
            replies += it.getValue("status")
        }
        try {
            activity.grant = true
            activity.onConsume = { consumed++ }
            owner.pause()
            setup("setupAuthorized")
            setup("setup")
            assertEquals(0, consumed)
            assertTrue(activity.grant)
            owner.resume()
            activity.onConsume = { consumed++; owner.pause() }
            setup("setupAuthorized")
            assertEquals(1, consumed)
            assertEquals(List(3) { "hostUnavailable" }, replies)
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            bridge.close()
            owner.stop().destroy()
        }
    }

    @Test fun cancelDuringAuthorizationDoesNotOpenAnEnrollmentPrompt() {
        val owner = Robolectric.buildActivity(SecureHost::class.java).setup()
        val bridge = BiometricBridge()
        val replies = mutableListOf<Any>()
        try {
            val activity = owner.get()
            activity.grant = true
            activity.onConsume = {
                bridge.call(activity, "cancel", emptyMap<String, Any>()) { replies += it.getValue("status") }
            }
            bridge.call(activity, "setupAuthorized", mapOf("type" to "BIOMETRIC_FACE")) {
                replies += it.getValue("status")
            }
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(listOf("canceled", "canceled"), replies)
        } finally {
            bridge.close()
            owner.pause().stop().destroy()
        }
    }

    @Test fun enrollmentRequiresNativeGrantEvenIfCallerTriesLegacySetup() {
        val plain = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val secure = Robolectric.buildActivity(SecureHost::class.java).setup()
        val bridge = BiometricBridge()
        val replies = mutableListOf<Any>()
        fun setup(host: ComponentActivity, method: String = "setupAuthorized") {
            bridge.call(host, method, mapOf("type" to "BIOMETRIC_FACE", "provider" to "SOFTWARE")) {
                replies += it.getValue("status")
            }
        }
        try {
            setup(plain.get())
            setup(secure.get())
            setup(secure.get(), "setup")
            assertEquals(List(3) { "authorizationRequired" }, replies)
            secure.get().grant = true
            setup(secure.get())
            assertEquals("dev.skomlach.biometric.compat.host.CompatPromptActivity",
                shadowOf(secure.get()).nextStartedActivity.component?.className)
            bridge.call(secure.get(), "cancel", emptyMap<String, Any>()) { replies += it.getValue("status") }
            setup(secure.get())
            assertEquals(listOf("canceled", "canceled", "authorizationRequired"), replies.takeLast(3))
        } finally {
            bridge.close()
            secure.pause().stop().destroy()
            plain.pause().stop().destroy()
        }
    }

    @Test fun coldStartDoesNotReportCachedAvailabilityAsDiscovery() {
        val bridge = BiometricBridge()
        val replies = mutableListOf<Map<String, Any>>()
        try {
            repeat(2) {
                bridge.call(null, "capabilities", emptyMap<String, Any>(), replies::add)
            }
            assertEquals(List(2) { mapOf("status" to "initializing") }, replies)
        } finally {
            bridge.close()
        }
    }

    @Test fun recreationHoldsOneResultAndRejectsAnotherRegistrationOrCancellation() {
        val pending = PendingCall()
        val owner = Any()
        val replies = mutableListOf<Any>()
        fun begin() = checkNotNull(pending.begin { replies += it.getValue("status") }).also {
            it.bind(owner)
            assertTrue(pending.suspendDelivery() === it)
            it.finish(mapOf("status" to "success"))
        }

        val first = begin()
        assertTrue(replies.isEmpty())
        pending.resumeDelivery(owner)
        pending.resumeDelivery(owner)
        assertEquals(listOf("success"), replies)
        begin()
        first.abort()
        pending.resumeDelivery(Any())
        begin()
        pending.cancel { replies += it.getValue("status") }
        pending.resumeDelivery(owner)
        begin()
        pending.detach()
        pending.resumeDelivery(owner)
        assertEquals(listOf("success", "canceled", "canceled", "canceled", "canceled"), replies)
    }

    @Test fun configurationChangeKeepsTheRequestUntilItsOwnerReturnsOrCancels() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val other = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val bridge = BiometricBridge()
        val replies = mutableListOf<Any>()
        fun call(method: String) = bridge.call(owner.get(), method, emptyMap<String, Any>()) {
            replies += it.getValue("status")
        }
        try {
            call("authenticate")
            bridge.detachForConfigurationChange()
            owner.recreate()
            bridge.reattach(owner.get())
            assertTrue(replies.isEmpty())
            call("authenticate")
            assertEquals(listOf("busy"), replies)
            call("cancel")
            assertEquals(listOf("busy", "canceled", "canceled"), replies)

            call("authenticate")
            bridge.detachForConfigurationChange()
            bridge.reattach(other.get())
            assertEquals(listOf("busy", "canceled", "canceled", "canceled"), replies)
        } finally {
            bridge.close()
            owner.pause().stop().destroy()
            other.pause().stop().destroy()
        }
    }

    @Test fun detachmentReleasesOnlyOwnPendingHandoffAndNoSamplesCrossIntent() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val first = BiometricBridge()
        val other = BiometricBridge()
        val replies = mutableListOf<Any>()
        fun send(engine: BiometricBridge, method: String) {
            engine.call(owner.get(), method, mapOf("type" to "BIOMETRIC_VOICE", "voicePhrase" to "private")) {
                replies.add(it.getValue("status"))
            }
        }
        try {
            send(first, "authenticate")
            val intent = shadowOf(owner.get()).nextStartedActivity
            assertEquals("dev.skomlach.biometric.compat.host.CompatPromptActivity", intent.component?.className)
            assertTrue(intent.extras?.keySet()?.none { intent.getStringExtra(it) == "private" } == true)
            send(first, "setup")
            send(other, "cancel")
            assertEquals(listOf("busy", "idle"), replies)
            first.detach()
            first.detach()
            send(other, "setup")
            other.close()
            assertEquals(listOf("busy", "idle", "canceled", "canceled"), replies)
        } finally {
            first.close()
            other.close()
            owner.pause().stop().destroy()
        }
    }
}
