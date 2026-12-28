package dev.skomlach.biometric.compat.engine.internal.behavior

import android.annotation.SuppressLint
import android.content.Context

import android.os.Bundle

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.readOwnedAuthStatusWithDeadline
import dev.skomlach.biometric.compat.R as BiometricR
import dev.skomlach.biometric.custom.behavior.R
import dev.skomlach.biometric.compat.utils.ScreenProtection
import dev.skomlach.biometric.compat.utils.isTouchObscured
import dev.skomlach.common.protection.A11yDetection
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.translate.LocalizationHelper
import kotlin.math.max

/** Exclusive input ownership also prevents restoring another capture's privacy settings. */
internal object CaptureInputOwnership {
    private val owners = java.util.WeakHashMap<Any, Any>()
    @Synchronized fun acquire(keys: List<Any>, owner: Any): Boolean {
        if (keys.any { owners.containsKey(it) && owners[it] !== owner }) return false
        keys.forEach { owners[it] = owner }
        return true
    }
    @Synchronized fun release(keys: List<Any>, owner: Any) {
        keys.forEach { if (owners[it] === owner) owners.remove(it) }
    }
}

internal class BehaviorCaptureController(
    private val rootView: View,
    private val builder: BiometricPromptCompat.Builder,
    private val enroll: Boolean,
    private val onInputError: ((CharSequence) -> Unit)? = null,
    private val dispatchBackground: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
    private val dispatchMain: (Runnable) -> Unit = ExecutorHelper::post,
    private val sources: Collection<BehaviorSource> = BehaviorSource.entries,
    private val onReady: () -> Unit
) {
    private var prepared = false
    private val keyDowns = ArrayList<Long>()
    private val keyUps = ArrayList<Long>()
    private val points = ArrayList<Float>()
    private lateinit var phraseInput: TextView
    private lateinit var signaturePad: SignaturePad
    private lateinit var modeGroup: RadioGroup
    private lateinit var actionButton: Button
    private lateinit var hintText: TextView
    private lateinit var errorText: TextView
    private var typingKeyboard: View? = null
    private var signatureLabel: TextView? = null
    private var ownsTypingView = false
    private var externalSignatureContainer: ViewGroup? = null
    private var inputSession: BehaviorInputSession? = null
    private val typed = StringBuilder()
    private var updatingModes = false
    private var overlayView: View? = null
    private var mirroredHostAction: Button? = null
    private var typingPolicy: BehaviorTypingInputPolicy? = null
    @Volatile private var sessionToken: BehaviorCaptureSessionToken? = null
    private var accessibilityPending = false
    private var accessibilityGeneration: Long? = null
    private var submissionPending = false
    private var captureInvalidated = false
    private val protectedOverlayViews = ArrayList<View>()
    private val inputProtection = ArrayList<InputProtection>()
    private var canceled = false
    private var disposed = false
    private var consumerMode: BehaviorMode? = null
    private var onInputReady: (() -> Unit)? = null
    private val account = BehaviorAccount.read(builder.getExtras())
    private var enrollmentBatch: BehaviorCaptureData? = null
    private var enrollmentPolicy = EnrollmentPolicy.STANDARD
    internal val additionalSamplesRequired get() = enrollmentBatch?.step?.additionalSamplesRequired ?: 0
    internal val needsAdditionalSample get() = additionalSamplesRequired > 0
    private var stylus: Boolean? = null
    internal val collectedSamples: Int
        get() = if (prepared && enroll) BehaviorMatcher.REQUIRED else enrollmentBatch?.samples?.size ?: 0
    private val inputOwner = Any()
    private var ownedInputKeys = emptyList<Any>()

    internal fun installConsumer(
        mode: BehaviorMode, keyboardContainer: ViewGroup?, policy: EnrollmentPolicy = EnrollmentPolicy.STANDARD,
        onInputReady: (() -> Unit)? = null
    ) {
        check(!disposed && consumerMode == null)
        require(mode == BehaviorMode.SIGNATURE || builder.getBehaviorTypingView() != null)
        require(mode == BehaviorMode.TYPING || builder.getBehaviorSignatureContainer() != null)
        require(keyboardContainer == null || mode != BehaviorMode.SIGNATURE &&
            keyboardContainer !== builder.getBehaviorSignatureContainer())
        consumerMode = mode
        enrollmentPolicy = policy
        this.onInputReady = onInputReady
        prepareInputs(rootView.context, keyboardContainer)
        if (keyboardContainer != null) {
            val keys = createTypingKeyboard(keyboardContainer.context)
            typingKeyboard = keys
            protectOverlayView(keys)
            keyboardContainer.addView(keys, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        startCaptureSession()
    }

    internal fun submitConsumer(): Boolean {
        if (!disposed && consumerMode != null) prepareExtras(synchronous = onInputReady == null)
        return prepared
    }

    internal fun restartConsumer() {
        if (!disposed && consumerMode != null) startCaptureSession()
    }

    fun install() {
        val container = rootView.findViewById<FrameLayout>(R.id.auth_content_container) ?: return
        installIn(container)
    }

    internal fun installIn(container: FrameLayout, hostAction: Button? = null) {
        if (overlayView != null || disposed || prepared) return
        prepareInputs(container.context)
        resetCapturedSample()
        val alternate = hostAction?.takeIf {
            isStrictBuiltInCapture() && it.isVisible && it.hasOnClickListeners()
        }
        overlayView = createContent(container, alternate).also { container.addView(it) }
        mirroredHostAction = alternate
        alternate?.visibility = View.GONE
        startCaptureSession()
    }

    fun consumePrepared(): Boolean = prepared

    fun cancel() {
        if (disposed || canceled) return
        canceled = true
        invalidateCapture()
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        try { disposeCapture() } finally {
            CaptureInputOwnership.release(ownedInputKeys, inputOwner)
            ownedInputKeys = emptyList()
        }
    }

    private fun disposeCapture() {
        enrollmentBatch = null
        hideOverlay()
        if (consumerMode != null) typingKeyboard?.let { (it.parent as? ViewGroup)?.removeView(it) }
        typingKeyboard = null
        inputProtection.forEach { state ->
            state.view.filterTouchesWhenObscured = state.originalFilter
            if (state.acquiredProtection) ScreenProtection.applyProtectionInView(state.view, false)
        }
        inputProtection.clear()
        typingPolicy?.close()
        typingPolicy = null
        if (::signaturePad.isInitialized) {
            ScreenProtection.applyProtectionInView(signaturePad, false)
        }
        if (::signaturePad.isInitialized) externalSignatureContainer?.removeView(signaturePad)
        externalSignatureContainer = null
        BehaviorCaptureSessionRegistry.invalidate(sessionToken)
        sessionToken = null
        captureInvalidated = true
        overlayView = null
        builder.getExtras()?.let { extras ->
            if (extras.getLong(EXTRA_BEHAVIOR_SESSION_NONCE, Long.MIN_VALUE) == submittedNonce) {
                builder.setExtras(android.os.Bundle(extras).apply { clearBehaviorInput(this) })
            }
        }
    }

    private fun prepareInputs(context: Context, keyboardContainer: ViewGroup? = null) {
        val keys = (listOf<Any>(builder) + listOfNotNull(
            builder.getBehaviorTypingView(), builder.getBehaviorSignatureContainer(), keyboardContainer)).distinct()
        check(CaptureInputOwnership.acquire(keys, inputOwner)) { "Behavior input is already being captured" }
        ownedInputKeys = keys
        phraseInput = builder.getBehaviorTypingView() ?: EditText(context).apply {
            hint = localized(R.string.biometriccompat_behavior_phrase_hint)
            isSingleLine = true
            inputType = InputType.TYPE_NULL
            isFocusableInTouchMode = true
            ownsTypingView = true
        }
        if (consumerMode != BehaviorMode.SIGNATURE) {
            typingPolicy = BehaviorTypingInputPolicy(phraseInput, ::captureHardwareKey)
            protectInput(phraseInput)
        }

        externalSignatureContainer = builder.getBehaviorSignatureContainer()
        externalSignatureContainer?.let {
            protectInput(it)
        }
        signaturePad = SignaturePad(
            context = externalSignatureContainer?.context ?: context,
            lineColor = ContextCompat.getColor(context, R.color.material_deep_teal_500),
            acceptsTouch = { selectedMode() != BehaviorMode.TYPING && acceptCaptureTouch(it) },
            acceptsTool = ::acceptSignatureTool,
            acceptsPoints = { count ->
                if (count > (MAX_CAPTURED_POINT_FLOATS - points.size) / BehaviorSample.POINT_STRIDE) {
                    invalidateCapture()
                    showInputError(localized(R.string.biometriccompat_behavior_error_signature_too_long))
                    false
                } else true
            },
            onPoint = { x, y, timestamp, pressure, size, strokeId ->
                val token = sessionToken
                if (token != null) {
                    points.add(x)
                    points.add(y)
                    points.add(token.relativeUptime(timestamp).toFloat())
                    points.add(pressure)
                    points.add(size)
                    points.add(strokeId.toFloat())
                }
            },
            onInvalidated = ::interruptCapture
        )
        externalSignatureContainer?.addView(
            signaturePad,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun acceptSignatureTool(event: MotionEvent): Boolean {
        if (inputSession?.acceptTouch(event, null) != true) return false
        val pen = when (event.getToolType(0)) {
            MotionEvent.TOOL_TYPE_STYLUS -> true
            MotionEvent.TOOL_TYPE_FINGER -> false
            else -> return false
        }
        if (stylus != null && stylus != pen) return false
        stylus = pen
        return true
    }

    private fun sourceFor(mode: BehaviorMode): BehaviorSource? {
        val hardware = inputSession?.hardwareTyping == true
        if (mode == BehaviorMode.TYPING) return if (hardware) BehaviorSource.HARDWARE else BehaviorSource.KEYS
        val pen = stylus ?: return null
        return when {
            mode == BehaviorMode.SIGNATURE -> if (pen) BehaviorSource.STYLUS else BehaviorSource.FINGER
            hardware -> if (pen) BehaviorSource.HARDWARE_STYLUS else BehaviorSource.HARDWARE_FINGER
            else -> if (pen) BehaviorSource.KEYS_STYLUS else BehaviorSource.KEYS_FINGER
        }
    }

    private fun startCaptureSession(batch: BehaviorCaptureData? = null) {
        if (disposed || canceled) return
        BehaviorCaptureSessionRegistry.invalidate(sessionToken)
        enrollmentBatch = batch
        if (enroll && ::actionButton.isInitialized) {
            actionButton.text = rootView.context.getString(R.string.biometriccompat_behavior_step,
                localized(R.string.biometriccompat_behavior_action_enroll), collectedSamples + 1, BehaviorMatcher.REQUIRED)
            actionButton.contentDescription = actionButton.text
            actionButton.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        resetCapturedSample()
        clearInputError()
        val token = BehaviorCaptureSessionRegistry.start(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
        sessionToken = token
        accessibilityPending = false
        accessibilityGeneration = null
        submissionPending = false
        if (!runtimeCaptureAllowed()) return
        val session = BehaviorInputSession(rootView.context, token.startedAtUptimeMs, sources)
        inputSession = session
        if (consumerMode == null) refreshModes(session)
        else typingKeyboard?.visibility = if (session.offersTouchKeys(selectedMode())) View.VISIBLE else View.GONE
        if (!session.supports(selectedMode(), typingKeyboard != null)) {
            rejectUnavailableInput()
            return
        }
        accessibilityPending = true
        val context = rootView.context.applicationContext
        checkCapture(token, synchronous = consumerMode != null && onInputReady == null,
            read = { A11yDetection.trustedGeneration(context) }
        ) { generation ->
            accessibilityPending = false
            if (generation == null || generation != A11yDetection.settingsGeneration) {
                rejectCaptureForAccessibility()
            } else {
                accessibilityGeneration = generation
                onInputReady?.invoke()
            }
        }
    }

    private fun <T> checkCapture(
        token: BehaviorCaptureSessionToken,
        synchronous: Boolean,
        read: () -> T,
        deliver: (T) -> Unit
    ) {
        if (synchronous) {
            deliver(read())
            return
        }
        readOwnedAuthStatusWithDeadline(dispatchBackground, dispatchMain,
            { ExecutorHelper.postDelayed(it, 5_000L) }, ExecutorHelper::removeCallbacks,
            { sessionToken === token && !disposed }, read
        ) { result ->
            result.fold(deliver) { error ->
                accessibilityPending = false
                submissionPending = false
                invalidateCapture()
                showInputError(localized(if (error is java.util.concurrent.TimeoutException)
                    R.string.biometriccompat_behavior_help_timeout else R.string.biometriccompat_behavior_help_unavailable))
            }
        }
    }

    private fun rejectUnavailableInput() {
        invalidateCapture()
        if (::actionButton.isInitialized) actionButton.isEnabled = false
        showInputError(localized(R.string.biometriccompat_behavior_help_unavailable))
    }

    private fun refreshModes(session: BehaviorInputSession) {
        updatingModes = true
        val typing = session.supports(BehaviorMode.TYPING, touchKeys = true)
        val signature = session.supports(BehaviorMode.SIGNATURE, touchKeys = true)
        val combined = session.supports(BehaviorMode.COMBINED, touchKeys = true)
        modeGroup.findViewById<View>(MODE_TYPING_ID).isEnabled = typing
        modeGroup.findViewById<View>(MODE_SIGNATURE_ID).isEnabled = signature
        modeGroup.findViewById<View>(MODE_COMBINED_ID).isEnabled = combined
        if (!session.supports(selectedMode(), touchKeys = true)) {
            when {
                typing -> modeGroup.check(MODE_TYPING_ID)
                signature -> modeGroup.check(MODE_SIGNATURE_ID)
                combined -> modeGroup.check(MODE_COMBINED_ID)
                else -> modeGroup.clearCheck()
            }
        }
        updatingModes = false
        updateModeVisibility()
    }

    private fun rejectCaptureForAccessibility() {
        invalidateCapture()
        showInputError(localized(R.string.biometriccompat_behavior_error_accessibility))
    }

    private fun createContent(container: FrameLayout, hostAction: Button?): View {
        val context = container.context
        val density = context.resources.displayMetrics.density
        val accent = TypedValue().let {
            context.theme.resolveAttribute(android.R.attr.colorAccent, it, true)
            if (it.resourceId != 0) ContextCompat.getColor(context, it.resourceId) else it.data
        }
        modeGroup = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            gravity = Gravity.CENTER
            addView(RadioButton(context).apply {
                id = MODE_TYPING_ID
                text = localized(R.string.biometriccompat_behavior_mode_typing)
            })
            addView(RadioButton(context).apply {
                id = MODE_SIGNATURE_ID
                text = localized(R.string.biometriccompat_behavior_mode_signature)
            })
            addView(RadioButton(context).apply {
                id = MODE_COMBINED_ID
                text = localized(R.string.biometriccompat_behavior_mode_combined)
            })
            check(MODE_COMBINED_ID)
            setOnCheckedChangeListener { _, _ ->
                if (updatingModes) return@setOnCheckedChangeListener
                // A mode owns its input devices, partial sample and pending submission.
                // Interrupted captures still require an explicit restart.
                if (!captureInvalidated && (enroll || submissionPending || inputSession?.hasInput == true)) {
                    startCaptureSession()
                } else {
                    updateModeVisibility()
                }
            }
        }
        val checked = intArrayOf(android.R.attr.state_checked)
        for (index in 0 until modeGroup.childCount) {
            (modeGroup.getChildAt(index) as RadioButton).apply {
                buttonDrawable = null
                gravity = Gravity.CENTER
                textSize = 12f
                minHeight = (48 * density).toInt()
                setPadding((4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt())
                background = rounded(0xFFFFFFFF.toInt(), 12f * density)
                backgroundTintList = ColorStateList(arrayOf(checked, intArrayOf()),
                    intArrayOf((accent and 0x00FFFFFF) or 0x30000000, 0x00000000))
                setTextColor(ColorStateList(arrayOf(checked, intArrayOf()),
                    intArrayOf(accent, ContextCompat.getColor(context, R.color.textColor))))
                layoutParams = RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        }

        actionButton = Button(context).apply {
            text = if (enroll) {
                localized(R.string.biometriccompat_behavior_action_enroll)
            } else {
                localized(R.string.biometriccompat_behavior_action_verify)
            }
            contentDescription = text
            backgroundTintList = ColorStateList.valueOf(accent)
            setTextColor(android.graphics.Color.WHITE)
            setOnClickListener { prepareExtras() }
        }
        hintText = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.textColor))
        }
        errorText = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
            setTextColor(ContextCompat.getColor(context, R.color.material_red_500))
        }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
            addView(modeGroup)
            addView(hintText, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(errorText, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            if (builder.getBehaviorTypingView() == null) {
                (phraseInput.parent as? ViewGroup)?.removeView(phraseInput)
                addView(phraseInput, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
            typingKeyboard = createTypingKeyboard(context).also {
                addView(it, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
            if (builder.getBehaviorSignatureContainer() == null) {
                (signaturePad.parent as? ViewGroup)?.removeView(signaturePad)
                addView(TextView(context).apply {
                    signatureLabel = this
                    text = localized(R.string.biometriccompat_behavior_signature_label)
                    gravity = Gravity.CENTER
                    setTextColor(ContextCompat.getColor(context, R.color.textColor))
                })
                addView(signaturePad, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    max(180, (180 * density).toInt())
                ))
            }
            updateModeVisibility()
        }

        return object : FrameLayout(context) {
            private val visibleFrame = Rect()

            override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean =
                acceptCaptureTouch(event, requireActive = false) && super.onFilterTouchEventForSecurity(event)

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                getWindowVisibleDisplayFrame(visibleFrame)
                val windowHeight = visibleFrame.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                val parentHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED)
                    windowHeight else MeasureSpec.getSize(heightMeasureSpec)
                val height = minOf((600 * density).toInt(), windowHeight, parentHeight).coerceAtLeast(1)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            }
        }.apply {
            filterTouchesWhenObscured = true
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.biometric_capture_panel_bg)
                addView(ScrollView(context).apply {
                    isFillViewport = true
                    addView(panel)
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                // Keep cancel/fallback reachable even when the capture fields need scrolling.
                if (hostAction != null) {
                    addView(Button(context).apply {
                        text = hostAction.text
                        minHeight = (48 * density).toInt()
                        setOnClickListener {
                            if (!disposed && isShown && hostAction.isEnabled) hostAction.performClick()
                        }
                    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT))
                }
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(Button(context).apply {
                        text = localized(R.string.biometriccompat_behavior_action_restart)
                        minWidth = 0
                        setOnClickListener { startCaptureSession() }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    actionButton.minWidth = 0
                    addView(actionButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
            addView(card, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            ).apply {
                leftMargin = (12 * density).toInt()
                rightMargin = (12 * density).toInt()
                topMargin = (12 * density).toInt()
                bottomMargin = (12 * density).toInt()
            })
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            card.setOnClickListener { }
            protectOverlayView(this)
            protectOverlayView(panel)
            protectOverlayView(card)
            protectOverlayView(actionButton)
            protectOverlayView(modeGroup)
            typingKeyboard?.let(::protectOverlayView)
        }
    }

    private fun isStrictBuiltInCapture(): Boolean =
        ownsTypingView && externalSignatureContainer == null

    private fun protectOverlayView(view: View) {
        ScreenProtection.applyProtectionInView(view)
        protectedOverlayViews += view
    }

    private fun hideOverlay(invalidateSession: Boolean = true) {
        overlayView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        overlayView = null
        mirroredHostAction?.visibility = View.VISIBLE
        mirroredHostAction = null
        if (ownsTypingView && ::phraseInput.isInitialized) (phraseInput.parent as? ViewGroup)?.removeView(phraseInput)
        if (externalSignatureContainer == null && ::signaturePad.isInitialized)
            (signaturePad.parent as? ViewGroup)?.removeView(signaturePad)
        protectedOverlayViews.forEach { ScreenProtection.applyProtectionInView(it, false) }
        protectedOverlayViews.clear()
        clearCapturedData()
        if (invalidateSession) {
            BehaviorCaptureSessionRegistry.invalidate(sessionToken)
            sessionToken = null
        }
    }

    private fun resetCapturedSample() {
        prepared = false
        captureInvalidated = false
        clearCapturedData()
        if (::actionButton.isInitialized) actionButton.isEnabled = true
    }

    private fun clearCapturedData() {
        stylus = null
        inputSession = null
        typed.clear()
        keyDowns.clear()
        keyUps.clear()
        points.clear()
        if (::signaturePad.isInitialized) signaturePad.clear()
        if (ownsTypingView && ::phraseInput.isInitialized) {
            phraseInput.text = ""
        }
    }

    private fun captureHardwareKey(event: KeyEvent): Boolean {
        if (selectedMode() == BehaviorMode.SIGNATURE) return false
        val delete = event.keyCode == KeyEvent.KEYCODE_DEL
        if (event.action !in KeyEvent.ACTION_DOWN..KeyEvent.ACTION_UP || event.keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            if (!captureInvalidated && !prepared && sessionToken != null) interruptCapture()
            return true
        }
        val char = event.unicodeChar
        if (!delete && (char !in 32..0xffff || char.toChar().isISOControl())) return false
        if (!runtimeCaptureAllowed() || captureInvalidated || prepared) return true
        val token = sessionToken ?: return true
        if (SystemClock.elapsedRealtime() - token.startedAtMs > MAX_CAPTURE_DURATION_MS) {
            invalidateCapture()
            showInputError(localized(R.string.biometriccompat_behavior_help_timeout))
            return true
        }
        val index = inputSession?.keySlot(event, keyDowns.size)
        if (index == null || event.isCtrlPressed || event.isMetaPressed) {
            interruptCapture()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (delete) {
                removeLastTypedCharacter()
            } else {
                appendTypedCharacter(char.toChar().toString(), event.eventTime, null)
            }
        } else if (!delete && index != BehaviorInputSession.DELETED_SLOT) {
            if (index !in keyUps.indices || keyUps[index] >= 0) interruptCapture()
            else keyUps[index] = token.relativeUptime(event.eventTime)
        }
        return true
    }

    private fun updateModeVisibility() {
        val mode = selectedMode()
        if (ownsTypingView) {
            phraseInput.visibility = if (mode != BehaviorMode.SIGNATURE) View.VISIBLE else View.GONE
        }
        typingKeyboard?.visibility = if (inputSession?.offersTouchKeys(mode) == true)
            View.VISIBLE else View.GONE
        signaturePad.visibility = if (mode != BehaviorMode.TYPING) View.VISIBLE else View.GONE
        signatureLabel?.visibility = signaturePad.visibility
        hintText.text = when (mode) {
            BehaviorMode.TYPING -> localized(R.string.biometriccompat_behavior_hint_typing)
            BehaviorMode.SIGNATURE -> localized(R.string.biometriccompat_behavior_hint_signature)
            BehaviorMode.COMBINED -> localized(R.string.biometriccompat_behavior_hint_combined)
        }
        if (!captureInvalidated) clearInputError()
    }

    private fun createTypingKeyboard(context: android.content.Context): View {
        val density = context.resources.displayMetrics.density
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
            KEY_ROWS.forEach { row ->
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    row.forEach { key ->
                        addView(createKeyButton(context, key), LinearLayout.LayoutParams(
                            0,
                            (48 * density).toInt(),
                            if (key == KEY_SPACE) 2f else 1f
                        ).apply {
                            leftMargin = (2 * density).toInt()
                            rightMargin = (2 * density).toInt()
                            topMargin = (2 * density).toInt()
                            bottomMargin = (2 * density).toInt()
                        })
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
        }
    }

    private fun createKeyButton(context: android.content.Context, key: String): TextView {
        val density = context.resources.displayMetrics.density
        return object : AppCompatTextView(context) {
            override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean =
                acceptCaptureTouch(event) && super.onFilterTouchEventForSecurity(event)
        }.apply {
            text = when (key) {
                KEY_SPACE -> localized(R.string.biometriccompat_behavior_key_space)
                KEY_BACKSPACE -> localized(R.string.biometriccompat_behavior_key_backspace)
                else -> key
            }
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.textColor))
            background = ContextCompat.getDrawable(context, R.drawable.biometric_capture_surface_bg)
            filterTouchesWhenObscured = true
            setOnTouchListener { view, event ->
                if (selectedMode() == BehaviorMode.SIGNATURE || !acceptCaptureTouch(event)) return@setOnTouchListener true
                if (inputSession?.acceptTouch(event, key) != true) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    interruptCapture()
                    return@setOnTouchListener true
                }
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                        if (key == KEY_BACKSPACE) removeLastTypedCharacter()
                        else appendTypedCharacter(key, event.downTime, event.eventTime)
                        // Only a validated touch can change the sample. A click alone carries no timing evidence.
                        view.performClick()
                    }
                }
                true
            }
        }
    }

    private fun appendTypedCharacter(key: String, downTime: Long, upTime: Long?) {
        val token = sessionToken ?: return
        if (!typed.contentEquals(phraseInput.text)) {
            interruptCapture()
            return
        }
        if (typed.length >= MAX_CAPTURED_TYPING_CHARS ||
            keyDowns.size >= MAX_CAPTURED_TYPING_EVENTS
        ) {
            invalidateCapture()
            showInputError(localized(R.string.biometriccompat_behavior_error_phrase_too_long))
            return
        }
        typed.append(key)
        keyDowns.add(token.relativeUptime(downTime))
        keyUps.add(upTime?.let(token::relativeUptime) ?: -1L)
        phraseInput.append(key)
    }

    private fun removeLastTypedCharacter() {
        if (!typed.contentEquals(phraseInput.text)) {
            interruptCapture()
            return
        }
        if (typed.isEmpty()) return
        typed.deleteCharAt(typed.lastIndex)
        keyDowns.removeAt(keyDowns.lastIndex)
        keyUps.removeAt(keyUps.lastIndex)
        phraseInput.text = typed.toString()
    }

    private fun invalidateCapture() {
        enrollmentBatch = null
        captureInvalidated = true
        BehaviorCaptureSessionRegistry.invalidate(sessionToken)
        sessionToken = null
        clearCapturedData()
    }

    private fun interruptCapture() {
        invalidateCapture()
        showInputError(localized(R.string.biometriccompat_behavior_error_capture_invalid))
    }

    private fun acceptCaptureTouch(event: MotionEvent, requireActive: Boolean = true): Boolean {
        if (isTouchObscured(event)) {
            invalidateCapture()
            showInputError(localized(R.string.biometriccompat_behavior_error_touch_obscured))
            return false
        }
        if (event.pointerCount != 1) {
            interruptCapture()
            return false
        }
        // Recovery and dismissal controls must remain usable after capture is invalidated.
        if (!requireActive) return true
        if (!runtimeCaptureAllowed()) return false
        if (captureInvalidated || disposed || prepared || sessionToken == null) return false
        if (SystemClock.elapsedRealtime() - sessionToken!!.startedAtMs > MAX_CAPTURE_DURATION_MS) {
            invalidateCapture()
            showInputError(localized(R.string.biometriccompat_behavior_help_timeout))
            return false
        }
        return true
    }

    private fun protectInput(view: View) {
        val originalFilter = view.filterTouchesWhenObscured
        val alreadyProtected = view.getTag(BiometricR.id.bio_tag_screen_protection_applied) == true
        if (!alreadyProtected) ScreenProtection.applyProtectionInView(view)
        inputProtection += InputProtection(view, originalFilter,
            !alreadyProtected && view.getTag(BiometricR.id.bio_tag_screen_protection_applied) == true)
        view.filterTouchesWhenObscured = true
    }

    private data class InputProtection(val view: View, val originalFilter: Boolean, val acquiredProtection: Boolean)
    private var submittedNonce: Long? = null

    private fun runtimeCaptureAllowed(): Boolean {
        if (canceled || disposed || accessibilityPending || submissionPending) return false
        if (accessibilityGeneration?.let { it != A11yDetection.settingsGeneration } == true) {
            rejectCaptureForAccessibility()
            return false
        }
        if (!BiometricPromptCompat.hasDetectedRuntimeHooks()) return true
        invalidateCapture()
        showInputError(localized(R.string.biometriccompat_behavior_help_unavailable))
        return false
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount")
    private fun prepareExtras(synchronous: Boolean = false) {
        if (prepared || captureInvalidated || !runtimeCaptureAllowed()) return
        val mode = selectedMode()
        if (inputSession?.complete != true ||
            mode != BehaviorMode.SIGNATURE && !typed.contentEquals(phraseInput.text)
        ) {
            interruptCapture()
            return
        }
        val phrase = typed.toString()
        val token = sessionToken ?: return
        val nowMs = SystemClock.elapsedRealtime()
        when (evaluateBehaviorCaptureSession(
            nowMs = nowMs,
            submitted = prepared,
            token = token,
            expectedNonce = token.nonce,
            maxDurationMs = MAX_CAPTURE_DURATION_MS
        )) {
            BehaviorCaptureSessionDecision.ACTIVE -> Unit
            BehaviorCaptureSessionDecision.EXPIRED -> {
                invalidateCapture()
                showInputError(localized(R.string.biometriccompat_behavior_help_timeout))
                return
            }
            BehaviorCaptureSessionDecision.ALREADY_SUBMITTED,
            BehaviorCaptureSessionDecision.INVALID_TOKEN -> return
        }
        val hasTyping = phrase.trim().length >= MIN_TYPING_CHARS &&
            keyDowns.size >= MIN_TYPING_EVENTS &&
            keyDowns.size == keyUps.size
        val hasSignature = points.size >= BehaviorSample.POINT_STRIDE * MIN_SIGNATURE_POINTS
        if ((mode == BehaviorMode.TYPING || mode == BehaviorMode.COMBINED) && !hasTyping) {
            showInputError(localized(R.string.biometriccompat_behavior_error_need_typing))
            return
        }
        if ((mode == BehaviorMode.SIGNATURE || mode == BehaviorMode.COMBINED) && !hasSignature) {
            showInputError(localized(R.string.biometriccompat_behavior_error_need_signature))
            return
        }
        val source = sourceFor(mode)
        val batch = enrollmentBatch
        if (source == null || (batch != null && batch.source != source) ||
            BehaviorAccount.read(builder.getExtras()) != account) {
            interruptCapture()
            return
        }
        if (source !in sources) {
            invalidateCapture()
            showInputError(localized(R.string.biometriccompat_behavior_help_not_registered))
            return
        }
        if (inputSession?.stillConnected(mode, source) != true) {
            rejectUnavailableInput()
            return
        }
        submissionPending = true
        val downs = keyDowns.toList()
        val ups = keyUps.toList()
        val strokeData = points.toFloatArray()
        val latestEvent = token.relativeUptime(SystemClock.uptimeMillis())
        val existingExtras = builder.getExtras()
        val captureContext = rootView.context.applicationContext
        val generation = accessibilityGeneration
        val enrolling = enroll
        val policy = enrollmentPolicy
        checkCapture(token, synchronous, read = {
            val trusted = generation != null && generation == A11yDetection.trustedGeneration(captureContext)
            val extras = if (trusted) runCatching {
                val sample = BehaviorSample(mode, phrase.trim(), downs, ups, decodeCapturedPoints(strokeData))
                    .normalizedForMode()
                val decision = evaluateBehaviorSampleIntegrity(sample, 0L, latestEvent, MAX_INTER_EVENT_GAP_MS, source)
                if (decision == BehaviorInputIntegrityDecision.ACCEPT) {
                    sealBehaviorExtras(existingExtras, sample, enrolling, token, SystemClock.elapsedRealtime(),
                        source, batch?.step ?: BehaviorMatcher.EnrollmentStep(emptyList()), policy)
                } else null
            }.getOrNull() else null
            strokeData.fill(0f)
            trusted to extras
        }) { (trusted, extras) ->
            submissionPending = false
            if (!runtimeCaptureAllowed()) return@checkCapture
            when {
                !trusted -> rejectCaptureForAccessibility()
                !synchronous && inputSession?.stillConnected(mode, source) != true -> rejectUnavailableInput()
                BehaviorAccount.read(builder.getExtras()) != account -> interruptCapture()
                extras == null -> {
                    if (enroll) startCaptureSession(batch)
                    showInputError(localized(R.string.biometriccompat_behavior_error_capture_invalid))
                }
                enroll && !BehaviorCaptureSessionRegistry.isCompleteEnrollment(token) -> {
                    val partial = BehaviorCaptureSessionRegistry.consumeCapture(
                        token.nonce, SystemClock.elapsedRealtime(), true)
                    if (partial == null) interruptCapture() else {
                        val restarted = partial.practiceSample == null && partial.samples.size <= collectedSamples
                        startCaptureSession(partial)
                        if (restarted) showInputError(localized(R.string.biometriccompat_behavior_error_capture_invalid))
                    }
                }
                else -> publishSample(token, extras)
            }
        }
    }

    private fun publishSample(token: BehaviorCaptureSessionToken, extras: Bundle) {
        enrollmentBatch = null
        prepared = true
        submittedNonce = token.nonce
        builder.setExtras(extras)
        if (::actionButton.isInitialized) actionButton.isEnabled = false
        rootView.findViewById<TextView>(R.id.status)?.text =
            localized(R.string.biometriccompat_behavior_status_checking)
        hideOverlay(invalidateSession = false)
        onReady()
    }

    private fun showInputError(message: CharSequence) {
        if (::errorText.isInitialized) {
            errorText.text = message
            errorText.visibility = View.VISIBLE
        }
        onInputError?.invoke(message)
        rootView.findViewById<TextView>(R.id.status)?.text = message
    }

    private fun clearInputError() {
        if (::errorText.isInitialized) {
            errorText.text = null
            errorText.visibility = View.GONE
        }
    }

    private fun selectedMode(): BehaviorMode {
        consumerMode?.let { return it }
        return when (modeGroup.checkedRadioButtonId) {
            MODE_TYPING_ID -> BehaviorMode.TYPING
            MODE_SIGNATURE_ID -> BehaviorMode.SIGNATURE
            else -> BehaviorMode.COMBINED
        }
    }

    private class SignaturePad(
        context: android.content.Context,
        lineColor: Int,
        private val acceptsTouch: (MotionEvent) -> Boolean,
        private val acceptsTool: (MotionEvent) -> Boolean,
        private val acceptsPoints: (Int) -> Boolean,
        private val onPoint: (Float, Float, Long, Float, Float, Int) -> Unit,
        private val onInvalidated: () -> Unit
    ) : View(context) {
        private val path = Path()
        private var strokeId = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lineColor
            strokeWidth = context.resources.displayMetrics.density * 2.5f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        init {
            filterTouchesWhenObscured = true
            ScreenProtection.applyProtectionInView(this)
            background = ContextCompat.getDrawable(
                context,
                R.drawable.biometric_capture_surface_bg
            )
        }

        fun clear() {
            parent?.requestDisallowInterceptTouchEvent(false)
            path.reset()
            strokeId = 0
            invalidate()
        }

        // This surface records strokes, not clicks. A synthetic click cannot supply signature evidence.
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!acceptsTouch(event)) return true
            if (!acceptsTool(event)) {
                onInvalidated()
                return true
            }
            // Admit a whole motion batch before drawing it, including historical stylus samples.
            val recordsPoints = event.actionMasked == MotionEvent.ACTION_DOWN ||
                event.actionMasked == MotionEvent.ACTION_MOVE
            if (recordsPoints && !acceptsPoints(event.historySize + 1)) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    path.moveTo(event.x, event.y)
                }
                MotionEvent.ACTION_MOVE -> path.lineTo(event.x, event.y)
                MotionEvent.ACTION_UP -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    strokeId++
                }
                MotionEvent.ACTION_CANCEL -> {
                    clear()
                    onInvalidated()
                    return true
                }
            }
            if (recordsPoints) {
                for (index in 0 until event.historySize) {
                    onPoint(
                        event.getHistoricalX(index),
                        event.getHistoricalY(index),
                        event.getHistoricalEventTime(index),
                        event.getHistoricalPressure(index),
                        event.getHistoricalSize(index),
                        strokeId
                    )
                }
                onPoint(event.x, event.y, event.eventTime, event.pressure, event.size, strokeId)
                invalidate()
                return true
            }
            return true
        }

        override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean =
            acceptsTouch(event) && super.onFilterTouchEventForSecurity(event)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawPath(path, paint)
        }
    }

    private companion object {
        const val MODE_TYPING_ID = 0x510001
        const val MODE_SIGNATURE_ID = 0x510002
        const val MODE_COMBINED_ID = 0x510003
        const val MAX_CAPTURED_TYPING_CHARS = 256
        const val MAX_CAPTURED_TYPING_EVENTS = 512
        const val MAX_CAPTURED_SIGNATURE_POINTS = 2048
        const val MAX_CAPTURED_POINT_FLOATS =
            MAX_CAPTURED_SIGNATURE_POINTS * BehaviorSample.POINT_STRIDE
        const val MAX_CAPTURE_DURATION_MS = 30_000L
        const val MAX_INTER_EVENT_GAP_MS = 2_000L
        const val MIN_TYPING_CHARS = 5
        const val MIN_TYPING_EVENTS = 5
        const val MIN_SIGNATURE_POINTS = 16
        const val KEY_SPACE = " "
        const val KEY_BACKSPACE = "backspace"
        val KEY_ROWS = listOf(
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
            listOf("z", "x", "c", "v", "b", "n", "m", KEY_BACKSPACE),
            listOf(KEY_SPACE)
        )

        fun rounded(color: Int, radius: Float): GradientDrawable {
            return GradientDrawable().apply {
                setColor(color)
                cornerRadius = radius
            }
        }
    }

    private fun localized(id: Int, vararg formatArgs: Any?): String {
        return LocalizationHelper.getLocalizedString(rootView.context, id, *formatArgs)
    }
}

private fun decodeCapturedPoints(values: FloatArray): List<BehaviorPoint> =
    List(values.size / BehaviorSample.POINT_STRIDE) { point ->
        val offset = point * BehaviorSample.POINT_STRIDE
        BehaviorPoint(
            x = values[offset],
            y = values[offset + 1],
            timestampMs = values[offset + 2].toLong(),
            pressure = values[offset + 3].takeIf { it >= 0f },
            size = values[offset + 4].takeIf { it >= 0f },
            strokeId = values[offset + 5].toInt()
        )
    }
