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

package dev.skomlach.biometric.compat.utils.activityView

import android.view.View
import android.view.ViewGroup
import android.view.Window
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.impl.dialogs.BiometricPromptCompatDialog
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl

class ActivityViewWatcher internal constructor(
    private val compatBuilder: BiometricPromptCompat.Builder,
    private val forceToCloseCallback: ForceToCloseCallback,
    hostWindow: View?
) {
    constructor(
        compatBuilder: BiometricPromptCompat.Builder,
        forceToCloseCallback: ForceToCloseCallback
    ) : this(compatBuilder, forceToCloseCallback, null)

    private fun contentRoot(view: View): ViewGroup? =
        view.findViewById<View>(Window.ID_ANDROID_CONTENT) as? ViewGroup ?: view as? ViewGroup

    private val views = run {
        if (hostWindow != null) return@run mutableListOf(hostWindow)
        val activity = compatBuilder.getActivity()
        // onCanceled can start another request while the previous prompt is still animating
        // out. Its removal must not look like the caller closing the new request's host.
        val previous = activity?.supportFragmentManager
            ?.findFragmentByTag(BiometricPromptCompatDialog.TAG) as? BiometricPromptCompatDialog
        val promptWindow = previous?.dialog?.window?.peekDecorView()
        ActiveWindow.getActiveWindows(activity).filterTo(mutableListOf()) {
            it !== promptWindow && contentRoot(it) != null
        }
    }
    private val activeView = hostWindow ?: ActiveWindow.getActiveWindow(views)
    private val windowForegroundBlurring: WindowForegroundBlurring? =
        if (activeView == null) null else
            WindowForegroundBlurring(
                compatBuilder,
                requireNotNull(contentRoot(activeView)),
                object : ForceToCloseCallback {
                    override fun onCloseBiometric() {
                        resetListeners()
                        forceToCloseCallback.onCloseBiometric()
                    }
                })
    private val backgroundBlurs = mutableListOf<WindowBackgroundBlurring>()

    init {
        views.remove(activeView)
        for (view in views) {
            backgroundBlurs.add(WindowBackgroundBlurring(requireNotNull(contentRoot(view))))
        }

    }

    fun setupListeners() {
        BiometricLoggerImpl.e("${this.javaClass.name}.setupListeners")
        for (back in backgroundBlurs) {
            back.setupListeners()
        }
        windowForegroundBlurring?.setupListeners()

    }

    fun resetListeners() {
        BiometricLoggerImpl.e("${this.javaClass.name}.resetListeners")
        for (back in backgroundBlurs) {
            back.resetListeners()
        }
        windowForegroundBlurring?.resetListeners()

    }

    interface ForceToCloseCallback {
        fun onCloseBiometric()
    }

}
