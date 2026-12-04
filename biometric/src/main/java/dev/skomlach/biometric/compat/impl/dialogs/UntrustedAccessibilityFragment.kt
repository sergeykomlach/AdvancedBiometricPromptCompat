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

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.readOwnedAuthStatusWithDeadline
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.permissionui.OwnedResultFragment
import dev.skomlach.common.protection.A11yDetection
import dev.skomlach.common.themes.SystemMonetDialogs

internal const val CREDENTIAL_STATUS_TIMEOUT_MS = 5_000L

internal fun trustedCredentialAccessibilityGeneration(context: Context): Long? {
    val generation = A11yDetection.settingsGeneration
    return generation.takeIf {
        A11yDetection.shouldWeTrustA11y(context) && it == A11yDetection.settingsGeneration
    }
}

class UntrustedAccessibilityFragment : OwnedResultFragment<Boolean>() {
    companion object {
        private const val TAG = "UntrustedAccessibilityFragment"
        private const val TITLE = "title"

        fun askForTrust(activity: FragmentActivity, callback: (Boolean) -> Unit) {
            launchOwned(activity, null) { callback(it != null) }
        }

        internal fun launchOwned(
            activity: FragmentActivity,
            title: CharSequence?,
            canLaunchSettings: () -> Boolean = { true },
            callback: (Long?) -> Unit
        ): () -> Unit {
            val fragment = UntrustedAccessibilityFragment().apply {
                arguments = Bundle().apply { putCharSequence(TITLE, title) }
                launchSettingsGuard = canLaunchSettings
            }
            return launchOwnedResult(activity, fragment, TAG) { confirmed ->
                callback(fragment.trustedGeneration?.takeIf {
                    confirmed == true && it == A11yDetection.settingsGeneration
                })
            }
        }
    }

    private var alert: Dialog? = null
    private var launchSettingsGuard: (() -> Boolean)? = null
    private var trustedGeneration: Long? = null
    @Volatile private var settingsCheckOwner: Any? = null
    private val settings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val app = context?.applicationContext
        val owner = Any()
        settingsCheckOwner = owner
        readOwnedAuthStatusWithDeadline(
            ExecutorHelper::startOnBackground, ExecutorHelper::post,
            { ExecutorHelper.postDelayed(it, CREDENTIAL_STATUS_TIMEOUT_MS) }, ExecutorHelper::removeCallbacks,
            { settingsCheckOwner === owner }, { app?.let(::trustedCredentialAccessibilityGeneration) }
        ) { result ->
            settingsCheckOwner = null
            trustedGeneration = result.getOrNull()
            completeRequest(trustedGeneration != null)
        }
    }

    override fun launchRequest() {
        val activity = requireActivity()
        val info = activity.applicationInfo
        val title = arguments?.getCharSequence(TITLE) ?: info.nonLocalizedLabel
            ?: (if (info.labelRes != 0) activity.getText(info.labelRes) else activity.packageName)
        alert = SystemMonetDialogs.showAlertDialog(
            activity, title = title, message = getString(R.string.biometriccompat_untrusted_a11y_settings), cancelable = false,
            negativeText = getString(android.R.string.cancel), onNegative = { completeRequest(false) },
            positiveText = getString(R.string.biometriccompat_open_accessibility_settings), onPositive = {
                try {
                    if (launchSettingsGuard?.invoke() == true) {
                        launchSettingsGuard = null
                        settings.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } else completeRequest(false)
                } catch (_: RuntimeException) {
                    completeRequest(false)
                }
            }
        )
    }

    override fun onDestroy() {
        launchSettingsGuard = null
        settingsCheckOwner = null
        super.onDestroy()
        alert?.dismiss()
        alert = null
    }
}
