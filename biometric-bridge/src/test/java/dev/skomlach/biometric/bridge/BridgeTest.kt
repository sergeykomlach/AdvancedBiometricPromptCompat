package dev.skomlach.biometric.bridge

import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeTest {
    @Test fun everySelectorSurvivesTransport() {
        for (type in BiometricType.entries) for (api in BiometricApi.entries)
            for (provider in BiometricProviderType.entries) for (confirmation in BiometricConfirmation.entries) {
                val request = BridgeRequest.parse(mapOf(
                    "type" to type.name, "api" to api.name, "provider" to provider.name,
                    "confirmation" to confirmation.name
                )).data.biometricAuthRequest
                assertEquals(type, request.type)
                assertEquals(api, request.api)
                assertEquals(provider, request.provider)
                assertEquals(confirmation, request.confirmation)
            }
    }

    @Test fun malformedOptionsCannotRelaxPolicy() {
        for (values in listOf(
            mapOf("strength" to "CLASS_4"), mapOf("provider" to null), mapOf("type" to 1),
            mapOf("confirmationRequired" to "true"), mapOf("fallbacks" to listOf(" ")),
            mapOf("fallbacks" to List(5) { "choice" }), mapOf("cipher" to "secret"),
            mapOf("allowDeviceCredential" to true, "strength" to "CLASS_3")
        )) assertThrows(IllegalArgumentException::class.java) { BridgeRequest.parse(values) }
    }

    @Test fun syntheticSuccessDoesNotClaimASystemBiometric() {
        val any = AuthenticationResult(BiometricType.BIOMETRIC_ANY)
        val payload = CompatAuthenticationResult.Success(setOf(any)).payload()
        assertEquals(listOf(mapOf("type" to "BIOMETRIC_ANY", "source" to "UNKNOWN")), payload["factors"])
    }

    @Test fun onlyTerminalSuccessIsAuthorizedAndDiagnosticsAreRedacted() {
        val failure = AuthenticationResult(BiometricType.BIOMETRIC_FACE,
            reason = AuthenticationFailureReason.TIMEOUT, description = "private")
        val result = CompatAuthenticationResult.Error(setOf(failure)).payload()
        assertEquals("error", result["status"])
        assertFalse(result.toString().contains("private"))
        assertTrue(result.toString().contains("TIMEOUT"))
        assertEquals("canceled", CompatAuthenticationResult.Canceled(emptySet()).payload()["status"])
        assertEquals(mapOf("status" to "fallback", "index" to 2),
            CompatAuthenticationResult.CustomFallbackSelected(2).payload())
        assertEquals("success", CompatAuthenticationResult.Success(
            setOf(AuthenticationResult(BiometricType.BIOMETRIC_FACE))).payload()["status"])
    }

    @Test fun oldCompletionCannotAffectReplacementOrAnotherEngine() {
        val first = PendingCall()
        val second = PendingCall()
        val replies = mutableListOf<String>()
        val old = first.begin { replies.add(it.getValue("status") as String) }!!
        old.stop = { old.finish(mapOf("status" to "success")) }
        assertEquals(null, first.begin { error("duplicate") })
        first.detach()
        val replacement = first.begin { replies.add(it.getValue("status") as String) }!!
        second.cancel { assertEquals("idle", it["status"]) }
        old.finish(mapOf("status" to "success"))
        replacement.finish(mapOf("status" to "error"))
        replacement.finish(mapOf("status" to "success"))
        assertEquals(listOf("canceled", "error"), replies)
    }

    @Test fun cancellationAndOriginalReplyWaitForReleaseAndSettleOnce() {
        val calls = PendingCall()
        val replies = mutableListOf<String>()
        var stops = 0
        val ticket = calls.begin { replies += "request ${it["status"]}" }!!
        ticket.stop = { stops++ }
        calls.cancel { replies += "cancel ${it["status"]}" }
        calls.cancel { assertEquals("busy", it["status"]) }
        assertEquals(1, stops)
        assertTrue(replies.isEmpty())
        assertEquals(null, calls.begin { error("Premature retry") })
        ticket.finish(mapOf("status" to "success"))
        assertTrue(calls.begin { error("Unexpected callback") } != null)
        ticket.finish(mapOf("status" to "success"))
        assertEquals(listOf("request canceled", "cancel canceled"), replies)
    }

    @Test fun noActivityOrClosedEngineNeverStartsAPrompt() {
        val bridge = BiometricBridge()
        val states = mutableListOf<Any>()
        fun send(method: String) = bridge.call(null, method, emptyMap<String, Any>()) {
            states.add(it.getValue("status"))
        }
        send("authenticate")
        send("setup")
        send("unknown")
        send("cancel")
        bridge.close()
        send("authenticate")
        assertEquals(listOf("unsupportedHost", "unsupportedHost", "invalidRequest", "idle", "detached"), states)
    }
}
