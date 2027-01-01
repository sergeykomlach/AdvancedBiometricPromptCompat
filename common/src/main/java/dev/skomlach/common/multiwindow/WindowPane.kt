package dev.skomlach.common.multiwindow

import android.app.Activity
import android.view.ViewTreeObserver
import androidx.annotation.RestrictTo
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Window-local coordinates. A separating crease can have zero thickness. */
internal fun windowPane(
    window: WindowBoundsPx, insets: WindowInsetsPx, separators: List<WindowBoundsPx>
): WindowBoundsPx? {
    if (window.isEmpty || separators.isEmpty()) return null
    val safe = WindowBoundsPx(window.left + insets.left, window.top + insets.top,
        window.width - insets.left - insets.right, window.height - insets.top - insets.bottom)
    if (safe.isEmpty) return null
    var panes = listOf(safe)
    for (gap in separators) {
        val vertical = gap.top <= window.top && gap.bottom >= window.bottom
        val horizontal = gap.left <= window.left && gap.right >= window.right
        if (vertical == horizontal || gap.width < 0 || gap.height < 0) continue
        panes = panes.flatMap { pane ->
            when {
                vertical && gap.left < pane.right && gap.right > pane.left -> listOf(
                    pane.copy(width = gap.left - pane.left),
                    pane.copy(left = gap.right, width = pane.right - gap.right)
                )
                horizontal && gap.top < pane.bottom && gap.bottom > pane.top -> listOf(
                    pane.copy(top = gap.bottom, height = pane.bottom - gap.bottom),
                    pane.copy(height = gap.top - pane.top)
                )
                else -> listOf(pane)
            }
        }.filterNot { it.isEmpty }
    }
    // Equal areas prefer the lower panel in tabletop and the left panel in book posture.
    return panes.maxByOrNull { it.width.toLong() * it.height }?.takeUnless { it == safe }
}

/** A floating window already fits system bars. An edge-to-edge host handles them inside its content. */
internal fun WindowBoundsPx.paneMargins(
    frame: WindowBoundsPx, bars: WindowInsetsPx, edgeToEdge: Boolean
): WindowInsetsPx {
    fun margin(distance: Int, bar: Int) = when {
        distance <= bar -> 0
        edgeToEdge -> distance
        else -> distance - bar
    }
    return WindowInsetsPx(margin(left - frame.left, bars.left), margin(top - frame.top, bars.top),
        margin(frame.right - right, bars.right), margin(frame.bottom - bottom, bars.bottom))
}

/** Physical margins for a single pane. Does not own the auth session. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@JvmSynthetic
fun Activity.observeWindowPane(
    owner: LifecycleOwner, edgeToEdge: Boolean = false, onChange: (Insets, Int) -> Unit
) {
    val decor = window.decorView
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var tracker: Job? = null
            var displayId = -1
            var gaps = emptyList<WindowBoundsPx>()
            var last: Insets? = null

            fun render() {
                if (gaps.isEmpty() && last == Insets.NONE) return
                val bars = ViewCompat.getRootWindowInsets(decor)?.getInsetsIgnoringVisibility(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                ) ?: Insets.NONE
                val frame = WindowBoundsPx(0, 0, decor.width, decor.height)
                val safe = WindowInsetsPx(bars.left, bars.top, bars.right, bars.bottom)
                val extra = windowPane(frame, safe, gaps)?.paneMargins(frame, safe, edgeToEdge)?.let {
                    Insets.of(it.left, it.top, it.right, it.bottom)
                } ?: Insets.NONE
                if (last != extra) {
                    last = extra
                    onChange(extra, displayId)
                }
            }

            fun layout() {
                val current = decor.display?.displayId ?: return
                if (current != displayId) {
                    tracker?.cancel()
                    displayId = current
                    last = null
                    gaps = emptyList()
                    tracker = launch {
                        flow {
                            val host = this@observeWindowPane
                            emitAll(WindowInfoTracker.getOrCreate(host).windowLayoutInfo(host))
                        }.catch { error ->
                            // Older OEMs can have an incompatible WindowManager extension.
                            if (error !is Exception && error !is LinkageError) throw error
                        }.collect { info ->
                            if (current != decor.display?.displayId) return@collect
                            gaps = info.displayFeatures.filterIsInstance<FoldingFeature>()
                                .filter { it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL }
                                .map { feature ->
                                    val bounds = feature.bounds
                                    WindowBoundsPx(bounds.left, bounds.top, bounds.width(), bounds.height())
                                }
                            render()
                        }
                    }
                }
                render()
            }

            val listener = ViewTreeObserver.OnGlobalLayoutListener { layout() }
            val tree = decor.viewTreeObserver
            tree.addOnGlobalLayoutListener(listener)
            try {
                layout()
                awaitCancellation()
            } finally {
                (tree.takeIf { it.isAlive } ?: decor.viewTreeObserver)
                    .takeIf { it.isAlive }?.removeOnGlobalLayoutListener(listener)
            }
        }
    }
}
