package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import dev.skomlach.biometric.compat.custom.VoiceRecordingLifetime as RecordingLifetime

// Keep the existing JVM class and signatures for clients of the provider AAR.
internal class VoiceRecordingLifetime(
    startRecording: () -> Unit,
    stopRecording: () -> Unit,
    releaseRecorder: () -> Unit
) {
    private val lifetime = RecordingLifetime(startRecording, stopRecording, releaseRecorder)

    val isActive: Boolean get() = lifetime.isActive
    fun start(): Boolean = lifetime.start()
    fun cancel() = lifetime.cancel()
    fun finish() = lifetime.finish()
}

