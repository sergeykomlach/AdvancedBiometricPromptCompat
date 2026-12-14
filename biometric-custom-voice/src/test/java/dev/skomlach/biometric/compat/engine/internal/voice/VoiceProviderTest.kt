package dev.skomlach.biometric.compat.engine.internal.voice

import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.MicrophoneVoicePromptFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProviderTest {
    @Test
    fun moduleIdPreservesPreviouslyStoredState() {
        // Literal historical name: a future class rename must not change the persisted namespace.
        val previousId = "dev.skomlach.biometric.compat.engine.internal.voice.VoiceBiometricManager".hashCode()

        assertEquals(previousId, VoiceProvider().moduleId)
    }

    @Test
    fun voiceProviderExposesVoicePromptFactory() {
        val factory = VoiceProvider().getPromptFactory()

        assertTrue(factory is MicrophoneVoicePromptFactory)
        assertTrue(factory.requiresReadyExtrasBeforeAuthentication)
        assertEquals(BiometricType.BIOMETRIC_VOICE, factory.biometricType)
    }
}
