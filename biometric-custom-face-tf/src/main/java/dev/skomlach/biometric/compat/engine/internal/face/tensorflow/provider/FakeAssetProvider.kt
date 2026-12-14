package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import java.io.IOException

class FakeAssetProvider(
    private val context: Context,
    private val assetPath: String
) : IFrameProvider {

    private class Playback(
        val handler: Handler,
        val files: Array<String>,
        val detector: FaceDetector,
        val listener: (Bitmap, List<Face>) -> Unit
    ) {
        var nextIndex = 0
    }

    private var playback: Playback? = null

    @Synchronized
    override fun start(
        faceDetector: FaceDetector,
        frameListener: (bitmap: Bitmap, faces: List<Face>) -> Unit,
        errorListener: (code: Int, message: String) -> Unit
    ) {
        stop()
        val files = try {
            context.assets.list(assetPath)
        } catch (error: IOException) {
            errorListener(0, error.message ?: "Asset Error")
            return
        }
        if (files.isNullOrEmpty()) {
            errorListener(0, "No assets found")
            return
        }

        val thread = HandlerThread("FakeAssetProvider").apply { start() }
        val handler = Handler(thread.looper)
        playback = Playback(handler, files, faceDetector, frameListener)
        postNextFrame(handler)
    }

    @Synchronized
    private fun postNextFrame(owner: Handler) {
        val current = playback?.takeIf { it.handler === owner } ?: return
        val fileName = current.files[current.nextIndex]
        current.nextIndex = (current.nextIndex + 1) % current.files.size
        owner.postDelayed({ detectFrame(owner, fileName) }, 500)
    }

    private fun detectFrame(owner: Handler, fileName: String) {
        val bitmap = try {
            context.assets.open("$assetPath/$fileName").use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } ?: return postNextFrame(owner)

        val task = try {
            synchronized(this) {
                val current = playback?.takeIf { it.handler === owner } ?: return bitmap.recycle()
                current.detector.process(InputImage.fromBitmap(bitmap, 0))
            }
        } catch (_: Exception) {
            bitmap.recycle()
            return postNextFrame(owner)
        }
        // ML Kit owns the bitmap until completion, even when stop() has retired its handler.
        task.addOnCompleteListener { result ->
            synchronized(this) {
                val current = playback
                if (current == null || current.handler !== owner || !result.isSuccessful) {
                    bitmap.recycle()
                } else {
                    current.listener(bitmap, result.result)
                }
                postNextFrame(owner)
            }
        }
    }

    @Synchronized
    override fun stop() {
        val previous = playback ?: return
        playback = null
        previous.handler.removeCallbacksAndMessages(null)
        previous.handler.looper.quitSafely()
    }

    override fun isHardwareSupported(): Boolean {
        try {
            return !context.assets.list(assetPath).isNullOrEmpty()
        } catch (e: IOException) {

        }
        return false
    }
}
