package dev.skomlach.biometric.compat.custom

import android.os.Binder
import android.os.Bundle
import androidx.annotation.RestrictTo
import dev.skomlach.biometric.compat.BiometricType

/** Only a fresh microphone recording may use this callback. Supplied PCM uses onReady. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
interface MicrophoneVoicePromptFactory : BackgroundSoftwareBiometricEnrollmentPromptFactory {
    interface Callbacks : SoftwareBiometricPromptHost.Callbacks {
        fun onMicrophoneReady(extras: Bundle)
    }
}

internal class SoftwareCaptureTrust(val profile: SoftwareBiometricSecurityProfile, val trusted: Boolean)

/** Selection checks the capture capability. Execution requires the recording from that exact prompt. */
internal fun SoftwareBiometricRuntime.captureTrust(microphone: Boolean): SoftwareCaptureTrust {
    val profile = manager.securityProfile
    if (microphone && !isRetired && promptFactory is MicrophoneVoicePromptFactory &&
        promptFactory.requiresReadyExtrasBeforeAuthentication &&
        promptFactory.biometricType == BiometricType.BIOMETRIC_VOICE &&
        manager.biometricType == BiometricType.BIOMETRIC_VOICE &&
        profile == SoftwareBiometricSecurityProfile.passiveCompatibility(BiometricType.BIOMETRIC_VOICE)
    ) {
        return SoftwareCaptureTrust(profile.copy(requiresTrustedCapture = true, allowsCompatibilityCapture = false), true)
    }
    return SoftwareCaptureTrust(profile, manager.trustedCaptureForAuthentication)
}

/** Local, single-use handoff. The public extras never certify, or provide, the recorded samples. */
internal class MicrophoneRecording(private val runtime: SoftwareBiometricRuntime) : Binder() {
    private var sample: FloatArray? = null
    private var rate = 0
    @Volatile private var closed = false

    @Synchronized
    fun prepare(extras: Bundle): Bundle? {
        if (closed || rate != 0 || runtime.isRetired) return null
        sample = VoicePcmInput.read(extras).singleOrNull() ?: return null
        rate = extras.getInt(VoicePcmInput.RATE)
        return VoicePcmInput.clear(extras).apply { putBinder(KEY, this@MicrophoneRecording) }
    }

    @Synchronized
    fun close() {
        closed = true
        sample?.fill(0f)
        sample = null
    }

    fun isCurrent(owner: SoftwareBiometricRuntime?) = owner === runtime && !closed && runtime.isSelected

    @Synchronized
    private fun take(owner: SoftwareBiometricRuntime?, request: Bundle): Boolean {
        val audio = sample ?: return false
        if (!isCurrent(owner) || VoicePcmInput.hasInput(request)) return false
        sample = null
        request.putInt(VoicePcmInput.RATE, rate)
        request.putFloatArray(VoicePcmInput.PCM, audio)
        return true
    }

    companion object {
        const val KEY = "biometric.internal.voice.recording"

        fun consume(owner: SoftwareBiometricRuntime?, request: Bundle?): MicrophoneRecording? {
            if (request == null) return null
            val recording = request.getBinder(KEY) as? MicrophoneRecording
            request.remove(KEY)
            return recording?.takeIf { it.take(owner, request) }
        }
    }
}
