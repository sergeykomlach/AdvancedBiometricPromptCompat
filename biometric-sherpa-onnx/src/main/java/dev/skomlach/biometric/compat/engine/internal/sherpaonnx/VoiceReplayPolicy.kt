package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

internal fun fingerprintVoiceSample(sample: VoiceSample): Long? {
    val pcm = sample.pcmFloat ?: return null
    var hash = FNV_OFFSET_BASIS
    hash = hash xor sample.sampleRateHz.toLong()
    hash *= FNV_PRIME
    hash = hash xor pcm.size.toLong()
    hash *= FNV_PRIME
    pcm.forEach { value ->
        hash = hash xor value.toRawBits().toLong()
        hash *= FNV_PRIME
    }
    return hash
}

private const val FNV_OFFSET_BASIS = -3750763034362895579L
private const val FNV_PRIME = 1099511628211L

