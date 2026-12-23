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

package dev.skomlach.biometric.compat

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometric
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiLocalAuthentication
import dev.skomlach.biometric.compat.impl.resolveLegacyFingerprintUi
import dev.skomlach.biometric.compat.impl.silentAuthTypes
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.CheckBiometricUI
import dev.skomlach.biometric.compat.utils.HardwareAccessImpl
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.compat.utils.hardware.SystemFaceEnrollment
import dev.skomlach.biometric.compat.utils.hardware.isPlatformFingerprintUnavailable
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.storage.SharedPreferenceProvider

object BiometricManagerCompat {
    private const val TAG = "BiometricManagerCompat"
    private val preferences by lazy {
        SharedPreferenceProvider.getPreferences("BiometricCompat_ManagerCompat")
    }
    private val stateCacheLock = Any()
    private val biometricAppSetting = BiometricAppSetting()

    /** Synchronous discovery/registration; may perform provider SDK and storage initialization. */
    @androidx.annotation.WorkerThread
    fun loadNonHardwareBiometrics() {
        LegacyBiometric.loadSoftwareModules()
        BiometricPromptCompat.invalidateAvailableAuthRequests()
    }

    fun unregisterAllNonHardwareBiometrics() {
        LegacyBiometric.unregisterAllNonHardwareBiometrics()
    }

    fun unloadNonHardwareBiometrics() {
        LegacyBiometric.unloadSoftwareModules()
        BiometricPromptCompat.invalidateAvailableAuthRequests()
    }

    @JvmStatic
    fun isDeviceSecureAvailable(): Boolean {
        val context = AndroidContext.appContext
        val keyguardManager =
            context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager?
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_SECURE_LOCK_SCREEN)) {
                keyguardManager?.isDeviceSecure == true || keyguardManager?.isKeyguardSecure == true
            } else keyguardManager?.isKeyguardSecure == true
        } else {
            return keyguardManager?.isDeviceSecure == true || keyguardManager?.isKeyguardSecure == true
        }
    }

    @JvmStatic
    fun shouldFallbackToDeviceCredentials(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        val snapshot = getAuthSnapshot(api)
        if (snapshot.readyForEnroll)
            return false

        return snapshot.available && isDeviceSecureAvailable()
    }


    @Deprecated("Due to restrictions, this method does not guarantee proper work")
    @JvmStatic
    fun resetBiometricEnrollChanged(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ) {
        if (api.api != BiometricApi.AUTO) {
            HardwareAccessImpl.getInstance(api)
                .updateBiometricEnrollChanged()
        } else {
            HardwareAccessImpl.getInstance(
                api.withApi(BiometricApi.BIOMETRIC_API)
            )
                .updateBiometricEnrollChanged()
            HardwareAccessImpl.getInstance(
                api.withApi(BiometricApi.LEGACY_API)
            )
                .updateBiometricEnrollChanged()
        }

        isBiometricEnrollChanged(api)
    }

    @Deprecated("Due to restrictions, this method does not guarantee proper work")
    @JvmStatic
    fun isBiometricEnrollChanged(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        if (!BiometricPromptCompat.API_ENABLED)
            return false
        BiometricLoggerImpl.e("NOTE!!! Be careful using 'isBiometricEnrollChanged' - due to technical limitations, it can return incorrect result in many cases")
        if (!BiometricPromptCompat.isInitialized) {
            BiometricLoggerImpl.e("Please call BiometricPromptCompat.init(null);  first")
            return preferences.getBoolean(api.stateCacheKey("isBiometricEnrollChanged"), false)
        }
        val result = if (api.api != BiometricApi.AUTO)
            HardwareAccessImpl.getInstance(api).isBiometricEnrollChanged
        else
            HardwareAccessImpl.getInstance(
                api.withApi(BiometricApi.LEGACY_API)
            ).isBiometricEnrollChanged || HardwareAccessImpl.getInstance(
                api.withApi(BiometricApi.BIOMETRIC_API)
            ).isBiometricEnrollChanged
        BiometricLoggerImpl.d("BiometricManagerCompat.isBiometricEnrollChanged for $api return $result")
        preferences.edit {
            putBoolean(api.stateCacheKey("isBiometricEnrollChanged"), result)
        }
        return result
    }

    @JvmStatic
    fun isSilentAuthAvailable(
        biometricAuthRequest: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        val primaryApi =
            if (HardwareAccessImpl.getInstance(biometricAuthRequest).isNewBiometricApi)
                BiometricApi.BIOMETRIC_API
            else
                BiometricApi.LEGACY_API
        val requestedTypes = biometricAuthRequest.expandedTypes()
        val primaryAvailableTypes = requestedTypes.filterTo(HashSet()) { type ->
            getAuthSnapshot(biometricAuthRequest.withApi(primaryApi).withType(type)).readyForEnroll
        }
        val allAvailableTypes = HashSet(primaryAvailableTypes)
        if (primaryApi == BiometricApi.BIOMETRIC_API) {
            requestedTypes.filterTo(allAvailableTypes) { type ->
                !primaryAvailableTypes.contains(type) &&
                        getAuthSnapshot(
                            biometricAuthRequest.withApi(BiometricApi.LEGACY_API).withType(type)
                        ).readyForEnroll
            }
        }
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        if (fingerprint !in allAvailableTypes) return allAvailableTypes.isNotEmpty()
        val module = LegacyBiometric.getSelectedBiometricModule(fingerprint, biometricAuthRequest.provider, enroll = false)
        val ui = module?.let {
            val hostMode = resolveFrameworkFingerprintWindowMode(AndroidContext.activity)
            val provider = CheckBiometricUI.provider(AndroidContext.appContext)
            resolveLegacyFingerprintUi(it, provider.availabilityWithoutPromptLayout.confirmedUnavailable,
                verifiedFrameworkOwner = FrameworkFingerprintUiProfile.readVerifiedOwners().ownerFor(hostMode)).decision
        }
        return silentAuthTypes(allAvailableTypes, biometricAuthRequest.confirmation, ui).isNotEmpty()
    }


    @JvmStatic
    fun isBiometricAvailable(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        return getAuthSnapshot(api).available
    }

    @JvmStatic
    fun isBiometricReadyForUsage(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        return getAuthSnapshot(api).readyForUsage
    }

    @JvmStatic
    fun isBiometricReadyForEnroll(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        return getAuthSnapshot(api).readyForEnroll
    }

    @JvmStatic
    fun isBiometricSensorPermanentlyLocked(
        api: BiometricAuthRequest = BiometricAuthRequest.default(),
        ignoreCameraCheck: Boolean = true
    ): Boolean {
        val result = getAuthSnapshot(api, ignoreCameraCheck).state.permanentlyLocked
        BiometricLoggerImpl.d("BiometricManagerCompat.isBiometricSensorPermanentlyLocked for $api return $result")
        return result
    }

    @JvmStatic
    fun isHardwareDetected(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        val result = getAuthSnapshot(api).state.hardwareDetected
        BiometricLoggerImpl.d("BiometricManagerCompat.isHardwareDetected for $api return $result")
        return result
    }

    @JvmStatic
    fun hasEnrolled(
        api: BiometricAuthRequest = BiometricAuthRequest.default()
    ): Boolean {
        val result = getAuthSnapshot(api).state.enrolled
        BiometricLoggerImpl.d("BiometricManagerCompat.hasEnrolled for $api return $result")
        return result
    }

    @JvmStatic
    fun isLockOut(
        api: BiometricAuthRequest = BiometricAuthRequest.default(),
        ignoreCameraCheck: Boolean = true
    ): Boolean {
        val result = getAuthSnapshot(api, ignoreCameraCheck).state.lockedOut
        BiometricLoggerImpl.d("BiometricManagerCompat.isLockOut for $api return $result")
        return result
    }

    @JvmStatic
    fun getAuthSnapshot(
        api: BiometricAuthRequest = BiometricAuthRequest.default(),
        ignoreCameraCheck: Boolean = true
    ): BiometricAuthSnapshot {
        val request = api.snapshotRequest()
        if (!BiometricPromptCompat.API_ENABLED || request == null) {
            return BiometricAuthSnapshot(
                request = api,
                routes = emptyList(),
                state = unavailableAuthState()
            )
        }

        if (!BiometricPromptCompat.isInitialized) {
            BiometricLoggerImpl.e("Please call BiometricPromptCompat.init(null);  first")
            return BiometricAuthSnapshot(
                request = api,
                routes = emptyList(),
                state = cachedAuthState(request, ignoreCameraCheck)
            )
        }

        val baseSnapshot = if (request.api == BiometricApi.AUTO) {
            autoAuthSnapshot(request)
        } else {
            directAuthSnapshot(request)
        }

        persistAuthState(request, baseSnapshot.state)
        val result = baseSnapshot.withEnvironmentState(ignoreCameraCheck)
        return if (request === api) result else result.copy(request = api)
    }

    // Refine a terminal diagnostic only. Do not change route eligibility or credential fallback.
    @JvmSynthetic
    internal fun resolveHardwareFailure(
        request: BiometricAuthRequest,
        failure: AuthenticationFailureReason
    ): AuthenticationFailureReason {
        if (failure != AuthenticationFailureReason.NO_HARDWARE &&
            failure != AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
        ) return failure
        if (request.provider == BiometricProviderType.SOFTWARE ||
            (request.type != BiometricType.BIOMETRIC_ANY && request.type != BiometricType.BIOMETRIC_FINGERPRINT) ||
            biometricAppSetting.enabled(AndroidContext.appContext) == false
        ) return failure
        return if (isPlatformFingerprintUnavailable()) AuthenticationFailureReason.HARDWARE_UNAVAILABLE else failure
    }

    @JvmSynthetic
    internal fun discoverAvailableAuthRequests(): List<BiometricAuthRequest> {
        val snapshot = getAuthSnapshot()
        // Preserve the per-API states used by callers before the next process finishes init.
        for (route in snapshot.routes) {
            if (route.request.type != BiometricType.BIOMETRIC_ANY) persistAuthState(route.request, route.state)
        }
        return discoveryCandidates(snapshot, ::isHardwareDetected)
    }

    private fun persistAuthState(api: BiometricAuthRequest, state: BiometricAuthState) {
        synchronized(stateCacheLock) {
            if (shouldPersistAuthState(persistedAuthState(api), state)) {
                preferences.edit {
                    putBoolean(api.stateCacheKey("isHardwareDetected"), state.hardwareDetected)
                    putBoolean(api.stateCacheKey("hasEnrolled"), state.enrolled)
                    putBoolean(api.stateCacheKey("isLockOut"), state.lockedOut)
                }
            }
        }
    }

    private fun persistedAuthState(api: BiometricAuthRequest): BiometricAuthState {
        return BiometricAuthState(
            hardwareDetected = preferences.getBoolean(api.stateCacheKey("isHardwareDetected"), false),
            enrolled = preferences.getBoolean(api.stateCacheKey("hasEnrolled"), false),
            lockedOut = preferences.getBoolean(api.stateCacheKey("isLockOut"), false),
            permanentlyLocked = false
        )
    }

    private fun cachedAuthState(
        api: BiometricAuthRequest,
        ignoreCameraCheck: Boolean
    ): BiometricAuthState {
        return persistedAuthState(api).withEnvironmentState(api, ignoreCameraCheck)
    }

    private fun directAuthSnapshot(api: BiometricAuthRequest): BiometricAuthSnapshot {
        val route = directAuthRouteState(api)
        return BiometricAuthSnapshot(
            request = api,
            routes = listOf(route),
            state = route.state
        )
    }

    private fun BiometricAuthRequest.expandedTypes(): List<BiometricType> {
        return if (type == BiometricType.BIOMETRIC_ANY) {
            BiometricType.entries.filterNot { it == BiometricType.BIOMETRIC_ANY }
        } else {
            listOf(type)
        }
    }

    private fun directAuthRouteState(api: BiometricAuthRequest): BiometricAuthRouteState {
        val access = HardwareAccessImpl.getInstance(api)
        val baseState = access.authState
        val state = if (api.provider == BiometricProviderType.SOFTWARE) baseState
            else baseState.copy(permanentlyLocked = baseState.permanentlyLocked ||
                    BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(api.type))
        return BiometricAuthRouteState(
            request = api,
            source = when (api.api) {
                BiometricApi.BIOMETRIC_API -> BiometricAuthRouteSource.BIOMETRIC_PROMPT
                else -> BiometricAuthRouteSource.LEGACY
            },
            state = state
        )
    }

    private fun autoAuthSnapshot(api: BiometricAuthRequest): BiometricAuthSnapshot {
        if (api.type == BiometricType.BIOMETRIC_ANY) {
            val typedSnapshots = BiometricType.entries
                .asSequence()
                .filterNot { it == BiometricType.BIOMETRIC_ANY }
                .map { autoTypedAuthSnapshot(api.withType(it)) }
                .toList()
            val routes = typedSnapshots.flatMap { it.routes }
            val untypedSystemRoute = if (routes.none {
                    it.source == BiometricAuthRouteSource.BIOMETRIC_PROMPT && it.state.available
                }) untypedSystemBiometricRoute(api) else null
            return BiometricAuthSnapshot(
                request = api,
                routes = routes + listOfNotNull(untypedSystemRoute),
                state = aggregateAnyBiometricState(typedSnapshots.map { it.state } + listOfNotNull(untypedSystemRoute?.state))
            )
        }
        return autoTypedAuthSnapshot(api)
    }

    /** A system success is usable for ANY when enrollment cannot be attributed to a modality. */
    internal fun untypedSystemBiometricRoute(request: BiometricAuthRequest): BiometricAuthRouteState? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !request.allowsUntypedSystemBiometric()) return null
        val systemRequest = request.withApi(BiometricApi.BIOMETRIC_API).withProvider(BiometricProviderType.HARDWARE)
        val hasUnattributedFace = LegacyBiometric.systemFaceEnrollment() == SystemFaceEnrollment.UNKNOWN
        if (!hasUnattributedFace &&
            !HardwareAccessImpl.getInstance(systemRequest.withType(BiometricType.BIOMETRIC_IRIS))
                .hasUnattributedPlatformIrisEnrollment()
        ) return null
        return directAuthRouteState(systemRequest).takeIf { it.state.available }
    }

    private fun autoTypedAuthSnapshot(api: BiometricAuthRequest): BiometricAuthSnapshot {
        val legacyRoute = directAuthRouteState(api.withApi(BiometricApi.LEGACY_API))
        val biometricPromptRoute = directAuthRouteState(api.withApi(BiometricApi.BIOMETRIC_API))
        return BiometricAuthSnapshot(
            request = api,
            routes = listOf(legacyRoute, biometricPromptRoute),
            state = aggregateTypedAutoBiometricState(
                legacyRoute.state,
                biometricPromptRoute.state,
                preferLegacyEnrollment = shouldPreferLegacyEnrollment(
                    api,
                    legacyRoute.state,
                    biometricPromptRoute.state
                )
            )
        )
    }

    private fun shouldPreferLegacyEnrollment(
        api: BiometricAuthRequest,
        legacyState: BiometricAuthState,
        biometricPromptState: BiometricAuthState
    ): Boolean {
        // The preference only changes the aggregate when the system alone reports enrollment.
        if (api.provider == BiometricProviderType.HARDWARE ||
            !legacyState.hardwareDetected || legacyState.enrolled ||
            !biometricPromptState.hardwareDetected || !biometricPromptState.enrolled
        ) {
            return false
        }
        val module = LegacyBiometric.getSelectedBiometricModule(
            api.type,
            api.provider,
            enroll = false
        ) ?: return false

        if (module !is SoftwareBiometricModule) {
            return false
        }

        return module.priority > BiometricModule.PRIORITY_SYSTEM_HARDWARE
    }

    private fun BiometricAuthState.withEnvironmentState(
        api: BiometricAuthRequest,
        ignoreCameraCheck: Boolean
    ): BiometricAuthState {
        val camera = if (!lockedOut && !ignoreCameraCheck && requiresAppCamera(api)) {
            SensorPrivacyCheck.cameraAvailability(includeBusy = true).forCamera {
                if (api.type != BiometricType.BIOMETRIC_FACE && api.type != BiometricType.BIOMETRIC_ANY) return@forCamera null
                val module = LegacyBiometric.getSelectedBiometricModule(
                    BiometricType.BIOMETRIC_FACE, api.provider, enroll = true)
                (module as? SoftwareBiometricModule)?.manager as? DirectCameraProvider
            }
        } else null
        return copy(
            hardwareDetected = hardwareDetected && biometricAppSetting.enabled(AndroidContext.appContext) != false,
            // A reversible camera restriction must not trigger permanent-lockout recovery.
            lockedOut = lockedOut || camera?.unavailable == true || camera == SensorAccess.BUSY
        )
    }

    private fun BiometricAuthSnapshot.withEnvironmentState(
        ignoreCameraCheck: Boolean
    ): BiometricAuthSnapshot {
        return copy(state = state.withEnvironmentState(request, ignoreCameraCheck))
    }

    private fun unavailableAuthState(): BiometricAuthState {
        return BiometricAuthState(
            hardwareDetected = false,
            enrolled = false,
            lockedOut = false,
            permanentlyLocked = false
        )
    }

    @JvmStatic
    fun getUsedPermissions(
        types: Collection<BiometricType>
    ): List<String> {
        val permission = getHardwarePermissions(types)
        permission.addAll(LegacyBiometric.getSoftwareModulePermissions(types))
        return ArrayList(permission)
    }

    internal fun getUsedPermissions(module: BiometricModule): List<String> {
        return when (module) {
            is SoftwareBiometricModule -> module.manager?.getPermissions() ?: emptyList()
            is AbstractBiometricModule -> getHardwarePermissions(module.biometricMethod)
            else -> emptyList()
        }.distinct()
    }

    internal fun getUsedPermissions(
        types: Collection<BiometricType>,
        biometricAuthRequest: BiometricAuthRequest,
        enroll: Boolean
    ): List<String> {
        val permission: MutableSet<String> = java.util.HashSet()
        if (biometricAuthRequest.provider != BiometricProviderType.SOFTWARE) {
            permission.addAll(getHardwarePermissions(types))
            // The platform prompt never invokes an app-side camera SDK.
            if (biometricAuthRequest.api == BiometricApi.BIOMETRIC_API) permission.remove(Manifest.permission.CAMERA)
        }

        if (biometricAuthRequest.provider != BiometricProviderType.HARDWARE) {
            permission.addAll(
                if (biometricAuthRequest.provider == BiometricProviderType.SOFTWARE) {
                    LegacyBiometric.getSoftwareModulePermissions(types)
                } else {
                    LegacyBiometric.getPreferredSoftwareModulePermissions(
                        types,
                        biometricAuthRequest.provider,
                        enroll
                    )
                }
            )
        }

        return ArrayList(permission)
    }

    private fun getHardwarePermissions(
        types: Collection<BiometricType>
    ): MutableSet<String> {
        val permission: MutableSet<String> = java.util.HashSet()
        types.forEach {
            if (Build.VERSION.SDK_INT >= 28 && it == BiometricType.BIOMETRIC_ANY) {
                permission.add("android.permission.USE_BIOMETRIC")
            } else {
                for (m in LegacyBiometric.availableBiometricMethods) {
                    if (it == m.biometricType) {
                        permission.addAll(getHardwarePermissions(m))
                    }
                }

            }
        }
        return permission
    }

    internal fun getHardwarePermissions(method: BiometricMethod): List<String> {
        return when (method) {
            BiometricMethod.DUMMY_BIOMETRIC -> listOf("android.permission.CAMERA")
            BiometricMethod.IRIS_ANDROIDAPI -> listOf("android.permission.USE_IRIS")
            BiometricMethod.IRIS_SAMSUNG -> listOf("com.samsung.android.camera.iris.permission.USE_IRIS")
            BiometricMethod.FACELOCK -> listOf("android.permission.WAKE_LOCK")
            BiometricMethod.FACE_HIHONOR,
            BiometricMethod.FACE_HIHONOR3D -> listOf("com.hihonor.permission.USE_FACERECOGNITION")
            BiometricMethod.FACE_HUAWEI,
            BiometricMethod.FACE_HUAWEI3D -> huaweiFacePermissions(method)
            BiometricMethod.FACE_SOTERAPI -> listOf("android.permission.USE_FACERECOGNITION")
            BiometricMethod.FACE_ANDROIDAPI -> listOf("android.permission.USE_FACE_AUTHENTICATION")
            BiometricMethod.FACE_SAMSUNG -> listOf("com.samsung.android.bio.face.permission.USE_FACE")
            BiometricMethod.FACE_OPPO -> listOf("oppo.permission.USE_FACE")
            BiometricMethod.FINGERPRINT_API23 -> listOf("android.permission.USE_FINGERPRINT")
            else -> emptyList()
        }
    }

    private fun huaweiFacePermissions(method: BiometricMethod): List<String> = buildList {
        add("com.huawei.permission.USE_FACERECOGNITION")
        if (method == BiometricMethod.FACE_HUAWEI3D &&
            HuaweiLocalAuthentication.requiresCamera(AndroidContext.appContext)
        ) {
            add(Manifest.permission.CAMERA)
        }
    }

    private fun requiresAppCamera(request: BiometricAuthRequest): Boolean {
        if (request.provider == BiometricProviderType.HARDWARE || request.api == BiometricApi.BIOMETRIC_API) {
            return false
        }
        val types = if (request.type == BiometricType.BIOMETRIC_ANY) {
            availableRouteTypesForCameraCheck(request)
        } else setOf(request.type)
        // A software face provider cannot make an independent fingerprint or system route unavailable.
        return types.isNotEmpty() && types.all { type ->
            Manifest.permission.CAMERA in getUsedPermissions(listOf(type), request, enroll = true)
        }
    }

    private fun availableRouteTypesForCameraCheck(
        biometricAuthRequest: BiometricAuthRequest
    ): Set<BiometricType> {
        return biometricAuthRequest.expandedTypes().filterTo(HashSet()) { type ->
            when (biometricAuthRequest.api) {
                BiometricApi.AUTO -> autoTypedAuthSnapshot(
                    biometricAuthRequest.withType(type)
                ).available

                BiometricApi.BIOMETRIC_API,
                BiometricApi.LEGACY_API -> directAuthSnapshot(
                    biometricAuthRequest.withType(type)
                ).available
            }
        }
    }
}

// This legacy setting is a veto, never evidence of an enrolled or usable biometric.
internal class BiometricAppSetting(private val sdk: Int = Build.VERSION.SDK_INT) {
    @Volatile private var cached: Pair<Long, Boolean?>? = null

    fun enabled(context: Context, now: Long = SystemClock.elapsedRealtime()): Boolean? {
        cached?.let { (timestamp, value) ->
            if (now - timestamp in 0 until 5_000L) return value
        }
        val enabled = try {
            readSetting(context)
        } catch (_: SecurityException) {
            // Older vendor builds may also restrict this read. Do not retry through a query.
            null
        } catch (e: Exception) {
            BiometricLoggerImpl.d { "Biometric app setting unavailable: ${e.javaClass.simpleName}" }
            null
        }
        cached = now to enabled
        return enabled
    }

    private fun readSetting(context: Context): Boolean? {
        // Android 17 restricts this key. Ordinary callers rely on the provider's own checks.
        if (sdk >= 37 && context.checkSelfPermission("android.permission.USE_BIOMETRIC_INTERNAL") !=
            PackageManager.PERMISSION_GRANTED
        ) return null
        val resolver = context.contentResolver
        when (Settings.Secure.getInt(resolver, "biometric_app_enabled", -1)) {
            0 -> return false
            1 -> return true
            -1 -> if (sdk >= 37) return null
            else -> return null
        }

        // Preserve the existing OEM veto on older systems with no standard key.
        val columns = arrayOf(Settings.Secure.NAME, Settings.Secure.VALUE)
        resolver.query(Settings.Secure.CONTENT_URI, columns, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(Settings.Secure.NAME)
            val valueIndex = cursor.getColumnIndex(Settings.Secure.VALUE)
            if (nameIndex < 0 || valueIndex < 0) return null
            while (cursor.moveToNext()) {
                val key = cursor.getString(nameIndex)?.lowercase() ?: continue
                if (key.startsWith("biometric_") && key.endsWith("_enabled") &&
                    cursor.getString(valueIndex)?.toIntOrNull() == 0
                ) return false
            }
        }
        return null
    }
}
