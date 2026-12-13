package dev.skomlach.biometric.compat.engine.internal.voice

import dev.skomlach.biometric.compat.custom.VoiceReplayHistory
import dev.skomlach.biometric.compat.custom.VoicePhrasePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceAttackMatrixTest {
    @Test
    fun knownVoiceAttackVectorsAreRejectedByPolicy() {
        val pcm = FloatArray(128) { it / 100f }
        val embedding = FloatArray(8) { if (it == 0) 1f else 0f }
        val history = VoiceReplayHistory { 10_000L }
        val fingerprints = listOf(fingerprintVoiceSample(VoiceSample(16_000, pcm, null, null)))
        val vectors = listOf(
            "embedding-only" to
                (evaluateVoiceSampleTrust(
                    VoiceSample(16_000, null, embedding, null), false
                ) == VoiceSampleTrustDecision.REJECT_PRECOMPUTED_EMBEDDING),
            "pcm-with-injected-embedding" to
                (evaluateVoiceSampleTrust(
                    VoiceSample(16_000, pcm, embedding, null), false
                ) == VoiceSampleTrustDecision.REJECT_PRECOMPUTED_EMBEDDING),
            "missing-phrase" to
                VoicePhrasePolicy.matching(listOf("challenge"), null) { it }.isEmpty(),
            "recent-replay" to
                (history.admit(fingerprints, isEnrollment = true) &&
                    !history.admit(fingerprints, isEnrollment = false))
        )

        assertEquals(emptyList<String>(), vectors.filterNot { it.second }.map { it.first })
    }
}
