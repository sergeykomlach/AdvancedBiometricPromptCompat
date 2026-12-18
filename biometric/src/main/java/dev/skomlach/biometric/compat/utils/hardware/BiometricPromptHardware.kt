/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.biometric.compat.utils.hardware

import android.annotation.TargetApi
import android.content.Context
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.core.content.edit
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricAuthState
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.isSamsungDeviceModel
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.contextprovider.AndroidContext.appContext
import dev.skomlach.common.device.hasFaceID
import dev.skomlach.common.device.hasHeartrateID
import dev.skomlach.common.device.hasIrisScanner
import dev.skomlach.common.device.hasPalmID
import dev.skomlach.common.device.hasVoiceID
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.storage.SharedPreferenceProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.security.InvalidKeyException
import java.security.KeyStore
import java.text.Normalizer
import java.util.IdentityHashMap
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.concurrent.withLock
import kotlin.reflect.KProperty

internal enum class PlatformFaceSupport { SUPPORTED, UNSUPPORTED, UNKNOWN }

internal enum class PlatformIrisSupport { SUPPORTED, UNSUPPORTED, UNKNOWN }

private const val FEATURE_SAMSUNG_IRIS = "com.samsung.android.camera.iris"

private fun hasDistinctFrameworkBiometricLabels(
    faceLabel: String?,
    fingerprintLabel: String?,
    biometricLabel: String?
): Boolean = !faceLabel.isNullOrBlank() && !fingerprintLabel.isNullOrBlank() &&
        !biometricLabel.isNullOrBlank() && setOf(faceLabel, fingerprintLabel, biometricLabel).size == 3

private fun hasExplicitIrisLabel(label: String?): Boolean {
    if (label.isNullOrBlank()) return false
    val iris = BiometricPromptHardware.BiometricLexicon.match(label, BiometricType.BIOMETRIC_IRIS)
    val normalizedLabel = " ${iris.normalizedSource} "
    val namesIris = iris.score >= 3 || iris.matchedTokens.any { " $it " in normalizedLabel }
    return namesIris &&
            !BiometricPromptHardware.BiometricLexicon.match(label, BiometricType.BIOMETRIC_FACE).matched &&
            !BiometricPromptHardware.BiometricLexicon.match(label, BiometricType.BIOMETRIC_FINGERPRINT).matched
}

internal enum class SystemFaceEnrollment {
    ENROLLED, NOT_ENROLLED, UNAVAILABLE_TO_APPS, UNKNOWN;

    val allowsSoftwareFallback: Boolean
        get() = this == NOT_ENROLLED || this == UNAVAILABLE_TO_APPS
}

internal fun resolvePlatformFaceSupport(
    settingName: String?,
    faceLabel: String?,
    fingerprintLabel: String?,
    biometricLabel: String?,
    faceIsOnlyPossibleOtherModality: Boolean,
    strongSettingName: () -> String? = { null },
    weakAuthStatus: () -> Int? = { null }
): PlatformFaceSupport {
    if (hasDistinctFrameworkBiometricLabels(faceLabel, fingerprintLabel, biometricLabel)) {
        fun supportsFace(label: String?): Boolean =
            label == faceLabel || (label == biometricLabel && faceIsOnlyPossibleOtherModality)

        if (supportsFace(settingName)) return PlatformFaceSupport.SUPPORTED
        if (settingName == fingerprintLabel) return PlatformFaceSupport.UNSUPPORTED
        // A positive STRONG label can disambiguate WEAK. A STRONG exclusion still allows Class 2.
        if (supportsFace(strongSettingName())) return PlatformFaceSupport.SUPPORTED
    }
    return if (settingName == null && weakAuthStatus() == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) {
        PlatformFaceSupport.UNSUPPORTED
    } else PlatformFaceSupport.UNKNOWN
}

internal fun resolvePlatformIrisSupport(
    settingName: String?,
    faceLabel: String?,
    fingerprintLabel: String?,
    biometricLabel: String?,
    hasIrisSensor: Boolean,
    hasFaceAndFingerprint: Boolean,
    strongSettingName: () -> String? = { null },
    weakAuthStatus: () -> Int? = { null }
): PlatformIrisSupport {
    val distinctLabels = hasDistinctFrameworkBiometricLabels(faceLabel, fingerprintLabel, biometricLabel)
    fun indicatesIris(label: String?): Boolean = hasExplicitIrisLabel(label) ||
            (distinctLabels && !hasFaceAndFingerprint && label == biometricLabel)

    if (hasIrisSensor && indicatesIris(settingName)) return PlatformIrisSupport.SUPPORTED
    if (distinctLabels && (settingName == faceLabel || settingName == fingerprintLabel)) {
        return PlatformIrisSupport.UNSUPPORTED
    }
    if (hasIrisSensor && indicatesIris(strongSettingName())) return PlatformIrisSupport.SUPPORTED
    return if (settingName == null && weakAuthStatus() == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) {
        PlatformIrisSupport.UNSUPPORTED
    } else PlatformIrisSupport.UNKNOWN
}

internal fun isIrisEnrollmentAdvertised(
    appSupport: PlatformIrisSupport,
    buttonLabel: String?,
    genericIrisLabel: String?,
    hasIrisSensor: Boolean,
    authStatus: () -> Int
): Boolean = hasIrisSensor && (hasExplicitIrisLabel(buttonLabel) ||
        (appSupport == PlatformIrisSupport.SUPPORTED &&
            !genericIrisLabel.isNullOrBlank() && buttonLabel == genericIrisLabel)) &&
        authStatus() == BiometricManager.BIOMETRIC_SUCCESS

internal fun resolvePlatformFaceEnrollment(
    hasFaceSensorSignal: Boolean,
    faceAuthenticationAdvertised: Boolean,
    appSupport: PlatformFaceSupport = PlatformFaceSupport.UNKNOWN
): SystemFaceEnrollment = when {
    faceAuthenticationAdvertised -> SystemFaceEnrollment.ENROLLED
    appSupport == PlatformFaceSupport.UNSUPPORTED -> SystemFaceEnrollment.UNAVAILABLE_TO_APPS
    hasFaceSensorSignal || appSupport == PlatformFaceSupport.SUPPORTED -> SystemFaceEnrollment.UNKNOWN
    else -> SystemFaceEnrollment.NOT_ENROLLED
}

internal inline fun isPlatformFaceHardwareAvailable(
    appSupport: PlatformFaceSupport,
    supportsAppBiometricStrings: Boolean,
    hasLegacyPlatformFaceEvidence: () -> Boolean,
    hasLegacySamsungFaceAndIris: () -> Boolean
): Boolean = when (appSupport) {
    PlatformFaceSupport.SUPPORTED -> true
    PlatformFaceSupport.UNSUPPORTED -> false
    PlatformFaceSupport.UNKNOWN -> (!supportsAppBiometricStrings && hasLegacyPlatformFaceEvidence()) ||
            hasLegacySamsungFaceAndIris()
}

internal inline fun isPlatformIrisHardwareAvailable(
    appSupport: PlatformIrisSupport,
    supportsAppBiometricStrings: Boolean,
    hasLegacyPlatformIrisEvidence: () -> Boolean,
    hasLegacySamsungFaceAndIris: () -> Boolean
): Boolean = when (appSupport) {
    PlatformIrisSupport.SUPPORTED -> true
    PlatformIrisSupport.UNSUPPORTED -> false
    PlatformIrisSupport.UNKNOWN -> (!supportsAppBiometricStrings && hasLegacyPlatformIrisEvidence()) ||
            hasLegacySamsungFaceAndIris()
}

// Discovery crosses the legacy and platform routes synchronously on the calling thread.
// Keep only platform observations here. Provider selection, sensor policy and lockout stay live.
private class Discovery {
    val platforms = IdentityHashMap<Context, PlatformQueries>()
    val sensors = IdentityHashMap<AbstractBiometricModule, Pair<Boolean, Boolean>>()
}

private val discovery = ThreadLocal<Discovery>()

@JvmSynthetic
internal fun <T> withBiometricDiscovery(block: () -> T): T {
    val previous = discovery.get()
    discovery.set(Discovery())
    return try {
        block()
    } finally {
        if (previous == null) discovery.remove() else discovery.set(previous)
    }
}

private fun platformQueries(context: Context): PlatformQueries =
    discovery.get()?.platforms?.getOrPut(context) { PlatformQueries(context) } ?: PlatformQueries(context)

/** Only built-in sensors. FaceLock and Lava include current camera policy in their hardware check. */
@JvmSynthetic
internal fun discoveryHardwareAndEnrollment(
    module: BiometricModule,
    managerAccessible: Boolean
): Pair<Boolean, Boolean>? {
    val sensors = discovery.get()?.sensors ?: return null
    if (module !is AbstractBiometricModule) return null
    if (!managerAccessible) {
        sensors.remove(module)
        return null
    }
    when (module.biometricMethod) {
        BiometricMethod.FINGERPRINT_API23, BiometricMethod.FINGERPRINT_SOTERAPI,
        BiometricMethod.FACE_ANDROIDAPI, BiometricMethod.FACE_SAMSUNG, BiometricMethod.FACE_OPPO,
        BiometricMethod.FACE_HUAWEI, BiometricMethod.FACE_HUAWEI3D, BiometricMethod.FACE_HIHONOR,
        BiometricMethod.FACE_HIHONOR3D, BiometricMethod.FACE_SOTERAPI, BiometricMethod.FACE_MIUI,
        BiometricMethod.IRIS_ANDROIDAPI, BiometricMethod.IRIS_SAMSUNG -> Unit
        else -> return null
    }
    return sensors.getOrPut(module) {
        val present = module.isHardwarePresent
        present to (present && module.hasEnrolled)
    }
}

@JvmSynthetic
internal fun hasBiometricSystemFeature(name: String): Boolean =
    if (discovery.get() == null) appContext.packageManager.hasSystemFeature(name)
    else platformQueries(appContext).hasFeature(name)

// Before Q, AndroidX delegates to FingerprintManager itself. On Q+ the aggregate
// status needs independent fingerprint evidence because it can describe another sensor.
@Suppress("DEPRECATION")
@JvmSynthetic
internal fun isPlatformFingerprintUnavailable(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    return try {
        val queries = platformQueries(appContext)
        queries.hasFeature(PackageManager.FEATURE_FINGERPRINT) &&
            queries.weak.status == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE &&
            appContext.getSystemService(FingerprintManager::class.java)?.isHardwareDetected == false
    } catch (_: Exception) {
        false
    }
}

// A failing getter must stay a failure for each caller's own fallback, including UNKNOWN.
// AndroidX Strings getters can each perform a separate Binder or Keystore call.
private class PlatformRead<T>(read: () -> T) {
    private val result by lazy(LazyThreadSafetyMode.NONE) { runCatching(read) }
    operator fun getValue(owner: Any, property: KProperty<*>): T = result.getOrThrow()
}

private class PlatformQueries(private val context: Context) {
    val modalities = mutableMapOf<BiometricType, BiometricPromptHardware.BiometricModalityDetector.Result>()
    private val features = mutableMapOf<String, Result<Boolean>>()
    val featureNames by PlatformRead {
        context.packageManager.systemAvailableFeatures?.mapNotNull(FeatureInfo::name).orEmpty()
    }

    fun hasFeature(name: String): Boolean = features.getOrPut(name) {
        runCatching { context.packageManager.hasSystemFeature(name) }
    }.getOrThrow()

    private val manager by PlatformRead { BiometricManager.from(context) }
    val weak = Strength(BiometricManager.Authenticators.BIOMETRIC_WEAK)
    val strong = Strength(BiometricManager.Authenticators.BIOMETRIC_STRONG)

    inner class Strength(authenticators: Int) {
        private val strings by PlatformRead { manager.getStrings(authenticators) }
        val buttonLabel by PlatformRead { strings?.buttonLabel?.toString() }
        val promptMessage by PlatformRead { strings?.promptMessage?.toString() }
        val settingName by PlatformRead { strings?.settingName?.toString() }
        val status by PlatformRead { manager.canAuthenticate(authenticators) }
    }

    val labels by lazy(LazyThreadSafetyMode.NONE) {
        try {
            biometricStrings()
        } catch (t: Throwable) {
            BiometricLoggerImpl.e(t)
            emptyList()
        }
    }

    private fun biometricStrings(): List<String> = listOf(
        weak.buttonLabel, weak.promptMessage, weak.settingName,
        strong.buttonLabel, strong.promptMessage, strong.settingName
    ).filterNotNull().filter(String::isNotBlank).distinct()

    private fun frameworkLabel(name: String) = context.resources.getIdentifier(name, "string", "android")
        .takeIf { it != 0 }?.let(context::getText)?.toString()

    val faceLabel by PlatformRead { frameworkLabel("face_app_setting_name") }
    val fingerprintLabel by PlatformRead { frameworkLabel("fingerprint_app_setting_name") }
    val biometricLabel by PlatformRead { frameworkLabel("biometric_app_setting_name") }
}

@TargetApi(Build.VERSION_CODES.P)
class BiometricPromptHardware(authRequest: BiometricAuthRequest) :
    AbstractHardware(authRequest) {
    companion object {
        @Volatile
        private var canAuthenticatePair: Pair<Long, Int>? = null
    }

    private val modalityCache =
        ConcurrentHashMap<BiometricType, Pair<Long, BiometricModalityDetector.Result>>()

    private fun modalityResult(type: BiometricType): BiometricModalityDetector.Result {
        // Different requests own different TTL caches. A discovery must see one fresh set.
        if (discovery.get() != null) return BiometricModalityDetector.detect(appContext, type)
        val now = SystemClock.elapsedRealtime()
        val cached = modalityCache[type]
        if (cached != null && now - cached.first < 1500L) {
            return cached.second
        }
        return BiometricModalityDetector.detect(appContext, type).also {
            modalityCache[type] = SystemClock.elapsedRealtime() to it
            BiometricLoggerImpl.d("modalityResult[$type]=$it")
        }
    }

    private val canAuthenticate: Int
        get() {
            if (discovery.get() != null) return getStatusCode()
            val cached = canAuthenticatePair
            if (cached != null && SystemClock.elapsedRealtime() - cached.first < 1000L) return cached.second
            try {
                return getStatusCode().also {
                    canAuthenticatePair = SystemClock.elapsedRealtime() to it
                }
            } catch (e: Throwable) {
                e(e, "BiometricPromptHardware - canAuthenticate")
                return canAuthenticatePair?.second ?: BiometricManager.BIOMETRIC_STATUS_UNKNOWN
            }
        }

    private fun getStatusCode(): Int {
        var code = BiometricManager.BIOMETRIC_STATUS_UNKNOWN
        try {
            val queries = platformQueries(appContext)
            // BIOMETRIC_WEAK already includes BIOMETRIC_STRONG.
            code = queries.weak.status
            if (code != BiometricManager.BIOMETRIC_SUCCESS) code = queries.strong.status
        } catch (e: Throwable) {
            e(e)
        } finally {
            e("BiometricPromptHardware - canAuthenticate=$code")
        }
        return code
    }

    private fun isAnyHardwareAvailable(status: Int): Boolean {
        return when (status) {
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> false //really no sensors
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> false //security patch required due to vulnerabilities
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> false //Some incompatibility issue
            BiometricManager.BIOMETRIC_SUCCESS -> true //all OK
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN -> true //some biometric exist, but unable to check properly
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> true //sensor Ok, just biometric data missing
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> true //sensor temporary unavailable
            else -> false
        }
    }

    private fun isAnyBiometricEnrolled(status: Int): Boolean {
        return when (status) {
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> false //really no sensors and enrolled data
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> false //security patch required due to vulnerabilities
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> false //Some incompatibility issue
            BiometricManager.BIOMETRIC_SUCCESS -> true //all OK
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN -> true //some biometric exist, but unable to check properly
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> false //no biometric
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> false
            //sensor temporary unavailable; fallback to legacy
            else -> false
        }
    }

    override val isHardwareAvailable: Boolean
        get() = getAuthState().hardwareDetected
    override val isBiometricEnrolled: Boolean
        get() = getAuthState().enrolled
    override val isLockedOut: Boolean
        get() = getAuthState().lockedOut

    override fun getAuthState(): BiometricAuthState {
        return if (biometricAuthRequest.type == BiometricType.BIOMETRIC_ANY) {
            anyAuthState()
        } else {
            typedAuthState(biometricAuthRequest.type)
        }
    }

    override fun lockout() {
        if (!isLockedOut) {
            if (biometricAuthRequest.type == BiometricType.BIOMETRIC_ANY) {
                for (type in BiometricType.entries) {
                    if (type == BiometricType.BIOMETRIC_ANY)
                        continue
                    if (isHardwareAvailableForType(type) && isBiometricEnrolledForType(type)) {
                        BiometricLockoutFix.lockout(type)
                    }
                }
            } else
                BiometricLockoutFix.lockout(biometricAuthRequest.type)
        }
    }

    private val isAnyLockedOut: Boolean
        get() {
            if (canAuthenticate == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE) return true
            for (type in BiometricType.entries) {
                if (BiometricLockoutFix.isLockOut(type))
                    return true
            }
            return false
        }//legacy

    private fun anyAuthState(): BiometricAuthState {
        val status = canAuthenticate
        val enrolled = isAnyBiometricEnrolled(status)
        return BiometricAuthState(
            hardwareDetected = isAnyHardwareAvailable(status),
            enrolled = enrolled,
            lockedOut = enrolled &&
                    (status == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ||
                            BiometricType.entries
                                .filterNot { it == BiometricType.BIOMETRIC_ANY }
                                .any { BiometricLockoutFix.isLockOut(it) }),
            permanentlyLocked = false
        )
    }

    private fun typedAuthState(type: BiometricType): BiometricAuthState {
        if (type == BiometricType.BIOMETRIC_FINGERPRINT) {
            val moduleState = LegacyBiometric.getAvailableBiometricModule(
                type,
                BiometricProviderType.HARDWARE
            )?.getModuleState()
            return BiometricAuthState(
                hardwareDetected = moduleState?.hardwarePresent == true,
                enrolled = moduleState?.enrolled == true,
                lockedOut = moduleState?.lockedOut == true,
                permanentlyLocked = moduleState?.permanentlyLocked == true
            )
        }

        val result = modalityResult(type)
        val hardwareDetected = isHardwareAvailableForType(type, result)
        val enrolled = hardwareDetected && isBiometricEnrolledForType(type, result)
        return BiometricAuthState(
            hardwareDetected = hardwareDetected,
            enrolled = enrolled,
            lockedOut = enrolled && isLockedOutForType(type),
            permanentlyLocked = false
        )
    }

    internal fun readPlatformFaceSupport(): PlatformFaceSupport =
        modalityResult(BiometricType.BIOMETRIC_FACE).faceSupport

    internal fun readPlatformFaceEnrollment(): SystemFaceEnrollment {
        val result = modalityResult(BiometricType.BIOMETRIC_FACE)
        val deviceFaceHint = BiometricPromptCompat.deviceInfo?.hasFaceID() == true
        // Aggregate prompt status describes eligible app authenticators and cannot establish
        // absence of an OEM face enrollment used only for device unlock.
        return resolvePlatformFaceEnrollment(
            hasFaceSensorSignal = result.hardwarePresent || deviceFaceHint,
            faceAuthenticationAdvertised = result.enrolledLikely,
            appSupport = result.faceSupport
        )
    }

    internal fun hasUnattributedPlatformIrisEnrollment(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val result = modalityResult(BiometricType.BIOMETRIC_IRIS)
        return result.hardwarePresent && result.irisSupport != PlatformIrisSupport.UNSUPPORTED &&
                !result.enrolledLikely
    }

    //OK to check in this way
    private fun isHardwareAvailableForType(type: BiometricType): Boolean {
        if (type == BiometricType.BIOMETRIC_FINGERPRINT) {
            return LegacyBiometric.getAvailableBiometricModule(
                type,
                BiometricProviderType.HARDWARE
            )?.isHardwarePresent == true
        }
        return isHardwareAvailableForType(type, modalityResult(type))
    }

    private fun isHardwareAvailableForType(
        type: BiometricType,
        modalityResult: BiometricModalityDetector.Result
    ): Boolean {
        if (type == BiometricType.BIOMETRIC_FACE) {
            val device = BiometricPromptCompat.deviceInfo
            val hasDeviceSensorInfo = device != null && device.sensors.isNotEmpty()
            val isSamsung = isSamsungDeviceModel(device?.model)
            return isPlatformFaceHardwareAvailable(
                appSupport = modalityResult.faceSupport,
                supportsAppBiometricStrings = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                hasLegacyPlatformFaceEvidence = {
                    checkDeviceFeature(type, modalityResult) &&
                        (!hasDeviceSensorInfo || isSamsung || device?.hasFaceID() == true)
                },
                hasLegacySamsungFaceAndIris = {
                    hasDeviceSensorInfo && isSamsung &&
                        SamsungLegacyBiometricDevices.hasSamsungFaceAndIris(device?.model)
                }
            )
        }
        if (type == BiometricType.BIOMETRIC_IRIS) {
            val device = BiometricPromptCompat.deviceInfo
            val hasDeviceSensorInfo = device != null && device.sensors.isNotEmpty()
            return isPlatformIrisHardwareAvailable(
                appSupport = modalityResult.irisSupport,
                supportsAppBiometricStrings = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                hasLegacyPlatformIrisEvidence = {
                    checkDeviceFeature(type, modalityResult) &&
                        (!hasDeviceSensorInfo || device?.hasIrisScanner() == true)
                },
                hasLegacySamsungFaceAndIris = {
                    hasDeviceSensorInfo && isSamsungDeviceModel(device?.model) &&
                        SamsungLegacyBiometricDevices.hasSamsungFaceAndIris(device?.model)
                }
            )
        }
        BiometricPromptCompat.deviceInfo?.let {
            if (it.sensors.isNotEmpty()) {
                return when (type) {
                    BiometricType.BIOMETRIC_VOICE -> it.hasVoiceID() && checkDeviceFeature(type, modalityResult)
                    BiometricType.BIOMETRIC_HEARTRATE -> it.hasHeartrateID() && checkDeviceFeature(
                        type,
                        modalityResult
                    )

                    BiometricType.BIOMETRIC_PALMPRINT -> it.hasPalmID() && checkDeviceFeature(type, modalityResult)
                    else -> checkDeviceFeature(type, modalityResult)
                }
            }
        }

        //legacy
        return checkDeviceFeature(type, modalityResult)
    }

    private fun checkDeviceFeature(
        type: BiometricType,
        result: BiometricModalityDetector.Result
    ): Boolean {
        return when (type) {
            BiometricType.BIOMETRIC_FACE,
            BiometricType.BIOMETRIC_IRIS,
            BiometricType.BIOMETRIC_FINGERPRINT -> {
                result.hardwarePresent &&
                        result.confidence != BiometricModalityDetector.Confidence.NONE
            }

            BiometricType.BIOMETRIC_VOICE,
            BiometricType.BIOMETRIC_HEARTRATE,
            BiometricType.BIOMETRIC_PALMPRINT -> {
                // only heuristic support
                result.hardwarePresent
            }

            else -> false
        }
    }

    //More or less ok this one
    private fun isLockedOutForType(type: BiometricType): Boolean =
        BiometricLockoutFix.isLockOut(type)

    private fun isBiometricEnrolledForType(type: BiometricType): Boolean {
        if (type == BiometricType.BIOMETRIC_FINGERPRINT) {
            return LegacyBiometric.getAvailableBiometricModule(
                type,
                BiometricProviderType.HARDWARE
            )?.hasEnrolled == true
        }

        return isBiometricEnrolledForType(type, modalityResult(type))
    }

    private fun isBiometricEnrolledForType(
        type: BiometricType,
        result: BiometricModalityDetector.Result
    ): Boolean = when (type) {
        BiometricType.BIOMETRIC_FACE -> LegacyBiometric.hasEnrolledLegacyFace() || result.enrolledLikely
        BiometricType.BIOMETRIC_IRIS -> result.enrolledLikely || (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
                BiometricPromptCompat.deviceInfo?.let {
                    it.sensors.isNotEmpty() && isSamsungDeviceModel(it.model)
                } == true &&
                isAnyBiometricEnrolled(canAuthenticate)
            )
        else -> false
    }

    override val isBiometricEnrollChanged: Boolean
        get() {
            EnrollCheckHelper.updateState()
            return SharedPreferenceProvider.getPreferences("BiometricPromptHardware")
                .getBoolean("isBiometricEnrollChanged", false)
        }

    override
    fun updateBiometricEnrollChanged() {
        updateBiometricEnrollChanged { true }
    }

    internal fun updateBiometricEnrollChanged(isActive: () -> Boolean) {
        if (isActive()) EnrollCheckHelper.acknowledge(isActive)
    }

    private object EnrollCheckHelper {
        const val KEY_NAME = "BiometricEnrollChanged.test-v2"
        private const val KEYSTORE_BIOMETRIC_UNAVAILABLE_RETRY_MS = 5 * 60 * 1000L
        private val lock = ReentrantLock()
        private val probePending = AtomicBoolean(false)
        private val keyStore: KeyStore by lazy {
            KeyStore.getInstance("AndroidKeyStore")
        }
        private var keyStoreBiometricUnavailableUntil = 0L

        init {
            ExecutorHelper.scope.launch {
                try {
                    lock.withLock {
                        keyStore.load(null)
                        keyStore.deleteEntry("BiometricEnrollChanged.test")
                    }
                } catch (_: Throwable) {
                }
                withContext(Dispatchers.Main) {
                    AndroidContext.resumedActivityLiveData.observeForever {
                        updateState()
                    }
                }
            }
        }

        fun updateState() {
            if (!probePending.compareAndSet(false, true)) return
            ExecutorHelper.startOnBackground {
                try {
                    lock.withLock {
                        val changed = isChanged() ?: return@withLock
                        SharedPreferenceProvider.getPreferences("BiometricPromptHardware")
                            .edit { putBoolean("isBiometricEnrollChanged", changed) }
                    }
                } catch (e: Throwable) {
                    BiometricLoggerImpl.e(e)
                } finally {
                    probePending.set(false)
                }
            }
        }

        fun acknowledge(isActive: () -> Boolean) {
            try {
                val prefs = SharedPreferenceProvider.getPreferences("BiometricPromptHardware")
                if (!prefs.getBoolean("isBiometricEnrollChanged", false)) return
                lock.withLock {
                    if (isActive() && prefs.getBoolean("isBiometricEnrollChanged", false)) {
                        keyStore.load(null)
                        val hasKey = keyStore.containsAlias(KEY_NAME)
                        if (!isActive()) return@withLock
                        if (hasKey) keyStore.deleteEntry(KEY_NAME)
                        if (!isActive()) return@withLock
                        prefs.edit { clear() }
                        keyStoreBiometricUnavailableUntil = 0L
                    }
                }
            } catch (e: Throwable) {
                BiometricLoggerImpl.e(e)
            }
        }

        private fun generateSecretKey(): SecretKey {
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore"
            )

            val builder = KeyGenParameterSpec.Builder(
                KEY_NAME,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)

            keyGenerator.init(builder.build())
            return keyGenerator.generateKey()
        }

        private fun getSecretKey(): SecretKey? {
            keyStore.load(null)
            return if (keyStore.containsAlias(KEY_NAME)) {
                keyStore.getKey(KEY_NAME, null) as? SecretKey
            } else {
                null
            }
        }

        private fun deleteSecretKey() {
            try {
                keyStore.load(null)
                if (keyStore.containsAlias(KEY_NAME)) {
                    keyStore.deleteEntry(KEY_NAME)
                }
            } catch (t: Throwable) {
                BiometricLoggerImpl.e(t)
            }
        }

        private fun getCipher(): Cipher {
            return Cipher.getInstance(
                "${KeyProperties.KEY_ALGORITHM_AES}/" +
                        "${KeyProperties.BLOCK_MODE_GCM}/" +
                        KeyProperties.ENCRYPTION_PADDING_NONE
            )
        }

        private fun getOrCreateFreshKey(forceRecreate: Boolean = false): SecretKey {
            if (forceRecreate) {
                deleteSecretKey()
            }
            return getSecretKey() ?: generateSecretKey()
        }

        private fun isRecoverableKeyFailure(t: Throwable): Boolean {
            val msg = t.message.orEmpty()
            return t is InvalidKeyException ||
                    t is KeyPermanentlyInvalidatedException ||
                    msg.contains("Incompatible block mode", ignoreCase = true) ||
                    msg.contains("INCOMPATIBLE_BLOCK_MODE", ignoreCase = true) ||
                    msg.contains(
                        "User changed or deleted their auth credentials",
                        ignoreCase = true
                    )
        }

        private fun isNoKeystoreBiometricEnrollment(t: Throwable): Boolean {
            val msg = t.message.orEmpty()
            return msg.contains("At least one biometric", ignoreCase = true) &&
                    msg.contains("must be enrolled to create keys", ignoreCase = true)
        }

        private fun isChanged(): Boolean? {
            if (SystemClock.elapsedRealtime() < keyStoreBiometricUnavailableUntil) return null
            val prefs = SharedPreferenceProvider.getPreferences("BiometricPromptHardware")
            repeat(2) { attempt ->
                try {
                    val cipher = getCipher()
                    val secretKey = getOrCreateFreshKey(forceRecreate = attempt > 0)
                    cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                    prefs.edit { putBoolean("isBiometricConfirmed", true) }
                    return false
                } catch (e: KeyPermanentlyInvalidatedException) {
                    BiometricLoggerImpl.e(e)
                    return true
                } catch (e: Throwable) {
                    if (e.message?.contains(
                            "User changed or deleted their auth credentials",
                            ignoreCase = true
                        ) == true
                    ) {
                        return true
                    }
                    if (isNoKeystoreBiometricEnrollment(e)) {
                        keyStoreBiometricUnavailableUntil =
                            SystemClock.elapsedRealtime() + KEYSTORE_BIOMETRIC_UNAVAILABLE_RETRY_MS
                        BiometricLoggerImpl.d(
                            "BiometricPromptHardware.EnrollCheckHelper: AndroidKeyStore has no biometric enrollment usable for auth-per-use keys"
                        )
                        return prefs.getBoolean("isBiometricConfirmed", false)
                    }
                    BiometricLoggerImpl.e(e)
                    if (isRecoverableKeyFailure(e) && attempt == 0) {
                        deleteSecretKey()
                        return@repeat
                    }
                    return null
                }
            }
            return null
        }
    }


    internal object BiometricModalityDetector {

        enum class Confidence {
            CONFIRMED,   // official feature + strong supporting signal
            LIKELY,      // official feature or strong OEM hint
            HEURISTIC,   // only weak/vendor signal
            NONE
        }

        data class Result(
            val type: BiometricType,
            val confidence: Confidence,
            val hardwarePresent: Boolean,
            val enrolledLikely: Boolean,
            val reasons: List<String> = emptyList(),
            val faceSupport: PlatformFaceSupport = PlatformFaceSupport.UNKNOWN,
            val irisSupport: PlatformIrisSupport = PlatformIrisSupport.UNKNOWN
        )

        fun detect(context: Context, type: BiometricType): Result {
            val queries = platformQueries(context)
            return queries.modalities.getOrPut(type) { detect(queries, type) }
        }

        private fun detect(queries: PlatformQueries, type: BiometricType): Result {
            return when (type) {
                BiometricType.BIOMETRIC_FACE -> detectFace(queries)
                BiometricType.BIOMETRIC_IRIS -> detectIris(queries)
                BiometricType.BIOMETRIC_FINGERPRINT -> detectFingerprint(queries)
                BiometricType.BIOMETRIC_VOICE -> detectHeuristicOnly(
                    queries,
                    type,
                    "voice",
                    emptyList()
                )

                BiometricType.BIOMETRIC_HEARTRATE -> detectHeuristicOnly(
                    queries,
                    type,
                    "heartrate",
                    emptyList()
                )

                BiometricType.BIOMETRIC_PALMPRINT -> detectHeuristicOnly(
                    queries,
                    type,
                    "palm",
                    emptyList()
                )

                else -> Result(
                    type,
                    Confidence.NONE,
                    hardwarePresent = false,
                    enrolledLikely = false
                )
            }
        }

        private fun detectFingerprint(queries: PlatformQueries): Result {
            val reasons = mutableListOf<String>()

            val officialFeature = queries.safeHasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            if (officialFeature) reasons += "feature:${PackageManager.FEATURE_FINGERPRINT}"

            val auth = authState(queries)
            val enrolledLikely = when {
                auth.strongSuccess || auth.weakSuccess -> true
                auth.noneEnrolled -> false
                else -> false
            }

            val confidence = when {
                officialFeature -> Confidence.CONFIRMED
                else -> Confidence.NONE
            }

            return Result(
                type = BiometricType.BIOMETRIC_FINGERPRINT,
                confidence = confidence,
                hardwarePresent = officialFeature,
                enrolledLikely = enrolledLikely,
                reasons = reasons
            )
        }

        private fun scoreLocalizedStrings(
            strings: List<String>,
            type: BiometricType,
            config: BiometricLexicon.Config = BiometricLexicon.Config()
        ): Pair<Int, Set<String>> {
            var totalScore = 0
            val matched = linkedSetOf<String>()

            for (value in strings) {
                val result = BiometricLexicon.match(value, type, config)
                if (result.matched) {
                    totalScore += result.score
                    matched += result.matchedTokens
                }
            }
            return totalScore to matched
        }

        private fun detectFace(queries: PlatformQueries): Result {
            val reasons = mutableListOf<String>()

            val officialFeature = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                queries.safeHasSystemFeature(PackageManager.FEATURE_FACE)
            } else {
                queries.safeHasSystemFeature("android.hardware.biometrics.face")
            }
            if (officialFeature) reasons += "feature:android.hardware.biometrics.face"

            val strings = queries.labels
            val (faceScore, faceTokens) = scoreLocalizedStrings(
                strings = strings,
                type = BiometricType.BIOMETRIC_FACE
            )

            if (faceScore >= 3) {
                reasons += "strings:face(score=$faceScore,tokens=${faceTokens.joinToString()})"
            }
            val vendorFaceFeature = findRelatedSystemFeatures(
                queries, "face", listOf(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        PackageManager.FEATURE_FACE
                    } else {
                        "android.hardware.biometrics.face"
                    }
                )
            )
            if (vendorFaceFeature.isNotEmpty()) {
                reasons += vendorFaceFeature.map { "vendorFeature:$it" }
            }

            val hardwarePresent = officialFeature || vendorFaceFeature.isNotEmpty()

            // Settings labels describe supported hardware even with no face enrolled.
            val enrolledLikely = hasFaceAuthenticationButton(queries)
            val faceSupport = if (enrolledLikely) PlatformFaceSupport.SUPPORTED
                else readFaceSupport(queries, officialFeature)

            val confidence = when {
                officialFeature && faceScore >= 3 -> Confidence.CONFIRMED
                officialFeature -> Confidence.LIKELY
                vendorFaceFeature.isNotEmpty() && faceScore >= 3 -> Confidence.LIKELY
                vendorFaceFeature.isNotEmpty() -> Confidence.HEURISTIC
                else -> Confidence.NONE
            }

            return Result(
                type = BiometricType.BIOMETRIC_FACE,
                confidence = confidence,
                hardwarePresent = hardwarePresent,
                enrolledLikely = enrolledLikely,
                reasons = reasons,
                faceSupport = faceSupport
            )
        }

        private fun readFaceSupport(queries: PlatformQueries, officialFaceFeature: Boolean): PlatformFaceSupport =
            runCatching {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@runCatching PlatformFaceSupport.UNKNOWN
                // AOSP uses a generic setting name for iris or for multiple modalities.
                val faceIsOnlyPossibleOtherModality = officialFaceFeature &&
                        queries.hasFeature(PackageManager.FEATURE_FINGERPRINT) &&
                        !queries.hasFeature(PackageManager.FEATURE_IRIS) &&
                        !queries.hasFeature(FEATURE_SAMSUNG_IRIS) &&
                        findRelatedSystemFeatures(queries, "iris", emptyList()).isEmpty()
                resolvePlatformFaceSupport(
                    queries.weak.settingName,
                    queries.faceLabel,
                    queries.fingerprintLabel,
                    queries.biometricLabel,
                    faceIsOnlyPossibleOtherModality,
                    strongSettingName = { queries.strong.settingName },
                    weakAuthStatus = { queries.weak.status }
                )
            }.getOrDefault(PlatformFaceSupport.UNKNOWN)

        private fun hasFaceAuthenticationButton(queries: PlatformQueries): Boolean = runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@runCatching false
            val faceLabel = queries.faceLabel
            listOf(queries.weak, queries.strong).any { strength ->
                val label = strength.buttonLabel ?: return@any false
                val faceOnly = label == faceLabel || (
                    scoreLocalizedStrings(listOf(label), BiometricType.BIOMETRIC_FACE).first >= 3 &&
                        scoreLocalizedStrings(listOf(label), BiometricType.BIOMETRIC_FINGERPRINT).first == 0 &&
                        scoreLocalizedStrings(listOf(label), BiometricType.BIOMETRIC_IRIS).first == 0
                )
                faceOnly && strength.status == BiometricManager.BIOMETRIC_SUCCESS
            }
        }.getOrDefault(false)

        private data class IrisPromptEvidence(
            val support: PlatformIrisSupport = PlatformIrisSupport.UNKNOWN,
            val enrollmentAdvertised: Boolean = false
        )

        private fun readIrisPromptEvidence(
            queries: PlatformQueries,
            hasIrisSensor: Boolean
        ): IrisPromptEvidence = runCatching {
            val weakSettingName = queries.weak.settingName
            val biometricLabel = queries.biometricLabel
            val faceLabel = queries.faceLabel
            val fingerprintLabel = queries.fingerprintLabel
            val hasFaceAndFingerprint = hasIrisSensor &&
                    (queries.hasFeature(PackageManager.FEATURE_FINGERPRINT) ||
                        findRelatedSystemFeatures(queries, "fingerprint", emptyList()).isNotEmpty()) &&
                    (queries.hasFeature(PackageManager.FEATURE_FACE) ||
                        findRelatedSystemFeatures(queries, "face", emptyList()).isNotEmpty())
            val support = resolvePlatformIrisSupport(
                settingName = weakSettingName,
                faceLabel = faceLabel,
                fingerprintLabel = fingerprintLabel,
                biometricLabel = biometricLabel,
                hasIrisSensor = hasIrisSensor,
                hasFaceAndFingerprint = hasFaceAndFingerprint,
                strongSettingName = { queries.strong.settingName },
                weakAuthStatus = { queries.weak.status }
            )
            val genericIrisLabel = biometricLabel.takeIf {
                // Other modalities can also explain a generic button. Require Iris evidence at the same strength.
                !hasFaceAndFingerprint && hasDistinctFrameworkBiometricLabels(faceLabel, fingerprintLabel, it)
            }
            val enrollmentAdvertised = hasIrisSensor && runCatching {
                isIrisEnrollmentAdvertised(
                    support, queries.weak.buttonLabel,
                    genericIrisLabel.takeIf { it == weakSettingName }, hasIrisSensor
                ) { queries.weak.status } || isIrisEnrollmentAdvertised(
                    support, queries.strong.buttonLabel,
                    genericIrisLabel.takeIf { it == queries.strong.settingName }, hasIrisSensor
                ) { queries.strong.status }
            }.getOrDefault(false)
            IrisPromptEvidence(
                if (enrollmentAdvertised) PlatformIrisSupport.SUPPORTED else support,
                enrollmentAdvertised
            )
        }.getOrDefault(IrisPromptEvidence())

        private fun detectIris(queries: PlatformQueries): Result {
            val reasons = mutableListOf<String>()

            val officialFeature = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                queries.safeHasSystemFeature(PackageManager.FEATURE_IRIS)
            } else {
                queries.safeHasSystemFeature("android.hardware.biometrics.iris")
            }
            if (officialFeature) reasons += "feature:android.hardware.biometrics.iris"

            val vendorIrisFeature = findRelatedSystemFeatures(
                queries, "iris", listOf(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        PackageManager.FEATURE_IRIS
                    } else {
                        "android.hardware.biometrics.iris"
                    }
                )
            ) + listOfNotNull(FEATURE_SAMSUNG_IRIS.takeIf { queries.safeHasSystemFeature(it) })
            if (vendorIrisFeature.isNotEmpty()) {
                reasons += vendorIrisFeature.map { "vendorFeature:$it" }
            }

            val hardwarePresent = officialFeature || vendorIrisFeature.isNotEmpty()
            val evidence = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                readIrisPromptEvidence(queries, hardwarePresent)
            } else {
                val (irisScore, irisTokens) =
                    scoreLocalizedStrings(queries.labels, BiometricType.BIOMETRIC_IRIS)
                if (irisScore >= 3) {
                    reasons += "strings:iris(score=$irisScore,tokens=${irisTokens.joinToString()})"
                }
                IrisPromptEvidence(
                    enrollmentAdvertised = irisScore >= 3 &&
                        authState(queries).let { it.weakSuccess || it.strongSuccess }
                )
            }

            val confidence = when {
                evidence.support == PlatformIrisSupport.SUPPORTED -> Confidence.CONFIRMED
                officialFeature -> Confidence.LIKELY
                vendorIrisFeature.isNotEmpty() -> Confidence.HEURISTIC
                else -> Confidence.NONE
            }

            return Result(
                type = BiometricType.BIOMETRIC_IRIS,
                confidence = confidence,
                hardwarePresent = hardwarePresent,
                enrolledLikely = evidence.enrollmentAdvertised,
                reasons = reasons,
                irisSupport = evidence.support
            )
        }

        private fun detectHeuristicOnly(
            queries: PlatformQueries,
            type: BiometricType,
            alias: String,
            systemFeatures: List<String>
        ): Result {
            val reasons = mutableListOf<String>()
            val matched = findRelatedSystemFeatures(queries, alias, systemFeatures)
            if (matched.isNotEmpty()) {
                reasons += matched.map { "vendorFeature:$it" }
            }

            return Result(
                type = type,
                confidence = if (matched.isNotEmpty()) Confidence.HEURISTIC else Confidence.NONE,
                hardwarePresent = matched.isNotEmpty(),
                enrolledLikely = false,
                reasons = reasons
            )
        }

        // A camera's face detection and names such as "interface" say nothing about authentication.
        private val cameraFeature = Regex("""(?:^|[._-])camera\d*(?:[._-]|$)""")
        private val faceFeature = Regex(
            """(?:^|\.)(?:(?:hardware|biometrics?|bio)\.face(?:[._-]?[23]d)?(?:\.support)?$|""" +
                """face[._-]?(?:unlock|auth(?:entication)?|recognition|id)(?:[._-]|$)|""" +
                """(?:unlock|auth(?:entication)?)\.face$)"""
        )

        private fun findRelatedSystemFeatures(
            queries: PlatformQueries,
            alias: String,
            systemFeatures: List<String>
        ): List<String> {
            val ignoredFeatures = systemFeatures.map { it.lowercase(Locale.ROOT) }
            val a = alias.lowercase(Locale.ROOT)
            return queries.featureNames
                .filter { name ->
                    val s = name.lowercase(Locale.ROOT)
                    if (s in ignoredFeatures) return@filter false
                    if (a == "face") {
                        return@filter faceFeature.containsMatchIn(s) && !cameraFeature.containsMatchIn(s)
                    }
                    a in s && (
                            ".hardware." in s ||
                                    ".biometric" in s ||
                                    "unlock" in s ||
                                    "recognition" in s ||
                                    "auth" in s
                            )
                }
                .distinct()
                .sorted()
        }

        private data class AuthState(
            val weakSuccess: Boolean,
            val strongSuccess: Boolean,
            val noneEnrolled: Boolean,
            val noHardware: Boolean
        )

        private fun authState(queries: PlatformQueries): AuthState {
            return try {
                val weak = queries.weak.status
                val strong = queries.strong.status
                AuthState(
                    weakSuccess = weak == BiometricManager.BIOMETRIC_SUCCESS,
                    strongSuccess = strong == BiometricManager.BIOMETRIC_SUCCESS,
                    noneEnrolled = weak == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
                            strong == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                    noHardware = weak == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE &&
                            strong == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
                )
            } catch (t: Throwable) {
                BiometricLoggerImpl.e(t)
                AuthState(
                    weakSuccess = false,
                    strongSuccess = false,
                    noneEnrolled = false,
                    noHardware = false
                )
            }
        }

        private fun PlatformQueries.safeHasSystemFeature(name: String): Boolean {
            return try {
                hasFeature(name)
            } catch (_: Throwable) {
                false
            }
        }

        private fun containsWord(value: String, token: String): Boolean {
            return value.lowercase(Locale.ROOT).contains(token.lowercase(Locale.ROOT))
        }
    }


    internal object BiometricLexicon {

        data class Config(
            val customTokens: Map<BiometricType, Set<String>> = emptyMap(),
            val customAliases: Map<BiometricType, Set<String>> = emptyMap(),
            val enableGenericEnglishAliases: Boolean = true
        )

        data class MatchResult(
            val matched: Boolean,
            val score: Int,
            val matchedTokens: Set<String>,
            val normalizedSource: String
        )

        private val defaultTokens: Map<BiometricType, Set<String>> = mapOf(
            BiometricType.BIOMETRIC_FACE to setOf(
                // English
                "face",
                "facial",
                "face unlock",
                "unlock with face",
                "face recognition",
                "facial recognition",
                "recognize face",
                "scan face",
                "face scan",
                "face authentication",
                "face auth",
                "face id",
                "3d face",
                "face verify",
                "verify face",

                // Ukrainian
                "обличчя",
                "облич",
                "розпізнавання обличчя",
                "сканування обличчя",
                "вхід по обличчю",
                "вхід за обличчям",
                "розблокування обличчям",

                // Russian
                "лицо",
                "лиц",
                "распознавание лица",
                "сканирование лица",
                "вход по лицу",
                "разблокировка лицом",

                // German
                "gesicht",
                "gesichtserkennung",
                "gesichtsentsperrung",

                // French
                "visage",
                "reconnaissance faciale",
                "déverrouillage par visage",

                // Spanish
                "cara",
                "rostro",
                "reconocimiento facial",
                "desbloqueo facial",

                // Italian
                "viso",
                "riconoscimento facciale",
                "sblocco facciale",

                // Portuguese
                "rosto",
                "reconhecimento facial",
                "desbloqueio facial",

                // Polish
                "twarz",
                "rozpoznawanie twarzy",
                "odblokowanie twarza",

                // Turkish
                "yuz",
                "yuz tanima",
                "yuzle kilit acma",

                // Arabic translit fallback
                "wajh",
                "taaruf alwajh",

                // Japanese translit/common kanji token
                "face unlock",
                "kao",
                "顔",
                "顔認証",

                // Korean
                "eolgul",
                "얼굴",
                "얼굴 인식",

                // Chinese
                "人脸",
                "面容",
                "人脸识别",
                "面容识别"
            ),

            BiometricType.BIOMETRIC_IRIS to setOf(
                // English
                "iris",
                "iris unlock",
                "iris scanner",
                "iris recognition",
                "iris authentication",
                "scan iris",
                "eye scan",
                "eye recognition",

                // Ukrainian
                "райдужка",
                "райдуж",
                "сканер райдужки",
                "розпізнавання райдужки",

                // Russian
                "радужка",
                "радуж",
                "сканер радужки",
                "распознавание радужки",

                // German
                "iris",
                "irisscanner",
                "iriserkennung",

                // French
                "iris",
                "reconnaissance de l iris",
                "scanner d iris",

                // Spanish
                "iris",
                "reconocimiento de iris",
                "escaner de iris",

                // Italian
                "iride",
                "riconoscimento dell iride",
                "scanner dell iride",

                // Portuguese
                "iris",
                "reconhecimento da iris",
                "scanner de iris",

                // Polish
                "teczo",
                "teczo\u0301wka",
                "skaner teczowki",
                "rozpoznawanie teczowki",

                // Turkish
                "iris",
                "iris tarama",
                "goz tarama",

                // Japanese
                "虹彩",
                "虹彩認証",

                // Korean
                "홍채",
                "홍채 인식",

                // Chinese
                "虹膜",
                "虹膜识别"
            )
        )

        private val defaultAliases: Map<BiometricType, Set<String>> = mapOf(
            BiometricType.BIOMETRIC_FACE to setOf(
                "faceid",
                "face id",
                "facelock",
                "face lock",
                "face bio",
                "face biometric",
                "facial biometrics"
            ),
            BiometricType.BIOMETRIC_IRIS to setOf(
                "iris bio",
                "iris biometric",
                "eye biometric"
            )
        )

        private val separators = Regex("[^\\p{L}\\p{N} ]+")
        private val whitespace = Regex("\\s+")
        private val defaultConfig = Config()
        private val normalizedDefaults = ConcurrentHashMap<BiometricType, Set<String>>()

        private fun normalizedTokens(type: BiometricType, config: Config): Set<String> = buildSet {
            fun addTokens(tokens: Set<String>?) {
                tokens?.forEach { token ->
                    val normalized = normalize(token)
                    if (normalized.isNotBlank()) add(normalized)
                }
            }
            addTokens(defaultTokens[type])
            addTokens(config.customTokens[type])
            if (config.enableGenericEnglishAliases) addTokens(defaultAliases[type])
            addTokens(config.customAliases[type])
        }

        fun match(
            rawText: String,
            type: BiometricType,
            config: Config = defaultConfig
        ): MatchResult {
            val normalized = normalize(rawText)
            if (normalized.isBlank()) {
                return MatchResult(
                    matched = false,
                    score = 0,
                    matchedTokens = emptySet(),
                    normalizedSource = normalized
                )
            }

            // Only the built-in dictionary is process-wide. Never retain OS labels or custom text.
            val tokens = if (config == defaultConfig) {
                normalizedDefaults.getOrPut(type) { normalizedTokens(type, defaultConfig) }
            } else normalizedTokens(type, config)

            val matchedTokens = mutableSetOf<String>()
            var score = 0

            for (token in tokens) {
                if (token in normalized) {
                    matchedTokens += token
                    score += tokenScore(token)
                }
            }

            return MatchResult(
                matched = matchedTokens.isNotEmpty(),
                score = score,
                matchedTokens = matchedTokens,
                normalizedSource = normalized
            )
        }

        fun normalize(raw: String): String {
            val lowered = raw.lowercase(Locale.ROOT)
            val normalized = Normalizer.normalize(lowered, Normalizer.Form.NFKD)
            val withoutDiacritics = buildString(normalized.length) {
                for (ch in normalized) {
                    if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                        append(ch)
                    }
                }
            }

            return withoutDiacritics
                .replace("&", " and ")
                .replace(separators, " ")
                .replace(whitespace, " ")
                .trim()
        }

        private fun tokenScore(token: String): Int {
            return when {
                token.length >= 18 -> 4
                token.length >= 10 -> 3
                token.length >= 5 -> 2
                else -> 1
            }
        }
    }

    @Deprecated("Legacy Samsung biometric devices")
    private object SamsungLegacyBiometricDevices {
        private val faceAndIrisModels = listOf(
            "galaxy s8",
            "galaxy s8+",
            "galaxy s9",
            "galaxy s9+",
            "galaxy note 8",
            "galaxy note 9",
            "galaxy tab s4"
        )

        fun hasSamsungFaceAndIris(marketingName: String?): Boolean {
            val normalized = normalizeSamsungMarketingName(marketingName) ?: return false
            return matchesAnyModel(normalized, faceAndIrisModels)
        }

        private fun matchesAnyModel(
            normalizedName: String,
            models: List<String>
        ): Boolean {
            return models.any { model -> containsWholeModel(normalizedName, model) }
        }

        private fun containsWholeModel(
            text: String,
            model: String
        ): Boolean {
            val regex = Regex("""(^|[^a-z0-9])${Regex.escape(model)}([^a-z0-9]|$)""")
            return regex.containsMatchIn(text)
        }

        private fun normalizeSamsungMarketingName(marketingName: String?): String? {
            val raw = marketingName
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotBlank() }
                ?: return null

            return raw
                .replace('+', '＋')
                .replace(Regex("""[\(\)\[\],/_-]"""), " ")
                .replace(Regex("""\b5g\b"""), " ")
                .replace(Regex("""\bduos\b"""), " ")
                .replace(Regex("""\bwifi\b"""), " ")
                .replace(Regex("""\blte\b"""), " ")
                .replace(Regex("""\btablet\b"""), " ")
                .replace(Regex("""\bsm-[a-z0-9]+\b"""), " ")
                .replace("samsung galaxy", "galaxy")
                .replace("samsung", " ")
                .replace("note8", "note 8")
                .replace("note9", "note 9")
                .replace("s8plus", "s8+")
                .replace("s9plus", "s9+")
                .replace("s8 plus", "s8+")
                .replace("s9 plus", "s9+")
                .replace("tabs4", "tab s4")
                .replace('＋', '+')
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
    }

    object PixelModelChecker {

        private val pixelRegex = Regex(
            pattern = """\b(?:google\s+)?pixel\s+(\d+)(?:\s*(a|pro|xl|fold))?(?:\s*(pro|xl|fold))?\b""",
            option = RegexOption.IGNORE_CASE
        )

        data class PixelModelInfo(
            val raw: String,
            val generation: Int,
            val tags: Set<String>
        )

        /**
         * - "Pixel 7a"           -> generation=7, tags=[a]
         * - "Google Pixel 8 Pro" -> generation=8, tags=[pro]
         * - "Pixel 9 Pro XL"     -> generation=9, tags=[pro, xl]
         * - "Pixel 9 Pro Fold"   -> generation=9, tags=[pro, fold]
         * - "Pixel 5"            -> generation=5, tags=[]
         */
        fun parse(input: String): PixelModelInfo? {
            val normalized = input
                .trim()
                .replace(Regex("""\s+"""), " ")

            val match = pixelRegex.find(normalized) ?: return null

            val generation = match.groupValues[1].toIntOrNull() ?: return null

            val tags = buildSet {
                match.groupValues.getOrNull(2)
                    ?.takeIf { it.isNotBlank() }
                    ?.lowercase()
                    ?.let(::add)

                match.groupValues.getOrNull(3)
                    ?.takeIf { it.isNotBlank() }
                    ?.lowercase()
                    ?.let(::add)
            }

            return PixelModelInfo(
                raw = input,
                generation = generation,
                tags = tags
            )
        }

        fun isPixel8OrNewer(input: String): Boolean {
            try {
                val info = parse(input) ?: return false
                return info.generation >= 8
            } catch (_: Exception) {
                return false
            }
        }

    }
}
