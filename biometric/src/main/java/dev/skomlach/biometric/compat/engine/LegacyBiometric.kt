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
import android.view.SurfaceView
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.normalizeBiometricErrorDescription
import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptRegistry
import dev.skomlach.biometric.compat.custom.isConfirmedEmpty
import dev.skomlach.biometric.compat.engine.core.Core
import dev.skomlach.biometric.compat.engine.core.interfaces.StatusAuthenticationListener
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

object LegacyBiometric {
    private const val INIT_AUTH_RETRY_DELAY_MS = 50L
    private const val INIT_AUTH_TIMEOUT_MS = 5000L
    private const val SOFTWARE_PREPARATION_TIMEOUT_MS = 5_000L
    private val moduleHashMap =
        Collections.synchronizedMap(HashMap<BiometricModuleKey, BiometricModule>())
    private val customModuleHashMap =
        Collections.synchronizedMap(HashMap<BiometricModuleKey, AbstractSoftwareBiometricManager>())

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

    @Synchronized
    internal fun resetSoftwarePermanentLockOutForDevice(onlyIfDiscovered: Boolean): Boolean =
        SoftwareBiometricPromptRegistry.maintain(AndroidContext.appContext, onlyIfDiscovered) {
            it.resetPermanentLockOutDurably()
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

    @Synchronized
    fun unregisterAllNonHardwareBiometrics() {
        SoftwareBiometricPromptRegistry.maintain(AndroidContext.appContext, onlyIfDiscovered = false) {
            it.remove(null)
        }
    }

    @Synchronized
    fun unloadSoftwareModules() {
        if (customLoading) return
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
    @Synchronized
    fun loadSoftwareModules() {
        if (customLoading || customModuleHashMap.isNotEmpty()) return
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

        val ts = System.currentTimeMillis()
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
        e("BiometricAuthentication.init() - done; ts=${System.currentTimeMillis() - ts} ms")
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
        selectedModules().forEach { module ->
            (module as? AbstractBiometricModule)?.updateBiometricEnrollChanged()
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
        bundle, provider, excludedModuleTags, allowCryptoFallback, null)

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
        dispatchMain: (Runnable) -> Unit = ExecutorHelper::post,
        isActive: () -> Boolean
    ) {
        val generation = selectionGeneration.get()
        val enroll = bundle?.getBoolean(BundleBuilder.ENROLL, false) == true
        readOwnedAuthStatus(dispatchBackground, dispatchMain,
            { generation == selectionGeneration.get() && isActive() }, {
                selectAuthenticationModules(requestedMethods, provider, enroll, excludedModuleTags)
            }
        ) { selected ->
            selected.onSuccess { modules ->
                authenticateInternal(biometricCryptographyPurpose, targetView, requestedMethods, listener,
                    bundle, provider, excludedModuleTags, allowCryptoFallback, owner, modules)
            }.onFailure {
                e(it)
                listener.onFailure(AuthenticationResult(requestedMethods.firstOrNull(),
                    reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE))
            }
        }
    }

    private fun selectAuthenticationModules(
        requestedMethods: List<BiometricType?>,
        provider: BiometricProviderType,
        enroll: Boolean,
        excludedModuleTags: Set<Int>
    ): List<Pair<BiometricType, BiometricModule>> = requestedMethods.filterNotNull().mapNotNull { type ->
        getPreferredBiometricModule(type, provider, enroll, excludedModuleTags)?.let { type to it }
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
        selected: List<Pair<BiometricType, BiometricModule>>? = null
    ) {
        val joining = owner != null && joinedSession.owns(owner)
        if ((!joining && (authInProgress.get() || joinedSession.isOccupied())) || requestedMethods.isEmpty()) {
            e("BiometricAuthentication not started, wrong state")
            return
        }

        if (initInProgress.get()) {
            if (owner != null) {
                // Session callers run after module preflight. Never replay their work as an
                // unowned request via the legacy initialization retry queue.
                listener.onFailure(AuthenticationResult(requestedMethods.firstOrNull(),
                    reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE))
                return
            }
            val viewRef = WeakReference(targetView)
            val methodsRef = requestedMethods.filterNotNull()
            retryAuthenticationAfterInit(
                biometricCryptographyPurpose,
                viewRef,
                methodsRef,
                listener,
                bundle,
                provider,
                excludedModuleTags,
                allowCryptoFallback,
                System.currentTimeMillis()
            )
            return
        }


        val activeModules = HashMap<Int, BiometricType>()
        var selectedAnyModule = false
        if (!joining) Core.cleanModules()
        if (owner != null && !joinedSession.claim(owner)) return

        val isEnroll = bundle?.getBoolean(BundleBuilder.ENROLL, false) == true
        (selected ?: selectAuthenticationModules(requestedMethods, provider, isEnroll, excludedModuleTags))
            .forEach { (type, module) ->
                if ((module as? SoftwareBiometricModule)?.runtime?.isRetired == true) return@forEach
                selectedAnyModule = true
                if (owner != null && !joinedSession.add(owner, module.tag())) return@forEach
                Core.registerSelectedModule(module)
                if (module is FacelockOldModule) module.setCallerView(targetView)
                if (module is SoterFaceUnlockModule) module.bundle = bundle
                if (module is SoterFingerprintUnlockModule) module.bundle = bundle
                if (module is SoftwareBiometricModule) module.bundle = bundle
                activeModules[module.tag()] = type
        }
        d("BiometricAuthentication.authenticate $activeModules")
        if (activeModules.isEmpty()) {
            if (selectedAnyModule && joining) return
            listener.onFailure(
                AuthenticationResult(
                    requestedMethods.firstOrNull(),
                    reason = AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
                )
            )
            return
        }

        authInProgress.set(true)
        val listenerRef = SoftReference(listener)
        val cryptoFailures = Collections.synchronizedSet(HashSet<Int>())

        Core.authenticateSelected(biometricCryptographyPurpose, object : StatusAuthenticationListener {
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
            ) {
                if (owner != null && !joinedSession.owns(owner)) return
                if (reason == AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR ||
                    (reason == AuthenticationFailureReason.CRYPTO_ERROR &&
                        cryptoFailures.add(tag) && cryptoFailures.size == activeModules.size)
                ) {
                    authInProgress.set(false)
                }
                listenerRef.get()?.onFailure(
                    AuthenticationResult(
                        activeModules[tag],
                        reason = reason,
                        description = normalizeBiometricErrorDescription(desc)
                    )
                )
            }

            override fun onCanceled(
                tag: Int,
                reason: AuthenticationFailureReason?,
                desc: CharSequence?
            ) {
                if (owner != null && !joinedSession.owns(owner)) return
                authInProgress.set(false)
                listenerRef.get()?.onCanceled(
                    AuthenticationResult(
                        activeModules[tag],
                        reason = reason,
                        description = desc
                    )
                )
            }
        }, allowCryptoFallback = allowCryptoFallback, moduleTags = activeModules.keys,
            isActive = { owner == null || joinedSession.owns(owner) })
    }

    private fun retryAuthenticationAfterInit(
        biometricCryptographyPurpose: BiometricCryptographyPurpose?,
        viewRef: WeakReference<SurfaceView?>,
        requestedMethods: List<BiometricType>,
        listener: LegacyBiometricAuthenticationListener,
        bundle: Bundle?,
        provider: BiometricProviderType,
        excludedModuleTags: Set<Int>,
        allowCryptoFallback: Boolean,
        startTime: Long
    ) {
        if (initInProgress.get() && System.currentTimeMillis() - startTime < INIT_AUTH_TIMEOUT_MS) {
            pendingAuthStart.schedule(INIT_AUTH_RETRY_DELAY_MS) {
                retryAuthenticationAfterInit(
                    biometricCryptographyPurpose,
                    viewRef,
                    requestedMethods,
                    listener,
                    bundle,
                    provider,
                    excludedModuleTags,
                    allowCryptoFallback,
                    startTime
                )
            }
            return
        }
        pendingAuthStart.schedule(0) {
            authenticate(
                biometricCryptographyPurpose,
                viewRef.get(),
                requestedMethods,
                listener,
                bundle,
                provider,
                excludedModuleTags,
                allowCryptoFallback
            )
        }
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
                    compareBy<Map.Entry<BiometricModuleKey, BiometricModule>> {
                        -it.value.priority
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
        val preparation = cancellationSignal?.let { signal ->
            OwnedSoftwarePreparation(
                callback, isActive, SOFTWARE_PREPARATION_TIMEOUT_MS, onUserActionDeferred == null,
                ExecutorHelper::postDelayed, ExecutorHelper::removeCallbacks
            ).also {
                signal.setOnCancelListener(it::cancel)
                it.start()
            }
        }
        val isPreparing = preparation?.let { it::isActive } ?: isActive
        val completion = preparation ?: callback
        readOwnedAuthStatus(ExecutorHelper::startOnBackground, ExecutorHelper::post, isPreparing, {
            selectAuthenticationModules(types.toList(), request.provider, enroll, excludedModuleTags)
                .map { it.second }.filterIsInstance<SoftwareBiometricModule>().distinct()
        }) { prepared ->
            val modules = prepared.getOrElse {
                e(it)
                completion.onPreparationError(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, null)
                return@readOwnedAuthStatus
            }
            val skippedTags = excludedModuleTags.toMutableSet()
            prepareSoftwareSequence(modules, { module, completion ->
                val manager = module.manager
                when {
                    manager == null -> completion.onPrepared()
                    !enroll && manager.biometricType == BiometricType.BIOMETRIC_VOICE -> {
                        readOwnedAuthStatus(ExecutorHelper::startOnBackground, ExecutorHelper::post, isPreparing, {
                            manager.getEnrollmentSnapshot().isConfirmedEmpty()
                        }) { snapshot ->
                            if (snapshot.getOrDefault(false)) completion.onPrepared()
                            else manager.prepareForAuthentication(completion)
                        }
                    }
                    else -> manager.prepareForAuthentication(completion)
                }
            }, onModuleSkipped, completion, isPreparing,
                dispatchFallback = ExecutorHelper::startOnBackground,
                dispatchContinuation = ExecutorHelper::post,
                onProviderException = { e(it) },
                onProviderFinished = { preparation?.onProviderFinished() },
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
            .filterNot { excludedModuleTags.contains(it.tag()) }
            .map { it to it.getModuleState() }
            .filter { (_, state) -> state.managerAccessible && state.hardwarePresent && !state.permanentlyLocked }
        return selectPreferredBiometricModule(modules, enroll)?.takeUnless { selected ->
            selected is SoftwareBiometricModule &&
                    shouldSuppressSoftwareFaceFallback(biometricType, provider, selected.priority) {
                        hasEnrolledLegacyFace() || hasEnrolledPlatformFace()
                    }
        }
    }

    // An excluded or temporarily unavailable OEM module can still have an enrolled face.
    internal fun hasEnrolledLegacyFace(): Boolean =
        getAvailableBiometricModules(BiometricType.BIOMETRIC_FACE, BiometricProviderType.HARDWARE)
            .any { module -> module.getModuleState().let { it.hardwarePresent && it.enrolled } }

    internal fun hasEnrolledPlatformFace(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val request = BiometricAuthRequest.default()
            .withApi(BiometricApi.BIOMETRIC_API)
            .withType(BiometricType.BIOMETRIC_FACE)
            .withProvider(BiometricProviderType.HARDWARE)
        return HardwareAccessImpl.getInstance(request).authState.available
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

internal fun selectPreferredBiometricModule(
    modules: List<Pair<BiometricModule, BiometricModuleState>>,
    enroll: Boolean
): BiometricModule? {
    modules.firstOrNull { (module, _) ->
        module.priority > BiometricModule.PRIORITY_SYSTEM_HARDWARE
    }?.let { return it.first }

    return if (enroll) {
        modules.firstOrNull()
    } else {
        modules.firstOrNull { (_, state) -> state.enrolled } ?: modules.firstOrNull()
    }?.first
}

internal fun shouldSuppressSoftwareFaceFallback(
    type: BiometricType?,
    provider: BiometricProviderType,
    priority: Int,
    hasEnrolledSystemFace: () -> Boolean
): Boolean = type == BiometricType.BIOMETRIC_FACE &&
    provider == BiometricProviderType.COMBINED &&
    priority <= BiometricModule.PRIORITY_SYSTEM_HARDWARE &&
    hasEnrolledSystemFace()
