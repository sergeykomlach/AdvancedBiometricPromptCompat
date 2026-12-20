package dev.skomlach.biometric.compat

import android.Manifest
import android.os.Bundle
import androidx.annotation.RestrictTo
import dev.skomlach.biometric.compat.custom.MicrophoneVoicePromptFactory
import dev.skomlach.biometric.compat.custom.SoftwareBiometricRuntime
import dev.skomlach.biometric.compat.custom.VoicePcmInput
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.Huawei3DFaceUnlockModule
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.common.permissions.PermissionUtils

private val SelectedBiometricRoute.usesAppSensor: Boolean
    get() = !usesBiometricPromptHardware && (provider == BiometricProviderType.SOFTWARE ||
        module is Huawei3DFaceUnlockModule)

// A cached route can be reused with a different input. Only PCM-aware voice prompts
// consume supplied samples instead of opening the microphone.
private inline fun List<String>.forInput(runtime: SoftwareBiometricRuntime?, hasVoiceInput: () -> Boolean): List<String> {
    if (Manifest.permission.RECORD_AUDIO !in this ||
        runtime?.manager?.biometricType != BiometricType.BIOMETRIC_VOICE ||
        runtime.promptFactory !is MicrophoneVoicePromptFactory || !hasVoiceInput()
    ) return this
    return filterNot { it == Manifest.permission.RECORD_AUDIO }
}

@JvmSynthetic
internal fun SelectedBiometricRoute.requiredPermissions(extras: Bundle?): List<String> =
    if (usesAppSensor) permissions.forInput((module as? SoftwareBiometricModule)?.runtime) {
        VoicePcmInput.hasInput(extras)
    } else permissions

/** Discovery and preparation may still lead to a permission request. Only capture consumes a grant. */
internal enum class SensorCheckStage { DISCOVERY, PREPARATION, CAPTURE }

internal class SensorDenial(val permission: String, val access: SensorAccess)

/** The absence of Camera2 devices says nothing about an independently attached camera. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
interface DirectCameraProvider {
    @JvmSynthetic
    fun hasDirectCamera(): Boolean
}

@JvmSynthetic
internal inline fun SensorAccess.forCamera(provider: () -> DirectCameraProvider?): SensorAccess =
    if (this == SensorAccess.UNAVAILABLE && provider()?.hasDirectCamera() == true)
        SensorAccess.NO_BLOCK_REPORTED else this

/** One worker pass. Never store these readings in a route, builder or hardware cache. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal class BiometricSensorAccess(
    private val stage: SensorCheckStage = SensorCheckStage.DISCOVERY,
    readCamera: () -> SensorAccess = { SensorPrivacyCheck.cameraAvailability() },
    readMicrophone: () -> SensorAccess = { SensorPrivacyCheck.microphoneAccess() }
) {
    private val camera = lazy(LazyThreadSafetyMode.NONE, readCamera)
    private val microphone = lazy(LazyThreadSafetyMode.NONE, readMicrophone)

    @get:JvmSynthetic
    val requiresResumedHost: Boolean
        get() = stage == SensorCheckStage.CAPTURE && (camera.isInitialized() || microphone.isInitialized())

    @JvmSynthetic
    fun blocks(module: BiometricModule?, extras: Bundle? = null): Boolean {
        if (module !is SoftwareBiometricModule && module !is Huawei3DFaceUnlockModule) return false
        val runtime = (module as? SoftwareBiometricModule)?.runtime
        val permissions = BiometricManagerCompat.getUsedPermissions(module)
        return denial(permissions.forInput(runtime) { VoicePcmInput.hasInput(extras) }, runtime) != null
    }

    @JvmSynthetic
    fun blocksInitialPreparation(runtime: SoftwareBiometricRuntime, hasVoiceInput: Boolean): Boolean =
        denial(runtime.manager.getPermissions().forInput(runtime) { hasVoiceInput }, runtime) != null

    @JvmSynthetic
    fun denial(route: SelectedBiometricRoute, extras: Bundle? = null): SensorDenial? =
        if (route.usesAppSensor) denial(route.requiredPermissions(extras),
            (route.module as? SoftwareBiometricModule)?.runtime) else null

    @JvmSynthetic
    fun blockedPermission(route: SelectedBiometricRoute, extras: Bundle? = null): String? =
        denial(route, extras)?.permission

    // Background preparation cannot request a permission. Resolve the input once for both checks.
    @JvmSynthetic
    fun canPrepareDeferred(route: SelectedBiometricRoute, extras: Bundle?): Boolean {
        val permissions = route.requiredPermissions(extras)
        return PermissionUtils.INSTANCE.hasSelfPermissions(permissions) &&
            (!route.usesAppSensor || denial(permissions, (route.module as? SoftwareBiometricModule)?.runtime) == null)
    }

    private fun denial(permissions: List<String>, runtime: SoftwareBiometricRuntime?): SensorDenial? {
        if (Manifest.permission.CAMERA in permissions) {
            val access = camera.value.forCamera { runtime?.manager as? DirectCameraProvider }
            if (access.preventsUse()) return SensorDenial(Manifest.permission.CAMERA, access)
        }
        if (Manifest.permission.RECORD_AUDIO in permissions && microphone.value.preventsUse()) {
            return SensorDenial(Manifest.permission.RECORD_AUDIO, microphone.value)
        }
        return null
    }

    private fun SensorAccess.preventsUse(): Boolean =
        if (stage == SensorCheckStage.CAPTURE) preventsCapture else unavailable
}
