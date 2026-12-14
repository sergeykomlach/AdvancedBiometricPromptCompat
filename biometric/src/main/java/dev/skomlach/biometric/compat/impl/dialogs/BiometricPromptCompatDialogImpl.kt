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

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.FragmentManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricFragmentHost
import androidx.core.content.ContextCompat
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BehaviorAuthMode
import dev.skomlach.biometric.compat.BiometricFallbackAction
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.supportsSystemFallbackOptions
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptDelegate
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptHost
import dev.skomlach.biometric.compat.custom.SoftwarePromptStatus
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import dev.skomlach.biometric.compat.impl.AuthCallback
import dev.skomlach.biometric.compat.impl.AuthResult
import dev.skomlach.biometric.compat.utils.BiometricTitle
import dev.skomlach.biometric.compat.utils.WindowFocusChangedListener
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.Utils
import dev.skomlach.common.translate.LocalizationHelper
import java.util.concurrent.atomic.AtomicBoolean


class BiometricPromptCompatDialogImpl(
    private val compatBuilder: BiometricPromptCompat.Builder,
    private var authCallback: AuthCallback?,
    private val isInScreen: Boolean = false
) {

    private val animateHandler: Handler
    private val dialog: BiometricPromptCompatDialog
    private val promptText: CharSequence
    private var fingerprintNeedsGuidance = false
    private val normalStatusText: CharSequence
        get() = when {
            !dialog.useSystemFingerprintMain -> promptText
            fingerprintNeedsGuidance -> dialog.systemFingerprintRetryHint ?: promptText
            else -> ""
        }
    private val too_many_attempts: CharSequence
    private val not_recognized: CharSequence
    private val inProgress = AtomicBoolean(false)
    val WHAT_RESTORE_NORMAL_STATE = 0

    var authFinishedCopy: MutableMap<BiometricType?, AuthResult> = mutableMapOf()
    private var softwarePromptDelegate: SoftwareBiometricPromptDelegate? = null
    internal var preparedExtras: android.os.Bundle? = null
        private set
    @Volatile private var feedbackClosed = false
    @Volatile private var feedbackGeneration = 0L
    private val foregroundFeedback = compatBuilder.foregroundFeedback
    internal var hideWhenWindowUnfocused: Boolean
        get() = dialog.hideWhenWindowUnfocused
        set(value) {
            dialog.hideWhenWindowUnfocused = value
        }
    internal var legacyUiTypes: Set<BiometricType>? = null
    private var feedbackDialogView: View? = null
    private val fallbackActions = compatBuilder.getCompatFallbackActions()
    private val onFallbackSelected = compatBuilder.onCompatFallbackSelected


    init {
        promptText = BiometricTitle.getRelevantTitle(
            compatBuilder.getActivity() ?: compatBuilder.getContext(),
            compatBuilder.getEffectiveAvailableTypes()
        )
        too_many_attempts = try {
            compatBuilder.getContext()
                .getString(androidx.biometric.R.string.fingerprint_error_lockout)
        } catch (_: Exception) {
            LocalizationHelper.getLocalizedString(
                compatBuilder.getContext(),
                R.string.biometriccompat_fingerprint_error_lockout
            )
        }
        not_recognized = try {
            compatBuilder.getContext()
                .getString(androidx.biometric.R.string.fingerprint_not_recognized)
        } catch (_: Exception) {
            LocalizationHelper.getLocalizedString(
                compatBuilder.getContext(),
                R.string.biometriccompat_fingerprint_not_recognized
            )
        }
        animateHandler = AnimateHandler(Looper.getMainLooper())
        dialog = BiometricPromptCompatDialog.getFragment(isInScreen)
        dialog.useSystemFallbackStyle = fallbackActions.isNotEmpty() && supportsSystemFallbackOptions()
        dialog.useSystemFingerprintGeometry = !isInScreen && !compatBuilder.enroll &&
            compatBuilder.getAuthenticationExecutionTypes().singleOrNull() == BiometricType.BIOMETRIC_FINGERPRINT &&
            primaryPreparedLegacyModule?.second is API23FingerprintModule
        dialog.onViewDestroyed = {
            clearFeedback()
            detachWindowListeners()
            val delegate = softwarePromptDelegate
            softwarePromptDelegate = null
            runCatching { delegate?.dispose() }.onFailure { e(it) }
        }
        dialog.setOnDismissListener {
            clearFeedback()
            e("BiometricPromptGenericImpl.AbstractBiometricPromptCompat. dismissed.")
            softwarePromptDelegate?.dispose()
            softwarePromptDelegate = null
            detachWindowListeners()
            if (inProgress.get()) {
                inProgress.set(false)
                authCallback?.stopAuth()
            }
            authCallback?.onUiClosed()
        }
        dialog.setOnCancelListener {
            clearFeedback(cancelCapture = true)
            e("BiometricPromptGenericImpl.AbstractBiometricPromptCompat. canceled.")

            authCallback?.cancelAuth()
            detachWindowListeners()
            if (inProgress.get()) {
                inProgress.set(false)
                authCallback?.stopAuth()
            }
        }
        dialog.bindInitialContent = {
            if (compatBuilder.getTitle() == null) {
                dialog.title?.visibility = View.GONE
            } else {
                dialog.title?.visibility = View.VISIBLE
                dialog.title?.text = compatBuilder.getTitle()
            }
            if (compatBuilder.getSubtitle() == null) {
                dialog.subtitle?.visibility = View.GONE
            } else {
                dialog.subtitle?.visibility = View.VISIBLE
                dialog.subtitle?.text = compatBuilder.getSubtitle()
            }
            if (compatBuilder.getDescription() == null) {
                dialog.description?.visibility = View.GONE
            } else {
                dialog.description?.visibility = View.VISIBLE
                dialog.description?.text = compatBuilder.getDescription()
            }

            dialog.negativeButton?.apply {
                val singleAction = fallbackActions.singleOrNull()
                text = when {
                    singleAction != null -> singleAction.label(context)
                    fallbackActions.isNotEmpty() -> dialog.systemFallbackCopy?.button
                        ?: context.getText(R.string.biometriccompat_verify_another_way)
                    else -> compatBuilder.getNegativeButtonText() ?: context.getText(android.R.string.cancel)
                }
                setOnClickListener {
                    if (!dialog.isBiometricPageActive) return@setOnClickListener
                    when {
                        singleAction != null -> selectFallback(singleAction)
                        fallbackActions.isNotEmpty() -> {
                            if (dialog.showFallbackOptions(fallbackActions, ::returnToBiometrics, ::selectFallback)) {
                                pauseBiometricPage()
                            }
                        }
                        else -> {
                            dismissDialog()
                            authCallback?.cancelAuth()
                        }
                    }
                }
            }

            dialog.showStatusMessage(normalStatusText)

            dialog.fingerprintIcon?.setState(
                FingerprintIconView.State.ON,
                false,
                primaryBiometricType
            )
        }
        dialog.setOnShowListener {
            // A first-frame button/outside tap can cancel before the queued OnShow arrives.
            if (!dialog.isActive) return@setOnShowListener
            attachWindowListeners()
            startBiometricPage()
        }
    }

    private fun startBiometricPage() {
        if (!dialog.isBiometricPageActive || feedbackDialogView != null) return
        // Each visit owns its software capture and feedback independently.
        feedbackClosed = false
        val generation = ++feedbackGeneration
        val primaryModule = primaryPreparedLegacyModule
        val source = primaryModule?.first ?: BiometricType.BIOMETRIC_ANY
        fun active() = !feedbackClosed && feedbackGeneration == generation && dialog.isBiometricPageActive
        dialog.rootView?.findViewById<View>(R.id.dialogLayout)?.let { card ->
            feedbackDialogView = card
            foregroundFeedback?.attachDialog(card) { status ->
                if (active()) {
                    val message = status?.asLegacyHelpMessage()
                    if (!message.isNullOrBlank()) fingerprintNeedsGuidance = true
                    val text = message ?: normalStatusText
                    if (dialog.status?.text?.toString() != text.toString()) dialog.showStatusMessage(text)
                    dialog.status?.setTextColor(ContextCompat.getColor(card.context,
                        if (status?.terminal == true) R.color.material_red_500 else R.color.textColor))
                }
            }
        }
        e("BiometricPromptGenericImpl.AbstractBiometricPromptCompat. started.")

        // The prepared module already passed provider availability checks off Main.
        // Reuse its paired prompt factory and let authentication recheck lockout.
        val runtime = (primaryModule?.second as? SoftwareBiometricModule)?.runtime
        softwarePromptDelegate = runtime?.takeIf { it.promptFactory?.biometricType == source }?.createPrompt(
                SoftwareBiometricPromptHost(
                    context = dialog.rootView?.context ?: compatBuilder.getContext(),
                    builder = compatBuilder,
                    enroll = compatBuilder.enroll,
                    rootView = dialog.rootView,
                    callbacks = object : SoftwareBiometricPromptHost.Callbacks, SoftwareBiometricFragmentHost {
                        override fun mountContent(ownerTag: String, fragment: Fragment): Boolean {
                            if (!active() || dialog.childFragmentManager.isStateSaved) return false
                            dialog.prepareSoftwareContent()
                            val root = dialog.rootView ?: return false
                            val auth = root.findViewById<View>(R.id.auth_content_container) ?: return false
                            val parent = auth.parent as? LinearLayout ?: return false
                            val content = root.findViewById<FragmentContainerView>(R.id.software_capture_content)
                                ?: FragmentContainerView(root.context).also {
                                    it.id = R.id.software_capture_content
                                    parent.addView(it, parent.indexOfChild(auth), LinearLayout.LayoutParams(-1, -2))
                                }
                            dialog.fingerprintIcon?.visibility = View.GONE
                            content.visibility = View.VISIBLE
                            return runCatching {
                                dialog.childFragmentManager.beginTransaction()
                                    .replace(content.id, fragment, ownerTag).commitNow()
                                true
                            }.getOrElse { e(it); false }
                        }

                        override fun unmountContent(ownerTag: String) {
                            if (!active() || dialog.childFragmentManager.isStateSaved || dialog.view == null) return
                            dialog.childFragmentManager.findFragmentByTag(ownerTag)?.let { fragment ->
                                // Disposal can occur from the parent's view-destruction transaction.
                                dialog.childFragmentManager.beginTransaction().remove(fragment).commit()
                            }
                        }
                        override fun onHelp(message: CharSequence) {
                            onStatus(SoftwarePromptStatus(primaryText = message))
                        }

                        override fun onStatus(status: SoftwarePromptStatus) {
                            dispatchFeedback(generation) {
                                if (active()) this@BiometricPromptCompatDialogImpl.onSoftwareStatus(status, source)
                            }
                        }

                        override fun onReady(extras: android.os.Bundle?) {
                            dispatchFeedback(generation) {
                                if (!active() || inProgress.get()) return@dispatchFeedback
                                preparedExtras = extras?.let { android.os.Bundle(it) }
                                startAuth()
                            }
                        }

                        override fun onFailure(result: dev.skomlach.biometric.compat.AuthenticationResult) {
                            dispatchFeedback(generation) { authCallback?.onPreAuthFailure(result) }
                        }

                        override fun isPromptActive(): Boolean = active()
                    }
                )
            )?.also { delegate ->
                if (delegate.shouldInstall()) {
                    delegate.install()
                }
                delegate.start()
            }

        startAuth()
    }

    private fun pauseBiometricPage() {
        clearFeedback()
        inProgress.set(false)
        authCallback?.pauseAuth()
        val delegate = softwarePromptDelegate
        softwarePromptDelegate = null
        runCatching { delegate?.dispose() }.onFailure { e(it) }
        val manager = dialog.childFragmentManager
        if (!manager.isStateSaved) {
            manager.findFragmentById(R.id.software_capture_content)?.let { child ->
                manager.beginTransaction().remove(child).commitNow()
            }
        }
    }

    private fun returnToBiometrics() {
        if (!dialog.returnToBiometrics()) return
        if (dialog.useSystemFingerprintMain) restoreFingerprintIndicator()
        startBiometricPage()
    }

    private fun selectFallback(action: BiometricFallbackAction) {
        if (!dialog.isActive) return
        if (dialog.useSystemFallbackStyle && action is BiometricFallbackAction.Custom) {
            if (dialog.isBiometricPageActive) pauseBiometricPage()
            dialog.dismissAfterFallbackSelection {
                if (onFallbackSelected?.invoke(action) != true) authCallback?.cancelAuth()
            }
            return
        }
        if (onFallbackSelected?.invoke(action) != true) return
        if (dialog.isBiometricPageActive) pauseBiometricPage()
        // Release this window/tag before a terminal callback can open a replacement prompt.
        dialog.dismissWithoutAnimation()
    }

    private val primaryPreparedLegacyModule
        get() = compatBuilder.preferredPreparedLegacyModule(
            (legacyUiTypes ?: compatBuilder.getAuthenticationExecutionTypes()).filterNot { authFinishedCopy.containsKey(it) }
        )

    private val primaryBiometricType: BiometricType
        get() = primaryPreparedLegacyModule?.first ?: BiometricType.BIOMETRIC_ANY
    private val onWindowFocusChangeListener: WindowFocusChangedListener =
        object : WindowFocusChangedListener {
            override fun onStartWatching() {
                e("BiometricPromptGenericImpl.onStartWatching")
            }

            override fun hasFocus(hasFocus: Boolean) {
                e("BiometricPromptGenericImpl.onWindowFocusChanged - fallback dialog $hasFocus")
                if (hasFocus) {
                    startAuth()
                } else {
                    if (keepAuthWhileWindowVisible) {
                        e("BiometricPromptGenericImpl.onWindowFocusChanged - do not cancelAuth - visible in multiwindow")
                        return
                    }
                    e("BiometricPromptGenericImpl.onWindowFocusChanged - cancelAuth")
                    cancelAuth()
                }
            }
        }


    private fun attachWindowListeners() {
        try {
            if (!isInScreen) {
                dialog.setWindowFocusChangedListener(onWindowFocusChangeListener)
            }
        } catch (we: Throwable) {
            e(we)
        }
    }

    private fun detachWindowListeners() {
        try {
            if (!isInScreen) {
                dialog.setWindowFocusChangedListener(null)
            }
        } catch (we: Throwable) {
            e(we)
        }
    }

    //in case app switched to the SplitScreen mode we need to skip onPause on lost focus cases
    private val keepAuthWhileWindowVisible: Boolean
        get() = compatBuilder.getMultiWindowSupport().isInMultiWindow &&
                inProgress.get() && dialog.isShowing

    private fun startAuth() {
        if (!inProgress.get() && dialog.isBiometricPageActive) {
            if (softwarePromptDelegate?.isReadyToStartAuth() == false) {
                return
            }
            inProgress.set(true)
            authCallback?.startAuth()
        }
    }

    private fun cancelAuth() {
        if (inProgress.get() && dialog.isShowing) {
            inProgress.set(false)
            authCallback?.stopAuth()
        }
    }

    fun showDialog() {
        feedbackClosed = false
        val generation = feedbackGeneration
        // Avoid executing FragmentManager transactions from a preceding fragment's callback.
        animateHandler.post {
            if (feedbackClosed || feedbackGeneration != generation) return@post
            val manager = compatBuilder.getActivity()?.supportFragmentManager
            val shown = manager != null && runCatching { dialog.showReplacingPrevious(manager) }
                .onFailure { e(it) }.getOrDefault(false)
            if (!shown) {
                authCallback?.onPreAuthFailure(AuthenticationResult(
                    compatBuilder.getBiometricAuthRequest().type,
                    reason = AuthenticationFailureReason.INTERNAL_ERROR
                ))
            }
        }
    }

    val authPreview: SurfaceView?
        get() = dialog.authPreview

    private fun clearFeedback(cancelCapture: Boolean = false) {
        val capture = softwarePromptDelegate.takeIf { cancelCapture && !feedbackClosed }
        feedbackClosed = true
        feedbackGeneration++
        preparedExtras = null
        foregroundFeedback?.detachDialog(feedbackDialogView)
        feedbackDialogView = null
        animateHandler.removeCallbacksAndMessages(null)
        // Stop pending input immediately. Keep the views mounted until the window finishes exiting.
        runCatching { capture?.cancel() }.onFailure { e(it) }
    }

    fun dismissDialog() {
        clearFeedback(cancelCapture = !inProgress.get())
        detachWindowListeners()
        cancelAuth()
        dialog.requestDismiss()
    }

    internal fun dismissForStageHandoff() {
        // The old backend has already stopped. Its window no longer owns session callbacks.
        authCallback = null
        inProgress.set(false)
        clearFeedback()
        detachWindowListeners()
        dialog.dismissForStageHandoff()
    }

    fun onHelp(msg: CharSequence?) {
        onSoftwareStatus(
            SoftwarePromptStatus(
                primaryText = msg ?: ""
            )
        )
    }

    fun onSoftwareStatus(status: SoftwarePromptStatus) {
        onSoftwareStatus(status, primaryBiometricType)
    }

    /** Synchronous main-thread onReady must bind extras before the final startAuth below start(). */
    private fun dispatchFeedback(generation: Long, action: () -> Unit) {
        val task = Runnable {
            if (!feedbackClosed && feedbackGeneration == generation && dialog.isActive) action()
        }
        if (Looper.myLooper() == animateHandler.looper) task.run() else animateHandler.post(task)
    }

    private fun onSoftwareStatus(status: SoftwarePromptStatus, source: BiometricType) {
        if (feedbackClosed) return
        val generation = feedbackGeneration
        dispatchFeedback(generation) {
            animateHandler.removeMessages(WHAT_RESTORE_NORMAL_STATE)
            val message = status.asLegacyHelpMessage()
            if (message.isNotBlank()) fingerprintNeedsGuidance = true

            if (compatBuilder.getBiometricFeedbackOptions().enabled && foregroundFeedback != null) {
                foregroundFeedback.show(source, status)
                return@dispatchFeedback
            }

            dialog.fingerprintIcon?.setState(FingerprintIconView.State.ON, primaryBiometricType)

            dialog.showStatusMessage(message)
            dialog.status?.setTextColor(
                ContextCompat.getColor(
                    dialog.status!!.context,
                    if (status.terminal) {
                        R.color.material_red_500
                    } else if (Utils.isAtLeastS) {
                        R.color.material_blue_500
                    } else {
                        R.color.material_deep_teal_500
                    }
                )
            )
            if (!status.terminal && !status.persistent) {
                animateHandler.sendEmptyMessageDelayed(
                    WHAT_RESTORE_NORMAL_STATE,
                    dialog.statusTimeoutMillis(2000)
                )
            }
        }
    }

    fun onFailure(isLockout: Boolean) {
        e("BiometricPromptGenericImpl.onFailure - $isLockout")
        if (feedbackClosed) return
        animateHandler.post {
            if (feedbackClosed || !dialog.isActive) return@post
            animateHandler.removeMessages(WHAT_RESTORE_NORMAL_STATE)

            fingerprintNeedsGuidance = true
            dialog.fingerprintIcon?.setState(FingerprintIconView.State.ERROR, primaryBiometricType)

            dialog.showStatusMessage(if (isLockout) too_many_attempts else not_recognized)
            dialog.status?.setTextColor(
                ContextCompat.getColor(
                    dialog.status!!.context, R.color.material_red_500
                )
            )
            animateHandler.sendEmptyMessageDelayed(
                WHAT_RESTORE_NORMAL_STATE,
                dialog.statusTimeoutMillis(2000)
            )
        }
    }

    private fun restoreFingerprintIndicator() {
        val status = dialog.status ?: return
        dialog.fingerprintIcon?.setState(FingerprintIconView.State.ON, primaryBiometricType)
        dialog.showStatusMessage(normalStatusText)
        status.setTextColor(ContextCompat.getColor(status.context, R.color.textColor))
        dialog.updateMonetColorsInternal(status.context)
    }

    private inner class AnimateHandler(looper: Looper) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            if (feedbackClosed || !dialog.isActive || dialog.status == null) return
            when (msg.what) {
                WHAT_RESTORE_NORMAL_STATE -> {
                    e("BiometricPromptGenericImpl.AnimateHandler")
                    restoreFingerprintIndicator()
                }
            }
        }
    }
}

internal fun BiometricPromptCompatDialog.showReplacingPrevious(manager: FragmentManager): Boolean {
    if (manager.isDestroyed || manager.isStateSaved) return false
    when (val existing = manager.findFragmentByTag(BiometricPromptCompatDialog.TAG)) {
        this -> return true
        is BiometricPromptCompatDialog -> existing.retireForReplacement()
        null -> Unit
        else -> return false
    }
    showNow(manager, BiometricPromptCompatDialog.TAG)
    return true
}
