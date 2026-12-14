package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.os.Build
import androidx.annotation.WorkerThread
import dalvik.system.BaseDexClassLoader
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import org.tensorflow.lite.Interpreter
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

enum class TfBackend {
    GPU,
    CPU
}

data class TfBackendSelection(
    val backend: TfBackend,
    val threads: Int,
    val reason: String
)

data class TfBackendRationality(
    val selection: TfBackendSelection,
    val antiSpoofingAllowed: Boolean,
    val maxRecommendedAntiSpoofingMs: Long,
    val reason: String
)

data class EffectiveTensorFlowFaceConfig(
    val base: TensorFlowFaceConfig,
    val deviceClass: DevicePerformanceClass,
    val profile: TensorFlowPerformanceProfile,
    val recognitionBackendPreference: TensorFlowBackendPreference,
    val antiSpoofingBackendPreference: TensorFlowBackendPreference,
    val antiSpoofingMode: AntiSpoofingMode,
    val antiSpoofingEnabled: Boolean,
    val maxDistanceThreshold: Float,
    val requiredConsecutiveMatches: Int,
    val maxHeadAngleX: Float,
    val maxHeadAngleY: Float,
    val minFaceSizePx: Int,
    val minBrightnessLuma: Int,
    val minLaplacianScore: Int,
    val recognitionCropScale: Float,
    val livenessCropScale: Float,
    val antiSpoofingScoreThreshold: Float,
    val antiSpoofingWindowSize: Int,
    val antiSpoofingMinFramesToDecide: Int,
    val antiSpoofingFrameStride: Int,
    val antiSpoofingWarmupMatches: Int,
    val antiSpoofingOnEnrollment: Boolean,
    val antiSpoofingOnAuthentication: Boolean,
    val errorCooldownMs: Long,
    val maxFailedAttemptsBeforeLockout: Int,
    val maxTemporaryLockoutsBeforePermanent: Int,
    val lockoutDurationMs: Long,
    val countFailedAttemptsForDistantMismatches: Boolean,
    val mismatchGraceDistanceDelta: Float,
    val recognitionCpuThreads: Int?,
    val antiSpoofingCpuThreads: Int?
)

object TfLiteBackendHelper {
    private const val TAG = "TfLiteBackendHelper"
    private const val MAX_DYNAMIC_CPU_THREADS = 6

    private val cachedSelections = ConcurrentHashMap<String, TfBackendSelection>()

    internal fun hasBundledCpuRuntime(): Boolean {
        val loader = Interpreter::class.java.classLoader as? BaseDexClassLoader ?: return true
        return loader.findLibrary("LiteRt") != null
    }

    /** Compatibility entry point for callers using the CPU-only LiteRT Interpreter. */
    fun createOptions(selection: TfBackendSelection): Interpreter.Options =
        Interpreter.Options().setNumThreads(cpuThreadCount(selection, null))

    internal fun cpuThreadCount(selection: TfBackendSelection, fallbackThreads: Int?): Int =
        (if (selection.backend == TfBackend.CPU) selection.threads
        else fallbackThreads ?: fallbackCpuThreads()).coerceAtLeast(1)

    /** May query EGL on first use. This policy does not select the inference backend. */
    @WorkerThread
    fun detectDevicePerformanceClass(config: TensorFlowFaceConfig): DevicePerformanceClass =
        detectDevicePerformanceClass(config, Build.VERSION.SDK_INT, availableCpuCores(), ::checkLegacyGpuSupport)

    private fun detectDevicePerformanceClass(
        config: TensorFlowFaceConfig,
        sdk: Int,
        cores: Int,
        wasGpuDelegateSupported: () -> Boolean
    ): DevicePerformanceClass {
        config.forceDeviceClass?.let { return it }
        return when {
            sdk >= Build.VERSION_CODES.P && cores >= 8 && wasGpuDelegateSupported() ->
                DevicePerformanceClass.HIGH_END
            sdk >= Build.VERSION_CODES.O && cores >= 4 -> DevicePerformanceClass.MID_RANGE
            else -> DevicePerformanceClass.LOW_END
        }
    }

    private fun checkLegacyGpuSupport(): Boolean = try {
        val snapshot = ByteArray(LegacyFaceTfGpuCompatibility.SNAPSHOT_SIZE)
        val assets = AndroidContext.appContext.assets
        DataInputStream(assets.open(LegacyFaceTfGpuCompatibility.ASSET_PATH)).use { input ->
            input.readFully(snapshot)
            check(input.read() == -1) { "Unexpected FaceTF compatibility snapshot size" }
        }
        LegacyFaceTfGpuCompatibility.isSupported(snapshot, readLegacyFaceTfGpuDeviceInfo())
    } catch (error: IOException) {
        LogCat.logException(error)
        false
    } catch (error: RuntimeException) {
        LogCat.logException(error)
        false
    } catch (error: LinkageError) {
        LogCat.logException(error)
        false
    }

    @WorkerThread
    fun resolveEffectiveConfig(base: TensorFlowFaceConfig): EffectiveTensorFlowFaceConfig =
        resolveEffectiveConfig(base, Build.VERSION.SDK_INT, availableCpuCores(), ::checkLegacyGpuSupport)

    // The manager only distinguishes low-end from GPU candidates. Do not initialize EGL
    // for the legacy high/mid label before the CPU can start processing frames.
    @JvmSynthetic
    internal fun resolveRuntimeConfig(base: TensorFlowFaceConfig): EffectiveTensorFlowFaceConfig =
        resolveEffectiveConfig(base, Build.VERSION.SDK_INT, availableCpuCores()) { false }

    internal fun resolveEffectiveConfig(
        base: TensorFlowFaceConfig,
        sdk: Int,
        cores: Int,
        wasGpuDelegateSupported: () -> Boolean
    ): EffectiveTensorFlowFaceConfig {
        val deviceClass = detectDevicePerformanceClass(base, sdk, cores, wasGpuDelegateSupported)
        val profile = if (base.performanceProfile == TensorFlowPerformanceProfile.AUTO) {
            TensorFlowPerformanceProfile.BALANCED
        } else {
            base.performanceProfile
        }

        // Preserve the stronger legacy preset on every device. Hardware capability may
        // influence scheduling and backend choice, never the evidence needed to pass.
        val modernPolicy = base.allowAdaptiveDeviceTuning && base.strictPolicyOnModernDevices
        val strict = profile == TensorFlowPerformanceProfile.STRICT
        val extraEvidence = modernPolicy || strict
        val distanceReduction = (if (modernPolicy) 0.02f else 0f) + (if (strict) 0.02f else 0f)
        val minFaceIncrease = (if (modernPolicy) 16 else 0) + (if (strict) 10 else 0)
        val brightnessIncrease = (if (modernPolicy) 4 else 0) + (if (strict) 4 else 0)
        val angleLimit = if (modernPolicy) 20f else 35f
        // The challenge uses the allowed yaw as a ceiling for its requested turn.
        val minimumYawLimit = if (base.faceChallengeEnabled) 10f else 0f
        val scoreLimit = base.antiSpoofingScoreThreshold.coerceAtMost(MINI_FAS_NET_MAX_SPOOF_SCORE)
        val minimumVotes = if (extraEvidence) max(base.antiSpoofingMinFramesToDecide, 4)
            else base.antiSpoofingMinFramesToDecide
        // Raising the vote requirement must never increase the number of dissenting frames
        // a caller permits. In particular, a unanimous window must stay unanimous.
        val windowSize = if (minimumVotes > base.antiSpoofingMinFramesToDecide) {
            val dissent = base.antiSpoofingWindowSize - base.antiSpoofingMinFramesToDecide
            max(base.antiSpoofingWindowSize, minimumVotes + dissent.coerceAtMost(2))
        } else base.antiSpoofingWindowSize
        val antiMode = if (base.antiSpoofingMode == AntiSpoofingMode.AUTO) {
            // Only collect evidence for the identity bound to this window.
            AntiSpoofingMode.AFTER_CANDIDATE
        } else base.antiSpoofingMode

        return EffectiveTensorFlowFaceConfig(
            base = base,
            deviceClass = deviceClass,
            profile = profile,
            recognitionBackendPreference = base.backendPreference,
            antiSpoofingBackendPreference = base.backendPreference,
            antiSpoofingMode = antiMode,
            antiSpoofingEnabled = base.antiSpoofingEnabled,
            maxDistanceThreshold = (base.maxDistanceThresholds - distanceReduction).coerceAtLeast(0.5f),
            requiredConsecutiveMatches = if (extraEvidence) max(base.requiredConsecutiveMatches, 3)
                else base.requiredConsecutiveMatches,
            maxHeadAngleX = base.maxHeadAngleX.coerceAtMost(angleLimit),
            maxHeadAngleY = base.maxHeadAngleY.coerceIn(minimumYawLimit, angleLimit),
            minFaceSizePx = base.minFaceSizePx.coerceAtMost(Int.MAX_VALUE - minFaceIncrease) + minFaceIncrease,
            minBrightnessLuma = (base.minBrightnessLuma + brightnessIncrease).coerceAtMost(255),
            minLaplacianScore = if (modernPolicy) base.minLaplacianScore.coerceAtMost(Int.MAX_VALUE - 100) + 100
                else base.minLaplacianScore,
            recognitionCropScale = base.recognitionCropScale,
            livenessCropScale = base.livenessCropScale,
            antiSpoofingScoreThreshold = if (strict) (scoreLimit - 0.02f).coerceAtLeast(0f) else scoreLimit,
            antiSpoofingWindowSize = windowSize,
            antiSpoofingMinFramesToDecide = minimumVotes,
            antiSpoofingFrameStride = if (extraEvidence) 1 else base.antiSpoofingFrameStride,
            antiSpoofingWarmupMatches = if (extraEvidence) max(base.antiSpoofingWarmupMatches, 2)
                else base.antiSpoofingWarmupMatches,
            antiSpoofingOnEnrollment = base.antiSpoofingOnEnrollment,
            antiSpoofingOnAuthentication = base.antiSpoofingOnAuthentication,
            errorCooldownMs = if (strict) max(base.errorCooldownMs, 2_500L) else base.errorCooldownMs,
            maxFailedAttemptsBeforeLockout = base.maxFailedAttemptsBeforeLockout,
            maxTemporaryLockoutsBeforePermanent = base.maxTemporaryLockoutsBeforePermanent,
            lockoutDurationMs = base.lockoutDurationMs,
            countFailedAttemptsForDistantMismatches = modernPolicy || base.countFailedAttemptsForDistantMismatches,
            mismatchGraceDistanceDelta = base.mismatchGraceDistanceDelta,
            recognitionCpuThreads = base.recognitionCpuThreads,
            antiSpoofingCpuThreads = base.antiSpoofingCpuThreads
        )
    }

    fun chooseRecognitionBackend(
        config: EffectiveTensorFlowFaceConfig,
        cacheKey: String = "Recognition"
    ): TfBackendSelection {
        val finalCacheKey =
            "$cacheKey-${config.deviceClass}-${config.recognitionBackendPreference}-${config.recognitionCpuThreads}"
        cachedSelections[finalCacheKey]?.let { return it }

        val selection = chooseBackend(
            preference = config.recognitionBackendPreference,
            customCpuThreads = config.recognitionCpuThreads,
            purpose = "recognition",
            allowGpuOnMidRange = true
        )
        cachedSelections[finalCacheKey] = selection
        LogCat.log(TAG, "$finalCacheKey selection -> $selection")
        return selection
    }

    fun chooseAntiSpoofingBackend(
        config: EffectiveTensorFlowFaceConfig,
        cacheKey: String = "AntiSpoofing"
    ): TfBackendSelection {
        val finalCacheKey =
            "$cacheKey-${config.deviceClass}-${config.antiSpoofingBackendPreference}-${config.antiSpoofingCpuThreads}"
        cachedSelections[finalCacheKey]?.let { return it }

        val allowGpu = config.deviceClass != DevicePerformanceClass.LOW_END
        val selection = chooseBackend(
            preference = config.antiSpoofingBackendPreference,
            customCpuThreads = config.antiSpoofingCpuThreads,
            purpose = "antiSpoofing",
            allowGpuOnMidRange = allowGpu
        )
        cachedSelections[finalCacheKey] = selection
        LogCat.log(TAG, "$finalCacheKey selection -> $selection")
        return selection
    }

    fun evaluateRationality(
        selection: TfBackendSelection,
        target: String,
        config: EffectiveTensorFlowFaceConfig
    ): TfBackendRationality {
        val maxMs = computeMaxRecommendedAntiSpoofingMs(config)
        val cores = availableCpuCores()
        val allowed = !target.contains("AntiSpoof", ignoreCase = true) || config.antiSpoofingEnabled

        val reason = buildString {
            append(target)
            append(if (allowed) " is allowed" else " is disabled")
            append(" for ")
            append(selection.backend)
            append("(")
            append(selection.threads)
            append(")")
            append("; sdk=")
            append(Build.VERSION.SDK_INT)
            append(", cores=")
            append(cores)
            append(", deviceClass=")
            append(config.deviceClass)
            append(", antiMode=")
            append(config.antiSpoofingMode)
            append(", stride=")
            append(config.antiSpoofingFrameStride)
        }

        return TfBackendRationality(
            selection = selection,
            antiSpoofingAllowed = allowed,
            maxRecommendedAntiSpoofingMs = maxMs,
            reason = reason
        )
    }

    private fun chooseBackend(
        preference: TensorFlowBackendPreference,
        customCpuThreads: Int?,
        purpose: String,
        allowGpuOnMidRange: Boolean
    ): TfBackendSelection {
        val cores = availableCpuCores()
        // Actual driver and model support are checked when opening the GPU session off Main.
        val gpuSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
        val canUseGpuHeuristically =
            gpuSupported && (allowGpuOnMidRange || isModernDeviceForGpuWorkloads(cores))
        val cpuThreads = customCpuThreads ?: fallbackCpuThreads()

        return when (preference) {
            TensorFlowBackendPreference.CPU_ONLY -> TfBackendSelection(
                backend = TfBackend.CPU,
                threads = cpuThreads,
                reason = "Forced CPU for $purpose"
            )

            TensorFlowBackendPreference.GPU_ONLY -> if (gpuSupported) {
                TfBackendSelection(TfBackend.GPU, 1, "Forced GPU for $purpose")
            } else {
                TfBackendSelection(
                    TfBackend.CPU,
                    cpuThreads,
                    "GPU requested but unavailable for $purpose"
                )
            }

            TensorFlowBackendPreference.GPU_PREFERRED -> if (gpuSupported) {
                TfBackendSelection(TfBackend.GPU, 1, "Preferred GPU for $purpose")
            } else {
                TfBackendSelection(
                    TfBackend.CPU,
                    cpuThreads,
                    "Preferred GPU unavailable for $purpose"
                )
            }

            TensorFlowBackendPreference.AUTO -> if (canUseGpuHeuristically) {
                TfBackendSelection(TfBackend.GPU, 1, "Heuristic GPU-first $purpose path")
            } else {
                TfBackendSelection(TfBackend.CPU, cpuThreads, "Heuristic CPU $purpose path")
            }
        }
    }

    private fun availableCpuCores(): Int = max(Runtime.getRuntime().availableProcessors(), 1)

    private fun isModernDeviceForGpuWorkloads(cores: Int): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cores >= 4
    }

    private fun recommendedMaxCpuThreads(cores: Int): Int {
        val safeCores = max(cores, 1)
        return when {
            safeCores <= 2 -> 2
            safeCores <= 4 -> safeCores
            safeCores <= 6 -> 4
            else -> minOf(MAX_DYNAMIC_CPU_THREADS, safeCores - 1)
        }.coerceAtLeast(1)
    }

    private fun fallbackCpuThreads(): Int {
        return recommendedMaxCpuThreads(availableCpuCores()).coerceAtMost(4)
    }

    private fun computeMaxRecommendedAntiSpoofingMs(config: EffectiveTensorFlowFaceConfig): Long {
        return when (config.deviceClass) {
            DevicePerformanceClass.HIGH_END -> 36L
            DevicePerformanceClass.MID_RANGE -> 28L
            DevicePerformanceClass.LOW_END -> 20L
        }
    }
}
