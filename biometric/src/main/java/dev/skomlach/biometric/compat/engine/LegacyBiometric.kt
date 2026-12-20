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

package dev.skomlach.biometric.compat.engine

import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BIOMETRIC_INITIALIZATION_TIMEOUT_MS
import dev.skomlach.biometric.compat.normalizeBiometricErrorDescription
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.crypto.AppFlowDecryption
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptRegistry
import dev.skomlach.biometric.compat.custom.isConfirmedEmpty
import dev.skomlach.biometric.compat.engine.core.Core
import dev.skomlach.biometric.compat.engine.core.interfaces.StatusAuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.TerminalAuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModuleState
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.DummyBiometricModule
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.engine.internal.face.android.AndroidFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.facelock.FacelockOldModule
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.Hihonor3DFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.HihonorFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.Huawei3DFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.HuaweiFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.lava.FaceunlockLavaModule
import dev.skomlach.biometric.compat.engine.internal.face.miui.MiuiFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.oppo.OppoFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.samsung.SamsungFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.face.soter.SoterFaceUnlockModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.SoterFingerprintUnlockModule
import dev.skomlach.biometric.compat.engine.internal.iris.android.AndroidIrisUnlockModule
import dev.skomlach.biometric.compat.engine.internal.iris.samsung.SamsungIrisUnlockModule
import dev.skomlach.biometric.compat.utils.HardwareAccessImpl
import dev.skomlach.biometric.compat.utils.hardware.PlatformFaceSupport
import dev.skomlach.biometric.compat.utils.hardware.SystemFaceEnrollment
import dev.skomlach.biometric.compat.utils.hardware.hasBiometricSystemFeature
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.ref.SoftReference
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import dev.skomlach.biometric.compat.readOwnedAuthStatus
import dev.skomlach.biometric.compat.impl.PendingAuthStart

private const val INIT_AUTH_RETRY_DELAY_MS = 50L
private const val FEATURE_SAMSUNG_FACE = "com.samsung.android.bio.face"

object LegacyBiometric {
    private val platformFaceRequest = BiometricAuthRequest.default()
        .withApi(BiometricApi.BIOMETRIC_API)
        .withType(BiometricType.BIOMETRIC_FACE)
        .withProvider(BiometricProviderType.HARDWARE)

    private const val SOFTWARE_PREPARATION_TIMEOUT_MS = 5_000L
    private val moduleHashMap =
        Collections.synchronizedMap(HashMap<BiometricModuleKey, BiometricModule>())
    private val customModuleHashMap =
        Collections.synchronizedMap(HashMap<BiometricModuleKey, AbstractSoftwareBiometricManager>())
    // Provider factories and durable maintenance must not delay authentication cancellation.
    private val softwareMaintenanceLock = Any()

    private val initInProgress = AtomicBoolean(false)
    private val authInProgress = AtomicBoolean(false)
    private val selectionGeneration = AtomicLong()
    private val joinedSession = LegacyAuthSession()
    private val pendingAuthStart = PendingAuthStart(ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks)

    @Volatile
    private var customLoading = false

    private val allMethods = Collections.synchronizedList(ArrayList<BiometricMethod>()).apply {
        add(BiometricMethod.DUMMY_BIOMETRIC)
        add(BiometricMethod.FACELOCK)
        add(BiometricMethod.FACEUNLOCK_LAVA)

        add(BiometricMethod.FINGERPRINT_SOTERAPI)
        add(BiometricMethod.FINGERPRINT_API23)

        if (Build.VERSION.SDK_INT >= 24) {
            add(BiometricMethod.FACE_SOTERAPI)
            add(BiometricMethod.FACE_OPPO)
            add(BiometricMethod.FACE_SAMSUNG)
            add(BiometricMethod.IRIS_SAMSUNG)
        }
        if (Build.VERSION.SDK_INT in 24..33) {
            add(BiometricMethod.FACE_MIUI)
        }
        if (Build.VERSION.SDK_INT in 21..28) {
            add(BiometricMethod.FACE_HUAWEI)
            add(BiometricMethod.FACE_HIHONOR)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            add(BiometricMethod.FACE_HUAWEI3D)
            add(BiometricMethod.FACE_HIHONOR3D)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            add(BiometricMethod.FACE_ANDROIDAPI)
            add(BiometricMethod.IRIS_ANDROIDAPI)
        }
    }

    fun resetSoftwarePermanentLockOut() {
        maintainSoftwareModules { it.resetPermanentLockOut() }
    }

    internal fun resetSoftwarePermanentLockOutForDevice(
        afterBoot: Boolean, isActive: () -> Boolean, credentialId: String?
    ): Boolean =
        synchronized(softwareMaintenanceLock) {
            if (!isActive()) return@synchronized false
            SoftwareBiometricPromptRegistry.maintain(AndroidContext.appContext, onlyIfDiscovered = afterBoot) {
                if (isActive()) it.resetPermanentLockOutDurably(isActive, preserveTemporary = afterBoot, credentialId = credentialId)
            } && isActive()
        }

    fun resetSoftwareLockOut() {
        maintainSoftwareModules { it.resetLockOut() }
    }

    private fun maintainSoftwareModules(action: (AbstractSoftwareBiometricManager) -> Unit) {
        val modules = synchronized(customModuleHashMap) { customModuleHashMap.values.toList() }
        modules.forEach { module ->
            // A provider's optional cleanup cannot abort another provider's success callback.
            try {
                action(module)
            } catch (error: Exception) {
                e(error, "Software biometric maintenance failed: ${module.javaClass.simpleName}")
            }
        }
    }

    fun getSoftwareModulePermissions(types: Collection<BiometricType>): List<String> {
        return selectedModules().filterIsInstance<SoftwareBiometricModule>()
            .mapNotNull { it.manager }.filter { it.biometricType in types }
            .flatMap { it.getPermissions() }.distinct()
    }

    fun getPreferredSoftwareModulePermissions(
        types: Collection<BiometricType>,
        provider: BiometricProviderType,
        enroll: Boolean,
        excludedModuleTags: Set<Int> = emptySet()
    ): List<String> {
        return types
            .mapNotNull { type ->
                getPreferredBiometricModule(type, provider, enroll, excludedModuleTags)
            }
            .filterIsInstance<SoftwareBiometricModule>()
            .flatMap { it.manager?.getPermissions() ?: emptyList() }
            .distinct()
    }

    fun rollbackLastEnrollInSoftwareModules() {
        d("BiometricAuthentication", "rollbackLastEnroll")
        synchronized(moduleHashMap) {
            moduleHashMap.values.forEach { module ->
                if (module is SoftwareBiometricModule) module.rollbackLastEnroll()
            }
        }
    }

    fun unregisterAllNonHardwareBiometrics() {
        synchronized(softwareMaintenanceLock) {
            SoftwareBiometricPromptRegistry.maintain(AndroidContext.appContext, onlyIfDiscovered = false) {
                it.remove(null)
            }
        }
    }

    fun unloadSoftwareModules(): Unit = synchronized(softwareMaintenanceLock) {
        if (customLoading) return@synchronized
        d("BiometricAuthentication", "resetSoftwareModules called")
        try {
            customLoading = true
            val keysToRemove = synchronized(customModuleHashMap) {
                val keys = customModuleHashMap.toMutableMap()
                customModuleHashMap.clear()
                keys
            }
            val modules = synchronized(moduleHashMap) {
                keysToRemove.keys.mapNotNull { moduleHashMap.remove(it) }
            }
            val runtimes = SoftwareBiometricPromptRegistry.retireRuntimes()
            Core.retireSoftwareModules(modules) {
                runtimes.forEach { runtime -> runCatching(runtime::close).onFailure { e(it) } }
            }
        } catch (e: Throwable) {
            e("BiometricAuthentication", "resetSoftwareModules failure", e)
        } finally {
            customLoading = false
        }
    }

    /** Synchronous provider discovery. Never call from a UI event or while holding a UI-owned lock. */
    @androidx.annotation.WorkerThread
    fun loadSoftwareModules(): Unit = synchronized(softwareMaintenanceLock) {
        if (customLoading || customModuleHashMap.isNotEmpty()) return@synchronized
        d("BiometricAuthentication", "loadSoftwareModules called")
        try {
            customLoading = true
            val newSoftwareModules = HashMap<BiometricModuleKey, BiometricModule>()
            val runtimesToRegister = SoftwareBiometricPromptRegistry.registeredRuntimes(AndroidContext.appContext)
            for (runtime in runtimesToRegister) {
                try {
                    val customManager = runtime.manager
                    val targetType = customManager.biometricType
                    val key = BiometricModuleKey.software(
                        runtime.moduleId,
                        targetType
                    )

                    if (customModuleHashMap.keys.any { it.id == key.id } ||
                        newSoftwareModules.keys.any { it.id == key.id }
                    ) {
                        e(
                            "BiometricAuthentication",
                            "Rejected duplicate software biometric module ID: ${key.id} (${key.method})"
                        )
                    } else {
                        val module = SoftwareBiometricModule(key.method, runtime, null)
                        // Read behavior enrollment and migrate its protected lockout state
                        // on this initialization worker before publishing the provider.
                        if (targetType == BiometricType.BIOMETRIC_BEHAVIOR) module.getModuleState()
                        customModuleHashMap[key] = customManager
                        newSoftwareModules[key] = module
                        d(
                            "BiometricAuthentication",
                            "Registered custom module: ${customManager.javaClass.simpleName} " +
                                "priority=${customManager.priority}"
                        )
                    }
                } catch (e: Throwable) {
                    e("BiometricAuthentication", "Error loading custom module", e)
                }
            }
            moduleHashMap.putAll(newSoftwareModules)
        } catch (e: Throwable) {
            e("BiometricAuthentication", "ServiceLoader failure", e)
        } finally {
            customLoading = false
        }
    }

    @JvmOverloads
    fun init(
        globalInitListener: LegacyBiometricInitListener? = null,
        mlist: Collection<BiometricType>? = null
    ) {
        if (!initInProgress.compareAndSet(false, true)) return

        val ts = SystemClock.elapsedRealtime()
        e("BiometricAuthentication.init() - started")

        val allMethodsCopy = synchronized(allMethods) { allMethods.toList() }
        val modulesMap = Collections.synchronizedMap(HashMap<BiometricMethod, BiometricModule>())

        try {
            val list = if (mlist.isNullOrEmpty()) {
                allMethodsCopy
            } else {
                allMethodsCopy.filter { method -> mlist.any { it == method.biometricType } }
            }

            if (list.isEmpty()) {
                finalizeInit(ts, modulesMap, globalInitListener)
                return
            }

            val counter = AtomicInteger(list.size)
            val initListener = object : LegacyBiometricInitListener {
                override fun initFinished(method: BiometricMethod, module: BiometricModule?) {
                    if (module?.isManagerAccessible == true && module.isHardwarePresent) {
                        modulesMap[method] = module
                    }
                    globalInitListener?.initFinished(method, module)
                    if (counter.decrementAndGet() == 0) {
                        finalizeInit(ts, modulesMap, globalInitListener)
                    }
                }

                override fun onBiometricReady() {}
            }

            for (method in list) {
                initModule(method, initListener)
            }
        } catch (e: Throwable) {
            e(e, "BiometricAuthentication")
            initInProgress.set(false)
        }
    }

    private fun finalizeInit(
        ts: Long,
        modules: Map<BiometricMethod, BiometricModule>,
        listener: LegacyBiometricInitListener?
    ) {
        synchronized(moduleHashMap) {
            // A caller may have registered software while the hardware probes were running.
            moduleHashMap.entries.removeAll { it.value !is SoftwareBiometricModule }
            moduleHashMap.putAll(modules.mapKeys { BiometricModuleKey.hardware(it.key) })
        }
        initInProgress.set(false)
        e("BiometricAuthentication.init() - done; ts=${SystemClock.elapsedRealtime() - ts} ms")
        listener?.onBiometricReady()
    }

    private fun initModule(method: BiometricMethod, initListener: LegacyBiometricInitListener) {
        ExecutorHelper.startOnBackground {
            try {
                when (method) {
                    BiometricMethod.DUMMY_BIOMETRIC -> DummyBiometricModule(initListener)
                    BiometricMethod.FACELOCK -> FacelockOldModule(initListener)
                    BiometricMethod.FACEUNLOCK_LAVA -> FaceunlockLavaModule(initListener)
                    BiometricMethod.FINGERPRINT_API23 -> API23FingerprintModule(initListener)
                    BiometricMethod.FINGERPRINT_SOTERAPI -> SoterFingerprintUnlockModule(
                        initListener
                    )

                    BiometricMethod.FACE_HUAWEI -> HuaweiFaceUnlockModule(initListener)
                    BiometricMethod.FACE_HUAWEI3D -> Huawei3DFaceUnlockModule(initListener)
                    BiometricMethod.FACE_HIHONOR -> HihonorFaceUnlockModule(initListener)
                    BiometricMethod.FACE_HIHONOR3D -> Hihonor3DFaceUnlockModule(initListener)
                    BiometricMethod.FACE_MIUI -> MiuiFaceUnlockModule(initListener)
                    BiometricMethod.FACE_SOTERAPI -> SoterFaceUnlockModule(initListener)
                    BiometricMethod.FACE_OPPO -> OppoFaceUnlockModule(initListener)
                    BiometricMethod.FACE_SAMSUNG -> SamsungFaceUnlockModule(initListener)
                    BiometricMethod.FACE_ANDROIDAPI -> AndroidFaceUnlockModule(initListener)
                    BiometricMethod.IRIS_SAMSUNG -> SamsungIrisUnlockModule(initListener)
                    BiometricMethod.IRIS_ANDROIDAPI -> AndroidIrisUnlockModule(initListener)
                    else -> initListener.initFinished(method, null)
                }
            } catch (e: Throwable) {
                e(e, "BiometricAuthentication")
                initListener.initFinished(method, null)
            }
        }
    }

    fun updateBiometricEnrollChanged() {
        updateBiometricEnrollChanged { true }
    }

    internal fun updateBiometricEnrollChanged(isActive: () -> Boolean) {
        if (!isActive()) return
        selectedModules().forEach { module ->
            (module as? AbstractBiometricModule)?.updateBiometricEnrollChanged(isActive)
        }
    }

    fun isEnrollChanged(): Boolean = selectedModules().any { it.isBiometricEnrollChanged }

    val availableBiometrics: List<BiometricType>
        get() = synchronized(moduleHashMap) {
            moduleHashMap.keys.map { it.biometricType }.distinct()
        }

    val availableBiometricMethods: List<BiometricMethod>
        get() = synchronized(moduleHashMap) {
            moduleHashMap.filterValues(::isSelectedRuntime).keys.map { it.method }.distinct()
        }

    val isLockOut: Boolean
        get() {
            val modules = selectedModules()
            if (modules.isEmpty()) return false
            return modules.all { it.getModuleState().lockedOut }
        }

    val isHardwareDetected: Boolean
        get() = selectedModules().any { it.getModuleState().hardwarePresent }

    fun areAvailableSoftwareModulesPermanentlyLockedOut(
        biometricType: BiometricType?,
        provider: BiometricProviderType
    ): Boolean {
        if (provider == BiometricProviderType.HARDWARE) return false
        val modules = if (biometricType == BiometricType.BIOMETRIC_ANY) {
            selectedModules()
        } else {
            getAvailableBiometricModules(biometricType, provider)
        }
        val availableModuleStates = modules
            .filter { providerMatches(it, provider) }
            .map { it.getModuleState() }
            .filter { it.hardwarePresent }
        if (availableModuleStates.isEmpty()) return false
        return availableModuleStates.all { it.permanentlyLocked }
    }

    val hasEnrolled: Boolean
        get() = selectedModules().any { it.getModuleState().enrolled }

    fun authenticate(
        biometricCryptographyPurpose: BiometricCryptographyPurpose?,
        targetView: SurfaceView?,
        requestedMethods: List<BiometricType?>,
        listener: LegacyBiometricAuthenticationListener,
        bundle: Bundle?,
        provider: BiometricProviderType = BiometricProviderType.COMBINED,
        excludedModuleTags: Set<Int> = emptySet(),
        allowCryptoFallback: Boolean = false
    ) = authenticateInternal(biometricCryptographyPurpose, targetView, requestedMethods, listener,
        bundle?.let(::Bundle)?.also(BundleBuilder::clearFingerprintPrompt),
        provider, excludedModuleTags, allowCryptoFallback, null)

    internal fun authenticateOffMain(
        owner: Any?,
        biometricCryptographyPurpose: BiometricCryptographyPurpose?,
        targetView: SurfaceView?,
        requestedMethods: List<BiometricType?>,
        listener: LegacyBiometricAuthenticationListener,
        bundle: Bundle?,
        provider: BiometricProviderType,
        excludedModuleTags: Set<Int>,
        allowCryptoFallback: Boolean,
        dispatchBackground: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
        dispatchMain: (Runnable) -> Unit = ::dispatchAuthenticationResultOnMain,
        expectedFingerprintModule: BiometricModule? = null,
        onFingerprintRouteChanged: (AuthenticationResult) -> Unit = listener::onFailure,
        appFlowDecryption: AppFlowDecryption? = null,
        preparedModules: Map<BiometricType, BiometricModule>? = null,
        isActive: () -> Boolean
    ) {
        val generation = selectionGeneration.get()
        val request = bundle?.let(::Bundle)
        val enroll = request?.getBoolean(BundleBuilder.ENROLL, false) == true
        readOwnedAuthStatus(dispatchBackground, dispatchMain,
            { generation == selectionGeneration.get() && isActive() }, {
                if (preparedModules == null) {
                    selectAuthenticationModules(requestedMethods, provider, enroll, excludedModuleTags)
                } else {
                    requestedMethods.filterNotNull().distinct().mapNotNull { type ->
                        val module = preparedModules[type] ?: return@mapNotNull null
                        val stillRegistered = module.tag() !in excludedModuleTags &&
                            getAvailableBiometricModules(type, provider).any { it === module }
                        if (stillRegistered && module.getModuleState().let {
                                it.managerAccessible && it.hardwarePresent && !it.permanentlyLocked && (enroll || it.enrolled)
                            }) type to module else null
                    }
                }
            }
        ) { selected ->
            val modules = selected.getOrElse {
                e(it)
                emptyList()
            }
            val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
            if (expectedFingerprintModule != null && fingerprint in requestedMethods &&
                modules.none { (type, module) -> type == fingerprint && module === expectedFingerprintModule }
            ) {
                onFingerprintRouteChanged(AuthenticationResult(
                    fingerprint, reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE
                ))
                return@readOwnedAuthStatus
            }
            authenticateInternal(biometricCryptographyPurpose, targetView, requestedMethods, listener,
                request, provider, excludedModuleTags, allowCryptoFallback, owner, modules,
                selectionFailed = selected.isFailure, dispatchResult = dispatchMain,
                appFlowDecryption = appFlowDecryption, isActive = isActive)
        }
    }

    private fun dispatchAuthenticationResultOnMain(task: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) task.run()
        else ExecutorHelper.post(task)
    }

    private fun selectAuthenticationModules(
        requestedMethods: List<BiometricType?>,
        provider: BiometricProviderType,
        enroll: Boolean,
        excludedModuleTags: Set<Int>
    ): List<Pair<BiometricType, BiometricModule>> = requestedMethods.filterNotNull().distinct().mapNotNull { type ->
        getPreferredBiometricModule(type, provider, enroll, excludedModuleTags)?.let { type to it }
    }

    private fun reportUnstartedTypes(
        requestedMethods: List<BiometricType?>,
        listener: LegacyBiometricAuthenticationListener,
        reason: AuthenticationFailureReason,
        isActive: () -> Boolean,
        startingTypes: Collection<BiometricType> = emptySet(),
        owner: Any? = null
    ) {
        val types: List<BiometricType?> = requestedMethods.filterNotNull().distinct().ifEmpty { listOf(null) }
        for (type in types) {
            if (!isActive()) return
            if (type != null && (type in startingTypes || owner != null && !joinedSession.finishUnstarted(owner, type))) continue
            listener.onFailure(AuthenticationResult(type, reason = reason))
        }
    }

    @Synchronized
    private fun authenticateInternal(
        biometricCryptographyPurpose: BiometricCryptographyPurpose?,
        targetView: SurfaceView?,
        requestedMethods: List<BiometricType?>,
        listener: LegacyBiometricAuthenticationListener,
        bundle: Bundle?,
        provider: BiometricProviderType,
        excludedModuleTags: Set<Int>,
        allowCryptoFallback: Boolean,
        owner: Any?,
        selected: List<Pair<BiometricType, BiometricModule>>? = null,
        selectionFailed: Boolean = false,
        dispatchResult: (Runnable) -> Unit = ::dispatchAuthenticationResultOnMain,
        initializationDeadline: Long? = null,
        appFlowDecryption: AppFlowDecryption? = null,
        isActive: () -> Boolean = { true }
    ) {
        if (requestedMethods.isEmpty() || !isActive()) return
        val generation = selectionGeneration.get()
        fun canDeliver() = generation == selectionGeneration.get() && isActive()
        fun sessionIsCurrent() = generation == selectionGeneration.get() && (owner == null || joinedSession.owns(owner))
        fun ownsSession() = sessionIsCurrent() && isActive()
        val joining = owner != null && joinedSession.owns(owner)
        if (!joining && (authInProgress.get() || joinedSession.isOccupied())) {
            e("BiometricAuthentication not started, wrong state")
            // Direct listeners may reenter here from a partially started request's onFailure.
            if (selected != null) reportUnstartedTypes(requestedMethods, listener,
                AuthenticationFailureReason.HARDWARE_UNAVAILABLE, ::canDeliver)
            return
        }

        if (initInProgress.get()) {
            if (selected != null || owner != null) {
                // Session callers run after module preflight. Never replay their work as an
                // unowned request via the legacy initialization retry queue.
                if (owner == null || joinedSession.claim(owner)) reportUnstartedTypes(requestedMethods, listener,
                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE, ::ownsSession, owner = owner)
                return
            }
            val viewRef = WeakReference(targetView)
            val methods = requestedMethods.filterNotNull()
            val deadline = initializationDeadline
                ?: (SystemClock.elapsedRealtime() + BIOMETRIC_INITIALIZATION_TIMEOUT_MS)
            waitForLegacyInitialization(
                deadline, SystemClock::elapsedRealtime, initInProgress::get, pendingAuthStart::schedule,
                isActive = ::canDeliver,
                onReady = {
                    // PendingAuthStart owns its monitor while polling. Reenter Legacy after it releases that monitor.
                    ExecutorHelper.post {
                        authenticateInternal(
                            biometricCryptographyPurpose, viewRef.get(), methods, listener, bundle,
                            provider, excludedModuleTags, allowCryptoFallback, owner = null,
                            initializationDeadline = deadline, isActive = ::canDeliver
                        )
                    }
                },
                onTimeout = {
                    ExecutorHelper.post {
                        reportUnstartedTypes(methods, listener, AuthenticationFailureReason.NOT_INITIALIZED_ERROR, ::canDeliver)
                    }
                }
            )
            return
        }


        val activeModules = HashMap<Int, BiometricType>()
        if (!joining) Core.cleanModules()
        if (owner != null && !joinedSession.claim(owner)) return

        val isEnroll = bundle?.getBoolean(BundleBuilder.ENROLL, false) == true
        val readyModules = (selected ?: selectAuthenticationModules(requestedMethods, provider, isEnroll, excludedModuleTags))
            .mapNotNull { (type, module) ->
                if ((module as? SoftwareBiometricModule)?.runtime?.isRetired == true) return@mapNotNull null
                val tag = module.tag()
                if (activeModules.containsKey(tag) || owner != null && !joinedSession.add(owner, type, tag)) return@mapNotNull null
                activeModules[tag] = type
                module
            }
        d("BiometricAuthentication.authenticate $activeModules")

        val hasReadyModules = readyModules.isNotEmpty()
        if (hasReadyModules) authInProgress.set(true)
        var startReadyModules = false
        try {
            reportUnstartedTypes(requestedMethods, listener,
                if (selectionFailed) AuthenticationFailureReason.HARDWARE_UNAVAILABLE
                else AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED,
                ::ownsSession, activeModules.values, owner)
            startReadyModules = hasReadyModules && ownsSession()
        } finally {
            if (hasReadyModules && !startReadyModules && !joining && sessionIsCurrent()) {
                authInProgress.set(false)
                if (owner != null) joinedSession.clear()
            }
        }
        if (!startReadyModules) return

        val previewModule = readyModules.firstOrNull { it is FacelockOldModule }
            ?: readyModules.firstOrNull {
                it is HuaweiFaceUnlockModule || it is HihonorFaceUnlockModule ||
                    it is SamsungFaceUnlockModule || it is SamsungIrisUnlockModule
            }
        readyModules.forEach { module ->
            Core.registerSelectedModule(module)
            val preview = targetView.takeIf { module === previewModule }
            when (module) {
                is FacelockOldModule -> module.setCallerView(preview)
                is HuaweiFaceUnlockModule -> module.setCallerView(preview)
                is HihonorFaceUnlockModule -> module.setCallerView(preview)
                is SamsungFaceUnlockModule -> module.setCallerView(preview)
                is SamsungIrisUnlockModule -> module.setCallerView(preview)
            }
            if (module is SoterFaceUnlockModule) module.bundle = bundle
            if (module is SoterFingerprintUnlockModule) module.bundle = bundle
        }
        val listenerRef = SoftReference(listener)
        val terminalFailures = Collections.synchronizedSet(HashSet<Int>())
        val finishedProviders = Collections.synchronizedSet(HashSet<Int>())
        val permissionFailures = Collections.synchronizedSet(HashSet<Int>())

        Core.authenticateSelected(biometricCryptographyPurpose, object : StatusAuthenticationListener, TerminalAuthenticationListener {
            override fun onHelp(msg: CharSequence?) {
                if (owner != null && !joinedSession.owns(owner)) return
                listenerRef.get()?.onHelp(msg)
            }

            override fun onStatus(moduleTag: Int, status: dev.skomlach.biometric.compat.custom.SoftwarePromptStatus) {
                if (owner != null && !joinedSession.owns(owner)) return
                listenerRef.get()?.onStatus(activeModules[moduleTag], status)
            }

            override fun onSuccess(tag: Int, crypto: BiometricCryptoObject?) {
                if (owner != null && !joinedSession.owns(owner)) return
                authInProgress.set(false)
                listenerRef.get()?.onSuccess(AuthenticationResult(activeModules[tag], crypto))
            }

            override fun onFailure(
                tag: Int,
                reason: AuthenticationFailureReason?,
                desc: CharSequence?
            ) = handleFailure(tag, reason, desc, terminal = reason == AuthenticationFailureReason.INSUFFICIENT_TRUST)

            override fun onTerminalFailure(
                moduleTag: Int, reason: AuthenticationFailureReason?, description: CharSequence?
            ) = handleFailure(moduleTag, reason, description, terminal = true)

            private fun handleFailure(
                tag: Int, reason: AuthenticationFailureReason?, desc: CharSequence?, terminal: Boolean
            ) {
                if (owner != null && !joinedSession.owns(owner)) return
                if (terminal && !finishedProviders.add(tag)) return
                val listener = listenerRef.get()
                val type = activeModules[tag]
                val result = AuthenticationResult(type, reason = reason,
                    description = normalizeBiometricErrorDescription(desc)
                )
                if (listener is PermissionFailureListener && type != null &&
                    reason == AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR
                ) {
                    if (!permissionFailures.add(tag)) return
                    authInProgress.set(false)
                    dispatchResult {
                        if (sessionIsCurrent()) listener.onPermissionFailure(result, type, tag)
                    }
                    return
                }
                val terminalFailure = terminal || reason == AuthenticationFailureReason.CRYPTO_ERROR ||
                    reason == AuthenticationFailureReason.INTERNAL_ERROR ||
                    reason == AuthenticationFailureReason.HARDWARE_UNAVAILABLE
                if (reason == AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR || (terminalFailure &&
                        terminalFailures.add(tag) && terminalFailures.size == activeModules.size)) {
                    authInProgress.set(false)
                }
                if (terminal && listener is TerminalLegacyBiometricAuthenticationListener) {
                    listener.onTerminalFailure(result)
                } else {
                    listener?.onFailure(result)
                }
            }

            override fun onCanceled(
                tag: Int,
                reason: AuthenticationFailureReason?,
                desc: CharSequence?
            ) {
                if (owner != null && !joinedSession.owns(owner)) return
                if (reason == AuthenticationFailureReason.CANCELED && (tag in permissionFailures || tag in finishedProviders)) return
                authInProgress.set(false)
                listenerRef.get()?.onCanceled(
                    AuthenticationResult(
                        activeModules[tag],
                        reason = reason,
                        description = desc
                    )
                )
            }
        }, allowCryptoFallback = allowCryptoFallback, selectedModules = readyModules, softwareExtras = bundle,
            appFlowDecryption = appFlowDecryption, isActive = ::sessionIsCurrent, canStart = ::ownsSession)
    }

    @Synchronized
    fun cancelAuthentication() {
        selectionGeneration.incrementAndGet()
        joinedSession.clear()
        pendingAuthStart.cancel()
        // A module callback may already have released the start gate. The remaining
        // modules still own live cancellation signals and must always be stopped.
        authInProgress.set(false)
        d("BiometricAuthentication.cancelAuthentication")
        selectedModules().forEach { module ->
            if (module is FacelockOldModule) module.stopAuth()
            if (module is FaceunlockLavaModule) module.stopAuth()
        }
        Core.cancelAuthentication()
    }

    fun getSettingsIntent(type: BiometricType): Intent? {
        val module = getAvailableBiometricModule(type) ?: return null
        return try {
            when (module) {
                is FacelockOldModule if type == BiometricType.BIOMETRIC_FACE ->
                    return Intent(DevicePolicyManager.ACTION_SET_NEW_PASSWORD)

                is MiuiFaceUnlockModule if type == BiometricType.BIOMETRIC_FACE ->
                    return Intent().setClassName(
                        "com.android.settings",
                        "com.android.settings.Settings"
                    )
                        .putExtra(
                            ":android:show_fragment",
                            "com.android.settings.security.MiuiSecurityAndPrivacySettings"
                        )

                is HuaweiFaceUnlockModule if type == BiometricType.BIOMETRIC_FACE ->
                    return Intent().setClassName(
                        "com.android.settings",
                        "com.android.settings.facechecker.unlock.FaceUnLockSettingsActivity"
                    )

                else -> null
            }
        } catch (e: Throwable) {
            e(e, "BiometricAuthentication.openSettings")
            null
        }
    }

    fun getAvailableBiometricModule(biometricType: BiometricType?): BiometricModule? {
        return getAvailableBiometricModule(biometricType, BiometricProviderType.COMBINED)
    }

    fun getAvailableBiometricModule(
        biometricType: BiometricType?,
        provider: BiometricProviderType
    ): BiometricModule? {
        return getAvailableBiometricModules(biometricType, provider).firstOrNull()
    }

    fun getSelectedBiometricModule(
        biometricType: BiometricType?,
        provider: BiometricProviderType,
        enroll: Boolean,
        excludedModuleTags: Set<Int> = emptySet()
    ): BiometricModule? {
        return getPreferredBiometricModule(biometricType, provider, enroll, excludedModuleTags)
    }

    fun getSelectedBiometricModule(
        biometricTypes: Collection<BiometricType>,
        provider: BiometricProviderType,
        enroll: Boolean,
        excludedModuleTags: Set<Int> = emptySet()
    ): Pair<BiometricType, BiometricModule>? {
        return biometricTypes
            .asSequence()
            .mapNotNull { type ->
                getPreferredBiometricModule(type, provider, enroll, excludedModuleTags)?.let { module ->
                    type to module
                }
            }
            .sortedWith(
                compareByDescending<Pair<BiometricType, BiometricModule>> { (_, module) ->
                    module.priority
                }.thenBy { (type, _) ->
                    type.ordinal
                }
            )
            .firstOrNull()
    }

    fun getAvailableBiometricModules(
        biometricType: BiometricType?,
        provider: BiometricProviderType = BiometricProviderType.COMBINED
    ): List<BiometricModule> {
        if (biometricType == null) return emptyList()
        return synchronized(moduleHashMap) {
            moduleHashMap.entries
                .filter { it.key.biometricType == biometricType }
                .filter { isSelectedRuntime(it.value) }
                .filter { providerMatches(it.value, provider) }
                .sortedWith(
                    compareByDescending<Map.Entry<BiometricModuleKey, BiometricModule>> {
                        it.value.priority
                    }.thenBy {
                        it.value is SoftwareBiometricModule
                    }.thenBy { it.key.id }
                )
                .map { it.value }
        }
    }

    fun prepareSoftwareModulesForAuthentication(
        request: BiometricAuthRequest,
        types: Collection<BiometricType>,
        enroll: Boolean,
        excludedModuleTags: Set<Int> = emptySet(),
        onModuleSkipped: (SoftwareBiometricModule) -> Unit = {},
        callback: AbstractSoftwareBiometricManager.PreparationCallback
    ) = prepareSoftwareModulesForAuthentication(
        request, types, enroll, excludedModuleTags, onModuleSkipped, callback, { true }
    )

    internal fun prepareSoftwareModulesForAuthentication(
        request: BiometricAuthRequest,
        types: Collection<BiometricType>,
        enroll: Boolean,
        excludedModuleTags: Set<Int>,
        onModuleSkipped: (SoftwareBiometricModule) -> Unit,
        callback: AbstractSoftwareBiometricManager.PreparationCallback,
        isActive: () -> Boolean,
        cancellationSignal: CancellationSignal? = null,
        onUserActionDeferred: ((SoftwareBiometricModule) -> Unit)? = null
    ) {
        if (!isActive()) return
        val preparation = OwnedSoftwarePreparation(
            callback, isActive, SOFTWARE_PREPARATION_TIMEOUT_MS, onUserActionDeferred == null,
            ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks
        )
        cancellationSignal?.setOnCancelListener(preparation::cancel)
        preparation.start()
        readOwnedAuthStatus(ExecutorHelper::startOnBackground, ExecutorHelper::post, preparation::isActive, {
            selectAuthenticationModules(types.toList(), request.provider, enroll, excludedModuleTags)
                .map { it.second }.filterIsInstance<SoftwareBiometricModule>().distinct()
        }) { prepared ->
            val modules = prepared.getOrElse {
                e(it)
                preparation.onPreparationError(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, null)
                return@readOwnedAuthStatus
            }
            val skippedTags = excludedModuleTags.toMutableSet()
            prepareSoftwareSequence(modules, { module, completion ->
                module.manager?.prepareForAuthentication(completion) ?: completion.onPrepared()
            }, onModuleSkipped, preparation, preparation::isActive,
                dispatchFallback = ExecutorHelper::startOnBackground,
                dispatchContinuation = ExecutorHelper::post,
                dispatchPrepare = ExecutorHelper::post,
                dispatchPreflight = ExecutorHelper::startOnBackground,
                shouldPrepare = { module ->
                    val manager = module.manager
                    manager != null && (enroll || manager.biometricType != BiometricType.BIOMETRIC_VOICE ||
                        !manager.getEnrollmentSnapshot().isConfirmedEmpty())
                },
                onProviderException = { e(it) },
                onProviderFinished = preparation::onProviderFinished,
                onUserActionDeferred = onUserActionDeferred
            ) { failed ->
                skippedTags += failed.tag()
                getPreferredBiometricModule(failed.biometricMethod.biometricType, request.provider,
                    enroll, skippedTags) as? SoftwareBiometricModule
            }
        }
    }

    private fun getPreferredBiometricModule(
        biometricType: BiometricType?,
        provider: BiometricProviderType,
        enroll: Boolean,
        excludedModuleTags: Set<Int> = emptySet()
    ): BiometricModule? {
        val modules = getAvailableBiometricModules(biometricType, provider)
        val candidates = buildList {
            for (module in modules) {
                if (module.tag() in excludedModuleTags || isUnavailablePlatformFace(module)) continue
                val state = module.getModuleState()
                if (!state.managerAccessible || !state.hardwarePresent || state.permanentlyLocked) continue
                add(module to state)
                // Already sorted by priority. No later provider can displace a ready match.
                if (enroll || (state.enrolled && !state.lockedOut)) break
            }
        }
        return selectPreferredBiometricModule(candidates, enroll)?.takeUnless { selected ->
            selected is SoftwareBiometricModule &&
                    shouldSuppressSoftwareFaceFallback(biometricType, provider, selected.priority, ::systemFaceEnrollment)
        }
    }

    // An excluded or temporarily unavailable OEM module can still have an enrolled face.
    private fun legacyFaceStates() =
        getAvailableBiometricModules(BiometricType.BIOMETRIC_FACE, BiometricProviderType.HARDWARE)
            .asSequence()
            .filterNot(::isUnavailablePlatformFace)
            .map { it.getModuleState() }
            .filter { it.hardwarePresent }

    private fun isUnavailablePlatformFace(module: BiometricModule): Boolean =
        module.tag() == BiometricMethod.FACE_ANDROIDAPI.id &&
                platformFaceSupport() == PlatformFaceSupport.UNSUPPORTED

    internal fun platformFaceSupport(): PlatformFaceSupport =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            HardwareAccessImpl.getInstance(platformFaceRequest).readPlatformFaceSupport()
        } else PlatformFaceSupport.UNKNOWN

    internal fun hasEnrolledLegacyFace(): Boolean = legacyFaceStates().any { it.enrolled }

    internal fun systemFaceEnrollment(): SystemFaceEnrollment {
        var hasLegacyHardware = false
        for (state in legacyFaceStates()) {
            if (state.enrolled) return SystemFaceEnrollment.ENROLLED
            hasLegacyHardware = true
        }
        val platform = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HardwareAccessImpl.getInstance(platformFaceRequest).readPlatformFaceEnrollment()
        } else SystemFaceEnrollment.NOT_ENROLLED
        return resolveSystemFaceEnrollment(platform, hasLegacyHardware, ::hasBiometricSystemFeature)
    }

    private fun providerMatches(
        module: BiometricModule,
        provider: BiometricProviderType
    ): Boolean {
        return when (provider) {
            BiometricProviderType.HARDWARE -> module !is SoftwareBiometricModule
            BiometricProviderType.SOFTWARE -> module is SoftwareBiometricModule
            BiometricProviderType.COMBINED -> true
        }
    }

    private fun isSelectedRuntime(module: BiometricModule): Boolean =
        (module as? SoftwareBiometricModule)?.runtime?.isSelected != false

    private fun selectedModules(): List<BiometricModule> = synchronized(moduleHashMap) {
        moduleHashMap.values.filter(::isSelectedRuntime)
    }
}

/** Polls one direct Legacy request within its original initialization deadline. */
internal fun waitForLegacyInitialization(
    deadline: Long,
    now: () -> Long,
    isInitializing: () -> Boolean,
    schedule: (Long, () -> Unit) -> Unit,
    isActive: () -> Boolean,
    onReady: () -> Unit,
    onTimeout: () -> Unit
) {
    fun poll() {
        if (!isActive()) return
        if (!isInitializing()) {
            onReady()
            return
        }
        val remaining = deadline - now()
        if (remaining <= 0) onTimeout()
        else schedule(minOf(INIT_AUTH_RETRY_DELAY_MS, remaining), ::poll)
    }
    poll()
}

internal fun selectPreferredBiometricModule(
    modules: List<Pair<BiometricModule, BiometricModuleState>>,
    enroll: Boolean
): BiometricModule? {
    if (enroll) return (modules.firstOrNull { (module, _) ->
        module.priority > BiometricModule.PRIORITY_SYSTEM_HARDWARE
    } ?: modules.firstOrNull())?.first
    return (modules.firstOrNull { (_, state) -> state.enrolled && !state.lockedOut }
        ?: modules.firstOrNull { (_, state) -> state.enrolled }
        ?: modules.firstOrNull())?.first
}

internal fun resolveSystemFaceEnrollment(
    platform: SystemFaceEnrollment,
    hasLegacyHardware: Boolean,
    hasSystemFeature: (String) -> Boolean
): SystemFaceEnrollment {
    if (!platform.allowsSoftwareFallback) return platform
    // The OEM feature is available even when the face manager cannot be queried.
    val legacyFaceAbsent = !hasLegacyHardware &&
            runCatching { hasSystemFeature(FEATURE_SAMSUNG_FACE) }.getOrNull() == false
    return if (legacyFaceAbsent) platform else SystemFaceEnrollment.UNKNOWN
}

internal fun shouldSuppressSoftwareFaceFallback(
    type: BiometricType?,
    provider: BiometricProviderType,
    priority: Int,
    systemFaceEnrollment: () -> SystemFaceEnrollment
): Boolean = type == BiometricType.BIOMETRIC_FACE &&
    provider == BiometricProviderType.COMBINED &&
    priority <= BiometricModule.PRIORITY_SYSTEM_HARDWARE &&
    !systemFaceEnrollment().allowsSoftwareFallback
