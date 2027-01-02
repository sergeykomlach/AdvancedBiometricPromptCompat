package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentId
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import dev.skomlach.common.network.TrustedTimeProvider
import android.util.Base64
import androidx.core.content.ContextCompat
import dev.skomlach.common.storage.editProtected
import dev.skomlach.common.storage.protectedKeys
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollmentVisibility
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareBiometricAssuranceLevel
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityProfile
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkScope
import dev.skomlach.biometric.zkfinger.R
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import dev.skomlach.common.translate.LocalizationHelper
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ZkFingerUnlockManager(
    private val context: Context
) : AbstractSoftwareBiometricManager() {

    override val priority: Int = PRIORITY_ABOVE_SYSTEM_HARDWARE
    override val securityProfile: SoftwareBiometricSecurityProfile =
        SoftwareBiometricSecurityProfile(
            biometricType = BiometricType.BIOMETRIC_FINGERPRINT,
            assurance = SoftwareBiometricAssuranceLevel.VENDOR_BACKED,
            requiresTrustedCapture = true,
            allowsCompatibilityCapture = false,
            supportsCryptoObject = false,
            maxCaptureDurationMs = 30_000L
        )
    override val trustedCaptureForAuthentication: Boolean = true

    companion object {
        const val IS_ENROLLMENT_KEY = "is_enrollment"
        const val ENROLLMENT_TAG_KEY = "enrollment_tag"

        private const val TAG = "ZkFingerUnlockManager"
        private const val STORAGE_NAME = "zkfinger_templates"
        private const val TEMPLATE_PREFIX = "template_"
        private const val IDENTIFY_BUFFER_SIZE = 256
        private const val USB_PERMISSION_POLL_INTERVAL_MS = 250L
        private const val USB_PERMISSION_TIMEOUT_MS = 30_000L

        @Volatile
        private var config: ZkFingerConfig = ZkFingerConfig()

        // ZKFingerService owns process-wide native state. All managers must open,
        // process and free it on the same worker, including cancellation cleanup.
        private val nativeHandler by lazy {
            Handler(HandlerThread("ZkFingerBackground").apply { start() }.looper)
        }

        private val activeSessionLock = Any()
        private val operationOwner = ZkFingerOperationOwner()
        private val templateOperations = SoftwareBiometricWorkScope(nonBlockingCancellation = true)

        @Volatile
        private var currentActiveManager: WeakReference<ZkFingerUnlockManager>? = null

        fun setZkFingerConfig(zkFingerConfig: ZkFingerConfig) {
            require(zkFingerConfig.enrollmentScanCount >= 1) {
                "enrollmentScanCount should be at least 1"
            }
            require(zkFingerConfig.productIds.isNotEmpty()) {
                "productIds should not be empty"
            }
            config = zkFingerConfig
        }

        private fun requestActiveSession(newManager: ZkFingerUnlockManager) {
            synchronized(activeSessionLock) {
                val previous = currentActiveManager?.get()
                if (previous != null) {
                    previous.cancelInternal()
                }
                currentActiveManager = WeakReference(newManager)
            }
        }

        private fun releaseSession(manager: ZkFingerUnlockManager) {
            synchronized(activeSessionLock) {
                if (currentActiveManager?.get() == manager) {
                    currentActiveManager = null
                }
            }
        }
    }

    private val effectiveConfig: ZkFingerConfig
        get() = sessionConfig ?: config

    private val prefs by lazy {
        getProtectedPreferences(STORAGE_NAME)
    }

    @Volatile
    private var sessionConfig: ZkFingerConfig? = null
    @Volatile
    private var captureSession = newCaptureSession()
    private data class UsbPermissionRequest(
        val intent: PendingIntent,
        val receiver: BroadcastReceiver,
        val poll: Runnable,
        val onCanceled: (() -> Unit)?
    )

    // Accessed only on the process-wide native worker.
    private var pendingUsbPermission: UsbPermissionRequest? = null

    private fun newCaptureSession() = ZkFingerCaptureSession { action ->
        nativeHandler.post { action() }
    }
    private var callbackHandler: Handler = Handler(Looper.getMainLooper())
    private var authCallback: AuthenticationCallback? = null
    @Volatile
    private var fingerprintSensor: ZkFingerSdkBridge.Sensor? = null
    private var isEnrolling = false
    private var enrollmentTag = ""
    private var enrollmentSamples = mutableListOf<ByteArray>()
    // Set only on the native worker after this session has successfully loaded its templates.
    private var loadedTemplateIds: Set<String> = emptySet()
    private val isSessionActive = AtomicBoolean(false)
    private val isOpening = AtomicBoolean(false)

    private val lockoutPolicy: LockoutPolicy
        get() = LockoutPolicy(
            maxFailedAttemptsBeforeLockout = effectiveConfig.maxFailedAttemptsBeforeLockout,
            maxTemporaryLockoutsBeforePermanent = effectiveConfig.maxTemporaryLockoutsBeforePermanent,
            lockoutDurationMs = effectiveConfig.lockoutDurationMs
        )

    override fun getTimeoutMessage(): CharSequence {
        return localized(R.string.biometriccompat_zkfinger_help_timeout)
    }

    override fun resetLockOut() {
        resetTemporaryLockoutState(prefs)
    }

    override fun resetPermanentLockOut() {
        resetPermanentLockoutState(prefs)
    }

    override fun getPermissions(): List<String> = emptyList()

    override fun prepareForAuthentication(
        callback: PreparationCallback
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        val delivery = object : PreparationCallback() {
            override fun onAwaitingUserAction(timeoutMillis: Long, cancel: Runnable): Boolean =
                callback.onAwaitingUserAction(timeoutMillis, cancel)

            override fun onPrepared() {
                mainHandler.post { callback.onPrepared() }
            }

            override fun onPreparationError(errMsgId: Int, errString: CharSequence?) {
                mainHandler.post { callback.onPreparationError(errMsgId, errString) }
            }

            override fun onPreparationCanceled() {
                mainHandler.post { callback.onPreparationCanceled() }
            }
        }
        nativeHandler.post { prepareOnWorker(delivery) }
    }

    private fun prepareOnWorker(callback: PreparationCallback) {
        try {
            if (sdkOrNull()?.hasNativeRuntime() != true) {
                callback.onPreparationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
                )
                return
            }
            val device = findSupportedDevice()
            if (device == null) {
                callback.onPreparationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                    localized(R.string.biometriccompat_zkfinger_help_sensor_not_found)
                )
                return
            }

            if (hasUsbPermission(device)) {
                callback.onPrepared()
                return
            }

            requestUsbPermission(
                device,
                onGranted = {
                    callback.onPrepared()
                },
                onDenied = {
                    callback.onPreparationError(
                        CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                        localized(R.string.biometriccompat_zkfinger_help_usb_permission_denied)
                    )
                },
                onDetached = {
                    callback.onPreparationError(
                        CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                        localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
                    )
                },
                onCanceled = callback::onPreparationCanceled,
                preparation = callback
            )
        } catch (e: Throwable) {
            LogCat.logException(e)
            callback.onPreparationError(
                CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
            )
        }
    }

    override val biometricType: BiometricType = BiometricType.BIOMETRIC_FINGERPRINT
    override val supportsStagedEnrollment: Boolean = true

    override fun isHardwareDetected(): Boolean = findSupportedDevice() != null && sdkOrNull()?.hasNativeRuntime() == true

    override fun hasEnrolledBiometric(): Boolean = getEnrolls().isNotEmpty()

    override fun getEnrollmentSnapshot(): SoftwareBiometricEnrollment =
        SoftwareBiometricEnrollment.read { getEnrolls() }

    override fun getManagers(): Set<Any> = setOfNotNull(fingerprintSensor)

    fun removeExact(id: String) = remove(SoftwareEnrollmentId.removal(id, ZK_ENROLLMENT_TAG_MAX_LENGTH))
    fun removeAll() = remove(null)

    override fun remove(extra: Bundle?) {
        val tag = extra?.getString(ENROLLMENT_TAG_KEY)
        if (extra != null && !SoftwareEnrollmentId.valid(tag, ZK_ENROLLMENT_TAG_MAX_LENGTH)) return
        operationOwner.revoke {
            templateOperations.revoke {
                if (tag == null) {
                    val ids = storedTemplateIds()
                    prefs.editProtected { ids.forEach { remove(TEMPLATE_PREFIX + it) } }
                    nativeHandler.post { runCatching { sdkOrNull()?.clear() } }
                } else {
                    removeTemplate(tag)
                    nativeHandler.post { runCatching { sdkOrNull()?.delete(tag) } }
                }
            }
        }
    }

    override fun getEnrollBundle(name: String?): Bundle {
        return Bundle().apply {
            putBoolean(IS_ENROLLMENT_KEY, true)
            putString(ENROLLMENT_TAG_KEY, SoftwareEnrollmentId.forEnrollment(name, ZK_ENROLLMENT_TAG_MAX_LENGTH))
        }
    }

    private fun storedTemplateIds(): List<String> =
        prefs.protectedKeys()
            .filter { it.startsWith(TEMPLATE_PREFIX) }
            .map { it.removePrefix(TEMPLATE_PREFIX) }

    override fun getEnrolls(): Collection<String> = SoftwareBiometricEnrollmentVisibility.visiblePreferenceIds(
        storedTemplateIds(), STORAGE_NAME, templateOperations.lock, prefs, TEMPLATE_PREFIX
    ).sorted()

    override fun authenticate(
        crypto: CryptoObject?,
        flags: Int,
        cancel: CancellationSignal?,
        callback: AuthenticationCallback?,
        handler: Handler?,
        extra: Bundle?
    ) {
        val extras = extra?.let(::Bundle)
        val resultHandler = handler ?: Handler(Looper.getMainLooper())
        // Own the request before posting it. A remove must also revoke a queued start,
        // and a different manager must not keep using the process-wide template cache.
        val session = operationOwner.tryStart {
            ZkFingerCaptureSession(operation = templateOperations.newSession(), onInvalidated = { retired ->
                resultHandler.post { callback?.onAuthenticationCancelled() }
                nativeHandler.post {
                    if (captureSession === retired) stopAuthentication()
                    operationOwner.release(retired)
                }
            }) { action -> nativeHandler.post { action() } }
        } ?: run {
            resultHandler.post {
                if (cancel?.isCanceled != true) {
                    callback?.onAuthenticationError(
                        CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                        context.getString(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
                    )
                }
            }
            return
        }
        cancel?.setOnCancelListener { session.invalidate() }
        nativeHandler.post {
            if (!session.isActive) return@post
            try {
                authenticateOnWorker(session, callback, resultHandler, extras)
            } catch (error: Exception) {
                failStartup(session, callback, resultHandler, error)
            } catch (error: LinkageError) {
                failStartup(session, callback, resultHandler, error)
            }
        }
    }

    private fun failStartup(
        session: ZkFingerCaptureSession,
        callback: AuthenticationCallback?,
        resultHandler: Handler,
        error: Throwable
    ) {
        LogCat.logException(error)
        val message = localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
        session.postCallback({ action -> resultHandler.post { action() } }, terminal = true) {
            operationOwner.release(session)
            callback?.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, message)
        }
        if (captureSession === session) {
            stopAuthentication()
            authCallback = null
            sessionConfig = null
            releaseSession(this)
        } else {
            session.stopCapture()
        }
    }

    private fun authenticateOnWorker(
        session: ZkFingerCaptureSession,
        callback: AuthenticationCallback?,
        handler: Handler?,
        extra: Bundle?
    ) {
        requestActiveSession(this)
        clearPendingUsbPermission()
        captureSession.invalidate()
        captureSession = session
        sessionConfig = config
        callbackHandler = handler ?: Handler(Looper.getMainLooper())
        authCallback = callback
        val lockoutError = checkLockoutState()
        if (lockoutError != null) {
            onAuthenticationError(lockoutError, lockoutMessage(lockoutError))
            authCallback = null
            sessionConfig = null
            releaseSession(this)
            return
        }

        isEnrolling = extra?.getBoolean(IS_ENROLLMENT_KEY, false) ?: false
        enrollmentTag = SoftwareEnrollmentId.forEnrollment(extra?.getString(ENROLLMENT_TAG_KEY), ZK_ENROLLMENT_TAG_MAX_LENGTH)
        enrollmentSamples.clear()

        if (!isHardwareDetected()) {
            onAuthenticationError(
                CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                localized(R.string.biometriccompat_zkfinger_help_sensor_not_found)
            )
            authCallback = null
            sessionConfig = null
            releaseSession(this)
            return
        }

        if (!isEnrolling && !hasEnrolledBiometric()) {
            onAuthenticationError(
                CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC,
                localized(R.string.biometriccompat_zkfinger_help_not_registered)
            )
            authCallback = null
            sessionConfig = null
            releaseSession(this)
            return
        }

        isSessionActive.set(true)
        session.post { openWhenUsbPermissionReady() }
    }

    private fun openWhenUsbPermissionReady() {
        if (!isSessionActive.get() || !isOpening.compareAndSet(false, true)) return
        try {
            val device = findSupportedDevice()
            if (device == null) {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                    localized(R.string.biometriccompat_zkfinger_help_sensor_not_found)
                )
                stopAuthentication()
                return
            }

            if (hasUsbPermission(device)) {
                openDevice(device)
                return
            }

            requestUsbPermission(
                device,
                onGranted = captureSession.bind<UsbDevice>(::openDevice),
                onDenied = captureSession.bind {
                    onAuthenticationError(
                        CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                        localized(R.string.biometriccompat_zkfinger_help_usb_permission_denied)
                    )
                    stopAuthentication()
                },
                onDetached = captureSession.bind {
                    onAuthenticationError(
                        CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                        localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
                    )
                    stopAuthentication()
                }
            )
        } catch (e: Throwable) {
            LogCat.logException(e)
            onAuthenticationError(
                CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
            )
            stopAuthentication()
        } finally {
            isOpening.set(false)
        }
    }

    private fun requestUsbPermission(
        targetDevice: UsbDevice,
        onGranted: (UsbDevice) -> Unit,
        onDenied: () -> Unit,
        onDetached: () -> Unit,
        onCanceled: (() -> Unit)? = null,
        preparation: PreparationCallback? = null
    ) {
        val manager = usbManager() ?: run {
            onDetached()
            return
        }
        val preparationCanceled = AtomicBoolean(false)
        val action = resolveZkPermissionAction(context.packageName, UUID.randomUUID())
        // UsbManager fills EXTRA_DEVICE and EXTRA_PERMISSION_GRANTED at delivery.
        val flags = PendingIntent.FLAG_ONE_SHOT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val permissionIntent = PendingIntent.getBroadcast(
            context, 0, Intent(action).setPackage(context.packageName), flags
        )
        val deadline = TrustedTimeProvider.deadline(USB_PERMISSION_TIMEOUT_MS)
        fun complete(result: () -> Unit) {
            clearPendingUsbPermission(notifyCancellation = false)
            if (!preparationCanceled.get()) result()
        }
        fun completeIfReady(denyIfMissingPermission: Boolean): Boolean {
            val state = try {
                manager.currentAttachment(targetDevice)?.let { it to manager.hasPermission(it) }
            } catch (error: RuntimeException) {
                LogCat.logException(error)
                null
            }
            val result: () -> Unit = when {
                state == null -> onDetached
                deadline.remainingMillis() == 0L -> onDenied
                state.second -> ({ onGranted(state.first) })
                denyIfMissingPermission -> onDenied
                else -> return false
            }
            complete(result)
            return true
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (pendingUsbPermission?.receiver !== this || preparationCanceled.get()) return
                if (intent.action != action && intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
                val device = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    }
                } catch (_: RuntimeException) {
                    return
                }
                if (device?.matchesAttachment(targetDevice) != true) return
                if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                    complete(onDetached)
                    return
                }
                completeIfReady(!intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        val poll = object : Runnable {
            override fun run() {
                if (pendingUsbPermission?.poll !== this || preparationCanceled.get()) return
                if (!completeIfReady(denyIfMissingPermission = false)) {
                    nativeHandler.postDelayed(this, USB_PERMISSION_POLL_INTERVAL_MS)
                }
            }
        }
        val request = UsbPermissionRequest(permissionIntent, receiver, poll, onCanceled)
        if (preparation != null) {
            val cancel = Runnable {
                preparationCanceled.set(true)
                nativeHandler.post {
                    if (pendingUsbPermission === request) clearPendingUsbPermission(notifyCancellation = false)
                }
            }
            if (!preparation.onAwaitingUserAction(USB_PERMISSION_TIMEOUT_MS, cancel)) {
                permissionIntent.cancel()
                preparation.onPreparationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, null)
                return
            }
            if (preparationCanceled.get()) {
                permissionIntent.cancel()
                return
            }
        }
        clearPendingUsbPermission()
        pendingUsbPermission = request
        try {
            val filter = IntentFilter(action).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
            ContextCompat.registerReceiver(
                context, receiver, filter, null, nativeHandler, ContextCompat.RECEIVER_NOT_EXPORTED
            )
            // Policy or attachment may have changed while the preparation UI was being admitted.
            if (completeIfReady(denyIfMissingPermission = false)) return
            if (preparationCanceled.get() || (preparation == null && !captureSession.isActive)) {
                clearPendingUsbPermission(notifyCancellation = false)
                return
            }
            manager.requestPermission(targetDevice, permissionIntent)
            nativeHandler.postDelayed(poll, USB_PERMISSION_POLL_INTERVAL_MS)
        } catch (error: Exception) {
            clearPendingUsbPermission(notifyCancellation = false)
            throw error
        }
    }

    private fun UsbManager.currentAttachment(target: UsbDevice): UsbDevice? =
        availableDevices()[target.deviceName]?.takeIf { it.matchesAttachment(target) }

    private fun UsbDevice.matchesAttachment(target: UsbDevice): Boolean =
        deviceName == target.deviceName && vendorId == target.vendorId && productId == target.productId

    private fun openDevice(device: UsbDevice) {
        val session = captureSession
        if (!isSessionActive.get() || !session.isActive) return
        try {
            val manager = checkNotNull(usbManager()) { "USB service unavailable" }
            val current = checkNotNull(manager.currentAttachment(device)) { "USB attachment unavailable" }
            if (!manager.hasPermission(current)) {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                    localized(R.string.biometriccompat_zkfinger_help_usb_permission_denied)
                )
                stopAuthentication()
                return
            }
            val sdk = requireSdk()
            loadedTemplateIds = loadTemplatesIntoEngine(sdk)
            // The SDK may spend time loading templates or opening the reader. Revalidate
            // the same attachment before using it and before consuming queued samples.
            fun stillAccessible(): Boolean {
                if (!session.isActive || !isSessionActive.get()) return false
                val accessible = try {
                    manager.currentAttachment(current)?.let(manager::hasPermission) == true
                } catch (_: RuntimeException) {
                    false
                }
                if (accessible) return session.isActive
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
                )
                stopAuthentication()
                return false
            }
            if (!stillAccessible()) return
            val sensor = sdk.createSensor(context, current)
            fingerprintSensor = sensor
            sdk.setCaptureListener(
                sensor = sensor,
                onExtracted = session.bindTemplate(onInvalid = {
                    if (stillAccessible()) rejectTemplate()
                }) { template ->
                    if (stillAccessible()) processTemplate(template)
                },
                onExtractError = session.bind<Int> { errorCode ->
                    if (!stillAccessible()) return@bind
                    LogCat.logError(TAG, "extractError=$errorCode")
                    onAuthenticationFailed()
                }
            )
            sdk.setExceptionListener(sensor, session.bind {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
                )
                stopAuthentication()
            })
            sdk.open(sensor, current)
            if (!stillAccessible()) return
            sdk.startCapture(sensor)
            postHelp(initialScanMessage())
        } catch (e: Throwable) {
            LogCat.logException(e)
            onAuthenticationError(
                CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
            )
            stopAuthentication()
        }
    }

    private fun processTemplate(template: ByteArray) {
        if (!isSessionActive.get() || !captureSession.isActive) return
        try {
            if (isEnrolling) {
                processEnrollmentTemplate(template)
            } else {
                processAuthenticationTemplate(template)
            }
        } catch (error: ProtectedStorageUnavailableException) {
            LogCat.logException(error)
            onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable))
            stopAuthentication()
        } catch (e: Throwable) {
            LogCat.logException(e)
            rejectTemplate()
        }
    }

    private fun rejectTemplate() {
        onAuthenticationError(
            CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
            localized(R.string.biometriccompat_zkfinger_help_template_error)
        )
        stopAuthentication()
    }

    private fun processEnrollmentTemplate(template: ByteArray) {
        val duplicate = identify(template)
        if (duplicate != null && duplicate.first != enrollmentTag) {
            onAuthenticationError(
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_zkfinger_help_already_registered)
            )
            stopAuthentication()
            return
        }

        val previous = enrollmentSamples.lastOrNull()
        if (previous != null && requireSdk().verify(previous, template) <= 0) {
            enrollmentSamples.clear()
            onAuthenticationError(
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_zkfinger_help_same_finger_required)
            )
            stopAuthentication()
            return
        }

        enrollmentSamples += template // The session already copied and bounded the vendor buffer.
        if (enrollmentSamples.size < effectiveConfig.enrollmentScanCount) {
            postHelp(
                localized(
                    R.string.biometriccompat_zkfinger_help_enroll_progress,
                    enrollmentSamples.size,
                    effectiveConfig.enrollmentScanCount
                )
            )
            return
        }

        postHelp(localized(R.string.biometriccompat_zkfinger_help_enroll_finalizing))
        val merged = if (enrollmentSamples.size >= 3) {
            val output = ByteArray(ZkTemplate.CAPACITY)
            val result = requireSdk().merge(enrollmentSamples[0], enrollmentSamples[1], enrollmentSamples[2], output)
            if (!ZkTemplate.validSize(result)) return rejectTemplate()
            // The vendor JNI signature alone does not establish a payload length. Preserve
            // the complete SDK output buffer, as required for previously enrolled records.
            output
        } else enrollmentSamples.first()

        if (requireSdk().save(merged, enrollmentTag) != 0) return rejectTemplate()

        captureSession.commit {
            saveTemplate(enrollmentTag, merged)
            resetPermanentLockOut()
        } ?: return
        onAuthenticationSucceeded()
        stopAuthentication()
    }

    private fun processAuthenticationTemplate(template: ByteArray) {
        val match = identify(template)
        if (match != null) {
            captureSession.commit { resetPermanentLockOut() } ?: return
            onAuthenticationSucceeded()
            stopAuthentication()
            return
        }

        val outcome = captureSession.commit {
            handleFailedAttempt()
            // Reading an expired lockout may also persist a reset.
            checkLockoutState() to Unit
        } ?: return
        val lockoutError = outcome.first
        if (lockoutError != null) {
            onAuthenticationError(lockoutError, lockoutMessage(lockoutError))
            stopAuthentication()
        } else {
            onAuthenticationFailed()
        }
    }

    private fun identify(template: ByteArray): Pair<String, Int>? {
        val buffer = ByteArray(IDENTIFY_BUFFER_SIZE)
        val score = requireSdk().identify(template, buffer, effectiveConfig.matchThreshold, 1)
        if (score <= 0) return null
        val payload = String(buffer, UTF_8).substringBefore('\u0000').trim()
        val parts = payload.split('\t')
        val id = parts.firstOrNull()?.trim().orEmpty()
        val parsedScore = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: score
        check(id in loadedTemplateIds) { "ZKFinger returned a template outside the current session" }
        return id to parsedScore
    }

    private fun loadTemplatesIntoEngine(sdk: ZkFingerSdkBridge): Set<String> {
        check(sdk.init() == 0) { "ZKFinger template engine did not initialize" }
        check(sdk.clear() == 0) { "ZKFinger template engine could not clear its cache" }
        return getEnrolls().mapTo(HashSet()) { id ->
            val encoded = checkNotNull(prefs.getString(TEMPLATE_PREFIX + id, null))
            val template = ZkTemplate.decode(encoded) { Base64.decode(it, Base64.NO_WRAP) }
            check(SoftwareEnrollmentId.valid(id, ZK_ENROLLMENT_TAG_MAX_LENGTH) && sdk.save(template, id) == 0) {
                "ZKFinger could not load a stored template"
            }
            id
        }
    }

    private fun saveTemplate(id: String, template: ByteArray) {
        prefs.editProtected {
            putString(
                TEMPLATE_PREFIX + id,
                Base64.encodeToString(ZkTemplate.checked(template), Base64.NO_WRAP)
            )
        }
    }

    private fun removeTemplate(id: String) {
        prefs.editProtected {
            remove(TEMPLATE_PREFIX + id)
        }
    }

    private fun checkLockoutState(): Int? {
        return readConnectedZkLockout(findSupportedDevice() != null) { getStoredLockoutError(prefs, lockoutPolicy) }
    }

    override fun getLockoutError(): Int? = checkLockoutState()

    private fun handleFailedAttempt() {
        recordFailedAttempt(prefs, lockoutPolicy)
    }

    private fun lockoutMessage(error: Int): String {
        if (error == CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE) {
            return localized(R.string.biometriccompat_zkfinger_help_sensor_unavailable)
        }
        return localized(zkFingerLockoutOutcomeForError(error).messageResId)
    }

    private fun cancelInternal() {
        captureSession.invalidate()
        stopAuthentication()
    }

    private fun stopAuthentication() {
        captureSession.stopCapture()
        clearPendingUsbPermission()
        if (!isSessionActive.compareAndSet(true, false)) return
        val sensor = fingerprintSensor
        fingerprintSensor = null
        val sdk = sdkOrNull()
        try {
            if (sensor != null && sdk != null) {
                sdk.stopCapture(sensor)
            }
        } catch (e: Throwable) {
            LogCat.logException(e)
        }
        try {
            if (sensor != null && sdk != null) {
                sdk.close(sensor)
            }
        } catch (e: Throwable) {
            LogCat.logException(e)
        }
        try {
            if (sensor != null && sdk != null) {
                sdk.destroy(sensor)
            }
        } catch (e: Throwable) {
            LogCat.logException(e)
        }
        runCatching { sdk?.free()?.let { check(it == 0) { "ZKFinger template engine cleanup failed" } } }
            .onFailure { LogCat.logException(it) }
        loadedTemplateIds = emptySet()
        authCallback = null
        enrollmentSamples.clear()
        isEnrolling = false
        releaseSession(this)
        sessionConfig = null
    }

    private fun findSupportedDevice(): UsbDevice? {
        val usbManager = usbManager() ?: return null
        val currentConfig = effectiveConfig
        if (currentConfig.vendorId <= 0 || currentConfig.productIds.isEmpty()) return null
        val supported = usbManager.availableDevices().values.asSequence().filter { device ->
            device.vendorId == currentConfig.vendorId &&
                    currentConfig.productIds.contains(device.productId)
        }
        return selectZkFingerAttachment(supported, currentConfig.deviceIndex) { it.productId }
    }

    private val pageSize by lazy {
        runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(-1L)
    }

    private fun sdkOrNull(): ZkFingerSdkBridge? = ZkFingerSdkBridge.loadOrNull(
        pageSize, context.resources.getBoolean(R.bool.biometriccompat_zkfinger_supports_16k)
    )

    private fun requireSdk(): ZkFingerSdkBridge = sdkOrNull()
        ?: error("ZKFinger SDK is not available in the application")

    private fun usbManager(): UsbManager? {
        return context.getSystemService(Context.USB_SERVICE) as? UsbManager
    }

    // hasPermission(device) is intentionally checked later. First use can still request it.
    private fun UsbManager.availableDevices(): Map<String, UsbDevice> = readZkUsbDevices(
        usbHostAvailable = { context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) },
        dataSignalingEnabled = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(DevicePolicyManager::class.java)?.isUsbDataSignalingEnabled
            } else null
        },
        enumerate = { deviceList }
    )

    private fun hasUsbPermission(device: UsbDevice): Boolean {
        return usbManager()?.hasPermission(device) == true
    }

    private fun clearPendingUsbPermission(notifyCancellation: Boolean = true) {
        val request = pendingUsbPermission ?: return
        pendingUsbPermission = null
        nativeHandler.removeCallbacks(request.poll)
        runCatching { context.unregisterReceiver(request.receiver) }
        runCatching { request.intent.cancel() }
        if (notifyCancellation) request.onCanceled?.invoke()
    }

    private fun onAuthenticationError(code: Int, msg: CharSequence?) {
        if (!captureSession.isActive) return
        val session = captureSession
        val callback = authCallback
        session.postCallback({ action -> callbackHandler.post { action() } }, terminal = true) {
            operationOwner.release(session)
            callback?.onAuthenticationError(code, msg)
        }
    }

    private fun postHelp(msg: CharSequence?) {
        if (!captureSession.isActive || msg.isNullOrBlank()) return
        val callback = authCallback
        captureSession.postCallback({ action -> callbackHandler.post { action() } }) {
            callback?.onAuthenticationHelp(CUSTOM_BIOMETRIC_ACQUIRED_PARTIAL, msg)
        }
    }

    private fun onAuthenticationSucceeded() {
        if (!captureSession.isActive) return
        val session = captureSession
        val callback = authCallback
        session.postCallback({ action -> callbackHandler.post { action() } }, terminal = true) {
            operationOwner.release(session)
            // The session already arbitrated success versus cancellation. A second
            // signal check here could drop success after cancellation lost its claim.
            callback?.onAuthenticationSucceeded(AuthenticationResult(null))
        }
    }

    private fun onAuthenticationFailed() {
        if (!captureSession.isActive) return
        val callback = authCallback
        captureSession.postCallback({ action -> callbackHandler.post { action() } }) {
            callback?.onAuthenticationFailed()
        }
    }

    private fun initialScanMessage(): CharSequence {
        return if (isEnrolling) {
            localized(
                R.string.biometriccompat_zkfinger_help_enroll_start,
                effectiveConfig.enrollmentScanCount
            )
        } else {
            localized(R.string.biometriccompat_zkfinger_help_scan_again)
        }
    }

    private fun localized(id: Int): String {
        return LocalizationHelper.getLocalizedString(context, id)
    }

    private fun localized(id: Int, vararg formatArgs: Any?): String {
        return LocalizationHelper.getLocalizedString(context, id, *formatArgs)
    }
}
