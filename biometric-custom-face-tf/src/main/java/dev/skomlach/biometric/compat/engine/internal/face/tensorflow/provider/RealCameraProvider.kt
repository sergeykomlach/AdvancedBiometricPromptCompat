package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.ImageUtils
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.custom.face.tf.R
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.permissions.PermissionUtils
import dev.skomlach.common.translate.LocalizationHelper
import kotlin.math.abs

class RealCameraProvider(private val context: Context) : IFrameProvider, CaptureContinuityProvider,
    ImageReader.OnImageAvailableListener {

    companion object {
        private const val MIN_PREVIEW_LONG_EDGE = 640
        private const val MIN_PREVIEW_SHORT_EDGE = 480
        // Device callbacks must still run after a stopped capture retires its frame thread.
        private val cameraStateHandler by lazy {
            Handler(HandlerThread("TensorFlowFaceCameraState").apply { start() }.looper)
        }
    }

    private var onFrame: ((List<Face>, () -> Bitmap) -> Unit)? = null
    private var onError: ((Int, String) -> Unit)? = null
    private var onDiscontinuity: (() -> Unit)? = null
    private var captureOwner: SoftwareBiometricWorkSession? = null

    @Synchronized
    override fun setCaptureDiscontinuityListener(listener: (() -> Unit)?) {
        onDiscontinuity = listener
    }
    private var backgroundHandler: Handler? = null
    private var mlKitDetector: FaceDetector? = null

    private val cameraManager: CameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    @Volatile private var lastDiscovery: CameraDiscovery? = null
    @Volatile private var sessionSource: FaceCameraSource? = null
    private var cameraDevice: CameraDevice? = null
    private var imageReader: ImageReader? = null
    private var imageLifetime: FrameResourceLifetime? = null
    private var warmup: FaceCameraWarmup? = null
    private var captureSession: CameraCaptureSession? = null
    private var sensorOrientation: Int = 0
    private var backgroundThread: HandlerThread? = null

    private var yData = ByteArray(0)
    private var uData = ByteArray(0)
    private var vData = ByteArray(0)
    private var argbPixels = IntArray(0)

    override fun start(
        faceDetector: FaceDetector,
        frameListener: (bitmap: Bitmap, faces: List<Face>) -> Unit,
        errorListener: (code: Int, message: String) -> Unit
    ) = startWithDeferredBitmap(faceDetector, { faces, createBitmap ->
        frameListener(createBitmap(), faces)
    }, errorListener)

    /** The bitmap supplier is valid only during this callback while the image is owned. */
    @Synchronized
    internal fun startWithDeferredBitmap(
        faceDetector: FaceDetector,
        frameListener: (List<Face>, () -> Bitmap) -> Unit,
        errorListener: (code: Int, message: String) -> Unit,
        source: FaceCameraSource? = null,
        owner: SoftwareBiometricWorkSession? = null
    ) {
        if (owner != null && !owner.isActive) return
        if (backgroundThread != null) stop()
        captureOwner = owner
        if (backgroundThread == null) {
            backgroundThread = HandlerThread("TensorFlowFaceCameraProvider").apply {
                start()
                backgroundHandler = Handler(looper)
            }
        }
        this.mlKitDetector = faceDetector
        this.onFrame = frameListener
        this.onError = errorListener
        startCamera(source)
    }

    @Synchronized
    internal fun stopIfOwnedBy(owner: SoftwareBiometricWorkSession) {
        if (captureOwner !== owner) return
        onDiscontinuity = null
        stop()
    }

    @Synchronized
    override fun stop() {
        captureOwner = null
        val reader = imageReader
        val lifetime = imageLifetime
        val session = captureSession
        val camera = cameraDevice
        val handler = backgroundHandler
        val thread = backgroundThread
        imageReader = null
        imageLifetime = null
        warmup = null
        captureSession = null
        cameraDevice = null
        sessionSource = null
        backgroundHandler = null
        backgroundThread = null
        onFrame = null
        onError = null
        mlKitDetector = null

        // The provider outlives the capture. Bitmap creation holds this same monitor and
        // copies the pixels, so no queued frame still needs the conversion buffers.
        yData.fill(0)
        uData.fill(0)
        vData.fill(0)
        argbPixels.fill(0)
        yData = ByteArray(0)
        uData = ByteArray(0)
        vData = ByteArray(0)
        argbPixels = IntArray(0)

        runCatching { reader?.setOnImageAvailableListener(null, null) }.onFailure { LogCat.logException(it) }
        runCatching { session?.stopRepeating() }.onFailure { LogCat.logException(it) }
        runCatching { session?.abortCaptures() }.onFailure { LogCat.logException(it) }
        runCatching { session?.close() }.onFailure { LogCat.logException(it) }
        if (camera != null) {
            runCatching { camera.close() }.onFailure { LogCat.logException(it) }
            SensorPrivacyCheck.notifySelfCameraClosed()
        }
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        // An in-flight detector still owns its image and releases it before closing the reader.
        runCatching { lifetime?.close() }.onFailure { LogCat.logException(it) }
    }

    override fun isHardwareSupported(): Boolean = selectCaptureCamera() != null

    internal fun reportsTrustedCapture(): Boolean {
        val discovery = lastDiscovery ?: discoverCamera()
        return (sessionSource ?: discovery.source)?.trusted == true
    }

    internal fun selectCaptureCamera(): FaceCameraSource? = discoverCamera().source

    override fun isHardwareCapabilityAvailable(): Boolean {
        val discovery = lastDiscovery ?: discoverCamera()
        val packageManager = context.packageManager
        return try {
                    packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT) ||
                    packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_EXTERNAL) ||
                    packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) ||
                    discovery.cameraIdsPresent || cameraManager.cameraIdList.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCamera(source: FaceCameraSource?) {
        try {
            if (!PermissionUtils.INSTANCE.hasSelfPermissions(Manifest.permission.CAMERA)) {
                failCapture(
                    AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                    R.string.biometriccompat_tf_face_help_model_no_camera_permissions
                )
                return
            }
            val selected = source ?: selectCaptureCamera() ?: run {
                failCapture(message = R.string.biometriccompat_tf_face_help_model_no_front_camera)
                return
            }

            val cameraId = selected.cameraId
            val characteristics = cameraManager.getCameraCharacteristics(cameraId)
            if (!selected.matches(cameraId, characteristics.lensFacing, characteristics.hardwareLevel)) {
                failCapture()
                return
            }
            val map = checkNotNull(characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0

            val validSizes = map.getOutputSizes(ImageFormat.YUV_420_888).filter { isUsablePreviewSize(it) }
            if (validSizes.isEmpty()) {
                failCapture(message = R.string.biometriccompat_tf_face_help_model_camera_low_res)
                return
            }

            val previewSize = chooseFacePreviewSize(
                validSizes, characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            )
            LogCat.log(
                javaClass.simpleName,
                "Using camera preview size: ${previewSize.width}x${previewSize.height}, sensorOrientation=$sensorOrientation"
            )

            imageReader = ImageReader.newInstance(
                previewSize.width,
                previewSize.height,
                ImageFormat.YUV_420_888,
                2
            )
            val sessionReader = imageReader ?: return
            imageLifetime = FrameResourceLifetime { sessionReader.close() }
            imageReader?.setOnImageAvailableListener(this, backgroundHandler)
            sessionSource = selected

            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    synchronized(this@RealCameraProvider) {
                        if (imageReader !== sessionReader) {
                            camera.close()
                            return
                        }
                        val openedCharacteristics = runCatching {
                            cameraManager.getCameraCharacteristics(camera.id)
                        }.getOrNull()
                        if (openedCharacteristics == null ||
                            !selected.matches(camera.id, openedCharacteristics.lensFacing, openedCharacteristics.hardwareLevel)
                        ) {
                            runCatching { camera.close() }.onFailure { LogCat.logException(it) }
                            failCapture()
                            return
                        }
                        SensorPrivacyCheck.notifySelfCameraOpened()
                        cameraDevice = camera
                        createCaptureSession()
                    }
                }

                override fun onClosed(camera: CameraDevice) {
                    synchronized(this@RealCameraProvider) {
                        if (imageReader === sessionReader && cameraDevice === camera) failCapture()
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    synchronized(this@RealCameraProvider) {
                        if (isCurrentFailedDevice(camera, sessionReader)) failCapture()
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    synchronized(this@RealCameraProvider) {
                        if (!isCurrentFailedDevice(camera, sessionReader)) return
                        failCapture(
                            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                            R.string.biometriccompat_tf_face_help_camera_error,
                            error
                        )
                    }
                }
            }, cameraStateHandler)
        } catch (error: Exception) {
            LogCat.logException(error)
            failCapture()
        }
    }

    private fun isCurrentFailedDevice(camera: CameraDevice, reader: ImageReader): Boolean {
        // Errors can arrive before onOpened or after stop has detached the old attempt.
        if (cameraDevice !== camera) runCatching { camera.close() }.onFailure { LogCat.logException(it) }
        return imageReader === reader
    }

    private fun createCaptureSession() {
        try {
            val sessionReader = imageReader ?: return
            val surface = sessionReader.surface
            val requestBuilder =
                cameraDevice?.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)?.apply {
                    addTarget(surface)
                } ?: return

            cameraDevice?.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        synchronized(this@RealCameraProvider) {
                            if (imageReader !== sessionReader) {
                                session.close()
                                return
                            }
                            captureSession = session
                            try {
                                val startup = FaceCameraWarmup()
                                warmup = startup
                                session.setRepeatingRequest(
                                    requestBuilder.build(),
                                    startup,
                                    backgroundHandler
                                )
                            } catch (e: Exception) {
                                LogCat.logException(e)
                                failCapture()
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        synchronized(this@RealCameraProvider) {
                            session.close()
                            if (imageReader === sessionReader) failCapture()
                        }
                    }
                },
                cameraStateHandler
            )
        } catch (e: Exception) {
            LogCat.logException(e)
            failCapture()
        }
    }

    private fun failCapture(
        code: Int = AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
        message: Int = R.string.biometriccompat_tf_face_help_model_error_generic,
        vararg formatArgs: Any
    ) {
        val notify = onError
        stop()
        notify?.invoke(code, LocalizationHelper.getLocalizedString(context, message, *formatArgs))
    }

    @Synchronized
    override fun onImageAvailable(reader: ImageReader?) {
        if (reader == null || reader !== imageReader) return
        val lifetime = imageLifetime ?: return
        val detector = mlKitDetector ?: return
        val image = try {
            lifetime.acquireFrame { reader.acquireLatestImage() }
        } catch (e: Exception) {
            LogCat.logException(e)
            onDiscontinuity?.invoke()
            null
        } ?: return

        val task = try {
            val startup = warmup
            if (startup != null) {
                if (!startup.acceptsFrame(image.timestamp, SystemClock.elapsedRealtime())) {
                    lifetime.completeFrame { image.close() }
                    return
                }
                warmup = null
            }
            detector.process(InputImage.fromMediaImage(image, sensorOrientation))
        } catch (e: Exception) {
            lifetime.completeFrame { image.close() }
            LogCat.logException(e)
            onDiscontinuity?.invoke()
            return
        }
        // This executor outlives the camera HandlerThread, so stop() cannot discard
        // the completion callback and leak an acquired image/reader.
        task.addOnCompleteListener(ExecutorHelper.backgroundExecutor) { result ->
            try {
                synchronized(this) {
                    if (reader !== imageReader || !lifetime.isOpen()) return@synchronized
                    if (result.isSuccessful) {
                        val faces = result.result
                        if (faces.isEmpty()) {
                            onDiscontinuity?.invoke()
                            return@synchronized
                        }
                        var bitmap: Bitmap? = null
                        try {
                            onFrame?.invoke(faces) { createImageBitmap(image).also { bitmap = it } }
                        } catch (error: Throwable) {
                            bitmap?.takeUnless { it.isRecycled }?.recycle()
                            throw error
                        }
                    } else {
                        result.exception?.let { LogCat.logException(it) }
                        onDiscontinuity?.invoke()
                    }
                }
            } catch (e: Exception) {
                LogCat.logException(e)
                synchronized(this) {
                    if (reader === imageReader && lifetime.isOpen()) onDiscontinuity?.invoke()
                }
            } finally {
                lifetime.completeFrame { image.close() }
            }
        }
    }

    private fun createImageBitmap(image: android.media.Image): Bitmap {
        val width = image.width
        val height = image.height
        val planes = image.planes
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer

        if (yData.size != yBuffer.remaining()) yData = ByteArray(yBuffer.remaining())
        if (uData.size != uBuffer.remaining()) uData = ByteArray(uBuffer.remaining())
        if (vData.size != vBuffer.remaining()) vData = ByteArray(vBuffer.remaining())
        yBuffer.get(yData)
        uBuffer.get(uData)
        vBuffer.get(vData)

        if (argbPixels.size != width * height) argbPixels = IntArray(width * height)
        ImageUtils.convertYUV420ToARGB8888(
            yData, uData, vData, width, height,
            planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride, argbPixels
        )

        val original = Bitmap.createBitmap(argbPixels, width, height, Bitmap.Config.ARGB_8888)
        var rotated: Bitmap? = null
        try {
            val matrix = Matrix().apply { postRotate(sensorOrientation.toFloat()) }
            return Bitmap.createBitmap(original, 0, 0, width, height, matrix, true).also { rotated = it }
        } finally {
            if (rotated !== original) original.recycle()
        }
    }

    private fun discoverCamera(): CameraDiscovery {
        val cameraIds = try {
            cameraManager.cameraIdList
        } catch (_: Exception) {
            emptyArray()
        }
        val sources = cameraIds.mapNotNull { id ->
            try {
                val characteristics = cameraManager.getCameraCharacteristics(id)
                FaceCameraSource.from(id, characteristics.lensFacing, characteristics.hardwareLevel)
                    ?.takeIf { hasUsablePreviewOutput(characteristics) }
            } catch (_: Exception) {
                // An external camera may have disconnected during enumeration.
                null
            }
        }
        return CameraDiscovery(FaceCameraSource.preferred(sources), cameraIds.isNotEmpty())
            .also { lastDiscovery = it }
    }

    private data class CameraDiscovery(val source: FaceCameraSource?, val cameraIdsPresent: Boolean)

    private val CameraCharacteristics.lensFacing: Int?
        get() = get(CameraCharacteristics.LENS_FACING)

    private val CameraCharacteristics.hardwareLevel: Int?
        get() = get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)

    private fun hasUsablePreviewOutput(characteristics: CameraCharacteristics): Boolean {
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return false
        return map.getOutputSizes(ImageFormat.YUV_420_888)
            ?.any { isUsablePreviewSize(it) } == true
    }

    private fun isUsablePreviewSize(size: Size): Boolean {
        return maxOf(size.width, size.height) >= MIN_PREVIEW_LONG_EDGE &&
                minOf(size.width, size.height) >= MIN_PREVIEW_SHORT_EDGE
    }
}

private val Size.longEdge get() = maxOf(width, height)
private val Size.shortEdge get() = minOf(width, height)

internal fun chooseFacePreviewSize(validSizes: List<Size>, activeArray: Rect?): Size {
    // Preserve the short-axis field of view for PAD on 4:3 sensors. Stay near the 720p
    // pixel budget and avoid forcing a narrower crop on native widescreen cameras.
    val aspect = activeArray?.takeUnless { it.isEmpty }?.let {
        maxOf(it.width(), it.height()).toDouble() / minOf(it.width(), it.height())
    }
    if (aspect == null || abs(aspect - 4.0 / 3) <= abs(aspect - 16.0 / 9)) {
        validSizes.filter { it.shortEdge >= 720 && it.longEdge <= 1280 && it.longEdge * 3 == it.shortEdge * 4 }
            .minByOrNull { abs(it.width * it.height - 1280 * 720) }?.let { return it }
    }
    return validSizes.filter { it.longEdge <= 1920 && it.shortEdge <= 1080 }.ifEmpty { validSizes }.maxWith(
        compareBy<Size> { minOf(it.longEdge, 1280) * minOf(it.shortEdge, 720) }
            .thenBy { -(abs(it.longEdge - 1280) + abs(it.shortEdge - 720)) }
            .thenBy { it.width * it.height }
    )
}

/** One per capture, with results and images dispatched on the same camera handler. */
internal class FaceCameraWarmup : CameraCaptureSession.CaptureCallback() {
    private var firstFrameMs: Long? = null
    private var settledSinceNs: Long? = null
    private var finished = false

    override fun onCaptureCompleted(
        session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
    ) {
        if (finished) return
        update(
            result.get(CaptureResult.CONTROL_AE_STATE),
            result.get(CaptureResult.CONTROL_AWB_STATE),
            result.get(CaptureResult.SENSOR_TIMESTAMP)
        )
    }

    fun update(ae: Int?, awb: Int?, timestampNs: Long?) {
        // Each metadata key is optional. A reported search still has to finish.
        val exposed = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
            ae == CaptureResult.CONTROL_AE_STATE_LOCKED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        val balanced = awb == null || awb == CaptureResult.CONTROL_AWB_STATE_CONVERGED ||
            awb == CaptureResult.CONTROL_AWB_STATE_LOCKED
        settledSinceNs = if (exposed && balanced) settledSinceNs ?: timestampNs ?: 0L else null
    }

    fun acceptsFrame(timestampNs: Long, nowMs: Long): Boolean {
        if (finished) return true
        val start = firstFrameMs ?: nowMs.also { firstFrameMs = it }
        // Compare only camera timestamps with each other. Missing or stuck metadata must
        // never stall the session. Normal quality and liveness checks still apply.
        finished = nowMs - start >= 500L || settledSinceNs?.let { timestampNs >= it } == true
        return finished
    }
}
