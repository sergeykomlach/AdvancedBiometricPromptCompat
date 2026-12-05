package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import dev.skomlach.biometric.compat.custom.SoftwareBiometricInitializationState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaOnnxVoiceEngineTest {
    @Test
    fun returnsEmbeddingProducedByConfiguredRuntime() {
        val expected = floatArrayOf(0.1f, -0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f)
        val runtime = FakeRuntime(available = true, embedding = expected)
        val engine = SherpaOnnxVoiceEngine(runtime)
        assertTrue(engine.prepare())
        val result = engine.extractEmbedding(sample())

        assertTrue(engine.isAvailable())
        assertArrayEquals(expected, result?.embedding, 0f)
        assertEquals(VoiceQualityIssue.NONE, result?.qualityIssue)
    }

    @Test
    fun reportsInvalidEmbeddingWhenRuntimeIsUnavailable() {
        val runtime = FakeRuntime(available = false, embedding = null)
        val engine = SherpaOnnxVoiceEngine(runtime)
        val result = engine.extractEmbedding(sample())

        assertFalse(engine.isAvailable())
        assertEquals(VoiceQualityIssue.EMBEDDING_INVALID, result?.qualityIssue)
    }

    @Test
    fun degradesToUnavailableWhenConsumerDidNotPackageSherpaRuntime() {
        val runtime = safelyCreateSherpaRuntime {
            throw NoClassDefFoundError("com/k2fsa/sherpa/onnx/SpeakerEmbeddingExtractor")
        }
        val engine = SherpaOnnxVoiceEngine(runtime)

        assertFalse(engine.isAvailable())
        assertEquals(
            VoiceQualityIssue.EMBEDDING_INVALID,
            engine.extractEmbedding(sample())?.qualityIssue
        )
    }

    @Test
    fun extractionFailureReleasesTheNativeRuntimeAndKeepsTheProviderSelection() {
        var closes = 0
        val runtime = object : SherpaOnnxEmbeddingRuntime {
            override val templateIdentity = "test-model"
            override fun isAvailable() = true
            override fun extractEmbedding(pcm: FloatArray, sampleRateHz: Int): FloatArray? =
                throw IllegalStateException("Extractor unavailable")
            override fun close() { closes++ }
        }
        val engine = SherpaOnnxVoiceEngine(runtime)
        assertTrue(engine.prepare())

        assertEquals(VoiceQualityIssue.EMBEDDING_INVALID, engine.extractEmbedding(sample())?.qualityIssue)
        assertEquals(SoftwareBiometricInitializationState.READY, engine.initializationState)
        assertFalse(engine.isAvailable())
        engine.closeRuntime()
        assertEquals(1, closes)
    }

    @Test
    fun missingNativeDestructorCannotEscapeFailedPreparation() {
        val runtime = object : SherpaOnnxEmbeddingRuntime {
            override fun isAvailable() = false
            override fun extractEmbedding(pcm: FloatArray, sampleRateHz: Int): FloatArray? = null
            override fun close() { throw UnsatisfiedLinkError("Optional destructor unavailable") }
        }
        val engine = SherpaOnnxVoiceEngine(runtime)

        assertFalse(engine.prepare())
        assertEquals(SoftwareBiometricInitializationState.FAILED, engine.initializationState)
    }

    private fun sample() = VoiceSample(
        sampleRateHz = 16_000,
        pcmFloat = floatArrayOf(0.1f, 0.2f, 0.3f),
        embedding = null,
        phrase = null
    )

    private class FakeRuntime(
        private val available: Boolean,
        private val embedding: FloatArray?
    ) : SherpaOnnxEmbeddingRuntime {
        override val templateIdentity = "test-model"
        override fun isAvailable(): Boolean = available

        override fun extractEmbedding(pcm: FloatArray, sampleRateHz: Int): FloatArray? = embedding
    }
}
