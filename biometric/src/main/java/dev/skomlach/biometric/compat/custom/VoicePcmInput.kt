package dev.skomlach.biometric.compat.custom

import android.os.Bundle
import androidx.annotation.RestrictTo

/** Shared request contract for the builder and both voice providers. Stored legacy data has its own decoder. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
object VoicePcmInput {
    internal const val RATE = "voice.sample_rate"
    private const val COUNT = "voice.sample_count"
    internal const val PCM = "voice.pcm_float"
    private const val EMBEDDING = "voice.embedding"
    private const val MAX_COUNT = 5

    // A malformed explicit request is still an input. It must never implicitly turn on the microphone.
    fun hasInput(extras: Bundle?): Boolean = extras != null &&
        (extras.containsKey(COUNT) || extras.containsKey(PCM) || extras.containsKey(EMBEDDING) ||
            extras.containsKey(RATE) || extras.keySet().any { it.startsWith("$PCM.") })

    fun clear(existing: Bundle?): Bundle = Bundle(existing ?: Bundle()).apply {
        remove(RATE)
        remove(COUNT)
        remove(PCM)
        remove(EMBEDDING)
        keySet().filter { it.startsWith("$PCM.") }.forEach { remove(it) }
    }

    fun replace(existing: Bundle?, sampleRateHz: Int, samples: Collection<FloatArray>): Bundle {
        require(samples.size in 1..MAX_COUNT) { "Expected one to five voice samples" }
        val batch = samples.toList()
        require(batch.size in 1..MAX_COUNT && batch.all { validSize(it, sampleRateHz) }) {
            "Invalid voice sample rate or PCM length"
        }
        return clear(existing).apply {
            putInt(RATE, sampleRateHz)
            if (batch.size == 1) {
                putFloatArray(PCM, batch.single().copyOf())
            } else {
                putInt(COUNT, batch.size)
                batch.forEachIndexed { index, sample -> putFloatArray("$PCM.$index", sample.copyOf()) }
            }
        }
    }

    fun read(extras: Bundle): List<FloatArray> {
        if (extras.containsKey(EMBEDDING)) return emptyList()
        val rate = extras.getInt(RATE, 0)
        val indexed = extras.containsKey(COUNT)
        val count = if (indexed) extras.getInt(COUNT, 0) else 1
        if (count !in 1..MAX_COUNT || (indexed && extras.containsKey(PCM))) return emptyList()
        if (extras.keySet().count { it.startsWith("$PCM.") } != (if (indexed) count else 0)) return emptyList()
        val batch = List(count) { index ->
            val sample = extras.getFloatArray(if (indexed) "$PCM.$index" else PCM) ?: return emptyList()
            if (!validSize(sample, rate)) return emptyList()
            sample
        }
        return batch.map { it.copyOf() }
    }

    private fun validSize(sample: FloatArray, rate: Int): Boolean =
        rate in 8_000..96_000 && sample.size in 1..(rate * 12)
}
