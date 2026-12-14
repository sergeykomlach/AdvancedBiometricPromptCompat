package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [FakeAssetProviderLifecycleTest.Frames::class])
class FakeAssetProviderLifecycleTest {
    @Implements(BitmapFactory::class)
    class Frames {
        companion object {
            lateinit var decoded: Bitmap

            @JvmStatic
            @Implementation
            fun decodeStream(stream: InputStream): Bitmap =
                Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { decoded = it }
        }
    }

    @Test
    fun completionFromStoppedSessionReleasesItsFrameWithoutDeliveringToTheNewListener() {
        val app = RuntimeEnvironment.getApplication()
        MlKit.initialize(app)
        // Reuse an existing asset directory. Only the shadow creates the synthetic frame.
        val provider = FakeAssetProvider(app, "tf_bio")
        val pending = LinkedBlockingQueue<TaskCompletionSource<List<Face>>>()
        val detector = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(FaceDetector::class.java)) { _, method, _ ->
            check(method.name == "process")
            val completion = TaskCompletionSource<List<Face>>()
            // Signal from the next handler turn, after the provider has attached its callback.
            Handler(checkNotNull(Looper.myLooper())).post { pending.add(completion) }
            completion.task
        } as FaceDetector
        val received = mutableListOf<String>()
        fun start(id: String): TaskCompletionSource<List<Face>> {
            provider.start(detector, { frame, _ ->
                received += id
                frame.recycle()
            }, { _, message -> error(message) })
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
            return checkNotNull(pending.poll(3, TimeUnit.SECONDS))
        }
        try {
            val previous = start("old")
            val oldFrame = Frames.decoded
            provider.stop()
            assertFalse(oldFrame.isRecycled)
            val current = start("current")
            previous.setResult(emptyList())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(oldFrame.isRecycled)
            assertEquals(emptyList<String>(), received)
            assertFalse(Frames.decoded.isRecycled)
            current.setResult(emptyList())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("current"), received)
        } finally {
            provider.stop()
        }
    }
}
