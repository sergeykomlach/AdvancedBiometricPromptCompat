package dev.skomlach.biometric.compat.engine.internal

import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.core.os.CancellationSignal
import androidx.core.view.isGone
import androidx.core.view.isVisible
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.ref.WeakReference
import java.util.WeakHashMap

private const val PREVIEW_TIMEOUT_MS = 1_000L

// Accessed on Main. A queued request must never change another request's preview.
private val waitingPreviews = WeakHashMap<SurfaceView, Any>()

internal fun startWithLegacyCameraPreview(
    preview: SurfaceView?,
    requestSignal: CancellationSignal?,
    captureSignal: CancellationSignal,
    isActive: () -> Boolean,
    onDeferredFailure: (Throwable) -> Unit,
    authenticate: (SurfaceView?) -> Unit
) {
    fun canStart() = requestSignal?.isCanceled != true && !captureSignal.isCanceled && isActive()
    val pending = preview?.let { view ->
        PendingLegacyCameraPreview(view, ::canStart) { readyView ->
            try {
                authenticate(readyView)
            } catch (error: Throwable) {
                if (canStart()) onDeferredFailure(error)
            }
        }
    }
    // The module keeps its last request signal. Do not keep the dialog alive through it.
    val pendingRef = WeakReference(pending)
    // managerAttempt owns the request listener and cancels this capture on cancellation or retry.
    captureSignal.setOnCancelListener { pendingRef.get()?.cancel() }
    if (pending != null) pending.start()
    else if (canStart()) authenticate(null)
}

/** Settles one preview wait on Main, including a late surface callback after a timeout. */
internal class LegacyCameraPreviewStart(
    private val canStart: () -> Boolean,
    private val clearWait: (keepPreview: Boolean) -> Unit,
    private val authenticate: (usePreview: Boolean) -> Unit
) {
    var isPending = true
        private set

    fun ready(usePreview: Boolean) {
        if (!isPending) return
        isPending = false
        val active = canStart()
        clearWait(active && usePreview)
        if (active && canStart()) authenticate(usePreview)
    }

    fun cancel() {
        if (!isPending) return
        isPending = false
        clearWait(false)
    }
}

private class PendingLegacyCameraPreview(
    private val view: SurfaceView,
    private val canStart: () -> Boolean,
    authenticate: (SurfaceView?) -> Unit
) : SurfaceHolder.Callback, View.OnAttachStateChangeListener {
    private val owner = Any()
    private var originalVisibility = View.INVISIBLE
    private val launch = LegacyCameraPreviewStart(canStart, ::clearWait) { usePreview ->
        authenticate(view.takeIf { usePreview })
    }
    private val timeout = Runnable { launch.ready(false) }

    fun start() = ExecutorHelper.post {
        if (!launch.isPending || !canStart()) {
            launch.cancel()
            return@post
        }
        if (view in waitingPreviews || !view.isAttachedToWindow ||
            view.windowVisibility != View.VISIBLE || view.isGone ||
            (view.parent as? View)?.isShown == false
        ) {
            launch.ready(false)
            return@post
        }
        waitingPreviews[view] = owner
        originalVisibility = view.visibility
        view.addOnAttachStateChangeListener(this)
        view.holder.addCallback(this)
        if (!launch.isPending || !canStart()) {
            launch.cancel()
            return@post
        }
        ExecutorHelper.postDelayed(timeout, PREVIEW_TIMEOUT_MS)
        view.visibility = View.VISIBLE
        startIfReady(view.holder)
    }

    fun cancel() = ExecutorHelper.post { launch.cancel() }

    override fun surfaceCreated(holder: SurfaceHolder) = startIfReady(holder)

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
        startIfReady(holder)

    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit

    override fun onViewAttachedToWindow(view: View) = Unit

    override fun onViewDetachedFromWindow(view: View) {
        // Let the dialog's cancellation run before falling back to the OEM's own UI.
        ExecutorHelper.removeCallbacks(timeout)
        ExecutorHelper.post(timeout)
    }

    private fun startIfReady(holder: SurfaceHolder) {
        if (view.isAttachedToWindow && view.isShown && holder.surface.isValid) launch.ready(true)
    }

    private fun clearWait(keepPreview: Boolean) {
        if (waitingPreviews[view] !== owner) return
        waitingPreviews.remove(view)
        ExecutorHelper.removeCallbacks(timeout)
        view.removeOnAttachStateChangeListener(this)
        view.holder.removeCallback(this)
        if (!keepPreview && view.isVisible) view.visibility = originalVisibility
    }
}
