package dev.skomlach.biometric.behavior.credential

import dev.skomlach.common.storage.SharedPreferenceProvider
import dev.skomlach.common.storage.editProtected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CredentialStorageTest {
    @Test fun protectedProfileRejectsMalformedDataUntilExplicitRemoval() = runBlocking {
        val owner = UUID.randomUUID().toString()
        val prefs = SharedPreferenceProvider.getProtectedPreferences("behavior.credential.v1")
        val key = "$owner:v1:PIN_4"
        val channel = CredentialChannel.pin(4)
        withContext(Dispatchers.Main) {
            var consent = true
            val guard = CredentialGuard(owner, "v1") { consent }
            suspend fun entry(): CredentialTypingSession {
                val input = guard.begin(channel)
                input.acceptedPress()
                for (interval in listOf(100L, 260L, 160L)) {
                    delay(interval)
                    input.acceptedPress()
                }
                return input
            }
            try {
                val cancelled = entry()
                consent = false
                assertTrue(cancelled.finish().isStale)
                assertFalse(cancelled.confirmTrusted())
                consent = true
                assertEquals(CredentialProfileState.EMPTY, guard.getProfileStatus(channel).state)

                val trusted = entry()
                assertEquals(CredentialStatus.LEARNING, trusted.finish().status)
                assertTrue(trusted.confirmTrusted())
                withContext(Dispatchers.IO) {
                    assertNotNull(prefs.getString(key, null))
                    prefs.editProtected { putString(key, "malformed") }
                }
                val profile = guard.getProfileStatus(channel)
                assertEquals(CredentialProfileState.UNAVAILABLE, profile.state)
                assertNull(profile.remainingVisits)
                val attempt = entry()
                val result = attempt.finish()
                assertFalse(result.isStale)
                assertEquals(CredentialStatus.UNAVAILABLE, result.status)
                assertFalse(attempt.confirmTrusted())
                withContext(Dispatchers.IO) { assertEquals("malformed", prefs.getString(key, null)) }
            } finally {
                consent = false
                guard.forget()
            }
        }
        assertFalse(prefs.contains(key))
    }
}
