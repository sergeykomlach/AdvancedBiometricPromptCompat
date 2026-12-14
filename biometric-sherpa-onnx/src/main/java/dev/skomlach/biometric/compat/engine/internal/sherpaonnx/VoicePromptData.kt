package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import android.os.Bundle
import dev.skomlach.biometric.compat.custom.VoicePcmInput
import dev.skomlach.biometric.compat.custom.VoicePhrasePolicy

internal const val VOICE_EXTRA_SAMPLE_RATE = "voice.sample_rate"
internal const val VOICE_EXTRA_PCM_FLOAT = "voice.pcm_float"
internal const val VOICE_EXTRA_EMBEDDING = "voice.embedding"
internal const val VOICE_EXTRA_PHRASE = "voice.phrase"
internal const val VOICE_EXTRA_SAMPLE_COUNT = "voice.sample_count"

internal fun buildVoiceExtras(
    existing: Bundle?,
    phrase: CharSequence?,
    sampleRateHz: Int,
    pcmSamples: Collection<FloatArray>
): Bundle {
    val extras = VoicePcmInput.replace(existing, sampleRateHz, pcmSamples)
    VoicePhrasePolicy.requestLabel(phrase)?.let { extras.putString(VOICE_EXTRA_PHRASE, it) }
    return extras
}

internal fun hasVoiceInput(extras: Bundle?): Boolean = VoicePcmInput.hasInput(extras)

