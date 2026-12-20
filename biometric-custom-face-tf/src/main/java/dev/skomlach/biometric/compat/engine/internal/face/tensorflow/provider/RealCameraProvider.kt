package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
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
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.FaceFrame
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.ImageUtils
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.measureFaceDetail
import dev.skomlach.biometric.compat.utils.SensorCaptureCheck
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.custom.face.tf.BuildConfig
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

    private var onFrame: ((List<Face>, () -> FaceFrame) -> Unit)? = null
    private var onError: ((Int, String) -> Unit)? = null
    private var onDiscontinuity: (() -> Unit)? = null
    private var captureOwner: SoftwareBiometricWorkSession? = null
    private var stabilizeStartup = false

    @Synchronized
    override fun setCaptureDiscontinuityListener(listener: (() -> Unit)?) {
        onDiscontinuity = listener
    }
    private var backgroundHandler: Handler? = null
    private var mlKitDetector: FaceDetector? = null

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private var usbCapture: UvcCapture? = null
    @Volatile private var sessionSource: FaceCameraSource? = null
    // UI trust queries use the last discovery. Availability and actual capture always enumerate again.
    @Volatile private var discoveredTrust: Boolean? = null
    private var cameraDevice: CameraDevice? = null
    private var imageReader: ImageReader? = null
    private var imageLifetime: FrameResourceLifetime? = null
    private var privacy = SensorCaptureCheck(SensorPrivacyCheck::isCameraCaptureBlocked)
    @Volatile private var warmup: FaceCameraWarmup? = null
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
        frameListener(createBitmap().bitmap, faces)
    }, errorListener)

    /** The bitmap supplier is valid only during this callback while the image is owned. */
    @Synchronized
    internal fun startWithDeferredBitmap(
        faceDetector: FaceDetector,
        frameListener: (List<Face>, () -> FaceFrame) -> Unit,
        errorListener: (code: Int, message: String) -> Unit,
        source: FaceCameraSource? = null,
        owner: SoftwareBiometricWorkSession? = null,
        stabilize: Boolean = false
    ) {
        if (owner != null && !owner.isActive) return
        if (backgroundThread != null) stop()
        captureOwner = owner
        privacy = SensorCaptureCheck(SensorPrivacyCheck::isCameraCaptureBlocked)
        stabilizeStartup = stabilize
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
        stabilizeStartup = false
        val reader = imageReader
        val lifetime = imageLifetime
        val session = captureSession
        val camera = cameraDevice
        val handler = backgroundHandler
        val thread = backgroundThread
        imageReader = null
        imageLifetime = null
        val controls = warmup?.controls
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
        usbCapture?.close()
        usbCapture = null
        if (BuildConfig.DEBUG && controls != null) handler?.post { controls.report() }
        thread?.quitSafely()
        // An in-flight detector still owns its image and releases it before closing the reader.
        runCatching { lifetime?.close() }.onFailure { LogCat.logException(it) }
    }

    override fun isHardwareSupported(): Boolean = selectCaptureCamera() != null

    internal fun reportsTrustedCapture(): Boolean =
        sessionSource?.trusted ?: discoveredTrust ?: (selectCaptureCamera()?.trusted == true)

    override fun isHardwareCapabilityAvailable(): Boolean = isHardwareSupported()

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
            if (SensorPrivacyCheck.isCameraCaptureBlocked()) {
                failCapture(message = R.string.biometriccompat_tf_face_help_model_camera_disabled)
                return
            }
            val selected = source ?: selectCaptureCamera() ?: run {
                failCapture()
                return
            }

            selected.usb?.let {
                sessionSource = selected
                startUsbCapture(it)
                return
            }
            val cameraManager = checkNotNull(cameraManager)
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

            val baseline = chooseFacePreviewSize(
                validSizes, characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            )
            val options = runCatching {
                faceCameraOptions(
                    selected.trusted,
                    continuousFaceFocus(characteristics[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE],
                        characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]),
                    characteristics[CameraCharacteristics.CONTROL_MAX_REGIONS_AF],
                    characteristics[CameraCharacteristics.CONTROL_MAX_REGIONS_AE]
                )
            }.getOrNull()
            val preview = if (options?.focusMode == null) baseline else detailedFacePreview(validSizes, baseline) {
                map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, it)
            }
            val sessionReader = try {
                prepareReader(preview)
            } catch (error: RuntimeException) {
                if (preview == baseline) throw error
                prepareReader(baseline)
            }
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
                        val fallback = baseline.takeUnless { it.width == sessionReader.width && it.height == sessionReader.height }
                        createCaptureSession(openedCharacteristics, options, fallback)
                    }
                }

                override fun onClosed(camera: CameraDevice) {
                    synchronized(this@RealCameraProvider) {
                        if (cameraDevice === camera) failCapture()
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
                        if (error == CameraDevice.StateCallback.ERROR_CAMERA_DISABLED) {
                            failCapture(message = R.string.biometriccompat_tf_face_help_model_camera_disabled)
                            return
                        }
                        failCapture(
                            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS,
                            R.string.biometriccompat_tf_face_help_camera_error,
                            error
                        )
                    }
                }
            }, cameraStateHandler)
        } catch (error: CameraAccessException) {
            if (error.reason == CameraAccessException.CAMERA_DISABLED) {
                failCapture(message = R.string.biometriccompat_tf_face_help_model_camera_disabled)
            } else failCapture()
        } catch (error: Exception) {
            LogCat.logException(error)
            failCapture()
        }
    }

    private fun isCurrentFailedDevice(camera: CameraDevice, reader: ImageReader): Boolean {
        // Errors can arrive before onOpened or after stop has detached the old attempt.
        if (cameraDevice !== camera) runCatching { camera.close() }.onFailure { LogCat.logException(it) }
        return cameraDevice === camera || imageReader === reader
    }

    private fun prepareReader(size: Size): ImageReader {
        imageLifetime?.close()
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        imageLifetime = FrameResourceLifetime { reader.close() }
        reader.setOnImageAvailableListener(this, backgroundHandler)
        LogCat.log(javaClass.simpleName, "Using camera preview size: $size, sensorOrientation=$sensorOrientation")
        return reader
    }

    private fun createCaptureSession(info: CameraCharacteristics, options: FaceCameraOptions?, fallback: Size?) {
        val sessionReader = imageReader ?: return
        fun retryOrFail() {
            if (imageReader !== sessionReader) return
            if (fallback != null && captureOwner?.isActive != false) {
                try {
                    prepareReader(fallback)
                    createCaptureSession(info, null, null)
                    return
                } catch (error: Exception) {
                    LogCat.logException(error)
                }
            }
            failCapture()
        }
        try {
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
                                val handler = checkNotNull(backgroundHandler)
                                val original = requestBuilder.build()
                                if (options != null) {
                                    try {
                                        warmup = FaceCameraControls(
                                            session, handler, requestBuilder, options, info, stabilizeStartup
                                        ) { controls -> restorePreview(session, controls, original) }.start()
                                        return
                                    } catch (_: Exception) {
                                        // An optional setting must not break a previously usable preview.
                                    }
                                }
                                val startup = FaceCameraWarmup()
                                startup.repeatPreview(session, original, handler)
                                warmup = startup
                            } catch (e: Exception) {
                                LogCat.logException(e)
                                captureSession = null
                                session.close()
                                retryOrFail()
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        synchronized(this@RealCameraProvider) {
                            session.close()
                            retryOrFail()
                        }
                    }
                },
                cameraStateHandler
            )
        } catch (e: Exception) {
            LogCat.logException(e)
            retryOrFail()
        }
    }

    // The unmodified TEMPLATE_PREVIEW has no optional controls and cannot trigger another restore.
    @Synchronized
    private fun restorePreview(session: CameraCaptureSession, controls: FaceCameraControls, original: CaptureRequest) {
        fun isCurrent() = captureSession === session && warmup?.controls === controls && captureOwner?.isActive != false
        if (!isCurrent()) return
        try {
            onDiscontinuity?.invoke()
            if (!isCurrent()) return
            val fallback = FaceCameraWarmup { failed ->
                synchronized(this@RealCameraProvider) {
                    if (warmup === failed && captureSession === session && captureOwner?.isActive != false) {
                        failCapture()
                    }
                }
            }
            fallback.repeatPreview(session, original, checkNotNull(backgroundHandler))
            warmup = fallback
        } catch (error: Exception) {
            LogCat.logException(error)
            if (isCurrent()) failCapture()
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

    override fun onImageAvailable(reader: ImageReader?) {
        // Each reader has a serial callback stream. Never query Android policy under the camera lock.
        val check = synchronized(this) {
            if (reader == null || reader !== imageReader) return
            privacy
        }
        if (check.blocksFrame()) {
            synchronized(this) {
                if (reader === imageReader) failCapture(message = R.string.biometriccompat_tf_face_help_model_camera_disabled)
            }
            return
        }
        processImage(reader)
    }

    @Synchronized
    private fun processImage(reader: ImageReader?) {
        if (reader == null || reader !== imageReader) return
        val lifetime = imageLifetime ?: return
        val detector = mlKitDetector ?: return
        val image = try {
            lifetime.acquireFrame { reader.acquireLatestImage() }
        } catch (e: Exception) {
            LogCat.logException(e)
            warmup?.stability?.interrupt()
            onDiscontinuity?.invoke()
            null
        } ?: return

        val startup = warmup
        val receivedMs = SystemClock.elapsedRealtime()
        val focusing = startup?.controls?.initialScan() == true
        val task = try {
            // Keep the callback until the request is replaced or stopped. The restored preview
            // has no controls, but still needs to report failures after its first usable frame.
            if (startup != null && !startup.acceptsFrame(image.timestamp, receivedMs)) {
                lifetime.completeFrame { image.close() }
                return
            }
            detector.process(InputImage.fromMediaImage(image, sensorOrientation))
        } catch (e: Exception) {
            lifetime.completeFrame { image.close() }
            startup?.stability?.interrupt()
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
                    // Restoring the preview reuses the same reader. An older ML Kit result
                    // must not seed the next window after the discontinuity.
                    if (startup !== warmup) return@synchronized
                    if (result.isSuccessful) {
                        val faces = result.result
                        val single = faces.singleOrNull()
                        startup?.controls?.let { postMetering(it, single, image.width, image.height) }
                        if (faces.isEmpty()) {
                            startup?.stability?.interrupt()
                            onDiscontinuity?.invoke()
                            return@synchronized
                        }
                        val stability = startup?.stability
                        if (stability != null && !stability.complete) {
                            val box = single?.boundingBox
                            val native = box?.let { nativeFaceBounds(it, image.width, image.height, sensorOrientation) }
                            val luma = native?.let {
                                val plane = image.planes[0]
                                sampleFaceLuma(plane.buffer, plane.rowStride, it)
                            }
                            if (!stability.accepts(image.timestamp, receivedMs, box, luma)) return@synchronized
                        }
                        var bitmap: Bitmap? = null
                        try {
                            onFrame?.invoke(faces) {
                                createImageBitmap(image, single, focusing).also { bitmap = it.bitmap }
                            }
                        } catch (error: Throwable) {
                            bitmap?.takeUnless { it.isRecycled }?.recycle()
                            throw error
                        }
                    } else {
                        startup?.stability?.interrupt()
                        result.exception?.let { LogCat.logException(it) }
                        onDiscontinuity?.invoke()
                    }
                }
            } catch (e: Exception) {
                LogCat.logException(e)
                synchronized(this) {
                    if (reader === imageReader && lifetime.isOpen()) {
                        startup?.stability?.interrupt()
                        onDiscontinuity?.invoke()
                    }
                }
            } finally {
                lifetime.completeFrame { image.close() }
            }
        }
    }

    // Copy only the rectangle. The ML Kit completion releases the image before this may run.
    private fun postMetering(controls: FaceCameraControls, face: Face?, width: Int, height: Int) {
        val bounds = face?.boundingBox?.let(::Rect)
        val orientation = sensorOrientation
        val owner = captureOwner
        backgroundHandler?.post {
            if (warmup?.controls !== controls || owner?.isActive == false) return@post
            try {
                controls.onFace(bounds, width, height, orientation)
            } catch (error: Exception) {
                synchronized(this@RealCameraProvider) {
                    if (warmup?.controls === controls && owner?.isActive != false) {
                        LogCat.logException(error)
                        failCapture()
                    }
                }
            }
        }
    }

    private fun createImageBitmap(image: android.media.Image, face: Face?, focusing: Boolean): FaceFrame {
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
        val native = if (BuildConfig.DEBUG && face != null) {
            measureFaceDetail(yData, planes[0].rowStride, width, height, sensorOrientation, face.boundingBox)
        } else null

        if (argbPixels.size != width * height) argbPixels = IntArray(width * height)
        ImageUtils.convertYUV420ToARGB8888(
            yData, uData, vData, width, height,
            planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride, argbPixels
        )

        val original = Bitmap.createBitmap(argbPixels, width, height, Bitmap.Config.ARGB_8888)
        var rotated: Bitmap? = null
        try {
            val matrix = Matrix().apply { postRotate(sensorOrientation.toFloat()) }
            rotated = Bitmap.createBitmap(original, 0, 0, width, height, matrix, true)
            return FaceFrame(rotated, native, focusing)
        } finally {
            if (rotated !== original) original.recycle()
        }
    }

    private fun startUsbCapture(target: UvcAttachment) {
        lateinit var capture: UvcCapture
        fun ownsSession() = usbCapture === capture && captureOwner?.isActive != false
        capture = UvcCapture(context.applicationContext, target, checkNotNull(backgroundHandler),
            checkNotNull(mlKitDetector), stabilizeStartup,
            active = { synchronized(this) { ownsSession() } },
            onFrame = { bitmap, faces ->
                synchronized(this) {
                    var transferred = false
                    if (ownsSession()) onFrame?.invoke(faces) {
                        transferred = true
                        FaceFrame(bitmap)
                    }
                    transferred
                }
            },
            onGap = { synchronized(this) { if (ownsSession()) onDiscontinuity?.invoke() } },
            onFailure = { status ->
                synchronized(this) {
                    if (ownsSession()) {
                        if (status == UsbCameraAccess.DENIED) {
                            failCapture(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS,
                                R.string.biometriccompat_tf_face_help_model_no_camera_permissions)
                        } else failCapture()
                    }
                }
            })
        usbCapture = capture
        capture.start()
    }

    internal fun selectCaptureCamera(): FaceCameraSource? {
        val selected = try {
            val manager = cameraManager
            var allowUsb = true
            val ids = try {
                manager?.cameraIdList.orEmpty()
            } catch (error: CameraAccessException) {
                if (error.reason != CameraAccessException.CAMERA_DISCONNECTED) throw error
                emptyArray()
            }
            val sources = ids.mapNotNull { id ->
                try {
                    val characteristics = checkNotNull(manager).getCameraCharacteristics(id)
                    FaceCameraSource.from(id, characteristics.lensFacing, characteristics.hardwareLevel)
                        ?.takeIf { hasUsablePreviewOutput(characteristics) }
                } catch (error: Exception) {
                    // A broken auxiliary camera must not veto another usable Camera2 source.
                    if (error !is IllegalArgumentException &&
                        (error !is CameraAccessException || error.reason != CameraAccessException.CAMERA_DISCONNECTED)
                    ) allowUsb = false
                    null
                }
            }
            FaceCameraSource.preferred(sources) ?:
                if (allowUsb) UvcAttachment.find(context)?.let(FaceCameraSource::direct) else null
        } catch (_: Exception) {
            // Busy, disabled or unreadable Camera2 must not silently switch a request to USB.
            null
        }
        discoveredTrust = selected?.trusted == true
        return selected
    }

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
internal class FaceCameraWarmup(
    val controls: FaceCameraControls? = null,
    val stability: FaceStartupStability? = null,
    private val onStalled: ((FaceCameraWarmup) -> Unit)? = null
) : CameraCaptureSession.CaptureCallback() {
    private val recovery = if (onStalled == null) null else FacePreviewRecovery()
    private var firstFrameMs: Long? = null
    private var settledSinceNs: Long? = null
    private var finished = false

    fun repeatPreview(session: CameraCaptureSession, request: CaptureRequest, handler: Handler) {
        val sequence = session.setRepeatingRequest(request, this, handler)
        recovery?.submitted(sequence)
    }

    override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
        if (failure.reason == CaptureFailure.REASON_ERROR && !failure.wasImageCaptured() &&
            recovery?.failed(failure.sequenceId) == true
        ) {
            onStalled?.invoke(this)
        }
    }

    override fun onCaptureCompleted(
        session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
    ) {
        recovery?.completed(result.sequenceId)
        val focus = controls?.onResult(result)
        if (finished && (stability == null || stability.complete)) return
        update(
            result.get(CaptureResult.CONTROL_AE_STATE),
            result.get(CaptureResult.CONTROL_AWB_STATE),
            result.get(CaptureResult.SENSOR_TIMESTAMP),
            focus,
            stability != null && result.get(CaptureResult.LENS_STATE) == CaptureResult.LENS_STATE_MOVING
        )
    }

    fun update(ae: Int?, awb: Int?, timestampNs: Long?, af: Int? = null, moving: Boolean = false) {
        // Each metadata key is optional. A reported search still has to finish.
        val exposed = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
            ae == CaptureResult.CONTROL_AE_STATE_LOCKED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        val balanced = awb == null || awb == CaptureResult.CONTROL_AWB_STATE_CONVERGED ||
            awb == CaptureResult.CONTROL_AWB_STATE_LOCKED
        val settled = exposed && balanced && !isFocusUnsettled(af)
        stability?.record(timestampNs, settled && !moving && af != CaptureResult.CONTROL_AF_STATE_INACTIVE)
        settledSinceNs = if (settled) settledSinceNs ?: timestampNs ?: 0L else null
    }

    fun acceptsFrame(timestampNs: Long, nowMs: Long): Boolean {
        if (finished) return true
        val start = firstFrameMs ?: nowMs.also {
            firstFrameMs = it
            stability?.start(it)
        }
        // Compare only camera timestamps with each other. Missing or stuck metadata must
        // never stall the session. Normal quality and liveness checks still apply.
        finished = nowMs - start >= 500L || settledSinceNs?.let { timestampNs >= it } == true
        return finished
    }
}
