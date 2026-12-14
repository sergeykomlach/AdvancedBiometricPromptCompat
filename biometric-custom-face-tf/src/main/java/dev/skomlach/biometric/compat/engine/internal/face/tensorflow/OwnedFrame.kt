package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap

internal class FaceFrame(
    val bitmap: Bitmap,
    val detail: FaceNativeQuality? = null,
    val focusing: Boolean = false
)

internal inline fun <T> useOwnedFrame(
    frame: T,
    release: (T) -> Unit,
    block: (T) -> Unit
) {
    try {
        block(frame)
    } finally {
        release(frame)
    }
}
