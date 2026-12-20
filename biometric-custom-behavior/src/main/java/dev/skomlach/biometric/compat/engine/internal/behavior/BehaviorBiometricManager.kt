package dev.skomlach.biometric.compat.engine.internal.behavior

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityProfile
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.biometric.custom.behavior.R
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.protection.A11yDetection
import dev.skomlach.common.translate.LocalizationHelper
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback
import dev.skomlach.biometric.compat.custom.newSoftwareBiometricWorker
import java.util.concurrent.Executor

class BehaviorBiometricManager internal constructor(
    private val context: Context,
    private val store: BehaviorTemplateStore,
    private val worker: Executor
) : AbstractSoftwareBiometricManager() {
    constructor(context: Context, store: BehaviorTemplateStore = BehaviorTemplateStore()) :
        this(context, store, WORKER)

    private data class Capture(
        val data: BehaviorCaptureData?,
        val enrollment: Boolean,
        val tag: String?,
        val captureUptimeMs: Long?
    )

    override val biometricType: BiometricType = BiometricType.BIOMETRIC_BEHAVIOR
    override val supportsStagedEnrollment: Boolean = true
    override val priority: Int = PRIORITY_BELOW_SYSTEM_HARDWARE
    override val securityProfile: SoftwareBiometricSecurityProfile =
        SoftwareBiometricSecurityProfile.passiveCompatibility(BiometricType.BIOMETRIC_BEHAVIOR)

    private var activeCallback: SoftwareBiometricWorkerCallback? = null
    private val prefs by lazy {
        dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences(
            LOCKOUT_STORAGE_NAME
        )
    }

    override fun getTimeoutMessage(): CharSequence =
        localized(R.string.biometriccompat_behavior_help_timeout)

    override fun resetLockOut() {
        store.updateLockout { resetTemporaryLockoutState(prefs) }
    }

    override fun resetPermanentLockOut() {
        store.updateLockout { resetPermanentLockoutState(prefs) }
    }

    override fun getPermissions(): List<String> = emptyList()

    override fun getLockoutError(): Int? = getStoredLockoutError(prefs, LOCKOUT_POLICY)

    override fun isHardwareDetected(): Boolean = BehaviorInputDevices.read(context).available

    /** Hardware-only query, including before enrollment. Set touchKeys=false for a host without measured keys. */
    @JvmOverloads
    fun isHardwareSupported(mode: BehaviorMode, touchKeys: Boolean = true): Boolean =
        BehaviorInputDevices.read(context).supports(mode, touchKeys)

    /** Query on a worker. Like BiometricAuthState.available, this is separate from lockout. */
    @androidx.annotation.WorkerThread
    @JvmOverloads
    fun isAvailable(accountId: String, mode: BehaviorMode, touchKeys: Boolean = true): Boolean {
        if (!isHardwareSupported(mode, touchKeys)) return false
        val sources = enrolledSources(accountId) ?: return false
        return BehaviorInputDevices.read(context).supports(mode, touchKeys, sources)
    }

    private fun enrolledSources(accountId: String): Set<BehaviorSource>? = try {
        store.enrolledSources(accountId)
    } catch (_: Exception) {
        null
    }

    internal fun loadEnrolledSources(accountId: String, deliver: (Set<BehaviorSource>?) -> Unit) {
        worker.execute {
            val sources = enrolledSources(accountId)
            ExecutorHelper.post { deliver(sources) }
        }
    }

    // The core combines this with isHardwareDetected for device-wide availability.
    // Administrative snapshots still include temporarily unusable and legacy profiles.
    override fun hasEnrolledBiometric(): Boolean {
        val devices = BehaviorInputDevices.read(context)
        return devices.available && store.hasUsableProfile(devices)
    }

    override fun getEnrollmentSnapshot(): SoftwareBiometricEnrollment =
        SoftwareBiometricEnrollment.read { getEnrolls() }

    override fun getManagers(): Set<Any> = setOf(this)

    override fun remove(extra: Bundle?) {
        val tag = extra?.getString(ENROLLMENT_TAG_KEY)
        if (extra?.containsKey(BehaviorAccount.EXTRA_ID) == true) {
            val account = requireNotNull(BehaviorAccount.read(extra))
            require(!extra.containsKey(ENROLLMENT_TAG_KEY) || !tag.isNullOrBlank())
            store.removeForAccount(account, tag)
        } else {
            require(extra == null || !tag.isNullOrBlank())
            store.remove(tag)
        }
    }

    override fun getEnrollBundle(name: String?): Bundle {
        return Bundle().apply {
            putBoolean(IS_ENROLLMENT_KEY, true)
            putString(ENROLLMENT_TAG_KEY, store.sanitizeTag(name))
        }
    }

    override fun getEnrolls(): Collection<String> = store.templateNames()

    @Synchronized
    override fun authenticate(
        crypto: CryptoObject?,
        flags: Int,
        cancel: CancellationSignal?,
        callback: AuthenticationCallback?,
        handler: Handler?,
        extra: Bundle?
    ) {
        if (cancel?.isCanceled == true) return
        activeCallback?.onAuthenticationCancelled()
        val resultHandler = handler ?: Handler(Looper.getMainLooper())
        val session = store.newWorkSession()
        lateinit var ownedCallback: SoftwareBiometricWorkerCallback
        val release = {
            synchronized(this) { if (activeCallback === ownedCallback) activeCallback = null }
        }
        ownedCallback = SoftwareBiometricWorkerCallback(session, resultHandler, callback, release)
        activeCallback = ownedCallback
        cancel?.setOnCancelListener { ownedCallback.onAuthenticationCancelled() }
        if (!session.isActive) return
        if (BiometricPromptCompat.hasDetectedRuntimeHooks()) {
            finishWithError(ownedCallback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_behavior_help_unavailable))
            return
        }

        fun deliverMatch(message: CharSequence, generation: Long?, source: BehaviorSource?) {
            resultHandler.postDelayed({
                if (!session.isActive) return@postDelayed
                val error = deliveryError(generation, source)
                if (error == null) callback?.onAuthenticationHelp(CUSTOM_BIOMETRIC_ACQUIRED_GOOD, message)

                // Help can change settings, disconnect the source, cancel or replace this request.
                // Claim and deliver on the destination thread without another queued success.
                if (!session.isActive) return@postDelayed
                val failure = error ?: deliveryError(generation, source)
                if (!session.complete()) return@postDelayed
                release()
                if (failure != null) {
                    callback?.onAuthenticationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, failure)
                } else {
                    callback?.onAuthenticationSucceeded(AuthenticationResult(crypto))
                }
            }, RESULT_DELAY_MS)
        }

        // Callers may clear their Bundle and arrays as soon as authenticate returns.
        val capture = snapshotCapture(extra)
        val queued = session.enqueueCapture(worker) {
            try {
                check(!BiometricPromptCompat.hasDetectedRuntimeHooks()) { "Behavior authentication rejected by runtime hook policy" }
                authenticateWithStorage(ownedCallback, capture, session, ::deliverMatch)
            } catch (error: Exception) {
                e(error, "Behavior authentication unavailable")
                finishWithError(ownedCallback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_behavior_help_unavailable))
            }
        }
        if (!queued) {
            finishWithError(ownedCallback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_behavior_help_unavailable))
        }
    }

    private fun snapshotCapture(extra: Bundle?): Capture {
        val enrollment = extra?.getBoolean(IS_ENROLLMENT_KEY, false) == true
        val nonce = extra?.takeIf { it.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) }?.getLong(EXTRA_BEHAVIOR_SESSION_NONCE)
        val token = nonce?.let(BehaviorCaptureSessionRegistry::token)
        // A sealed handle always resolves to its private snapshot, never to caller-modified arrays.
        val account = BehaviorAccount.read(extra)
        val data = nonce?.let {
            BehaviorCaptureSessionRegistry.consumeCapture(it, SystemClock.elapsedRealtime(), enrollment)
        }?.takeIf { it.account == account }
        return Capture(data, enrollment, extra?.getString(ENROLLMENT_TAG_KEY),
            token?.relativeUptime(SystemClock.uptimeMillis()))
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    private fun authenticateWithStorage(
        callback: AuthenticationCallback,
        capture: Capture,
        session: SoftwareBiometricWorkSession,
        onMatched: (CharSequence, Long?, BehaviorSource?) -> Unit
    ) {
        val lockoutError = session.runIfActive(::getLockoutError)
        if (!session.isActive) return
        if (lockoutError != null) {
            finishWithError(callback, lockoutError, lockoutMessage(lockoutError))
            return
        }

        val isEnrollment = capture.enrollment
        val data = capture.data
        val sample = data?.samples?.lastOrNull()
        val devices = BehaviorInputDevices.read(context)
        if (!devices.available || sample != null && (!data.source.accepts(sample.mode) || !devices.supports(data.source))) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_behavior_help_unavailable))
            return
        }
        if (sample == null || data.account == null ||
            (isEnrollment && data.samples.size != BehaviorMatcher.REQUIRED)) {
            e("BehaviorBiometricManager.authenticate sample=missing_or_incomplete")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_behavior_help_sample_missing)
            )
            return
        }
        val generation = A11yDetection.trustedGeneration(context)
        if (generation == null) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_behavior_error_accessibility))
            return
        }
        val captureUptimeMs = capture.captureUptimeMs
        if (captureUptimeMs == null) {
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_behavior_error_capture_invalid)
            )
            return
        }
        val inputDecision = evaluateBehaviorSampleIntegrity(
            sample, 0L, captureUptimeMs, MAX_INTER_EVENT_GAP_MS, data.source)
        if (inputDecision != BehaviorInputIntegrityDecision.ACCEPT) {
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_behavior_error_capture_invalid)
            )
            return
        }
        val qualityIssue = sample.qualityIssue(data.source)
        val metrics = sample.metrics().toLogString()
        if (qualityIssue != BehaviorQualityIssue.NONE) {
            e("BehaviorBiometricManager.authenticate quality=$qualityIssue metrics=$metrics")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                qualityMessage(qualityIssue)
            )
            return
        }

        val admitted = session.runIfActive {
            data.samples.all {
                store.checkAndRememberSample(it, SystemClock.elapsedRealtime(), isEnrollment, data.source) ==
                    BehaviorReplayDecision.ACCEPT
            }
        } ?: return
        if (!admitted) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_behavior_error_capture_invalid))
            return
        }

        if (isEnrollment) {
            val tag = try {
                store.save(capture.tag, data.samples, data.account, data.source, session) ?: return
            } catch (_: IllegalArgumentException) {
                // A single externally supplied capture can exceed the bounded storage format.
                finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                    localized(R.string.biometriccompat_behavior_error_capture_invalid))
                return
            }
            session.runIfActive { resetTemporaryLockoutState(prefs) } ?: return
            e("BehaviorBiometricManager.enroll quality=OK metrics=$metrics")
            onMatched(localized(R.string.biometriccompat_behavior_help_enrolled, tag), null, null)
            return
        }

        val references = store.references(data.account, data.source, sample.mode)
        if (!session.isActive) return
        if (references.isEmpty()) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC,
                localized(R.string.biometriccompat_behavior_help_not_registered))
            return
        }
        val score = BehaviorMatcher.score(references, sample, data.source)
        if (BehaviorMatcher.matches(score, sample, data.source)) {
            session.runIfActive { resetTemporaryLockoutState(prefs) } ?: return
            onMatched(localized(R.string.biometriccompat_behavior_help_accepted), generation, data.source)
        } else {
            val updatedLockout = session.runIfActive {
                recordFailedAttempt(prefs, LOCKOUT_POLICY)
                getLockoutError()
            }
            if (!session.isActive) return
            if (updatedLockout != null) {
                finishWithError(callback, updatedLockout, lockoutMessage(updatedLockout))
            } else {
                finishWithError(
                    callback,
                    CUSTOM_BIOMETRIC_ERROR_NOT_MATCHED,
                    localized(R.string.biometriccompat_behavior_help_not_matched)
                )
            }
        }
    }

    private fun qualityMessage(issue: BehaviorQualityIssue): CharSequence {
        return when (issue) {
            BehaviorQualityIssue.NONE -> localized(R.string.biometriccompat_behavior_help_sample_valid)
            BehaviorQualityIssue.TYPING_PHRASE_TOO_SHORT ->
                localized(R.string.biometriccompat_behavior_help_typing_phrase_short)
            BehaviorQualityIssue.TYPING_SAMPLE_TOO_SHORT ->
                localized(R.string.biometriccompat_behavior_help_typing_sample_short)
            BehaviorQualityIssue.TYPING_EVENT_MISMATCH ->
                localized(R.string.biometriccompat_behavior_help_typing_event_mismatch)
            BehaviorQualityIssue.TYPING_TIMING_TOO_FAST ->
                localized(R.string.biometriccompat_behavior_help_typing_too_fast)
            BehaviorQualityIssue.TYPING_TIMING_TOO_UNIFORM ->
                localized(R.string.biometriccompat_behavior_help_typing_too_uniform)
            BehaviorQualityIssue.SIGNATURE_SAMPLE_TOO_SHORT ->
                localized(R.string.biometriccompat_behavior_help_signature_sample_short)
            BehaviorQualityIssue.SIGNATURE_PATH_TOO_SHORT ->
                localized(R.string.biometriccompat_behavior_help_signature_path_short)
            BehaviorQualityIssue.SIGNATURE_SHAPE_TOO_SMALL ->
                localized(R.string.biometriccompat_behavior_help_signature_shape_small)
            BehaviorQualityIssue.SIGNATURE_SHAPE_TOO_SIMPLE ->
                localized(R.string.biometriccompat_behavior_help_signature_shape_simple)
            BehaviorQualityIssue.SIGNATURE_DUPLICATE_POINTS ->
                localized(R.string.biometriccompat_behavior_help_signature_duplicate_points)
        }
    }

    private fun deliveryError(generation: Long?, source: BehaviorSource?): CharSequence? = when {
        generation != null && generation != A11yDetection.settingsGeneration ->
            localized(R.string.biometriccompat_behavior_error_accessibility)
        BiometricPromptCompat.hasDetectedRuntimeHooks() ||
            source != null && !BehaviorInputDevices.read(context).supports(source) ->
            localized(R.string.biometriccompat_behavior_help_unavailable)
        else -> null
    }

    private fun finishWithError(
        callback: AuthenticationCallback,
        error: Int,
        message: CharSequence
    ) {
        callback.onAuthenticationError(error, message)
    }

    private fun lockoutMessage(error: Int): CharSequence {
        return when (error) {
            CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE -> localized(R.string.biometriccompat_behavior_help_unavailable)
            CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT ->
                localized(R.string.biometriccompat_behavior_help_lockout_permanent)
            CUSTOM_BIOMETRIC_ERROR_LOCKOUT ->
                localized(R.string.biometriccompat_behavior_help_lockout)
            else -> localized(R.string.biometriccompat_behavior_help_unavailable)
        }
    }

    private fun localized(id: Int, vararg formatArgs: Any?): String {
        return LocalizationHelper.getLocalizedString(context, id, *formatArgs)
    }

    private companion object {
        val WORKER = newSoftwareBiometricWorker("BehaviorBiometricManager")
        const val IS_ENROLLMENT_KEY = "is_enrollment"
        const val ENROLLMENT_TAG_KEY = "enrollment_tag"
        const val LOCKOUT_STORAGE_NAME = "behavior_lockout"
        const val RESULT_DELAY_MS = 500L
        const val MAX_INTER_EVENT_GAP_MS = 2_000L

        val LOCKOUT_POLICY = LockoutPolicy(
            maxFailedAttemptsBeforeLockout = 5,
            maxTemporaryLockoutsBeforePermanent = 5,
            lockoutDurationMs = 30_000L
        )
    }
}
