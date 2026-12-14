package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.MicrophoneVoicePromptFactory
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaOnnxProviderPriorityTest {
    @Test
    fun selectedProviderWaitsForMicrophoneCapture() {
        val factory = SherpaOnnxProvider().getPromptFactory()
        assertTrue(factory is MicrophoneVoicePromptFactory)
        assertTrue(factory.requiresReadyExtrasBeforeAuthentication)
        assertEquals(BiometricType.BIOMETRIC_VOICE, factory.biometricType)
    }

    @Test
    fun sherpaUsesTheHighPrioritySoftwareVoiceSlot() {
        assertTrue(SherpaOnnxProvider().promptFactoryPriority > 0)
        assertTrue(SherpaOnnxProvider.MODULE_PRIORITY > BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE)
    }
}
