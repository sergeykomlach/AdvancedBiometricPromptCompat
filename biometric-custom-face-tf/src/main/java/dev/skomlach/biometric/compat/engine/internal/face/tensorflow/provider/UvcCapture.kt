package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.media.ImageReader
import android.os.Handler
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import com.mikimn.droiduvc.StreamFormat
import com.mikimn.droiduvc.StreamMode
import com.mikimn.droiduvc.UvcCamera
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.common.misc.ExecutorHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Keep memory and USB bandwidth bounded. Prefer the smallest viable mode at about 30 fps.
internal fun chooseUvcMode(modes: List<StreamMode>): StreamMode? = modes.asSequence()
    .filter { it.format.isRenderable && it.width in 640..1920 && it.height in 480..1080 && it.fps in 1..60 }
    .minWithOrNull(compareBy<StreamMode> { it.width * it.height }
        .thenBy { kotlin.math.abs(it.fps - 30) }.thenBy { it.format != StreamFormat.MJPEG })

/** The driver writes RGBX to ANativeWindow. Copy only active pixels, never row padding. */
internal fun copyUsbPixels(buffer: ByteBuffer, width: Int, height: Int, stride: Int): Bitmap {
    require(width in 1..1920 && height in 1..1080 && stride >= width * 4)
    require((height - 1L) * stride + width * 4 <= buffer.remaining())
    val source = buffer.slice().order(ByteOrder.BIG_ENDIAN)
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        source.position(y * stride)
        for (x in 0 until width) {
            pixels[y * width + x] = (source.int ushr 8) or 0xff000000.toInt()
        }
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** One connection and one producer per attempt. Native work runs on the provider's frame thread. */
internal class UvcCapture(
    private val context: Context,
    private val target: UvcAttachment,
    private val handler: Handler,
    private val detector: FaceDetector,
    private val stabilize: Boolean,
    private val active: () -> Boolean,
    private val onFrame: (Bitmap, List<Face>) -> Boolean,
    private val onGap: () -> Unit,
    private val onFailure: (UsbCameraAccess) -> Unit
) {
    private var connection: UsbDeviceConnection? = null
    private var camera: UvcCamera? = null
    private var reader: ImageReader? = null
    private var readyAt = 0L
    private var lastFrame = 0L
    @Volatile private var detecting = false

    private val watchdog = object : Runnable {
        override fun run() {
            if (!active()) return
            val status = access()
            if (status != UsbCameraAccess.GRANTED) onFailure(status)
            else if (SystemClock.elapsedRealtime() - lastFrame >= 4_000L) onFailure(UsbCameraAccess.UNAVAILABLE)
            else handler.postDelayed(this, 250L)
        }
    }

    private fun access(): UsbCameraAccess = try {
        val manager = context.getSystemService(UsbManager::class.java)
        val device = manager?.let(target::current)
        when {
            device == null -> UsbCameraAccess.UNAVAILABLE
            !manager.hasPermission(device) || SensorPrivacyCheck.cameraAccess() != SensorAccess.NO_BLOCK_REPORTED ->
                UsbCameraAccess.DENIED
            else -> UsbCameraAccess.GRANTED
        }
    } catch (_: RuntimeException) {
        UsbCameraAccess.UNAVAILABLE
    }

    fun start() {
        handler.post {
            if (!active()) return@post
            try {
                val status = access()
                if (status != UsbCameraAccess.GRANTED) {
                    onFailure(status)
                    return@post
                }
                val manager = checkNotNull(context.getSystemService(UsbManager::class.java))
                val device = checkNotNull(target.current(manager))
                val usb = checkNotNull(manager.openDevice(device))
                connection = usb
                if (!active()) return@post
                val opened = UvcCamera.open(usb.fileDescriptor)
                camera = opened
                val mode = checkNotNull(chooseUvcMode(opened.supportedModes()))
                if (!active()) return@post
                check(access() == UsbCameraAccess.GRANTED)
                val images = ImageReader.newInstance(mode.width, mode.height, PixelFormat.RGBX_8888, 3)
                reader = images
                images.setOnImageAvailableListener(::readFrame, handler)
                val actual = opened.start(images.surface, mode)
                check(actual.width == mode.width && actual.height == mode.height && actual.format == mode.format)
                lastFrame = SystemClock.elapsedRealtime()
                // There is no Camera2 AE/AF metadata. Use the same upper bound as startup stabilization.
                readyAt = lastFrame + if (stabilize) 1_500L else 0L
                handler.post(watchdog)
            } catch (_: Exception) {
                onFailure(UsbCameraAccess.UNAVAILABLE)
            } catch (_: LinkageError) {
                onFailure(UsbCameraAccess.UNAVAILABLE)
            }
        }
    }

    private fun readFrame(images: ImageReader) {
        if (!active()) return
        try {
            val bitmap = images.acquireLatestImage()?.use { image ->
                lastFrame = SystemClock.elapsedRealtime()
                if (detecting || lastFrame < readyAt) return
                val plane = image.planes.single()
                check(plane.pixelStride == 4 && image.width == images.width && image.height == images.height)
                copyUsbPixels(plane.buffer, image.width, image.height, plane.rowStride)
            } ?: return
            detecting = true
            try {
                detector.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnCompleteListener(ExecutorHelper.backgroundExecutor) { task ->
                        var transferred = false
                        try {
                            if (!active()) return@addOnCompleteListener
                            val status = access()
                            if (status != UsbCameraAccess.GRANTED) onFailure(status)
                            else if (!task.isSuccessful || task.result.isEmpty()) onGap()
                            else transferred = onFrame(bitmap, task.result)
                        } catch (_: Exception) {
                            onFailure(UsbCameraAccess.UNAVAILABLE)
                        } finally {
                            if (!transferred) bitmap.recycle()
                            detecting = false
                        }
                    }
            } catch (failure: Throwable) {
                bitmap.recycle()
                throw failure
            }
        } catch (_: Exception) {
            onFailure(UsbCameraAccess.UNAVAILABLE)
        } catch (_: LinkageError) {
            onFailure(UsbCameraAccess.UNAVAILABLE)
        }
    }

    /** Called after retiring the owner, before quitting the looper. Unblock the producer before joining it. */
    fun close() {
        handler.post {
            handler.removeCallbacks(watchdog)
            try {
                reader?.close()
            } finally {
                try { camera?.close() } finally { connection?.close() }
            }
        }
    }
}
