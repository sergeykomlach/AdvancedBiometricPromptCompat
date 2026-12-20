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

package dev.skomlach.biometric.compat.utils

import android.Manifest
import android.app.Activity
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.core.view.ViewCompat
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.permissions.PermissionUtils
import dev.skomlach.common.protection.A11yDetection
import java.util.WeakHashMap

object ScreenProtection {
    /** Current optional policies the host delegates to the library until it releases the window. */
    data class WindowPolicies(
        val overlayWindowsHidden: Boolean? = null,
        val recentsScreenshotEnabled: Boolean? = null
    ) {
        internal companion object {
            fun legacy(includeHostActivity: Boolean) = WindowPolicies(
                overlayWindowsHidden = false,
                recentsScreenshotEnabled = if (includeHostActivity) true else null
            )
        }
    }

    private data class ProtectedViewState(
        val importantForAccessibility: Int,
        val importantForAutofill: Int?,
        val originalAccessibilityDelegate: View.AccessibilityDelegate?,
        val obscuredTouchFilterAcquired: Boolean
    )

    // Main-thread state. The process observer never owns a Window, View or Activity.
    private val protectedWindows = WeakHashMap<Window, WindowProtectionState>()
    private val protectedViews = WeakHashMap<View, Unit>()
    private var readerCheckGeneration: Long? = null
    private val observeSettings by lazy {
        val context = AndroidContext.appContext
        val resolver = context.contentResolver
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                onServicesChanged(context)
            }
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, observer
            )
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(AccessibilityManager::class.java)
                    ?.addAccessibilityServicesStateChangeListener(ExecutorHelper.executor) {
                        onServicesChanged(context)
                    }
            }
        }.onFailure {
            runCatching { resolver.unregisterContentObserver(observer) }
            BiometricLoggerImpl.e("ScreenProtection", "Unable to observe accessibility settings")
        }.isSuccess
    }

    private fun onServicesChanged(context: Context) {
        A11yDetection.clearCache()
        ExecutorHelper.post {
            protectedViews.keys.forEach(::restrictAccessibility)
            refreshReaderAccess(context)
        }
    }

    private val blockingDelegate = object : View.AccessibilityDelegate() {
        override fun sendAccessibilityEvent(host: View, eventType: Int) = Unit

        override fun performAccessibilityAction(
            host: View,
            action: Int,
            args: Bundle?
        ): Boolean = false

        override fun sendAccessibilityEventUnchecked(
            host: View,
            event: AccessibilityEvent
        ) = Unit

        override fun dispatchPopulateAccessibilityEvent(
            host: View,
            event: AccessibilityEvent
        ): Boolean = false

        override fun onPopulateAccessibilityEvent(
            host: View,
            event: AccessibilityEvent
        ) = Unit

        override fun onInitializeAccessibilityEvent(
            host: View,
            event: AccessibilityEvent
        ) = Unit

        override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfo
        ) = Unit

        override fun addExtraDataToAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfo,
            extraDataKey: String,
            arguments: Bundle?
        ) = Unit

        override fun onRequestSendAccessibilityEvent(
            host: ViewGroup,
            child: View,
            event: AccessibilityEvent
        ): Boolean = false

        override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProvider? = null
    }
    //disable next features:
    //Screenshots
    //Accessibility Services
    //Android Oreo autofill in the app

    private fun applyProtectionInWindowInternal(
        window: Window,
        disableWindow: Boolean,
        previousPolicies: WindowPolicies?
    ) {
        val protection = if (disableWindow) {
            protectedWindows.getOrPut(window, ::WindowProtectionState)
        } else protectedWindows[window] ?: return

        // FLAG_SECURE is the mandatory protection. Keep it outside the optional
        // Android-version-specific controls so their failures cannot hide or
        // accidentally bypass the primary security decision.
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        protection.update(
            protect = disableWindow,
            isSecure = window.attributes.flags and flag != 0
        ) { secure ->
            try {
                if (secure) window.addFlags(flag) else window.clearFlags(flag)
            } catch (error: Throwable) {
                BiometricLoggerImpl.e("ScreenProtection", "Unable to change FLAG_SECURE", error)
                try {
                    window.setFlags(if (secure) flag else 0, flag)
                } catch (fallbackError: Throwable) {
                    BiometricLoggerImpl.e(
                        "ScreenProtection",
                        "Unable to change FLAG_SECURE with setFlags",
                        fallbackError
                    )
                    throw fallbackError
                }
            }
        }
        protection.updateOptionalPolicy(
            WindowProtectionState.OptionalPolicy.HIDE_OVERLAYS,
            disableWindow, previousPolicies?.overlayWindowsHidden
        ) { hidden ->
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && runCatching {
                if (!PermissionUtils.INSTANCE.hasSelfPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)) {
                    return@updateOptionalPolicy false
                }
                window.setHideOverlayWindows(hidden)
            }.onFailure { BiometricLoggerImpl.e("ScreenProtection", it) }.isSuccess
        }
        protection.updateOptionalPolicy(
            WindowProtectionState.OptionalPolicy.RECENTS_SCREENSHOTS,
            disableWindow, previousPolicies?.recentsScreenshotEnabled
        ) { enabled ->
            val activity = window.context as? Activity
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && activity != null && runCatching {
                activity.setRecentsScreenshotEnabled(enabled)
            }.onFailure { BiometricLoggerImpl.e("ScreenProtection", it) }.isSuccess
        }
        if (!disableWindow && !protection.hasChanges) protectedWindows.remove(window)
    }

    /**
     * Protects the window and hides overlays where supported. [includeHostActivity] also
     * disables Recents screenshots where supported. Release restores the legacy defaults
     * for optional policies acquired here. Supply [WindowPolicies] when the host uses
     * other values for these setter-only APIs.
     */
    fun applyProtectionInWindow(
        window: Window?,
        disableWindow: Boolean = true,
        includeHostActivity: Boolean = false
    ) = applyProtectionInWindow(window, WindowPolicies.legacy(includeHostActivity), disableWindow)

    /**
     * Temporarily tightens the supplied optional policies where supported. Null values leave
     * the corresponding policy with the host. Release with the same window and [disableWindow]
     * set to false. Releases restore only values changed by this acquisition.
     */
    fun applyProtectionInWindow(
        window: Window?,
        previousPolicies: WindowPolicies?,
        disableWindow: Boolean = true
    ) {
        if (window == null) return

        applyProtectionInWindowInternal(window, disableWindow, previousPolicies)
        applyProtectionInView(
            window.findViewById(Window.ID_ANDROID_CONTENT) ?: return,
            disableWindow
        )
    }

    fun applyProtectionInView(
        view: View,
        disableView: Boolean = true
    ) {
        try {
            if (disableView) {
                protectView(view)
                protectedViews[view] = Unit
                refreshReaderAccess(view.context.applicationContext)
            } else {
                protectedViews.remove(view)
                rollbackView(view)
            }
        } catch (e: Exception) {
            //not sure is exception can happen, but better to track at least
            BiometricLoggerImpl.e("ScreenProtection", e)
        }
    }

    private fun refreshReaderAccess(context: Context, legacyRetries: Int = 2) {
        val generation = A11yDetection.settingsGeneration
        // All protected views use the same service snapshot, including views added during a scan.
        if (protectedViews.isEmpty() || readerCheckGeneration == generation) return
        readerCheckGeneration = generation
        ExecutorHelper.startOnBackground {
            val allowed = runCatching {
                generation == A11yDetection.settingsGeneration && observeSettings &&
                    A11yDetection.hasWhiteListedService(context)
            }.getOrDefault(false)
            val retry = !allowed && legacyRetries > 0 && generation == A11yDetection.settingsGeneration &&
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                runCatching {
                    observeSettings && !Settings.Secure.getString(context.contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).isNullOrEmpty()
                }.getOrDefault(false)
            ExecutorHelper.post {
                if (readerCheckGeneration != generation) return@post
                readerCheckGeneration = null
                if (generation != A11yDetection.settingsGeneration) {
                    protectedViews.keys.forEach(::restrictAccessibility)
                    refreshReaderAccess(context)
                    return@post
                }
                if (allowed) {
                    protectedViews.keys.forEach { view ->
                        val state = view.getTag(R.id.bio_tag_screen_protection_state) as? ProtectedViewState
                            ?: return@forEach
                        // An explicit NO overrides the platform's AUTO inference.
                        val sensitive = invokeAccessibilityDataSensitiveApiOrNull {
                            view.isAccessibilityDataSensitive
                        }
                        if (sensitive == false) {
                            restrictAccessibility(view)
                            return@forEach
                        }
                        ViewCompat.setImportantForAccessibility(view, state.importantForAccessibility)
                        view.accessibilityDelegate = state.originalAccessibilityDelegate
                    }
                } else {
                    protectedViews.keys.forEach(::restrictAccessibility)
                    if (retry && protectedViews.isNotEmpty()) {
                        readerCheckGeneration = generation
                        ExecutorHelper.postDelayed({
                            if (readerCheckGeneration == generation) {
                                readerCheckGeneration = null
                                if (generation == A11yDetection.settingsGeneration) {
                                    refreshReaderAccess(context, legacyRetries - 1)
                                } else {
                                    refreshReaderAccess(context)
                                }
                            }
                        }, LEGACY_SERVICE_BIND_RETRY_MS)
                    }
                }
            }
        }
    }

    private const val LEGACY_SERVICE_BIND_RETRY_MS = 750L

    private fun protectView(view: View) {
        val alreadyApplied =
            view.getTag(R.id.bio_tag_screen_protection_applied) as? Boolean ?: false

        if (!alreadyApplied) {
            val state = ProtectedViewState(
                importantForAccessibility = view.importantForAccessibility,
                importantForAutofill = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    view.importantForAutofill
                } else null,
                originalAccessibilityDelegate = AccessibilityDelegateAccess.get(view),
                obscuredTouchFilterAcquired = supportsAccessibilityDataSensitiveApi() && !view.filterTouchesWhenObscured
            )
            view.setTag(R.id.bio_tag_screen_protection_state, state)
            if (state.obscuredTouchFilterAcquired) {
                // Android infers sensitivity for AUTO from this reversible touch policy.
                // There is no public getter for the explicit YES, NO or AUTO setting.
                view.filterTouchesWhenObscured = true
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ViewCompat.setImportantForAutofill(
                view,
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            )
        }

        restrictAccessibility(view)

        view.setTag(R.id.bio_tag_screen_protection_applied, true)
    }

    private fun restrictAccessibility(view: View) {
        ViewCompat.setImportantForAccessibility(view, ViewCompat.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        view.accessibilityDelegate = blockingDelegate
    }

    private fun rollbackView(view: View) {
        val state =
            view.getTag(R.id.bio_tag_screen_protection_state) as? ProtectedViewState ?: run {
                view.setTag(R.id.bio_tag_screen_protection_applied, false)
                return
            }

        ViewCompat.setImportantForAccessibility(view, state.importantForAccessibility)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            state.importantForAutofill?.let {
                ViewCompat.setImportantForAutofill(view, it)
            }
        }

        if (state.obscuredTouchFilterAcquired) {
            view.filterTouchesWhenObscured = false
        }

        view.accessibilityDelegate = state.originalAccessibilityDelegate

        view.setTag(R.id.bio_tag_screen_protection_applied, false)
        view.setTag(R.id.bio_tag_screen_protection_state, null)
    }

}

internal class WindowProtectionState {
    enum class OptionalPolicy(val protectedValue: Boolean) {
        HIDE_OVERLAYS(true),
        RECENTS_SCREENSHOTS(false)
    }

    private var acquired = false
    private val acquiredPolicies = mutableSetOf<OptionalPolicy>()
    val hasChanges: Boolean get() = acquired || acquiredPolicies.isNotEmpty()

    fun update(
        protect: Boolean,
        isSecure: Boolean,
        setSecure: (Boolean) -> Unit
    ) {
        if (protect) {
            if (!isSecure) {
                setSecure(true)
                acquired = true
            }
        } else if (acquired) {
            if (isSecure) setSecure(false)
            acquired = false
        }
    }

    fun updateOptionalPolicy(
        policy: OptionalPolicy,
        protect: Boolean,
        currentValue: Boolean?,
        write: (Boolean) -> Boolean
    ) {
        if (protect) {
            if (currentValue == !policy.protectedValue && policy !in acquiredPolicies &&
                write(policy.protectedValue)
            ) {
                acquiredPolicies.add(policy)
            }
        } else if (policy in acquiredPolicies && write(!policy.protectedValue)) {
            acquiredPolicies.remove(policy)
        }
    }
}

private fun supportsAccessibilityDataSensitiveApi(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, lambda = 0)
internal fun <T> invokeAccessibilityDataSensitiveApiOrNull(apiCall: () -> T): T? {
    if (!supportsAccessibilityDataSensitiveApi()) return null

    return try {
        apiCall()
    } catch (_: NoSuchMethodError) {
        null
    }
}
