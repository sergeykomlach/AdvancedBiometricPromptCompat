package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import dev.skomlach.common.storage.ProtectedStorageUnavailableException

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback
import dev.skomlach.biometric.compat.custom.newSoftwareBiometricWorker
import android.os.SystemClock
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareBiometricDeferredInitialization
import dev.skomlach.biometric.compat.custom.SoftwareBiometricInitializationState
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityProfile
import dev.skomlach.biometric.sherpaonnx.R
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.storage.SharedPreferenceProvider
import dev.skomlach.common.translate.LocalizationHelper
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.atomic.AtomicInteger

class SherpaOnnxBiometricManager(
    private val context: Context,
    private val store: VoiceTemplateStore = VoiceTemplateStore(),
    private val engine: VoiceEngine = SherpaOnnxVoiceEngine(context.applicationContext),
    private val modulePriority: Int = PRIORITY_BELOW_SYSTEM_HARDWARE
) : AbstractSoftwareBiometricManager(), SoftwareBiometricDeferredInitialization {

    override val initializationState: SoftwareBiometricInitializationState
        get() = (engine as? SoftwareBiometricDeferredInitialization)?.initializationState
            ?: SoftwareBiometricInitializationState.READY

    override val biometricType: BiometricType = BiometricType.BIOMETRIC_VOICE
    override val supportsStagedEnrollment: Boolean = true
    override val priority: Int = modulePriority
    override val securityProfile: SoftwareBiometricSecurityProfile =
        SoftwareBiometricSecurityProfile.passiveCompatibility(BiometricType.BIOMETRIC_VOICE)
    // PCM may originate from the caller. Phrase metadata and duplicate hashes do not prove liveness.
    override val trustedCaptureForAuthentication: Boolean = false

    private val worker = newSoftwareBiometricWorker("SherpaOnnxBiometricManager")

    internal fun closeRuntime() {
        worker.execute { (engine as? SherpaOnnxVoiceEngine)?.closeRuntime() }
    }
    @Volatile private var activeOperation: SoftwareBiometricWorkSession? = null
    private var activeCallback: SoftwareBiometricWorkerCallback? = null
    private var lastProbeFingerprint: Long? = null
    private var lastProbeAtMs: Long = 0L
    private val prefs by lazy {
        SharedPreferenceProvider.getProtectedPreferences(LOCKOUT_STORAGE_NAME)
    }

    override fun getTimeoutMessage(): CharSequence =
        localized(R.string.biometriccompat_voice_help_timeout)

    override fun resetLockOut() {
        resetTemporaryLockoutState(prefs)
    }

    override fun resetPermanentLockOut() {
        resetPermanentLockoutState(prefs)
    }

    override fun getPermissions(): List<String> = listOf(Manifest.permission.RECORD_AUDIO)

    override fun getLockoutError(): Int? =
        if (pendingCaptureLockouts.get() != 0) CUSTOM_BIOMETRIC_ERROR_LOCKOUT
        else getStoredLockoutError(prefs, LOCKOUT_POLICY)

    internal fun triggerAutoCaptureLockout(deliver: (VoiceLockoutOutcome) -> Unit) {
        pendingCaptureLockouts.incrementAndGet()
        worker.execute {
            val outcome = try {
                forceLockout(prefs, LOCKOUT_POLICY)
                voiceLockoutOutcomeForError(
                    getStoredLockoutError(prefs, LOCKOUT_POLICY) ?: CUSTOM_BIOMETRIC_ERROR_LOCKOUT
                )
            } catch (error: ProtectedStorageUnavailableException) {
                e(error, "Voice lockout storage unavailable")
                voiceLockoutOutcomeForError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE)
            } finally {
                pendingCaptureLockouts.decrementAndGet()
            }
            ExecutorHelper.post { deliver(outcome) }
        }
    }

    override fun isHardwareDetected(): Boolean {
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) &&
            (initializationState == SoftwareBiometricInitializationState.NEW ||
                initializationState == SoftwareBiometricInitializationState.PREPARING ||
                engine.isAvailable())
    }

    // Stored profiles keep the route discoverable so incompatible profiles receive repair guidance.
    // Authentication still requires a matching identity; this is not an engine-readiness signal.
    override fun hasEnrolledBiometric(): Boolean = getEnrolls().isNotEmpty()

    /** Use this after preparation to distinguish saved profiles from usable profiles. */
    fun getEnrollmentStatus(): VoiceEnrollmentStatus = store.enrollmentStatus(templateIdentity())

    override fun prepareForAuthentication(callback: PreparationCallback) {
        val resultHandler = Handler(Looper.getMainLooper())
        worker.execute {
            val ready = prepareVoiceEngine(engine)
            resultHandler.post {
                if (ready) callback.onPrepared()
                else callback.onPreparationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_voice_help_unavailable))
            }
        }
    }

    internal fun checkEnrollment(deliver: (dev.skomlach.biometric.compat.AuthenticationResult?) -> Unit) {
        worker.execute {
            val problem = enrollmentProblem()
            ExecutorHelper.post { deliver(problem) }
        }
    }

    private fun enrollmentProblem(): dev.skomlach.biometric.compat.AuthenticationResult? {
        val status = try {
            getEnrollmentStatus()
        } catch (_: Exception) {
            VoiceEnrollmentStatus.ENGINE_NOT_READY
        } catch (_: LinkageError) {
            VoiceEnrollmentStatus.ENGINE_NOT_READY
        }
        val messageId = when (status) {
            VoiceEnrollmentStatus.READY -> return null
            VoiceEnrollmentStatus.NOT_ENROLLED -> R.string.biometriccompat_voice_help_not_registered
            VoiceEnrollmentStatus.REENROLLMENT_REQUIRED -> R.string.biometriccompat_voice_help_reenrollment_required
            VoiceEnrollmentStatus.ENGINE_NOT_READY -> R.string.biometriccompat_voice_help_unavailable
        }
        return dev.skomlach.biometric.compat.AuthenticationResult(
            type = biometricType,
            reason = if (status == VoiceEnrollmentStatus.ENGINE_NOT_READY)
                AuthenticationFailureReason.HARDWARE_UNAVAILABLE
            else AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED,
            description = localized(messageId)
        )
    }

    override fun getEnrollmentSnapshot(): SoftwareBiometricEnrollment =
        SoftwareBiometricEnrollment.read { getEnrolls() }

    override fun getManagers(): Set<Any> = setOf(this, engine)

    @Synchronized
    override fun remove(extra: Bundle?) {
        activeCallback?.onAuthenticationCancelled()
        store.remove(extra?.getString(ENROLLMENT_TAG_KEY))
    }

    override fun getEnrollBundle(name: String?): Bundle {
        return Bundle().apply {
            putBoolean(IS_ENROLLMENT_KEY, true)
            putString(ENROLLMENT_TAG_KEY, store.sanitizeTag(name))
        }
    }

    // Complete membership must not change while a model is preparing or after a model update.
    override fun getEnrolls(): Collection<String> = store.templateNames()

    private fun templateIdentity(): String? = voiceEnrollmentIdentity(engine)

    @Synchronized
    override fun authenticate(
        crypto: CryptoObject?,
        flags: Int,
        cancel: CancellationSignal?,
        callback: AuthenticationCallback?,
        handler: Handler?,
        extra: Bundle?
    ) {
        activeCallback?.onAuthenticationCancelled()
        val session = store.newWorkSession().also { activeOperation = it }
        val resultHandler = handler ?: Handler(Looper.getMainLooper())
        val workerCallback = SoftwareBiometricWorkerCallback(session, resultHandler, callback) {
            synchronized(this) {
                if (activeOperation === session) {
                    activeOperation = null
                    activeCallback = null
                }
            }
        }
        activeCallback = workerCallback
        cancel?.setOnCancelListener(workerCallback::onAuthenticationCancelled)
        // Snapshot bounded PCM arrays before returning ownership of the Bundle to the caller.
        val samples = VoiceSample.fromBundleSamples(extra)
        val isEnrollment = extra?.getBoolean(IS_ENROLLMENT_KEY, false) == true
        val enrollmentTag = extra?.getString(ENROLLMENT_TAG_KEY)
        val queued = session.enqueueCapture(worker) {
            try {
                authenticateWithStorage(session, crypto, workerCallback, samples, isEnrollment, enrollmentTag)
            } catch (error: Exception) {
                e(error, "Voice authentication unavailable")
                finishWithError(workerCallback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_voice_help_unavailable))
            } catch (error: LinkageError) {
                e(error, "Voice runtime unavailable")
                finishWithError(workerCallback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    localized(R.string.biometriccompat_voice_help_unavailable))
            }
        }
        if (!queued) {
            finishWithError(workerCallback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_voice_help_unavailable))
        }
    }

    private fun authenticateWithStorage(
        session: SoftwareBiometricWorkSession,
        crypto: CryptoObject?,
        callback: AuthenticationCallback?,
        samples: List<VoiceSample>,
        isEnrollment: Boolean,
        enrollmentTag: String?
    ) {
        if (!session.isActive) return

        val lockoutError = getLockoutError()
        if (lockoutError != null) {
            finishWithError(callback, lockoutError, lockoutMessage(lockoutError))
            return
        }

        if (!isHardwareDetected()) {
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT,
                localized(R.string.biometriccompat_voice_help_unavailable)
            )
            return
        }

        if (!isEnrollment && !store.hasTemplate()) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC,
                localized(R.string.biometriccompat_voice_help_not_registered))
            return
        }

        if (!prepareVoiceEngine(engine)) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_voice_help_unavailable))
            return
        }
        if (!session.isActive) return
        if (!isEnrollment) {
            enrollmentProblem()?.let { problem ->
                finishWithError(callback,
                    if (problem.reason == AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
                        CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE else CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC,
                    problem.description ?: localized(R.string.biometriccompat_voice_help_unavailable))
                return
            }
        }

        if (!hasRecordAudioPermission()) {
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                localized(R.string.biometriccompat_voice_help_permission_required)
            )
            return
        }

        if (samples.isEmpty()) {
            e("SherpaOnnxBiometricManager.authenticate sample=missing_or_incomplete")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_voice_help_sample_required)
            )
            return
        }
        val sample = samples.first()

        val trustIssue = samples
            .map { evaluateVoiceSampleTrust(it, allowPrecomputedEmbedding = false) }
            .firstOrNull { it != VoiceSampleTrustDecision.ACCEPT }
        if (trustIssue != null) {
            e("SherpaOnnxBiometricManager.authenticate rejected_untrusted_input=$trustIssue")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_voice_help_sample_required)
            )
            return
        }

        val sampleQualityIssue = samples
            .map { it.qualityIssue() }
            .firstOrNull { it != VoiceQualityIssue.NONE }
            ?: VoiceQualityIssue.NONE
        if (sampleQualityIssue != VoiceQualityIssue.NONE) {
            e("SherpaOnnxBiometricManager.authenticate quality=$sampleQualityIssue samples=${samples.size}")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                qualityMessage(sampleQualityIssue)
            )
            return
        }

        val sampleFingerprints = samples.map(::fingerprintVoiceSample)
        val hasMissingFingerprint = sampleFingerprints.any { it == null }
        val hasDuplicateSamples = sampleFingerprints.size != sampleFingerprints.toSet().size
        if (hasMissingFingerprint || hasDuplicateSamples) {
            e(
                "SherpaOnnxBiometricManager.authenticate replay_risk=" +
                    "missing=$hasMissingFingerprint duplicate=$hasDuplicateSamples"
            )
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                qualityMessage(VoiceQualityIssue.SAMPLE_REPLAY_RISK)
            )
            return
        }

        val currentFingerprint = sampleFingerprints.first() ?: return
        val nowMs = SystemClock.elapsedRealtime()
        if (!isEnrollment && evaluateVoiceReplay(
                previousFingerprint = lastProbeFingerprint,
                currentFingerprint = currentFingerprint,
                nowMs = nowMs,
                previousAtMs = lastProbeAtMs,
                freshnessWindowMs = REPLAY_FRESHNESS_WINDOW_MS
            ) == VoiceReplayDecision.REJECT_REPLAY
        ) {
            e("SherpaOnnxBiometricManager.authenticate replay_risk=recent_duplicate")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                qualityMessage(VoiceQualityIssue.SAMPLE_REPLAY_RISK)
            )
            return
        }
        lastProbeFingerprint = currentFingerprint
        lastProbeAtMs = nowMs

        val identity = templateIdentity()
        if (identity.isNullOrBlank()) {
            finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
                localized(R.string.biometriccompat_voice_help_unavailable))
            return
        }
        val embeddingResults = samples.map {
            if (!session.isActive) return
            engine.extractEmbedding(it)
        }
        if (!session.isActive) return
        val preprocessMetrics = embeddingResults
            .mapNotNull { it?.preprocessMetrics }
            .joinToString(separator = ";") { it.toLogString() }
        val embeddingQualityIssue = embeddingResults
            .map { it?.qualityIssue ?: VoiceQualityIssue.SAMPLE_MISSING }
            .firstOrNull { it != VoiceQualityIssue.NONE }
            ?: VoiceQualityIssue.NONE
        val embeddings = embeddingResults
            .mapNotNull { it?.embedding?.takeIf { embedding -> embedding.isValidEmbedding() } }
        val featureBatches = embeddingResults
            .map { it?.featureFrames.orEmpty() }
        if (embeddings.size != samples.size || embeddingQualityIssue != VoiceQualityIssue.NONE) {
            e("SherpaOnnxBiometricManager.authenticate embedding_quality=$embeddingQualityIssue metrics=$preprocessMetrics")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                qualityMessage(embeddingQualityIssue)
            )
            return
        }

        if (isEnrollment) {
            val normalizedTag = store.sanitizeTag(enrollmentTag) ?: java.util.UUID.randomUUID().toString()
            val trained = trainVoiceTemplates(normalizedTag, sample.phrase, embeddings, featureBatches)
            if (trained.isEmpty()) {
                finishWithError(callback, CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                    qualityMessage(VoiceQualityIssue.EMBEDDING_INVALID))
                return
            }
            val tag = session.runIfActive {
                val savedTag = store.saveTrained(normalizedTag, trained, identity)
                resetTemporaryLockoutState(prefs)
                savedTag
            } ?: return
            e(
                "SherpaOnnxBiometricManager.enroll quality=OK samples=${embeddings.size} " +
                    "featureBatches=${featureBatches.size} featureFrames=${featureBatches.sumOf { it.size }} " +
                    "metrics=$preprocessMetrics"
            )
            finishWithSuccess(
                callback,
                crypto,
                localized(R.string.biometriccompat_voice_help_enrolled, tag)
            )
            return
        }

        val embedding = embeddings.first()
        val probeFrames = embeddingResults.firstOrNull()?.featureFrames.orEmpty()

        val templates = store.loadTemplates(identity)
        if (templates.isEmpty()) {
            e("SherpaOnnxBiometricManager.authenticate templates=0")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC,
                localized(if (store.hasTemplate()) R.string.biometriccompat_voice_help_reenrollment_required
                    else R.string.biometriccompat_voice_help_not_registered)
            )
            return
        }

        val phraseRequired = isVoicePhraseRequired(templates.map { it.phrase })
        val matchingTemplates = templates.filter { template ->
            !phraseRequired || evaluateVoicePhraseChallenge(template.phrase, sample.phrase) ==
                VoicePhraseChallengeDecision.ACCEPT
        }
        if (matchingTemplates.isEmpty()) {
            val phraseChallenge = templates
                .map { template -> evaluateVoicePhraseChallenge(template.phrase, sample.phrase) }
                .firstOrNull { it != VoicePhraseChallengeDecision.ACCEPT }
                ?: VoicePhraseChallengeDecision.REJECT_MISSING_PHRASE
            e("SherpaOnnxBiometricManager.authenticate phrase_challenge=$phraseChallenge")
            finishWithError(
                callback,
                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                localized(R.string.biometriccompat_voice_help_not_matched)
            )
            return
        }
        val bestMatch = matchingTemplates
            .groupBy { it.tag }
            .values
            .map { enrolledTemplates ->
                matchVoiceTemplatesDetailed(enrolledTemplates, embedding, probeFrames, TOP_K_TEMPLATES)
            }
            .maxByOrNull { it.score }
            ?: VoiceTemplateMatch(0f, VoiceMatchMethod.NONE, 0, 0, probeFrames.size, null)

        e(
            "SherpaOnnxBiometricManager.authenticate templates=${templates.size} " +
                "candidates=${matchingTemplates.size} " +
                "method=${bestMatch.method} score=${bestMatch.score} threshold=$MATCH_THRESHOLD " +
                "probeFrames=${bestMatch.probeFrameCount} gmmModels=${bestMatch.gmmModelCount} " +
                "metrics=$preprocessMetrics " +
                "gmm=${bestMatch.gmmDetails?.toLogString().orEmpty()}"
        )
        if (bestMatch.score >= MATCH_THRESHOLD) {
            session.runIfActive { resetTemporaryLockoutState(prefs) } ?: return
            finishWithSuccess(
                callback,
                crypto,
                localized(R.string.biometriccompat_voice_help_accepted)
            )
        } else {
            session.runIfActive { recordFailedAttempt(prefs, LOCKOUT_POLICY) } ?: return
            val updatedLockout = getLockoutError()
            if (updatedLockout != null) {
                finishWithError(callback, updatedLockout, lockoutMessage(updatedLockout))
            } else {
                finishWithError(
                    callback,
                    CUSTOM_BIOMETRIC_ERROR_VENDOR,
                    localized(R.string.biometriccompat_voice_help_not_matched)
                )
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            context.packageManager.checkPermission(
                Manifest.permission.RECORD_AUDIO,
                context.packageName
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun qualityMessage(issue: VoiceQualityIssue): CharSequence {
        return when (issue) {
            VoiceQualityIssue.NONE -> localized(R.string.biometriccompat_voice_help_sample_valid)
            VoiceQualityIssue.SAMPLE_MISSING ->
                localized(R.string.biometriccompat_voice_help_sample_missing)
            VoiceQualityIssue.SAMPLE_RATE_TOO_LOW ->
                localized(R.string.biometriccompat_voice_help_sample_rate_low)
            VoiceQualityIssue.SAMPLE_TOO_SHORT ->
                localized(R.string.biometriccompat_voice_help_sample_short)
            VoiceQualityIssue.SAMPLE_TOO_LONG ->
                localized(R.string.biometriccompat_voice_help_sample_long)
            VoiceQualityIssue.SAMPLE_TOO_QUIET ->
                localized(R.string.biometriccompat_voice_help_sample_quiet)
            VoiceQualityIssue.SAMPLE_TOO_FLAT ->
                localized(R.string.biometriccompat_voice_help_sample_flat)
            VoiceQualityIssue.SAMPLE_CLIPPED ->
                localized(R.string.biometriccompat_voice_help_sample_clipped)
            VoiceQualityIssue.SAMPLE_REPLAY_RISK ->
                localized(R.string.biometriccompat_voice_help_sample_replay_risk)
            VoiceQualityIssue.EMBEDDING_INVALID ->
                localized(R.string.biometriccompat_voice_help_embedding_invalid)
        }
    }

    private fun finishWithSuccess(
        callback: AuthenticationCallback?,
        crypto: CryptoObject?,
        helpMessage: CharSequence
    ) {
        callback?.onAuthenticationHelp(CUSTOM_BIOMETRIC_ACQUIRED_GOOD, helpMessage)
        callback?.onAuthenticationSucceeded(AuthenticationResult(crypto))
    }

    private fun finishWithError(
        callback: AuthenticationCallback?,
        error: Int,
        message: CharSequence
    ) {
        callback?.onAuthenticationError(error, message)
    }

    private fun lockoutMessage(error: Int): CharSequence {
        return when (error) {
            CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE -> localized(R.string.biometriccompat_voice_help_unavailable)
            CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT ->
                localized(R.string.biometriccompat_voice_help_lockout_permanent)
            CUSTOM_BIOMETRIC_ERROR_LOCKOUT ->
                localized(R.string.biometriccompat_voice_help_lockout)
            else -> localized(R.string.biometriccompat_voice_help_unavailable)
        }
    }

    private fun localized(id: Int, vararg formatArgs: Any?): String {
        return LocalizationHelper.getLocalizedString(context, id, *formatArgs)
    }

    internal companion object {
        private val pendingCaptureLockouts = AtomicInteger(0)
        private const val IS_ENROLLMENT_KEY = "is_enrollment"
        private const val ENROLLMENT_TAG_KEY = "enrollment_tag"
        private const val LOCKOUT_STORAGE_NAME = "sherpa_onnx_voice_lockout"
        private const val MATCH_THRESHOLD = 0.78f
        private const val TOP_K_TEMPLATES = 3
        private const val REPLAY_FRESHNESS_WINDOW_MS = 30_000L


        private val LOCKOUT_POLICY = LockoutPolicy(
            maxFailedAttemptsBeforeLockout = 5,
            maxTemporaryLockoutsBeforePermanent = 5,
            lockoutDurationMs = 30_000L
        )
    }
}

private fun GmmConfidenceDetails.toLogString(): String {
    return "avgLL=$averageLogLikelihood enrollLL=$enrollmentLogLikelihood " +
        "drop=$likelihoodDrop allowedDrop=$allowedDrop components=$componentCount"
}

