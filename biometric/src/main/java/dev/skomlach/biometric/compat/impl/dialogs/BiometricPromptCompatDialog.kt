/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.biometric.compat.impl.dialogs

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AppCompatDialog
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.os.BuildCompat
import androidx.core.graphics.Insets
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.skomlach.biometric.compat.BiometricFallbackAction
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.supportsSystemFallbackOptions
import dev.skomlach.biometric.compat.utils.FingerprintSensorDetector
import dev.skomlach.biometric.compat.utils.BiometricTouchGuard
import dev.skomlach.biometric.compat.utils.ScreenProtection
import dev.skomlach.biometric.compat.utils.WindowFocusChangedListener
import dev.skomlach.biometric.compat.utils.activityView.biometricTextTimeout
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.biometric.compat.utils.themes.DarkLightThemes
import dev.skomlach.common.misc.BroadcastTools
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.misc.Utils
import dev.skomlach.common.multiwindow.MultiWindowSupport
import dev.skomlach.common.multiwindow.observeWindowPane
import dev.skomlach.common.statusbar.ColorUtil
import dev.skomlach.common.themes.monet.SystemColorScheme
import dev.skomlach.common.themes.monet.toArgb


class BiometricPromptCompatDialog : DialogFragment() {
    companion object {
        const val TAG =
            "dev.skomlach.biometric.compat.impl.dialogs.BiometricPromptCompatDialogImpl"

        private const val SYSTEM_SHEET_ENTER_MS = 350L
        private const val SYSTEM_SHEET_EXIT_MS = 350L

        fun getFragment(isInscreenLayout: Boolean): BiometricPromptCompatDialog {
            val fragment = BiometricPromptCompatDialog()
            fragment.arguments = Bundle().apply {
                this.putBoolean("isInscreenLayout", isInscreenLayout)
            }
            return fragment
        }
    }

    private var containerView: View? = null
    private var udfpsScrollView: UdfpsScrollView? = null
    private val isInScreenLayout: Boolean get() = arguments?.getBoolean("isInscreenLayout") == true
    private var nativeStyle: NativeDialogStyle? = null
    private var nativeStyleSession: NativeDialogStyleApplier.Session? = null
    private var softwareContentActive = false
    private var requestedStyleKey: String? = null
    private var enterAnimationFinished = false
    private var fallbackPage: BiometricFallbackView? = null
    var title: TextView? = null
        private set
    var subtitle: TextView? = null
        private set
    var description: TextView? = null
        private set
    var status: TextView? = null
        private set
    var negativeButton: Button? = null
        private set
    var fingerprintIcon: FingerprintIconView? = null
        private set
    var authPreview: SurfaceView? = null
        private set
    var rootView: View? = null
        private set
    private var focusListener: WindowFocusChangedListener? = null
    private var foregroundVisibility: ForegroundDialogVisibility? = null
    private var contentAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    internal var hideWhenWindowUnfocused = false
    val isShowing: Boolean
        get() = dialog?.isShowing == true
    internal val isActive: Boolean
        get() = isShowing && dismissal == null && !dismissingForStageHandoff

    internal var dismissingForStageHandoff = false
        private set
    internal val isBiometricPageActive: Boolean
        get() = isActive && fallbackPage == null
    internal var useSystemFallbackStyle = false
    internal var useSystemFingerprintGeometry = false
    internal val useSystemFingerprintMain: Boolean
        get() = useSystemFingerprintGeometry && supportsSystemFallbackOptions()
    internal val systemFingerprintRetryHint: String?
        get() = nativeStyle?.modern?.fingerprintRetryHint
    internal val systemFallbackCopy: SystemBiometricDialogResources.FallbackCopy?
        get() = activity?.let(SystemBiometricDialogResources::cachedFallbackCopy)
    internal var bindInitialContent: (() -> Unit)? = null
    internal var onViewDestroyed: (() -> Unit)? = null
    private var wallpaperReceiverContext: Context? = null
    private var dismissDialogInterface: DialogInterface.OnDismissListener? = null
    private var cancelDialogInterface: DialogInterface.OnCancelListener? = null
    private var onShowDialogInterface: DialogInterface.OnShowListener? = null
    private enum class Dismissal { NORMAL, FALLBACK_SELECTION }
    private var dismissal: Dismissal? = null
    private var sheetAnimator: ValueAnimator? = null
    private var sheetProgress = 0f
    private var sheetDimAmount = 0f
    private var pendingEnterAnimation: OneShotPreDrawListener? = null
    private var dismissRequested = false
    private var firstDrawView: View? = null
    private var firstDrawObserver: ViewTreeObserver? = null
    private var firstDrawListener: ViewTreeObserver.OnDrawListener? = null
    private var hostLayoutView: View? = null
    private var paneMargins = Insets.NONE
    private var hostDisplayId: Int? = null
    private var hostLayoutObserver: ViewTreeObserver? = null
    private val hostLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (!applyPendingNativeStyle()) updateDialogWindowSize()
    }

    private val wallpaperChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateMonetColorsInternal(context ?: return)
        }
    }
    override fun onCancel(dialog: DialogInterface) {
        dismissWithAnimation { cancelDialogInterface?.onCancel(dialog) }
    }

    override fun onDismiss(dialog: DialogInterface) {
        val listener = dismissDialogInterface.also { dismissDialogInterface = null }
        try {
            super.onDismiss(dialog)
        } finally {
            listener?.onDismiss(dialog)
        }
    }

    override fun dismiss() {
        dismissWithAnimation()
    }

    internal fun requestDismiss() {
        // Auth cancellation supersedes a pending selection, but must not cut short a normal exit.
        if (dismissal == Dismissal.FALLBACK_SELECTION && sheetAnimator != null) {
            dismissWithoutAnimation()
            return
        }
        if (isShowing) dismiss() else dismissRequested = true
    }

    internal fun dismissForStageHandoff() {
        dismissingForStageHandoff = true
        dismissWithoutAnimation()
    }

    internal fun retireForReplacement() {
        // The replacement already owns the flow. The old window must not stop its backend.
        dismissDialogInterface = null
        cancelDialogInterface = null
        dialog?.setOnShowListener(null)
        dismissForStageHandoff()
    }

    internal fun dismissWithoutAnimation() {
        cancelSheetAnimation()
        if (!isAdded) {
            dismissRequested = true
        } else if (parentFragmentManager.isStateSaved) {
            dismissAllowingStateLoss()
        } else {
            dismissNow()
        }
    }

    internal fun dismissAfterFallbackSelection(onDismissed: () -> Unit) {
        val closingDialog = dialog ?: return
        if (!isActive || !isAdded) return
        dismissal = Dismissal.FALLBACK_SELECTION
        pendingEnterAnimation?.removeListener()
        pendingEnterAnimation = null
        animateSheet(entering = false) {
            if (isAdded && dialog === closingDialog) {
                onDismissed()
                if (isAdded && dialog === closingDialog) dismissWithoutAnimation()
            }
        }
    }

    private fun cancelSheetAnimation() {
        val animator = sheetAnimator ?: return
        sheetAnimator = null
        animator.cancel()
    }

    private fun animateSheet(entering: Boolean, onEnd: () -> Unit) {
        cancelSheetAnimation()
        val window = dialog?.window
        val viewport = view
        val panel = udfpsScrollView ?: containerView
        if (window == null || viewport == null || panel == null || !isShowing ||
            !viewport.isAttachedToWindow || !viewport.isLaidOut) {
            onEnd()
            return
        }

        fun positionPanel() {
            // The sensor layout already occupies its own bounded window. Other panels can
            // rest in the center, so include the empty space below them in the travel.
            val distance = if (panel === viewport) viewport.height else viewport.height - panel.top
            panel.translationY = distance * (1f - sheetProgress)
        }

        fun render(progress: Float) {
            sheetProgress = progress
            positionPanel()
            if (useSystemFallbackStyle) viewport.alpha = progress
            if (foregroundVisibility?.visible != false) window.setDimAmount(sheetDimAmount * progress)
        }

        val target = if (entering) 1f else 0f
        if (entering && foregroundVisibility?.visible == false) {
            // Lay out the hidden start frame. The first allowed reveal owns the transition.
            render(0f)
            return
        }
        if (sheetProgress == target || foregroundVisibility?.visible == false ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            render(target)
            onEnd()
            return
        }
        val animator = ValueAnimator.ofFloat(sheetProgress, target)
        sheetAnimator = animator
        animator.duration = if (entering) SYSTEM_SHEET_ENTER_MS else SYSTEM_SHEET_EXIT_MS
        animator.interpolator = AnimationUtils.loadInterpolator(
            panel.context, if (entering) android.R.interpolator.linear_out_slow_in
            else android.R.interpolator.fast_out_linear_in
        )
        // Software capture can resize the panel after this frame's animator callback.
        val onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionPanel() }
        panel.addOnLayoutChangeListener(onLayout)
        animator.addUpdateListener { render(it.animatedValue as Float) }
        animator.doOnEnd {
            panel.removeOnLayoutChangeListener(onLayout)
            if (sheetAnimator === it) {
                sheetAnimator = null
                onEnd()
            }
        }
        animator.start()
    }

    private fun dismissWithAnimation(onCancel: (() -> Unit)? = null) {
        if (!isAdded || dismissal != null) return
        // Cancellation can synchronously request dismissal again through the auth callback.
        dismissal = Dismissal.NORMAL
        pendingEnterAnimation?.removeListener()
        pendingEnterAnimation = null
        try {
            onCancel?.invoke()
        } finally {
            val closingDialog = dialog
            if (isAdded) animateSheet(entering = false) {
                if (isAdded && dialog === closingDialog) {
                    dismissAllowingStateLoss()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_BiometricPromptDialog)
    }

    override fun onStart() {
        super.onStart()
        if (dismissRequested) {
            dismissRequested = false
            dismiss()
        } else {
            foregroundVisibility?.onWindowFocusChanged(
                isActive && dialog?.window?.peekDecorView()?.hasWindowFocus() == true
            )
        }
    }

    override fun onStop() {
        foregroundVisibility?.onWindowFocusChanged(false)
        super.onStop()
    }

    fun makeVisible() {
        containerView?.alpha = 1f
    }

    fun makeInvisible() {
        containerView?.alpha = 0.01f
    }

    internal fun showStatusMessage(message: CharSequence) {
        status?.apply {
            if (text != message) text = message
            if (useSystemFingerprintMain) {
                visibility = if (message.isBlank()) View.INVISIBLE else View.VISIBLE
            }
        }
    }

    internal fun statusTimeoutMillis(originalMillis: Int): Long =
        status?.context?.let { biometricTextTimeout(it, originalMillis) } ?: originalMillis.toLong()

    internal fun showFallbackOptions(
        actions: List<BiometricFallbackAction>,
        onBack: () -> Unit,
        onSelected: (BiometricFallbackAction) -> Unit
    ): Boolean {
        if (!supportsSystemFallbackOptions() || !isBiometricPageActive) return false
        val root = rootView as? LinearLayout ?: return false
        val card = root.findViewById<View>(R.id.dialogLayout)
        val page = BiometricFallbackView(root.context, actions, systemFallbackCopy, onBack, onSelected)
        page.background = root.context.biometricSheetBackground()
        beginFallbackPageTransition(root)
        fallbackPage = page
        card.visibility = View.GONE
        root.addView(page, LinearLayout.LayoutParams(-1, -2))
        makeVisible()
        updateDialogWindowSize()
        return true
    }

    internal fun returnToBiometrics(): Boolean {
        val page = fallbackPage ?: return false
        if (!isActive) return false
        rootView?.let(::beginFallbackPageTransition)
        fallbackPage = null
        (page.parent as? ViewGroup)?.removeView(page)
        rootView?.findViewById<View>(R.id.dialogLayout)?.visibility = View.VISIBLE
        if (!applyPendingNativeStyle()) updateDialogWindowSize()
        return true
    }

    private fun beginFallbackPageTransition(root: View) {
        if (root !is ViewGroup || !root.isLaidOut) return
        TransitionManager.beginDelayedTransition(root, AutoTransition().setDuration(150L))
    }

    fun setOnDismissListener(dialogInterface: DialogInterface.OnDismissListener) {
        dismissDialogInterface = dialogInterface
    }

    fun setOnCancelListener(dialogInterface: DialogInterface.OnCancelListener) {
        this.cancelDialogInterface = dialogInterface
    }

    fun setOnShowListener(dialogInterface: DialogInterface.OnShowListener) {
        dialog?.setOnShowListener(dialogInterface) ?: run {
            this.onShowDialogInterface = dialogInterface
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        @LayoutRes
        val res: Int =
            if (isInScreenLayout) R.layout.biometric_prompt_dialog_content_inscreen else
                R.layout.biometric_prompt_dialog_content
        containerView = inflater.inflate(
            res,
            container,
            false
        )
        rootView = containerView?.findViewById(R.id.dialogContent)
        title = rootView?.findViewById(R.id.title)
        subtitle = rootView?.findViewById(R.id.subtitle)
        description = rootView?.findViewById(R.id.description)
        status = rootView?.findViewById<TextView>(R.id.status)?.apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        negativeButton = rootView?.findViewById(android.R.id.button1)
        fingerprintIcon = rootView?.findViewById(R.id.fingerprint_icon)
        // The camera preview is backed by a separate surface.
        authPreview = rootView?.findViewById<SurfaceView>(R.id.auth_preview)?.apply { setSecure(true) }
        // Child fragments are restored before OnShow. Their container must already exist.
        rootView?.findViewById<View>(R.id.auth_content_container)?.let { auth ->
            val parent = auth.parent as? LinearLayout ?: return@let
            if (rootView?.findViewById<View>(R.id.software_capture_content) == null) {
                parent.addView(FragmentContainerView(requireContext()).apply {
                    id = R.id.software_capture_content
                    visibility = View.GONE
                }, parent.indexOfChild(auth), LinearLayout.LayoutParams(-1, -2))
            }
        }
        // Never wait for resource I/O or change the profile during the initial enter animation.
        val host = requireActivity()
        val availableWidth = MultiWindowSupport.get(host).dialogWindowSize().x
        val styleKey = SystemBiometricDialogResources.configurationKey(host)
        requestedStyleKey = styleKey.takeIf { it.isNotEmpty() && !SystemBiometricDialogResources.hasCachedResult(host) }
        SystemBiometricDialogResources.warmUp(host)
        nativeStyle = SystemBiometricDialogResources.cached(host)?.takeIf { it.fitsWindow(availableWidth) }
        nativeStyleSession = NativeDialogStyleApplier.Session(containerView!!)
        nativeStyle?.let {
            nativeStyleSession?.apply(
                it, isInScreenLayout, systemFingerprint = useSystemFingerprintGeometry
            )
        }
        // wrap_content must see the initial text and visibility before its first measurement.
        bindInitialContent?.invoke()
        applySystemFallbackStyle()
        authPreview?.layoutParams?.takeIf { nativeStyle?.modern == null }?.let {
            val params = it as FrameLayout.LayoutParams
            val view = rootView?.findViewById<FrameLayout>(R.id.auth_content_container)
            view?.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            params.height = view?.measuredHeight ?: params.height
            authPreview?.layoutParams = params
        }
        rootView?.setOnClickListener(null)

        if (isInScreenLayout) {
            return UdfpsScrollView(inflater.context).apply {
                addView(containerView, FrameLayout.LayoutParams(-1, -2))
                udfpsScrollView = this
            }
        }
        // A floating WRAP_CONTENT window clips a centered panel at its resting bottom edge.
        return object : ScrollView(inflater.context) {
            private val slop = ViewConfiguration.get(context).scaledWindowTouchSlop

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                // Bottom/center gravity can place the top of an overflowing card above scrollY=0.
                val panel = getChildAt(0) ?: return
                if (panel.top < 0) panel.offsetTopAndBottom(-panel.top)
            }

            // This non-actionable container relays outside gestures to Dialog. The cancel button owns the click.
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(event: MotionEvent): Boolean {
                val panel = getChildAt(0)
                if (!isCancelable || event.y + scrollY in (panel.y - slop)..(panel.y + panel.height + slop)) {
                    return super.onTouchEvent(event)
                }
                // Let the platform apply the dialog's outside-touch policy and gesture timing.
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_UP) {
                    val outside = MotionEvent.obtain(event)
                    try {
                        outside.setLocation(event.x, -slop - 1f)
                        dialog?.onTouchEvent(outside)
                    } finally {
                        outside.recycle()
                    }
                }
                return true
            }
        }.apply {
            addView(containerView, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
    }

    private fun unregisterWallpaperReceiver() {
        val context = wallpaperReceiverContext ?: return
        wallpaperReceiverContext = null
        try { BroadcastTools.unregisterGlobalBroadcastIntent(context, wallpaperChangedReceiver) }
        catch (error: Throwable) { e(error, "setupMonet") }
    }

    override fun onDestroyView() {
        foregroundVisibility?.onWindowFocusChanged(false)
        foregroundVisibility = null
        cancelSheetAnimation()
        onViewDestroyed?.invoke()
        unregisterWallpaperReceiver()
        pendingEnterAnimation?.removeListener()
        pendingEnterAnimation = null
        clearFirstDrawListener()
        (hostLayoutObserver?.takeIf { it.isAlive } ?: hostLayoutView?.viewTreeObserver)
            ?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(hostLayoutListener)
        hostLayoutObserver = null
        hostLayoutView = null
        paneMargins = Insets.NONE
        hostDisplayId = null
        negativeButton?.setOnClickListener(null)
        title = null
        subtitle = null
        description = null
        status = null
        negativeButton = null
        fallbackPage = null
        fingerprintIcon = null
        authPreview = null
        rootView = null
        nativeStyle = null
        nativeStyleSession = null
        requestedStyleKey = null
        enterAnimationFinished = false
        containerView = null
        udfpsScrollView = null
        focusListener = null
        super.onDestroyView()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        dismissal = null
        sheetProgress = 0f
        return object : AppCompatDialog(ContextThemeWrapper(requireContext(), theme), theme) {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                if (this@BiometricPromptCompatDialog.dialog === this) {
                    foregroundVisibility?.onWindowFocusChanged(hasFocus && isActive)
                }
            }

            private val touchGuard = BiometricTouchGuard()

            override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                touchGuard.dispatch(event, foregroundVisibility?.visible != false) { super.dispatchTouchEvent(it) }

            override fun cancel() {
                // Dialog.cancel() dismisses the window before OnCancelListener is delivered.
                this@BiometricPromptCompatDialog.onCancel(this)
            }
        }.apply {
            val currentMode = DarkLightThemes.getNightModeCompatWithInscreen(context)
            val NIGHT_MODE = if (currentMode == UiModeManager.MODE_NIGHT_YES) {
                AppCompatDelegate.MODE_NIGHT_YES
            } else if (currentMode == UiModeManager.MODE_NIGHT_AUTO) {
                if (BuildCompat.isAtLeastP()) {
                    //Android 9+ deal with dark mode natively
                    AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                } else {
                    AppCompatDelegate.MODE_NIGHT_AUTO_TIME
                }
            } else {
                if (BuildCompat.isAtLeastP()) {
                    //Android 9+ deal with dark mode natively
                    AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                } else {
                    AppCompatDelegate.MODE_NIGHT_NO
                }
            }
            delegate.localNightMode = NIGHT_MODE
            this.setCanceledOnTouchOutside(true)
            this.setOnShowListener(onShowDialogInterface)
            ScreenProtection.applyProtectionInWindow(window)
            window?.let {
                // Own both effects from the first frame, without a second theme transition.
                it.setWindowAnimations(0)
                sheetDimAmount = it.attributes.dimAmount
                it.setDimAmount(0f)
                if (hideWhenWindowUnfocused) configureForegroundVisibility(it)
            }
        }
    }

    private fun configureForegroundVisibility(window: Window) {
        val decor = window.decorView
        val originalAlpha = decor.alpha
        fun render(visible: Boolean) {
            if (visible && pendingEnterAnimation == null && !enterAnimationFinished && sheetAnimator == null) {
                view?.let(::startEntry)
            }
            // A zero-alpha window can be excluded from input focus, so it could never
            // pass canReveal even when the platform shows no fingerprint prompt.
            decor.alpha = if (visible) originalAlpha else 0f
            window.setDimAmount(if (visible) sheetDimAmount * sheetProgress else 0f)
            view?.importantForAccessibility =
                if (visible) contentAccessibility else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        foregroundVisibility = ForegroundDialogVisibility(
            ExecutorHelper::postDelayed,
            ExecutorHelper::removeCallbacks,
            canReveal = { dialog?.window === window && isActive && decor.hasWindowFocus() },
            render = ::render
        )
        // Keep a focusable window and its layout attached so legacy auth and previews can start.
        render(false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (foregroundVisibility?.visible == false) {
            contentAccessibility = view.importantForAccessibility
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (savedInstanceState != null && bindInitialContent == null && onShowDialogInterface == null) {
            // Auth owners/controllers are deliberately not serialized. Never resume an orphan UI.
            view.post {
                if (isAdded && this.view === view && bindInitialContent == null && onShowDialogInterface == null)
                    dismissAllowingStateLoss()
            }
        }
        SystemBiometricDialogResources.updates.observe(viewLifecycleOwner) {
            // LiveData may coalesce completions of several concurrent configuration prefetches.
            // Always inspect the current key, not only the last completion's key.
            applyPendingNativeStyle()
        }
        viewLifecycleOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val context = context ?: return@LifecycleEventObserver
                    try {
                        if (wallpaperReceiverContext == null) {
                            BroadcastTools.registerGlobalBroadcastIntent(
                                context, wallpaperChangedReceiver,
                                IntentFilter(Intent.ACTION_WALLPAPER_CHANGED)
                            )
                            wallpaperReceiverContext = context
                        }
                        updateMonetColorsInternal(context)
                    } catch (error: Throwable) { e(error, "setupMonet") }
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> unregisterWallpaperReceiver()
                else -> Unit
            }
        })
        val host = requireActivity()
        val decor = host.window.decorView
        hostLayoutView = decor
        hostLayoutObserver = decor.viewTreeObserver.also {
            it.addOnGlobalLayoutListener(hostLayoutListener)
        }
        hostDisplayId = decor.display?.displayId
        host.observeWindowPane(viewLifecycleOwner, onChange = ::onHostPaneChanged)
        updateDialogWindowSize()
        observeFirstContentDraw(view)
        // This one-shot callback allows the frame to draw; it never waits for OnShow/auth.
        pendingEnterAnimation = view.doOnPreDraw {
            pendingEnterAnimation = null
            startEntry(view)
        }
    }

    private fun startEntry(view: View) {
        if (!isActive || this.view !== view) return
        animateSheet(entering = true) {
            if (isActive && this.view === view) {
                enterAnimationFinished = true
                logDialogTiming("enter_animation_end")
                view.post { if (this.view === view) applyPendingNativeStyle() }
            }
        }
    }

    private fun observeFirstContentDraw(view: View) {
        if (!BiometricLoggerImpl.DEBUG) return
        firstDrawView = view
        firstDrawObserver = view.viewTreeObserver
        firstDrawListener = object : ViewTreeObserver.OnDrawListener {
            private var recorded = false

            override fun onDraw() {
                if (recorded) return
                recorded = true
                // Draw dispatch on the UI thread, not GPU completion or display presentation.
                if (isActive) logDialogTiming("first_content_draw")
                view.post {
                    if (firstDrawListener === this) clearFirstDrawListener()
                }
            }
        }
        firstDrawObserver?.addOnDrawListener(firstDrawListener)
    }

    private fun clearFirstDrawListener() {
        firstDrawListener?.let { listener ->
            (firstDrawObserver?.takeIf { it.isAlive } ?: firstDrawView?.viewTreeObserver)
                ?.takeIf { it.isAlive }?.removeOnDrawListener(listener)
        }
        firstDrawListener = null
        firstDrawObserver = null
        firstDrawView = null
    }

    private fun logDialogTiming(event: String) {
        BiometricLoggerImpl.d {
            val content = rootView?.findViewById<View>(R.id.dialogLayout)
            "BiometricDialogTiming: $event uptimeMs=${SystemClock.uptimeMillis()} " +
                    "dialog=${System.identityHashCode(this)} width=${content?.width} height=${content?.height} " +
                    "style=${nativeStyle?.source ?: "fallback"}"
        }
    }

    @JvmSynthetic
    internal fun onHostPaneChanged(margins: Insets, displayId: Int) {
        val host = activity ?: return
        val content = view ?: return
        val activeDialog = dialog ?: return
        if (dismissal != null || dismissingForStageHandoff) return
        val moved = hostDisplayId != displayId
        if (moved || paneMargins != margins) {
            hostDisplayId = displayId
            paneMargins = margins
            requestedStyleKey = SystemBiometricDialogResources.configurationKey(host)
            if (!applyPendingNativeStyle()) updateDialogWindowSize()
            if (moved) SystemBiometricDialogResources.warmUp(host)
        }
        // Android may move the Activity and its attached window in separate traversals.
        // Never start a second request or dispatch a late cancel to a replacement.
        content.postOnAnimation {
            if (view !== content || dialog !== activeDialog || !isActive ||
                host.window.decorView.display?.displayId != displayId) return@postOnAnimation
            val actual = activeDialog.window?.peekDecorView()?.display?.displayId
            if (actual != null && actual != displayId) activeDialog.cancel()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val host = activity ?: return
        requestedStyleKey = SystemBiometricDialogResources.configurationKey(host)
        // This callback can precede the decor's first layout for the new configuration.
        val size = MultiWindowSupport.get(host).dialogWindowSize(useAttachedGeometry = false)
        if (!applyPendingNativeStyle(size)) updateDialogWindowSize(size)
        SystemBiometricDialogResources.warmUp(host)
    }

    private fun applyPendingNativeStyle(size: Point? = null): Boolean {
        val key = requestedStyleKey ?: return false
        if (!NativeDialogLayoutPolicy.canRebuildNativeContent(
                enterAnimationFinished, isBiometricPageActive, softwareContentActive,
                authPreview?.visibility == View.VISIBLE
            )) return false
        val host = activity ?: return false
        if (key != SystemBiometricDialogResources.configurationKey(host) ||
            !SystemBiometricDialogResources.hasCachedResult(host)) return false
        requestedStyleKey = null
        val availableSize = size ?: MultiWindowSupport.get(host).dialogWindowSize()
        val style = SystemBiometricDialogResources.cached(host)?.takeIf {
            it.fitsWindow(availableSize.x - paneMargins.left - paneMargins.right)
        }
        if (style != nativeStyle) {
            nativeStyle = style
            nativeStyleSession?.apply(
                style, isInScreenLayout, systemFingerprint = useSystemFingerprintGeometry
            )
            applySystemFallbackStyle()
            updateMonetColorsInternal(host)
        }
        updateDialogWindowSize(availableSize)
        return true
    }

    internal fun prepareSoftwareContent() {
        softwareContentActive = true
        requestedStyleKey = null
        nativeStyleSession?.apply(null, isInScreenLayout)
        nativeStyle = null
        // Match the legacy capture card on layouts where only the title would set its width.
        rootView?.findViewById<View>(R.id.dialogLayout)?.let { card ->
            card.minimumWidth = maxOf(card.minimumWidth, card.context.biometricSheetDp(390))
        }
        applySystemFallbackStyle()
        updateDialogWindowSize()
    }

    private fun applySystemFallbackStyle() {
        if (!useSystemFallbackStyle || !supportsSystemFallbackOptions()) return
        val button = negativeButton ?: return
        val holder = button.parent as LinearLayout
        val bar = holder.parent as LinearLayout
        val card = rootView?.findViewById<View>(R.id.dialogLayout) ?: return
        val context = card.context
        button.applySystemFallbackButtonStyle()
        button.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = (context.biometricSheetDp(24) - card.paddingStart).coerceAtLeast(0)
            bottomMargin = context.biometricSheetDp(8)
        }
        holder.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        bar.layoutParams = bar.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        bar.children.filter { it !== holder }.forEach {
            it.visibility = View.INVISIBLE
            it.layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
        }
        updateSystemFallbackColors()
    }

    private fun updateSystemFallbackColors() {
        if (!useSystemFallbackStyle || !supportsSystemFallbackOptions()) return
        val card = rootView?.findViewById<View>(R.id.dialogLayout) ?: return
        val context = card.context
        card.backgroundTintList = null
        val background = card.background as? GradientDrawable
        if (background == null) card.background = context.biometricSheetBackground() else {
            background.mutate()
            background.setColor(context.biometricSheetColor())
            background.cornerRadius = context.biometricSheetDp(28).toFloat()
        }
        negativeButton?.setTextColor(context.biometricActionColor())
    }

    private fun updateDialogWindowSize(size: Point? = null) {
        val host = activity ?: return
        val window = dialog?.window ?: return
        val availableSize = size ?: MultiWindowSupport.get(host).dialogWindowSize()
        val page = fallbackPage
        val rotation = nativePromptDisplayRotation(host)
        val placement = if (isInScreenLayout && page == null && rotation != null) udfpsPlacement(host, rotation) else null
        val insets = ViewCompat.getRootWindowInsets(host.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val constrained = paneMargins != Insets.NONE
        val availableWidth = minOf(availableSize.x - paneMargins.left - paneMargins.right,
            placement?.width ?: Int.MAX_VALUE).coerceAtLeast(1)
        val availableHeight = minOf(
            availableSize.y - (insets?.top ?: 0) - (insets?.bottom ?: 0) - paneMargins.top - paneMargins.bottom,
            placement?.height ?: Int.MAX_VALUE
        ).coerceAtLeast(1)
        udfpsScrollView?.maximumHeight = availableHeight

        val modern = nativeStyle?.modern
        val authOnLeft = if (modern?.twoPane == true) when (rotation) {
            Surface.ROTATION_270 -> true
            Surface.ROTATION_90 -> false
            else -> null
        } else null
        val fingerprint = modern?.fingerprintGeometry?.takeIf {
            useSystemFingerprintGeometry && page == null && !constrained &&
                host.window.decorView.display?.displayId == Display.DEFAULT_DISPLAY
        }
        val sideInset = if (authOnLeft == true) insets?.left ?: 0 else insets?.right ?: 0
        val side = fingerprint?.side?.takeIf { authOnLeft != null }
        val panelWidth = fingerprint?.panelWidth
        nativeStyleSession?.limitHeight(
            if (constrained || modern?.twoPane == true || placement != null) availableHeight else availableSize.y,
            NativeDialogPaneLayout.Position(
                iconBottom = fingerprint?.bottom?.takeIf { modern?.twoPane != true || side != null }
                    ?.let { (it - (insets?.bottom ?: 0)).coerceAtLeast(0) },
                iconSide = side?.let { (it - sideInset).coerceAtLeast(0) },
                authOnLeft = authOnLeft,
                indicatorWidth = fingerprint?.indicatorWidth,
                headerTopInset = if (side != null) insets?.top ?: 0 else 0
            )
        )
        val defaultWidth = resources.getDimensionPixelSize(R.dimen.dialog_width)
        val style = nativeStyle
        val width = when {
            page != null -> {
                val horizontalInsets = (rootView?.paddingStart ?: 0) + (rootView?.paddingEnd ?: 0)
                (page.context.biometricSheetDp(640) + horizontalInsets).coerceAtMost(availableWidth)
            }
            side != null && panelWidth != null -> (panelWidth - sideInset).coerceIn(1, availableWidth)
            style != null -> style.windowWidth(availableWidth, defaultWidth, availableHeight)
            defaultWidth > 0 -> defaultWidth.coerceAtMost(availableWidth)
            constrained || placement != null -> availableWidth
            else -> WindowManager.LayoutParams.MATCH_PARENT
        }
        val gravity = when {
            page != null -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            placement != null -> placement.gravity
            side != null -> Gravity.BOTTOM or (if (authOnLeft == true) PHYSICAL_LEFT else PHYSICAL_RIGHT)
            isInScreenLayout -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            else -> style?.gravity ?: Gravity.BOTTOM
        }
        val absolute = Gravity.getAbsoluteGravity(gravity, host.window.decorView.layoutDirection)
        val x = (placement?.xOffset ?: 0) + paneOffset(absolute, paneMargins.left, paneMargins.right, true)
        val y = (placement?.yOffset ?: 0) + paneOffset(absolute, paneMargins.top, paneMargins.bottom, false)
        val height = if (isInScreenLayout) WindowManager.LayoutParams.WRAP_CONTENT else {
            val panel = containerView
            val params = panel?.layoutParams as? FrameLayout.LayoutParams
            if (params != null && params.gravity != gravity) {
                params.gravity = gravity
                panel.layoutParams = params
            }
            if (constrained) availableHeight else WindowManager.LayoutParams.MATCH_PARENT
        }
        val attributes = window.attributes
        if (attributes.width == width && attributes.height == height &&
            attributes.gravity == gravity && attributes.x == x && attributes.y == y) return
        attributes.width = width
        attributes.height = height
        attributes.gravity = gravity
        attributes.x = x
        attributes.y = y
        window.attributes = attributes
    }

    @Suppress("DEPRECATION")
    private fun udfpsPlacement(host: Activity, rotation: Int): UdfpsDialogPlacement? {
        val decor = host.window.decorView
        val visible = Rect().also(decor::getWindowVisibleDisplayFrame)
        val display = decor.display ?: host.windowManager.defaultDisplay
        val size = Point().also(display::getRealSize)
        if (size.x <= 0 || size.y <= 0) return null
        val screen = DialogBounds(0, 0, size.x, size.y)
        var frame = DialogBounds(visible.left, visible.top, visible.right, visible.bottom)
            .intersection(screen) ?: return null
        if (decor.width > 0 && decor.height > 0) {
            val location = IntArray(2).also(decor::getLocationOnScreen)
            frame = frame.intersection(DialogBounds(location[0], location[1],
                location[0] + decor.width, location[1] + decor.height)) ?: return null
        }
        frame = DialogBounds(frame.left + paneMargins.left, frame.top + paneMargins.top,
            frame.right - paneMargins.right, frame.bottom - paneMargins.bottom)
        if (frame.width <= 0 || frame.height <= 0) return null
        val isSensorDisplay = display.displayId == Display.DEFAULT_DISPLAY
        val sensor = if (isSensorDisplay) FingerprintSensorDetector.udfpsLocation(host)?.let { location ->
            val nativeMode = display.supportedModes.maxByOrNull { it.physicalWidth.toLong() * it.physicalHeight }
                ?: display.mode
            location.onDisplay(nativeMode.physicalWidth, nativeMode.physicalHeight, screen, rotation,
                host.biometricSheetDp(8))
        } else null
        return placeUdfpsDialog(frame, screen, sensor, rotation, host.biometricSheetDp(160), host.biometricSheetDp(96),
            onSensorDisplay = isSensorDisplay)
    }

    private class UdfpsScrollView(context: Context) : ScrollView(context) {
        var maximumHeight = Int.MAX_VALUE
            set(value) {
                if (field == value) return
                field = value
                requestLayout()
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (maximumHeight == Int.MAX_VALUE) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                maximumHeight
            } else minOf(maximumHeight, MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
        }
    }

    fun <T : View?> findViewById(id: Int): T? {
        return dialog?.findViewById<T>(id)
    }

    internal fun updateMonetColorsInternal(context: Context) {
        if (Utils.isAtLeastT) {
//            E: [MonetColor api33_finger_bg = neutral1[700]; distance=0.02147931470032775]
//            E: [MonetColor api33_finger_lines = accent1[100]; distance=0.03441162299750387]

//            E: [MonetColor status_night = neutral1[200]; distance=0.016637805624463507]
//            E: [MonetColor button_night = accent1[100]; distance=0.005545935208154502]

//            E: [MonetColor status_day = neutral1[500]; distance=0.01616904070533888]
//            E: [MonetColor button_day = accent1[600]; distance=0.005545935208154502]
            val negativeButtonColor = ContextCompat.getColor(
                context,
                if (Utils.isAtLeastS) R.color.material_blue_500 else R.color.material_deep_teal_500
            )

            val textColor = ContextCompat.getColor(context, R.color.textColor)

            try {
                val monetColors = SystemColorScheme()
                if (DarkLightThemes.isNightModeCompatWithInscreen(context)) {
                    fingerprintIcon?.tintColor(monetColors.accent1[100]?.toArgb())
                    status?.setTextColor(
                        monetColors.neutral1[200]?.toArgb() ?: textColor
                    )
                    negativeButton?.setTextColor(
                        monetColors.accent1[100]?.toArgb() ?: negativeButtonColor
                    )
                    rootView?.findViewById<ViewGroup>(R.id.dialogLayout)?.let {
                        setTextToTextViews(it, monetColors.neutral1[50]?.toArgb() ?: textColor)
                        monetColors.neutral1[900]?.toArgb()?.let { color ->
                            ViewCompat.setBackgroundTintList(
                                it,
                                ColorStateList.valueOf(color)
                            )
                        } ?: run {
                            ViewCompat.setBackgroundTintList(
                                it, null
                            )
                        }

                    }
                } else {
                    fingerprintIcon?.tintColor(monetColors.accent1[100]?.toArgb())
                    negativeButton?.setTextColor(
                        monetColors.accent1[600]?.toArgb() ?: negativeButtonColor
                    )
                    status?.setTextColor(
                        monetColors.neutral1[500]?.toArgb() ?: textColor
                    )
                    rootView?.findViewById<ViewGroup>(R.id.dialogLayout)?.let {
                        setTextToTextViews(it, monetColors.neutral1[900]?.toArgb() ?: textColor)
                        monetColors.neutral1[50]?.toArgb()?.let { color ->
                            ViewCompat.setBackgroundTintList(
                                it,
                                ColorStateList.valueOf(color)
                            )
                        } ?: run {
                            ViewCompat.setBackgroundTintList(
                                it, null
                            )
                        }
                    }

                }

            } catch (e: Throwable) {
                e(e, "Monet colors")
            }

        } else if (Utils.isAtLeastS) {
            val negativeButtonColor = ContextCompat.getColor(
                context,
                if (Utils.isAtLeastS) R.color.material_blue_500 else R.color.material_deep_teal_500
            )

            val textColor = ContextCompat.getColor(context, R.color.textColor)

            try {
                val monetColors = SystemColorScheme()
                if (DarkLightThemes.isNightModeCompatWithInscreen(context)) {
                    fingerprintIcon?.tintColor(monetColors.accent1[300]?.toArgb())
                    negativeButton?.setTextColor(
                        monetColors.accent2[100]?.toArgb() ?: negativeButtonColor
                    )
                    rootView?.findViewById<ViewGroup>(R.id.dialogLayout)?.let {
                        setTextToTextViews(it, monetColors.neutral1[50]?.toArgb() ?: textColor)
                        monetColors.neutral1[900]?.toArgb()?.let { color ->
                            ViewCompat.setBackgroundTintList(
                                it,
                                ColorStateList.valueOf(color)
                            )
                        } ?: run {
                            ViewCompat.setBackgroundTintList(
                                it, null
                            )
                        }

                    }
                } else {
                    fingerprintIcon?.tintColor(monetColors.accent1[600]?.toArgb())
                    negativeButton?.setTextColor(
                        monetColors.neutral2[500]?.toArgb() ?: negativeButtonColor
                    )
                    rootView?.findViewById<ViewGroup>(R.id.dialogLayout)?.let {
                        setTextToTextViews(it, monetColors.neutral1[900]?.toArgb() ?: textColor)
                        monetColors.neutral1[50]?.toArgb()?.let { color ->
                            ViewCompat.setBackgroundTintList(
                                it,
                                ColorStateList.valueOf(color)
                            )
                        } ?: run {
                            ViewCompat.setBackgroundTintList(
                                it, null
                            )
                        }
                    }

                }

            } catch (e: Throwable) {
                e(e, "Monet colors")
            }
        }
        updateSystemFallbackColors()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun findNearestColor(name: String, color: Int) {
        var k: Int? = null
        var swatch: String? = null
        var distance: Double = Double.MAX_VALUE
        val monetColors = SystemColorScheme()
        for (key in monetColors.accent1.keys) {
            val value = monetColors.accent1[key] ?: continue
            val d = ColorUtil.colorDistance(value.toArgb(), color)
            if (d <= distance) {
                distance = d
                k = key
                swatch = "accent1"
            }
        }
        for (key in monetColors.accent2.keys) {
            val value = monetColors.accent2[key] ?: continue
            val d = ColorUtil.colorDistance(value.toArgb(), color)
            if (d <= distance) {
                distance = d
                k = key
                swatch = "accent2"
            }
        }
        for (key in monetColors.accent3.keys) {
            val value = monetColors.accent3[key] ?: continue
            val d = ColorUtil.colorDistance(value.toArgb(), color)
            if (d <= distance) {
                distance = d
                k = key
                swatch = "accent3"
            }
        }

        for (key in monetColors.neutral1.keys) {
            val value = monetColors.neutral1[key] ?: continue
            val d = ColorUtil.colorDistance(value.toArgb(), color)
            if (d <= distance) {
                distance = d
                k = key
                swatch = "neutral1"
            }
        }
        for (key in monetColors.neutral2.keys) {
            val value = monetColors.neutral2[key] ?: continue
            val d = ColorUtil.colorDistance(value.toArgb(), color)
            if (d <= distance) {
                distance = d
                k = key
                swatch = "neutral2"
            }
        }
        e("MonetColor $name = $swatch[$k]; distance=$distance")
    }

    private fun setTextToTextViews(view: View?, color: Int) {
        if (view is TextView && view !is Button) {
            view.setTextColor(color)
        } else if (view is ViewGroup) {
            val count = view.childCount
            for (i in 0 until count) {
                setTextToTextViews(view.getChildAt(i), color)
            }
        }
    }

    fun setWindowFocusChangedListener(listener: WindowFocusChangedListener?) {
        focusListener = listener
    }
}
