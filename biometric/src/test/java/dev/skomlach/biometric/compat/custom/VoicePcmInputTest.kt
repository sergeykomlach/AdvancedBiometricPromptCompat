package dev.skomlach.biometric.compat.custom

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BundleBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], manifest = Config.NONE)
class VoicePcmInputTest {
    @Test fun builderRejectsWholeBatchAndExplicitNullClearsInput() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
                .setVoicePcmSample(16_000, floatArrayOf(0.8f))
            val sample = floatArrayOf(0.5f)
            for (bad in listOf(emptyList(), List(6) { sample }, listOf(sample, floatArrayOf()),
                listOf(sample, FloatArray(192_001)))) {
                assertThrows(IllegalArgumentException::class.java) { builder.setVoicePcmSamples(16_000, bad) }
            }
            assertThrows(IllegalArgumentException::class.java) { builder.setVoicePcmSample(0, sample) }
            assertEquals(0.8f, VoicePcmInput.read(builder.getExtras()!!).single().single(), 0f)
            builder.setVoicePcmSample(16_000, null)
            assertFalse(VoicePcmInput.hasInput(builder.getExtras()))
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun preparedInputIsScopedToOneRequestWithTheSameBuilder() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), host.get())
            repeat(2) { iteration ->
                val sample = floatArrayOf(iteration.toFloat())
                val captured = VoicePcmInput.replace(null, 16_000, listOf(sample))
                val request = BundleBuilder.create(builder, captured)
                sample.fill(0f)
                assertEquals(iteration.toFloat(), VoicePcmInput.read(request).single().single(), 0f)
                assertFalse(VoicePcmInput.hasInput(BundleBuilder.create(builder)))
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun malformedAudioIsRejectedWithoutRequestingAutomaticCapture() {
        val extras = Bundle().apply {
            putInt("voice.sample_rate", 16000)
            putFloatArray("voice.pcm_float.0", floatArrayOf(0.5f))
        }
        assertTrue(VoicePcmInput.hasInput(extras))
        assertTrue(VoicePcmInput.read(extras).isEmpty())
        extras.putInt("voice.sample_count", 1)
        assertEquals(1, VoicePcmInput.read(extras).size)
        extras.putFloatArray("voice.pcm_float", floatArrayOf(0.5f))
        assertTrue(VoicePcmInput.read(extras).isEmpty())
        extras.remove("voice.pcm_float")
        extras.putInt("voice.sample_count", 0)
        assertTrue(VoicePcmInput.read(extras).isEmpty())
    }
}
