package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.common.network.TrustedTimeProvider
import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollmentVisibility
import dev.skomlach.biometric.compat.custom.SoftwareBiometricAssuranceLevel
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityProfile
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkScope
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback
import dev.skomlach.biometric.compat.custom.newSoftwareBiometricWorker
import dev.skomlach.biometric.compat.DirectCameraProvider
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.CaptureContinuityProvider
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.FaceCameraPreparations
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.IFrameProvider
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.RealCameraProvider
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.UsbCameraAccess
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.UvcPermissionRequest
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.custom.face.tf.BuildConfig
import dev.skomlach.biometric.custom.face.tf.R
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.permissions.PermissionUtils
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import dev.skomlach.common.translate.LocalizationHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min

/**
 * The host must verify the user's identity before starting enrollment, including
 * migration from MobileFaceNet. Authentication never creates an Intel profile.
 */
class TensorFlowFaceUnlockManager(
    private val context: Context
) : AbstractSoftwareBiometricManager(), DirectCameraProvider {

    override val priority: Int = PRIORITY_BELOW_SYSTEM_HARDWARE
    override val securityProfile: SoftwareBiometricSecurityProfile
        get() = captureSecurityProfile(trustedCaptureForAuthentication)
    override val trustedCaptureForAuthentication: Boolean
        get() = (frameProvider as? RealCameraProvider)?.reportsTrustedCapture() == true

    private fun captureSecurityProfile(trustedCapture: Boolean): SoftwareBiometricSecurityProfile =
        SoftwareBiometricSecurityProfile(
            biometricType = BiometricType.BIOMETRIC_FACE,
            assurance = when {
                !trustedCapture -> SoftwareBiometricAssuranceLevel.LEGACY_COMPATIBILITY
                baseConfig.faceChallengeEnabled -> SoftwareBiometricAssuranceLevel.ACTIVE_CHALLENGE
                else -> SoftwareBiometricAssuranceLevel.PASSIVE_MATCH
            },
            requiresTrustedCapture = trustedCapture,
            allowsCompatibilityCapture = !trustedCapture,
            supportsCryptoObject = false,
            maxCaptureDurationMs = 30_000L
        )

    companion object {
        private const val TAG = "TensorFlowFaceUnlockManager"
        const val IS_ENROLLMENT_KEY = "is_enrollment"
        const val ENROLLMENT_TAG_KEY = "enrollment_tag"
        private const val AUTO_ENROLLMENT_ID_KEY = "auto_enrollment_id"

        private const val KEY_ERROR_ACTIVE_UNTIL_TIMESTAMP = "error_active_until_timestamp"

        @Volatile
        private var config: TensorFlowFaceConfig = TensorFlowFaceConfig()

        private val worker = newSoftwareBiometricWorker("FaceUnlockWorker")
        private val workScope = SoftwareBiometricWorkScope(nonBlockingCancellation = true)
        private val sessionOwner = FaceSessionOwner()

        private val configurationObserverRegistered = AtomicBoolean(false)
        private val prefetchLock = Any()
        private var prefetchJob: Job? = null

        init {
            prefetchLocalizationStrings()
        }

        private fun prefetchLocalizationStrings() {
            try {
                val stringIds: Array<Int> = R.string::class.java
                    .fields
                    .asSequence()
                    .filter { it.type == Int::class.javaPrimitiveType }
                    .filter { it.name.startsWith("biometriccompat_") }
                    .mapNotNull { field ->
                        try {
                            field.getInt(null)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    .toList()
                    .toTypedArray()

                scheduleLocalizationPrefetch(stringIds)
                if (configurationObserverRegistered.compareAndSet(false, true)) {
                    ExecutorHelper.post {
                        AndroidContext.configurationLiveData.observeForever {
                            scheduleLocalizationPrefetch(stringIds)
                        }
                    }
                }
            } catch (e: Throwable) {
                LogCat.logException(e)
            }
        }

        private fun scheduleLocalizationPrefetch(stringIds: Array<Int>) {
            synchronized(prefetchLock) {
                prefetchJob?.cancel()
                prefetchJob = ExecutorHelper.scope.launch {
                    try {
                        LocalizationHelper.prefetch(AndroidContext.appContext, *stringIds)
                    } catch (e: Throwable) {
                        LogCat.logException(e, TAG)
                    }
                }
            }
        }

        fun setTensorFlowFaceConfig(tensorFlowFaceConfig: TensorFlowFaceConfig) {
            config = tensorFlowFaceConfig
        }

        private fun sanitizeEnrollmentTag(tag: String?): String? {
            return tag
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.replace(Regex("[^A-Za-z0-9_.-]"), "_")
                ?.take(MAX_ENROLLMENT_TAG_LENGTH)
        }

        private const val MAX_ENROLLMENT_TAG_LENGTH = 80
    }

    private val baseConfig: TensorFlowFaceConfig by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { config }

    private val effectiveConfig: EffectiveTensorFlowFaceConfig by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TfLiteBackendHelper.resolveRuntimeConfig(baseConfig).also {
            LogCat.log(TAG, "Effective config: $it")
        }
    }

    private val recognitionModelAvailable: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TfLiteBackendHelper.hasBundledCpuRuntime() &&
            hasAssetFile(context.assets, TFLiteObjectDetectionAPIModel.INTEL_MODEL_ASSET)
    }

    @Volatile private var frameProvider: IFrameProvider = RealCameraProvider(context)
    @Volatile private var pendingOperation: SoftwareBiometricWorkSession? = null
    private var cancelPendingOperation: (() -> Unit)? = null
    private var frameSession: FaceCaptureSession? = null
    private var frameTicket: Long? = null
    private var runningProvider: IFrameProvider? = null
    private val isSessionActive = AtomicBoolean(false)
    private val retired = AtomicBoolean(false)
    private val cameraPreparations = FaceCameraPreparations()
    private var usbPreparation: UvcPermissionRequest? = null
    private val spoofWindow by lazy {
        FaceAntiSpoofingWindow(
            effectiveConfig.antiSpoofingWindowSize,
            effectiveConfig.antiSpoofingMinFramesToDecide,
            effectiveConfig.antiSpoofingScoreThreshold
        )
    }
    private var antiSpoofCandidateId: String? = null
    private val enrollmentIdentity = FaceEnrollmentIdentity()
    private val qualityEvaluator by lazy { FaceQualityEvaluator() }
    private val qualityHints = FaceQualityHints()
    private val qualityStats = if (BuildConfig.DEBUG) FaceQualityStats() else null
    private var processedFrameCounter = 0
    private val frameDiagnostics = if (BuildConfig.DEBUG) IntArray(FrameOutcome.entries.size) else null
    private var consecutiveMatchCounter = 0
    private var lastMatchedId: String? = null
    private val faceChallengeRandom = SecureRandom()
    private val faceChallengeIdentity = FaceChallengeIdentityBinding()
    private var faceChallengeSessionNonce: Long? = null
    private var faceChallengeActions: List<FaceChallengeAction> = emptyList()
    private var faceChallengeIndex = 0
    private val faceChallengeStepTimer = FaceChallengeStepTimer()

    private val faceDetectorState = lazy {
        try {
            FaceDetection.getClient(
                FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                    .build()
            )
        } catch (e: Exception) {
            LogCat.logException(e)
            null
        }
    }
    private val faceDetector: FaceDetector? by faceDetectorState

    private val recognitionBackend: TfBackendSelection by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val ts = SystemClock.elapsedRealtime()
        TfLiteBackendHelper.chooseRecognitionBackend(effectiveConfig, "Recognition").also {
            LogCat.log(TAG, "recognitionBackend ${SystemClock.elapsedRealtime() - ts}ms; $it")
        }
    }

    private val antiSpoofingBackend: TfBackendSelection by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val ts = SystemClock.elapsedRealtime()
        TfLiteBackendHelper.chooseAntiSpoofingBackend(effectiveConfig, "AntiSpoofing").also {
            LogCat.log(TAG, "antiSpoofingBackend ${SystemClock.elapsedRealtime() - ts}ms; $it")
        }
    }

    private val antiSpoofingRationality: TfBackendRationality by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val ts = SystemClock.elapsedRealtime()
        TfLiteBackendHelper.evaluateRationality(
            antiSpoofingBackend,
            "FaceAntiSpoofing",
            effectiveConfig
        ).also {
            LogCat.log(TAG, "antiSpoofingRationality ${SystemClock.elapsedRealtime() - ts}ms; $it")
        }
    }

    private val antiSpoofingEnabled: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        antiSpoofingRationality.antiSpoofingAllowed
    }

    private val antiSpoofingState = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        if (!antiSpoofingEnabled) {
            LogCat.log(TAG, "AntiSpoofingModel disabled: ${antiSpoofingRationality.reason}")
            return@lazy null
        }
        val ts = SystemClock.elapsedRealtime()
        try {
            FaceAntiSpoofing.createManaged(
                context.assets,
                antiSpoofingBackend,
                effectiveConfig.antiSpoofingCpuThreads,
                effectiveConfig.antiSpoofingScoreThreshold
            ).also {
                LogCat.log(TAG, "AntiSpoofingModel init takes ${SystemClock.elapsedRealtime() - ts}ms")
            }
        } catch (e: Throwable) {
            LogCat.log(TAG, "AntiSpoofingModel init failed: ${e.message}")
            null
        }
    }
    private val antiSpoofing: FaceAntiSpoofing? by antiSpoofingState

    private val detectorState = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            val ts = SystemClock.elapsedRealtime()
            TFLiteObjectDetectionAPIModel.createIntelManaged(
                context.assets,
                context.cacheDir,
                recognitionBackend,
                effectiveConfig.recognitionCpuThreads,
                effectiveConfig.maxDistanceThreshold,
                effectiveConfig.mismatchGraceDistanceDelta
            ).also {
                LogCat.log(
                    TAG,
                    "TFLiteObjectDetectionAPIModel init takes ${SystemClock.elapsedRealtime() - ts}ms"
                )
            }
        } catch (e: Throwable) {
            LogCat.logException(e)
            null
        }
    }
    private val detector: TFLiteObjectDetectionAPIModel? by detectorState

    // Only the serial face worker owns this state. Warm models may outlive a capture.
    private val autoStore by lazy { FaceTfAutoStore(context, effectiveConfig) }
    private var captureStore: FaceTfAutoStore? = null
    private var autoSession: FaceTfAutoSession? = null

    private fun beginFrameTiming(): FaceTfFrameTiming? {
        val store = captureStore ?: return null
        val session = autoSession ?: FaceTfAutoSession(
            store.load(),
            detector?.activeBackend() == TfBackend.GPU && antiSpoofing?.activeBackend() == TfBackend.GPU
        ).also { autoSession = it }
        return FaceTfFrameTiming(session.backend)
    }

    internal fun closeRuntime() {
        if (!retired.compareAndSet(false, true)) return
        synchronized(this) {
            cameraPreparations.take()
            cancelPendingOperation?.invoke()
        }
        worker.execute {
            usbPreparation?.cancel()
            stopAuthentication()
            if (faceDetectorState.isInitialized()) {
                runCatching { faceDetector?.close() }.onFailure { LogCat.logException(it) }
            }
            if (detectorState.isInitialized()) detector?.close()
            if (antiSpoofingState.isInitialized()) antiSpoofing?.close()
        }
    }

    private var authCallback: AuthenticationCallback? = null
    private var deliverAuthentication: ((Long) -> Unit)? = null
    private var isEnrolling: Boolean = false
    private var enrollmentTag: String = ""
    private var autoEnrollmentId = false

    private val facePreferences
        get() = getProtectedPreferences(TFLiteObjectDetectionAPIModel.INTEL_STORAGE_NAME)

    private val lockoutPolicy: LockoutPolicy
        get() = LockoutPolicy(
            maxFailedAttemptsBeforeLockout = baseConfig.maxFailedAttemptsBeforeLockout,
            maxTemporaryLockoutsBeforePermanent = baseConfig.maxTemporaryLockoutsBeforePermanent,
            lockoutDurationMs = baseConfig.lockoutDurationMs
        )

    @Synchronized
    fun setFrameProvider(provider: IFrameProvider) {
        cancelPendingOperation?.invoke()
        cameraPreparations.invalidate()
        worker.execute {
            usbPreparation?.cancel()
            stopAuthentication()
        }
        this.frameProvider = provider
    }

    private fun storedLockoutError(): Int? = getStoredLockoutError(facePreferences, lockoutPolicy)

    override fun getLockoutError(): Int? = storedLockoutError()
        ?: if (frameProvider.isHardwareSupported()) null else CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE

    private fun recordAttemptAndStopIfLocked(): Boolean {
        val lockout = commitSessionState {
            recordFailedAttemptAndGetLockout(facePreferences, lockoutPolicy)
        } ?: return false
        // The failure is durable. End capture outside the session and preferences monitors.
        onAuthenticationError(lockout, lockoutMessage(lockout))
        return true
    }

    private fun isErrorActive(): Boolean {
        val prefs = facePreferences
        val activeUntil = prefs.getLong(KEY_ERROR_ACTIVE_UNTIL_TIMESTAMP, 0L)
        if (!TrustedTimeProvider.timerActive(prefs, KEY_ERROR_ACTIVE_UNTIL_TIMESTAMP, activeUntil, effectiveConfig.errorCooldownMs)) {
            if (activeUntil != 0L) {
                commitSessionState {
                    prefs.edit {
                        remove(KEY_ERROR_ACTIVE_UNTIL_TIMESTAMP)
                        remove("$KEY_ERROR_ACTIVE_UNTIL_TIMESTAMP.timer")
                    }
                }
            }
            return false
        }
        return true
    }

    private fun setErrorActive(durationMs: Long = effectiveConfig.errorCooldownMs): Unit? =
        commitSessionState {
            facePreferences.edit {
                TrustedTimeProvider.putTimer(this, KEY_ERROR_ACTIVE_UNTIL_TIMESTAMP, durationMs)
            }
        }

    private fun <T> commitSessionState(action: () -> T): T? {
        val session = frameSession ?: return null
        val ticket = frameTicket
        return if (ticket == null) session.operation.runIfActive(action)
        else session.commit(ticket, action)
    }

    private fun stopAuthentication() {
        if (!isSessionActive.compareAndSet(true, false)) return

        autoSession?.snapshot()?.let { captureStore?.save(it) }
        autoSession = null
        captureStore = null
        qualityHints.clear()
        qualityStats?.finish()?.let { LogCat.log(TAG, it) }

        frameDiagnostics?.let { counts ->
            val summary = FrameOutcome.entries.mapNotNull { outcome ->
                counts[outcome.ordinal].takeIf { it > 0 }?.let { "${outcome.name}=$it" }
            }
            if (summary.isNotEmpty()) LogCat.log(TAG, "FaceTF frame outcomes (enrollment=$isEnrolling): $summary")
            counts.fill(0)
        }
        clearAntiSpoofingWindow()

        try {
            (runningProvider as? CaptureContinuityProvider)?.setCaptureDiscontinuityListener(null)
            runningProvider?.stop()
            runningProvider = null
        } catch (e: Throwable) {
            LogCat.logException(e)
        }

        processedFrameCounter = 0
        consecutiveMatchCounter = 0
        lastMatchedId = null
        faceChallengeActions = emptyList()
        faceChallengeIdentity.reset()
        faceChallengeIndex = 0
        faceChallengeSessionNonce = null
        faceChallengeStepTimer.clear()
        // Keep the compiled models warm without retaining the last capture or decoded profiles.
        if (detectorState.isInitialized()) detector?.clearCaptureData()
        if (antiSpoofingState.isInitialized()) antiSpoofing?.clearCaptureData()
        frameSession?.operation?.takeUnless { it.isActive }?.let(sessionOwner::release)
        frameSession = null
        enrollmentTag = ""
        authCallback = null
        deliverAuthentication = null
        isEnrolling = false
    }

    override fun getTimeoutMessage(): CharSequence {
        return LocalizationHelper.getLocalizedString(
            context,
            R.string.biometriccompat_tf_face_help_timeout
        )
    }

    override fun resetLockOut() {
        resetTemporaryLockoutState(facePreferences)
    }

    override fun resetPermanentLockOut() {
        resetPermanentLockoutState(facePreferences)
    }

    override fun getPermissions(): List<String> = listOf(Manifest.permission.CAMERA)
    override val biometricType: BiometricType = BiometricType.BIOMETRIC_FACE
    override val supportsStagedEnrollment: Boolean = true

    @Synchronized
    override fun prepareForAuthentication(callback: PreparationCallback) {
        val provider = frameProvider
        val attempt = cameraPreparations.begin(provider)
        val mainHandler = Handler(Looper.getMainLooper())
        fun active() = !retired.get() && cameraPreparations.owns(attempt)
        fun deliver(action: () -> Unit) {
            mainHandler.post {
                if (active()) action() else callback.onPreparationCanceled()
            }
        }
        worker.execute {
            if (!active()) {
                mainHandler.post { callback.onPreparationCanceled() }
                return@execute
            }
            try {
                if (!recognitionModelAvailable) {
                    deliver {
                        callback.onPreparationError(
                            CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                            LocalizationHelper.getLocalizedString(
                                context,
                                R.string.biometriccompat_tf_face_help_model_not_available
                            )
                        )
                    }
                    return@execute
                }
                usbPreparation?.cancel()
                val recognition = detector
                val source = (provider as? RealCameraProvider)?.selectCaptureCamera()
                fun prepared() {
                    if (cameraPreparations.confirm(attempt, source)) callback.onPrepared()
                    else callback.onPreparationCanceled()
                }
                val available = if (provider is RealCameraProvider) source != null else provider.isHardwareSupported()
                if (recognition == null || faceDetector == null || !available) {
                    deliver {
                        callback.onPreparationError(
                            CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                            LocalizationHelper.getLocalizedString(
                                context,
                                R.string.biometriccompat_tf_face_help_model_not_available
                            )
                        )
                    }
                    return@execute
                }

                if (!recognition.waitUntilReady()) {
                    deliver {
                        callback.onPreparationError(
                            CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                            LocalizationHelper.getLocalizedString(
                                context,
                                R.string.biometriccompat_tf_face_help_model_not_available
                            )
                        )
                    }
                    return@execute
                }

                if (antiSpoofingEnabled && antiSpoofing?.waitUntilReady() != true) {
                    deliver {
                        callback.onPreparationError(
                            CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                            LocalizationHelper.getLocalizedString(
                                context,
                                R.string.biometriccompat_tf_face_help_model_not_available
                            )
                        )
                    }
                    return@execute
                }

                val usb = source?.usb
                if (usb == null) {
                    deliver { prepared() }
                } else if (!active()) {
                    deliver { callback.onPreparationCanceled() }
                } else {
                    lateinit var request: UvcPermissionRequest
                    request = UvcPermissionRequest(context.applicationContext, usb, worker, callback) { result ->
                        if (usbPreparation === request) usbPreparation = null
                        deliver {
                            when {
                                result == UsbCameraAccess.CANCELLED ->
                                    callback.onPreparationCanceled()
                                result == UsbCameraAccess.GRANTED -> prepared()
                                result == UsbCameraAccess.DENIED -> callback.onPreparationError(
                                    CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                                    context.getString(R.string.biometriccompat_tf_face_help_model_no_camera_permissions))
                                else -> callback.onPreparationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                                    context.getString(R.string.biometriccompat_tf_face_help_model_error_generic))
                            }
                        }
                    }
                    usbPreparation = request
                    request.start()
                }
            } catch (e: Throwable) {
                LogCat.logException(e)
                deliver {
                    callback.onPreparationError(
                        CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                        LocalizationHelper.getLocalizedString(
                            context,
                            R.string.biometriccompat_tf_face_help_model_not_available
                        )
                    )
                }
            }
        }
    }

    @JvmSynthetic
    override fun hasDirectCamera(): Boolean =
        (frameProvider as? RealCameraProvider)?.selectCaptureCamera()?.usb != null

    override fun isHardwareDetected(): Boolean {
        return recognitionModelAvailable && frameProvider.isHardwareCapabilityAvailable()
    }

    override fun hasEnrolledBiometric(): Boolean = getEnrolls().isNotEmpty()

    override fun getManagers(): Set<Any> = emptySet()

    override fun remove(extra: Bundle?) {
        val name = extra?.getString(ENROLLMENT_TAG_KEY)
        val enrollmentScoped = extra?.getBoolean(IS_ENROLLMENT_KEY) == true
        if (enrollmentScoped && name.isNullOrBlank()) return
        if (enrollmentScoped && name != null && !SoftwareBiometricEnrollmentVisibility.isVisible(name)) {
            // Rollback can arrive after the next request started. An unpublished ID
            // cannot be used for login. Only its own writer needs to be stopped.
            synchronized(workScope.lock) {
                sessionOwner.revokeEnrollment(name)
                TFLiteObjectDetectionAPIModel.deleteIntelStoredTemplates(name)
            }
            return
        }
        sessionOwner.revoke {}
        workScope.revoke {
            if (enrollmentScoped) {
                TFLiteObjectDetectionAPIModel.deleteIntelStoredTemplates(name)
            } else {
                val intel = runCatching { TFLiteObjectDetectionAPIModel.deleteIntelStoredTemplates(name) }
                val legacy = runCatching { TFLiteObjectDetectionAPIModel.deleteStoredTemplates(name) }
                intel.exceptionOrNull()?.let { error ->
                    legacy.exceptionOrNull()?.takeUnless { it === error }?.let(error::addSuppressed)
                    throw error
                }
                legacy.getOrThrow()
            }
        }
    }

    override fun getEnrollBundle(name: String?): Bundle {
        val explicitId = sanitizeEnrollmentTag(name)
        return Bundle().apply {
            putBoolean(IS_ENROLLMENT_KEY, true)
            putString(ENROLLMENT_TAG_KEY, explicitId ?: newFaceEnrollmentId())
            if (explicitId == null) putBoolean(AUTO_ENROLLMENT_ID_KEY, true)
        }
    }

    override fun getEnrolls(): Collection<String> {
        val namespace = TFLiteObjectDetectionAPIModel.INTEL_STORAGE_NAME
        val ids = readIntelFaceEnrollmentIds(
            getProtectedPreferences(namespace).getString(REGISTERED_TEMPLATES_PREF_KEY, null)
        )
        return SoftwareBiometricEnrollmentVisibility.visibleIds(ids, namespace) { abandoned ->
            abandoned.forEach { TFLiteObjectDetectionAPIModel.deleteIntelStoredTemplates(it) }
        }
    }

    override fun getEnrollmentSnapshot(): SoftwareBiometricEnrollment =
        SoftwareBiometricEnrollment.read {
            val ids = getEnrolls()
            // The enrollment tracker acknowledges a published transaction on a worker.
            if (ids.isNotEmpty() && TFLiteObjectDetectionAPIModel.hasPendingLegacyCleanup()) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    worker.execute { TFLiteObjectDetectionAPIModel.retireLegacyTemplates() }
                } else {
                    TFLiteObjectDetectionAPIModel.retireLegacyTemplates()
                }
            }
            ids
        }

    @Synchronized
    override fun authenticate(
        crypto: CryptoObject?,
        flags: Int,
        cancel: CancellationSignal?,
        callback: AuthenticationCallback?,
        handler: Handler?,
        extra: Bundle?
    ) {
        if (retired.get()) {
            (handler ?: Handler(Looper.getMainLooper())).post { callback?.onAuthenticationCancelled() }
            return
        }
        val operation = workScope.newSession().also { pendingOperation = it }
        val session = FaceCaptureSession(operation)
        val resultHandler = handler ?: Handler(Looper.getMainLooper())
        val releaseOperation: () -> Unit = {
            sessionOwner.release(operation)
            synchronized(this) {
                if (pendingOperation === operation) {
                    pendingOperation = null
                    cancelPendingOperation = null
                }
            }
        }
        val workerCallback = SoftwareBiometricWorkerCallback(operation, resultHandler, callback, releaseOperation)
        val arguments = extra?.let(::Bundle)
        val provider = frameProvider
        val preparation = cameraPreparations.take()
        val requestedId = sanitizeEnrollmentTag(arguments?.getString(ENROLLMENT_TAG_KEY))
        val cancelAttempt = {
            workerCallback.onAuthenticationCancelled()
            sessionOwner.release(operation)
            if (provider is RealCameraProvider) {
                // Do not queue camera shutdown behind a stalled native inference.
                ExecutorHelper.startOnBackground { provider.stopIfOwnedBy(operation) }
            }
            worker.execute { if (frameSession === session) stopAuthentication() }
        }
        cancelPendingOperation = cancelAttempt
        sessionOwner.claim(operation, requestedId.takeIf { arguments?.getBoolean(IS_ENROLLMENT_KEY) == true }, cancelAttempt)
        cancel?.setOnCancelListener(cancelAttempt)
        worker.execute {
            stopAuthentication()
            if (retired.get()) workerCallback.onAuthenticationCancelled()
            if (!operation.isActive) {
                sessionOwner.release(operation)
                return@execute
            }
            frameSession = session
            authCallback = workerCallback
            deliverAuthentication = { ticket ->
                if (session.reserveAuthentication(ticket)) {
                    val posted = resultHandler.post {
                        val accepted = sessionOwner.completeAuthentication(session, ticket, worker) {
                            try {
                                resetPermanentLockOut()
                            } catch (error: ProtectedStorageUnavailableException) {
                                LogCat.logException(error, TAG)
                            } finally {
                                if (frameSession === session) stopAuthentication()
                            }
                        }
                        if (accepted) {
                            releaseOperation()
                            callback?.onAuthenticationSucceeded(AuthenticationResult(null))
                        }
                    }
                    if (!posted) {
                        operation.cancel()
                        releaseOperation()
                        stopAuthentication()
                    }
                }
            }
            try {
                authenticateWithStorage(arguments, provider, requestedId, preparation, callback)
            } catch (error: ProtectedStorageUnavailableException) {
                onProtectedStorageUnavailable(error)
            } catch (error: Exception) {
                LogCat.logException(error)
                workerCallback.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, getTimeoutMessage())
                stopAuthentication()
            } catch (error: LinkageError) {
                LogCat.logException(error)
                workerCallback.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, getTimeoutMessage())
                stopAuthentication()
            }
        }
    }

    private fun authenticateWithStorage(
        extra: Bundle?, provider: IFrameProvider, requestedId: String?,
        preparation: FaceCameraPreparations.Attempt?, callback: AuthenticationCallback?
    ) {
        isSessionActive.set(true)
        clearAntiSpoofingWindow()
        processedFrameCounter = 0
        consecutiveMatchCounter = 0
        lastMatchedId = null

        storedLockoutError()?.let { error ->
            onAuthenticationError(error, lockoutMessage(error))
            return
        }
        val camera = provider as? RealCameraProvider
        val captureSource = camera?.selectCaptureCamera()
        val hardwareSupported = if (camera != null) captureSource != null else provider.isHardwareSupported()
        if (!hardwareSupported || !cameraPreparations.permitsCapture(preparation, provider, captureSource, callback)) {
            // Discovery can also fail on busy, restricted or disconnected cameras.
            val reason = if (camera != null && SensorPrivacyCheck.isCameraBlocked()) {
                R.string.biometriccompat_tf_face_help_model_camera_disabled
            } else R.string.biometriccompat_tf_face_help_model_error_generic
            onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                LocalizationHelper.getLocalizedString(context, reason))
            return
        }
        if (camera != null && !PermissionUtils.INSTANCE.hasSelfPermissions(Manifest.permission.CAMERA)) {
            onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                LocalizationHelper.getLocalizedString(context, R.string.biometriccompat_tf_face_help_model_no_camera_permissions))
            return
        }

        isEnrolling = extra?.getBoolean(IS_ENROLLMENT_KEY, false) ?: false
        autoEnrollmentId = requestedId == null || extra?.getBoolean(AUTO_ENROLLMENT_ID_KEY) == true
        enrollmentTag = requestedId ?: newFaceEnrollmentId()

        val usesRealCameraProvider = camera != null
        val trustedCapture = captureSource?.trusted == true
        if (!permitsCaptureForRequest(extra, captureSecurityProfile(trustedCapture), trustedCapture)) {
            onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                context.getString(dev.skomlach.biometric.compat.R.string.biometriccompat_authentication_trust_required))
            stopAuthentication()
            return
        }
        when (
            resolveTensorFlowFacePreflightIssue(
                isHardwareDetected = recognitionModelAvailable && (captureSource != null || provider.isHardwareCapabilityAvailable()),
                usesRealCameraProvider = usesRealCameraProvider,
                isCameraBlocked = usesRealCameraProvider && SensorPrivacyCheck.isCameraBlocked(),
                isCameraInUse = usesRealCameraProvider && SensorPrivacyCheck.isCameraInUse(),
                isEnrolling = isEnrolling,
                hasEnrolledBiometric = hasEnrolledBiometric(),
                antiSpoofingAvailable = isAntiSpoofingEnabledForFlow() && antiSpoofing != null,
                requireAntiSpoofing = effectiveConfig.base.requireAntiSpoofingForAuthentication,
                requireRealCameraProvider = effectiveConfig.base.requireRealCameraProviderForAuthentication
            )
        ) {
            TensorFlowFacePreflightIssue.HARDWARE_MISSING -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_not_available
                    )
                )
                stopAuthentication()
                return
            }

            TensorFlowFacePreflightIssue.CAMERA_BLOCKED -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_camera_disabled
                    )
                )
                stopAuthentication()
                return
            }

            TensorFlowFacePreflightIssue.CAMERA_IN_USE -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_error_generic
                    )
                )
                stopAuthentication()
                return
            }

            TensorFlowFacePreflightIssue.NO_ENROLLED_BIOMETRIC -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC,
                    LocalizationHelper.getLocalizedString(
                        context,
                        if (TFLiteObjectDetectionAPIModel.hasLegacyStoredTemplates()) {
                            R.string.biometriccompat_tf_face_help_reenrollment_required
                        } else R.string.biometriccompat_tf_face_help_model_not_registered
                    )
                )
                stopAuthentication()
                return
            }

            TensorFlowFacePreflightIssue.ANTI_SPOOFING_UNAVAILABLE -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_not_available
                    )
                )
                stopAuthentication()
                return
            }

            TensorFlowFacePreflightIssue.UNTRUSTED_CAPTURE_PROVIDER -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_untrusted_capture
                    )
                )
                stopAuthentication()
                return
            }

            null -> {
            }
        }

        restartFaceChallenge()
        val session = frameSession ?: return
        if (!canStartAuthenticationSession()) return
        runningProvider = provider
        // Start the asynchronous cache read while Camera2 opens.
        captureStore = if (effectiveConfig.canTuneFaceTf(isEnrolling, trustedCapture)) autoStore else null
        (provider as? CaptureContinuityProvider)?.setCaptureDiscontinuityListener {
            onCaptureDiscontinuity(session)
        }
        val onError: (Int, String) -> Unit = { code, msg ->
            session.discontinue()
            worker.execute {
                if (frameSession === session && session.operation.isActive && isSessionActive.get()) {
                    onAuthenticationError(code, msg)
                    stopAuthentication()
                }
            }
        }
        val detector = requireNotNull(faceDetector)
        val enrollment = isEnrolling
        if (camera != null) {
            // An active challenge already has a timed sequence. Do not consume its first step here.
            val stabilize = isAntiSpoofingEnabledForFlow() && (enrollment || !baseConfig.faceChallengeEnabled)
            camera.startWithDeferredBitmap(detector, { faces, createBitmap ->
                enqueueFrame(session, faces, enrollment, createBitmap)
            }, onError, source = checkNotNull(captureSource), owner = session.operation, stabilize = stabilize)
        } else {
            provider.start(detector, { bitmap, faces ->
                var submitted = false
                try {
                    if (faces.isEmpty()) onCaptureDiscontinuity(session)
                    else submitted = enqueueFrame(session, faces, enrollment) { FaceFrame(bitmap) }
                } finally {
                    if (!submitted && !bitmap.isRecycled) bitmap.recycle()
                }
            }, onError)
        }
    }

    private fun restartFaceChallenge(announce: Boolean = true) {
        faceChallengeIdentity.reset()
        faceChallengeActions = emptyList()
        faceChallengeIndex = 0
        faceChallengeSessionNonce = null
        if (!isEnrolling && effectiveConfig.base.faceChallengeEnabled) {
            val nonce = faceChallengeRandom.nextLong()
            faceChallengeSessionNonce = nonce
            faceChallengeActions = faceChallengeSessionNonce
                ?.let {
                    generateFaceChallenge(
                        sessionNonce = it,
                        length = effectiveConfig.base.faceChallengeLength
                    )
                }
                .orEmpty()
            faceChallengeIndex = 0
            faceChallengeStepTimer.restart(SystemClock.elapsedRealtime())
            if (announce) emitFaceChallengeInstruction()
        }
    }

    private fun onCaptureDiscontinuity(session: FaceCaptureSession) {
        // This invalidates a frame even when the inference worker is busy.
        if (session.discontinue()) worker.execute { resetAfterCaptureGap(session) }
    }

    private fun resetAfterCaptureGap(session: FaceCaptureSession) {
        if (frameSession !== session || !session.operation.isActive || !isSessionActive.get()) return
        val gap = session.consumeDiscontinuity() ?: return
        qualityHints.interrupt()
        recordFrameOutcome(when (gap) {
            FaceCaptureGap.NO_FACE -> FrameOutcome.NO_FACE
            FaceCaptureGap.AMBIGUOUS_FACES, FaceCaptureGap.MULTIPLE_FACES ->
                FrameOutcome.MULTIPLE_FACES
        })
        clearAntiSpoofingWindow()
        processedFrameCounter = 0
        consecutiveMatchCounter = 0
        lastMatchedId = null
        faceChallengeStepTimer.deferUntilMatch()
        restartFaceChallenge()
        val help = when (gap) {
            FaceCaptureGap.NO_FACE -> R.string.biometriccompat_tf_face_help_model_not_detected
            FaceCaptureGap.AMBIGUOUS_FACES -> return
            FaceCaptureGap.MULTIPLE_FACES -> R.string.biometriccompat_tf_face_help_model_too_many_faces
        }
        authCallback?.onAuthenticationHelp(CUSTOM_BIOMETRIC_ACQUIRED_PARTIAL,
            LocalizationHelper.getLocalizedString(context, help))
    }

    private fun enqueueFrame(
        session: FaceCaptureSession, faces: List<Face>, enrollment: Boolean, createBitmap: () -> FaceFrame
    ): Boolean {
        val submit: (Long) -> Unit = { ticket ->
            val frame = createBitmap()
            worker.execute {
                try {
                    useOwnedFrame(frame, { if (!it.bitmap.isRecycled) it.bitmap.recycle() }) { owned ->
                        if (frameSession === session && session.owns(ticket) && isSessionActive.get()) {
                            resetAfterCaptureGap(session)
                            if (session.owns(ticket)) {
                                frameTicket = ticket
                                processFaces(owned, faces)
                            }
                        }
                    }
                } catch (error: ProtectedStorageUnavailableException) {
                    onProtectedStorageUnavailable(error)
                } catch (error: Exception) {
                    LogCat.logException(error)
                    onCaptureDiscontinuity(session)
                } catch (error: LinkageError) {
                    LogCat.logException(error)
                    onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, getTimeoutMessage().toString())
                    stopAuthentication()
                } finally {
                    frameTicket = null
                    session.releaseFrame()
                }
            }
        }
        return session.enqueueDetectedFrame(
            faces.size, enrollment || baseConfig.faceChallengeEnabled, SystemClock.elapsedRealtime(),
            onDiscontinuity = { worker.execute { resetAfterCaptureGap(session) } },
            submit = submit
        )
    }
    private fun clearAntiSpoofingWindow() {
        if (spoofWindow.reset() && isSessionActive.get()) recordFrameOutcome(FrameOutcome.PAD_RESET)
        antiSpoofCandidateId = null
        enrollmentIdentity.clear()
    }

    private fun isAntiSpoofingEnabledForFlow(): Boolean = antiSpoofingEnabled &&
        effectiveConfig.antiSpoofingMode != AntiSpoofingMode.OFF &&
        if (isEnrolling) effectiveConfig.antiSpoofingOnEnrollment else effectiveConfig.antiSpoofingOnAuthentication

    private enum class FrameOutcome {
        NO_FACE,
        MULTIPLE_FACES,
        FACE_SIZE,
        HEAD_POSE,
        QUALITY_CROP,
        BRIGHTNESS,
        SHARPNESS,
        LANDMARK_ALIGNMENT,
        EMBEDDING_UNAVAILABLE,
        IDENTITY_MISMATCH,
        PAD_CPU,
        PAD_GPU,
        PAD_REDUCED_CONTEXT,
        PAD_NEAR_THRESHOLD,
        PAD_RESET,
        PAD_PENDING,
        PAD_PASS,
        PAD_SPOOF,
        PAD_UNAVAILABLE
    }

    private fun recordFrameOutcome(outcome: FrameOutcome) {
        frameDiagnostics?.let { it[outcome.ordinal]++ }
    }

    private sealed class FaceAttemptResult {
        object Success : FaceAttemptResult()
        object MatchInProgress : FaceAttemptResult()
        data class NoMatch(val distance: Float) : FaceAttemptResult()
        data class InvalidFace(val help: Int) : FaceAttemptResult()
        object Spoof : FaceAttemptResult()
        object FatalError : FaceAttemptResult()
    }

    private fun readAntiSpoofingScore(
        frame: Bitmap, face: Face, timing: FaceTfFrameTiming? = null
    ): FaceTfResult<Float>? {
        val engine = antiSpoofing ?: return null
        return try {
            val crop = createMiniFasNetCrop(frame, face.boundingBox) ?: return null
            try {
                engine.evaluate(crop, timing).also { sample ->
                    if (frameDiagnostics != null && sample != null && sample.value in 0f..1f) {
                        recordFrameOutcome(if (sample.backend == TfBackend.GPU) FrameOutcome.PAD_GPU else FrameOutcome.PAD_CPU)
                        if (miniFasNetCropScale(face.boundingBox, frame.width, frame.height) < MINI_FAS_NET_CROP_SCALE) {
                            recordFrameOutcome(FrameOutcome.PAD_REDUCED_CONTEXT)
                        }
                        if (abs(sample.value - effectiveConfig.antiSpoofingScoreThreshold) <= 0.02f) {
                            recordFrameOutcome(FrameOutcome.PAD_NEAR_THRESHOLD)
                        }
                    }
                }
            } finally {
                crop.recycle()
            }
        } catch (e: Throwable) {
            LogCat.logException(e, TAG)
            null
        }
    }

    private fun checkFaceLiveness(score: FaceTfResult<Float>?): FaceAttemptResult? {
        val required = effectiveConfig.base.requireAntiSpoofingForAuthentication
        val decision = spoofWindow.add(score?.value, score?.backend ?: TfBackend.CPU)
        recordFrameOutcome(when (decision) {
            FaceAntiSpoofingDecision.PENDING, FaceAntiSpoofingDecision.RETRY_ON_CPU -> FrameOutcome.PAD_PENDING
            FaceAntiSpoofingDecision.PASS -> FrameOutcome.PAD_PASS
            FaceAntiSpoofingDecision.SPOOF -> FrameOutcome.PAD_SPOOF
            FaceAntiSpoofingDecision.UNAVAILABLE -> FrameOutcome.PAD_UNAVAILABLE
        })
        if (isFaceLivenessAccepted(decision, required)) return null
        if (decision == FaceAntiSpoofingDecision.RETRY_ON_CPU) {
            antiSpoofing?.useCpu()
            return FaceAttemptResult.MatchInProgress
        }
        if (decision == FaceAntiSpoofingDecision.PENDING) return FaceAttemptResult.MatchInProgress
        clearAntiSpoofingWindow()
        consecutiveMatchCounter = 0
        lastMatchedId = null
        if (decision == FaceAntiSpoofingDecision.SPOOF) {
            handleSpoofFailure()
            return FaceAttemptResult.Spoof
        }
        onAuthenticationError(
            CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
            LocalizationHelper.getLocalizedString(context, R.string.biometriccompat_tf_face_help_model_not_available)
        )
        return FaceAttemptResult.FatalError
    }

    private fun onAuthenticationError(code: Int, msg: String) {
        try {
            val ticket = frameTicket
            // A capture gap cannot undo a failure that has already consumed an attempt.
            // Operation cancellation still revokes delivery through the worker callback.
            val committed = code == CUSTOM_BIOMETRIC_ERROR_LOCKOUT ||
                code == CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT ||
                code == SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED
            if (!committed && ticket != null && frameSession?.owns(ticket) != true) return
            setErrorActive()
            authCallback?.onAuthenticationError(code, msg)
            // The callback is terminal even for a direct manager user without a module wrapper.
            stopAuthentication()
        } catch (error: ProtectedStorageUnavailableException) {
            onProtectedStorageUnavailable(error)
        }
    }

    private fun onProtectedStorageUnavailable(error: ProtectedStorageUnavailableException) {
        LogCat.logException(error, TAG)
        val callback = authCallback
        // Error delivery must not read/write the cooldown in the unavailable store again.
        stopAuthentication()
        callback?.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
            LocalizationHelper.getLocalizedString(context,
                R.string.biometriccompat_tf_face_help_model_not_available))
    }

    private fun canStartAuthenticationSession(): Boolean {
        return shouldStartTensorFlowFaceSession(isSessionActive =
            isSessionActive.get() && frameSession?.operation?.isActive == true)
    }

    private fun lockoutMessage(error: Int): String = LocalizationHelper.getLocalizedString(
        context,
        when (error) {
            CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> R.string.biometriccompat_tf_face_help_too_many_attempts_permanent
            CUSTOM_BIOMETRIC_ERROR_LOCKOUT -> R.string.biometriccompat_tf_face_help_too_many_attempts_try_later
            else -> R.string.biometriccompat_tf_face_help_model_not_available
        }
    )

    private fun handleMismatch(distance: Float) {
        val shouldCount = effectiveConfig.countFailedAttemptsForDistantMismatches ||
                distance <= effectiveConfig.maxDistanceThreshold + effectiveConfig.mismatchGraceDistanceDelta
        if (shouldCount) {
            if (recordAttemptAndStopIfLocked()) return
        } else LogCat.log(TAG, "Mismatch ignored for lockout accounting")
        // Keep the current stream and its attempt budget. A retry must still wait for
        // the configured cooldown, and must start a fresh challenge on the next match.
        setErrorActive() ?: return
        if (effectiveConfig.base.faceChallengeEnabled) faceChallengeStepTimer.deferUntilMatch()
        authCallback?.onAuthenticationFailed()
    }

    private fun processFaces(frame: FaceFrame, faces: List<Face>) {
        val ts = SystemClock.elapsedRealtime()
        LogCat.log(TAG, "processFaces >")
        try {
            if (isErrorActive()) return
            if (faces.isEmpty()) {
                recordFrameOutcome(FrameOutcome.NO_FACE)
                clearAntiSpoofingWindow()
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_NO_SPACE,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_not_detected
                    )
                )
                return
            }
            if ((isEnrolling || effectiveConfig.base.faceChallengeEnabled) && faces.size != 1) {
                clearAntiSpoofingWindow()
                consecutiveMatchCounter = 0
                lastMatchedId = null
                restartFaceChallenge()
                return
            }

            val sortedFaces = faces.sortedByDescending {
                it.boundingBox.width() * it.boundingBox.height()
            }

            processedFrameCounter++

            var bestMismatchDistance: Float? = null
            var qualityHint: Int? = null

            for (face in sortedFaces) {
                when (val result = processSingleFace(frame, face)) {
                    FaceAttemptResult.Success -> return

                    FaceAttemptResult.MatchInProgress -> {
                        qualityHints.interrupt()
                        return
                    }

                    is FaceAttemptResult.NoMatch -> {
                        bestMismatchDistance = when {
                            bestMismatchDistance == null -> result.distance
                            result.distance < bestMismatchDistance -> result.distance
                            else -> bestMismatchDistance
                        }
                    }

                    is FaceAttemptResult.InvalidFace -> {
                        // Faces are largest first. Emit one actionable hint for this frame.
                        if (qualityHint == null) qualityHint = result.help
                    }

                    FaceAttemptResult.Spoof,
                    FaceAttemptResult.FatalError -> return
                }
            }

            clearAntiSpoofingWindow()
            consecutiveMatchCounter = 0
            lastMatchedId = null

            if (bestMismatchDistance != null) {
                qualityHints.interrupt()
                handleMismatch(bestMismatchDistance)
                return
            }

            qualityHint?.let { hint ->
                if (effectiveConfig.base.faceChallengeEnabled) {
                    restartFaceChallenge(announce = faceChallengeActions.getOrNull(faceChallengeIndex) != FaceChallengeAction.CENTER)
                }
                // A bad frame has already invalidated all evidence. Debounce only its UI message.
                if (frame.focusing && hint == R.string.biometriccompat_tf_face_help_model_image_is_blurry) {
                    qualityHints.interrupt()
                    return
                }
                if (!qualityHints.shouldShow(hint, SystemClock.elapsedRealtime())) return
                authCallback?.onAuthenticationHelp(
                    CUSTOM_BIOMETRIC_ACQUIRED_PARTIAL,
                    LocalizationHelper.getLocalizedString(context, hint)
                )
            }
        } finally {
            LogCat.log(TAG, "processFaces < ${SystemClock.elapsedRealtime() - ts}ms")
        }
    }

    private fun handleSpoofFailure() {
        val result = commitSessionState {
            faceSpoofFailureCode(isEnrolling) {
                recordFailedAttemptAndGetLockout(facePreferences, lockoutPolicy)
            }
        } ?: return
        val message = if (result == SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED) {
            LocalizationHelper.getLocalizedString(context, R.string.biometriccompat_tf_face_help_model_fake_face_detected)
        } else lockoutMessage(result)
        onAuthenticationError(result, message)
    }

    private fun rejectFrame(outcome: FrameOutcome, hint: Int): FaceAttemptResult.InvalidFace {
        recordFrameOutcome(outcome)
        return FaceAttemptResult.InvalidFace(hint)
    }

    private fun processSingleFace(
        frame: FaceFrame,
        face: Face
    ): FaceAttemptResult {
        val bitmap = frame.bitmap
        when (qualityEvaluator.rejection(frame, face, effectiveConfig, antiSpoofingEnabled, qualityStats)) {
            FaceQualityRejection.SMALL -> return rejectFrame(
                FrameOutcome.FACE_SIZE, R.string.biometriccompat_tf_face_help_move_closer)
            FaceQualityRejection.POSE -> return rejectFrame(
                FrameOutcome.HEAD_POSE, R.string.biometriccompat_tf_face_help_model_look_straight_ahead)
            FaceQualityRejection.CROP -> return rejectFrame(
                FrameOutcome.QUALITY_CROP, R.string.biometriccompat_tf_face_help_center_face)
            FaceQualityRejection.DARK -> return rejectFrame(
                FrameOutcome.BRIGHTNESS, R.string.biometriccompat_tf_face_help_model_too_dark)
            FaceQualityRejection.BLUR -> return rejectFrame(
                FrameOutcome.SHARPNESS, R.string.biometriccompat_tf_face_help_model_image_is_blurry)
            null -> Unit
        }

        val alignedFace = alignIntelFace(bitmap, face)
            ?: return rejectFrame(FrameOutcome.LANDMARK_ALIGNMENT, R.string.biometriccompat_tf_face_help_show_face)

        try {
            val needsLiveness = effectiveConfig.base.requireAntiSpoofingForAuthentication ||
                isAntiSpoofingEnabledForFlow()
            val measuredBefore = !isEnrolling && needsLiveness &&
                effectiveConfig.antiSpoofingMode == AntiSpoofingMode.BEFORE_RECOGNITION &&
                processedFrameCounter % effectiveConfig.antiSpoofingFrameStride == 0
            val timing = beginFrameTiming()
            val scoreBefore = if (measuredBefore) readAntiSpoofingScore(bitmap, face, timing) else null

            val results = detector?.recognizeFrame(alignedFace, isEnrolling, timing)
            if (results.isNullOrEmpty()) {
                recordFrameOutcome(FrameOutcome.EMBEDDING_UNAVAILABLE)
                clearAntiSpoofingWindow()
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_NO_SPACE,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_not_detected
                    )
                )
                return FaceAttemptResult.FatalError
            }

            val result = results.minByOrNull { it.distance ?: Float.MAX_VALUE }
                ?: return rejectFrame(FrameOutcome.EMBEDDING_UNAVAILABLE, R.string.biometriccompat_tf_face_help_model_retry)

            if (isEnrolling) {
                // The closest stored identity cannot identify an as-yet unregistered person.
                val embedding = (result.extra as? Array<*>)?.singleOrNull() as? FloatArray
                try {
                    if (embedding == null || !enrollmentIdentity.accepts(embedding, effectiveConfig.maxDistanceThreshold)) {
                        return rejectFrame(FrameOutcome.IDENTITY_MISMATCH, R.string.biometriccompat_tf_face_help_model_retry)
                    }
                    if (needsLiveness) {
                        checkFaceLiveness(readAntiSpoofingScore(bitmap, face))?.let { return it }
                    }
                    val saved = commitSessionState {
                        val classifier = checkNotNull(detector)
                        if (autoEnrollmentId) {
                            if (!classifier.registerNew(enrollmentTag, result)) return@commitSessionState false
                        } else {
                            classifier.register(enrollmentTag, result)
                        }
                        true
                    } ?: return FaceAttemptResult.FatalError
                    if (!saved) {
                        onAuthenticationError(
                            CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                            LocalizationHelper.getLocalizedString(context, R.string.biometriccompat_tf_face_help_model_retry)
                        )
                        return FaceAttemptResult.FatalError
                    }
                } catch (_: FaceTemplateCapacityException) {
                    onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_NO_SPACE, LocalizationHelper.getLocalizedString(
                        context, R.string.biometriccompat_tf_face_help_enrollment_limit
                    ))
                    return FaceAttemptResult.FatalError
                } finally {
                    embedding?.fill(0f)
                }
                LogCat.logError(TAG, "processFaces onAuthenticationSucceeded (enroll)")
                authCallback?.onAuthenticationSucceeded(AuthenticationResult(null))
                stopAuthentication()
                return FaceAttemptResult.Success
            }

            val distance = result.distance
                ?: return rejectFrame(FrameOutcome.EMBEDDING_UNAVAILABLE, R.string.biometriccompat_tf_face_help_model_retry)
            val id = result.id
            val attempt = evaluateFaceAuthenticationAttempt(
                state = FaceAuthenticationAttemptState(lastMatchedId, consecutiveMatchCounter),
                candidateId = id,
                distance = distance,
                maximumDistance = effectiveConfig.maxDistanceThreshold,
                requiredConsecutiveMatches = effectiveConfig.requiredConsecutiveMatches
            )
            val matched = attempt.outcome != FaceAuthenticationAttemptOutcome.RETRY
            if (!matched) recordFrameOutcome(FrameOutcome.IDENTITY_MISMATCH)

            if (effectiveConfig.base.faceChallengeEnabled) {
                val candidateId = id.takeIf { matched }
                if (faceChallengeIdentity.update(candidateId)) {
                    restartFaceChallenge()
                    faceChallengeIdentity.update(candidateId)
                    clearAntiSpoofingWindow()
                    consecutiveMatchCounter = 0
                    lastMatchedId = null
                }
                // Yaw from an unknown face cannot advance or complete another person's challenge.
                if (!matched || !isFaceChallengeSatisfied(face)) {
                    return if (matched) FaceAttemptResult.MatchInProgress else FaceAttemptResult.NoMatch(distance)
                }
            }

            if (!matched || id != antiSpoofCandidateId) {
                clearAntiSpoofingWindow()
                if (matched) antiSpoofCandidateId = id
            }

            consecutiveMatchCounter = attempt.state.consecutiveMatches
            lastMatchedId = attempt.state.matchedId
            if (needsLiveness) {
                when (effectiveConfig.faceLivenessStep(attempt, processedFrameCounter)) {
                    FaceLivenessStep.WARMUP -> return FaceAttemptResult.MatchInProgress
                    FaceLivenessStep.SKIP -> Unit
                    FaceLivenessStep.EVALUATE -> {
                        val score = if (measuredBefore) scoreBefore else readAntiSpoofingScore(bitmap, face, timing)
                        if (timing != null && AndroidContext.resumedActivityLiveData.value != null) {
                            commitSessionState { autoSession?.observe(timing) }
                        }
                        checkFaceLiveness(score)?.let { return it }
                    }
                }
            }
            when (attempt.outcome) {
                FaceAuthenticationAttemptOutcome.SUCCESS -> {
                    val ticket = frameTicket ?: return FaceAttemptResult.FatalError
                    deliverAuthentication?.invoke(ticket)
                    return FaceAttemptResult.Success
                }
                FaceAuthenticationAttemptOutcome.MATCH_IN_PROGRESS -> return FaceAttemptResult.MatchInProgress
                FaceAuthenticationAttemptOutcome.RETRY -> Unit
            }

            return FaceAttemptResult.NoMatch(distance)
        } finally {
            if (!alignedFace.isRecycled) alignedFace.recycle()
        }
    }

    private fun isFaceChallengeSatisfied(face: Face): Boolean {
        if (faceChallengeActions.isEmpty()) return true

        val nowMs = SystemClock.elapsedRealtime()
        when (
            evaluateFaceChallengeGuard(
                stepStartedAtMs = faceChallengeStepTimer.onMatchingFrame(nowMs),
                nowMs = nowMs,
                rejectedAttempts = faceChallengeStepTimer.rejectedAttempts,
                maxRejectedAttempts = effectiveConfig.base.faceChallengeMaxRejectedAttempts,
                stepTimeoutMs = effectiveConfig.base.faceChallengeStepTimeoutMs
            )
        ) {
            FaceChallengeGuardDecision.TIMEOUT -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_TIMEOUT,
                    getTimeoutMessage().toString()
                )
                stopAuthentication()
                return false
            }

            FaceChallengeGuardDecision.ATTEMPTS_EXCEEDED -> {
                onAuthenticationError(
                    CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                    LocalizationHelper.getLocalizedString(
                        context,
                        R.string.biometriccompat_tf_face_help_model_retry
                    )
                )
                stopAuthentication()
                return false
            }

            FaceChallengeGuardDecision.ALLOW -> Unit
        }

        val tolerance = effectiveConfig.base.faceChallengeToleranceDegrees
        val targetMagnitude = min(
            effectiveConfig.base.faceChallengeYawDegrees,
            effectiveConfig.maxHeadAngleY
        )
        return when (
            advanceFaceChallenge(
                expected = faceChallengeActions,
                index = faceChallengeIndex,
                yawDegrees = face.headEulerAngleY,
                toleranceDegrees = tolerance,
                targetYawMagnitudeDegrees = targetMagnitude
            )
        ) {
            FaceChallengeDecision.IN_PROGRESS -> {
                faceChallengeStepTimer.restart(nowMs, previous = faceChallengeActions[faceChallengeIndex])
                faceChallengeIndex++
                emitFaceChallengeInstruction(stepChanged = true)
                false
            }

            FaceChallengeDecision.COMPLETE -> {
                faceChallengeActions = emptyList()
                faceChallengeIndex = 0
                faceChallengeStepTimer.clear()
                true
            }

            FaceChallengeDecision.REJECTED -> {
                faceChallengeStepTimer.observeRejectedPose(
                    faceChallengeActions[faceChallengeIndex], face.headEulerAngleY, targetMagnitude, nowMs
                )
                emitFaceChallengeInstruction()
                false
            }
        }
    }

    private fun emitFaceChallengeInstruction(stepChanged: Boolean = false) {
        val action = faceChallengeActions.getOrNull(faceChallengeIndex) ?: return
        val actionTextRes = when (action) {
            FaceChallengeAction.CENTER -> R.string.biometriccompat_tf_face_challenge_center
            FaceChallengeAction.LEFT -> R.string.biometriccompat_tf_face_challenge_left
            FaceChallengeAction.RIGHT -> R.string.biometriccompat_tf_face_challenge_right
        }
        val actionText = LocalizationHelper.getLocalizedString(context, actionTextRes)
        authCallback?.onAuthenticationHelp(
            if (stepChanged) CUSTOM_BIOMETRIC_ACQUIRED_GOOD else CUSTOM_BIOMETRIC_ACQUIRED_PARTIAL,
            LocalizationHelper.getLocalizedString(
                context,
                R.string.biometriccompat_tf_face_challenge_instruction,
                actionText
            )
        )
    }
}
