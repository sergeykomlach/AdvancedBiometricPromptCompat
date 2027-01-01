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

package dev.skomlach.biometric.app

import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import androidx.multidex.MultiDexApplication
import dev.skomlach.biometric.app.devtools.AppMonitoringDevTools
import dev.skomlach.biometric.app.devtools.LogCat
import dev.skomlach.biometric.app.utils.MailTo
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.common.multiwindow.observeWindowPane
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.conscrypt.Conscrypt
import java.security.Security

open class App : MultiDexApplication() {
    override fun onCreate() {
        super.onCreate()
        MailTo.resumeArchiveCleanup(this)
        Security.insertProviderAt(Conscrypt.newProvider(), 1)
        // The demo always loads the behavior provider. Overlap its key derivation with UI startup.
        SharedPreferenceProvider.warmUpProtectedStorage()
        BiometricPromptCompat.logging(BuildConfig.DEBUG)
        if (BuildConfig.DEBUG) {
            AppMonitoringDevTools(this).enableMonitoringTools(true)
            LogCat.start()
        }
    }
}

/** Resize the existing host, preserving the embedded engine, focus, scroll and normal inset handling. */
internal fun FragmentActivity.fitDemoToPane(owner: LifecycleOwner = this, target: View? = null) {
    var original: Insets? = null
    observeWindowPane(owner, edgeToEdge = true) { extra, _ ->
        if (original == null && extra == Insets.NONE) return@observeWindowPane
        val content = target ?: findViewById<View>(android.R.id.content) ?: return@observeWindowPane
        val params = content.layoutParams as? ViewGroup.MarginLayoutParams ?: return@observeWindowPane
        val base = original ?: Insets.of(params.leftMargin, params.topMargin, params.rightMargin, params.bottomMargin)
        original = base
        params.setMargins(base.left + extra.left, base.top + extra.top,
            base.right + extra.right, base.bottom + extra.bottom)
        content.layoutParams = params
    }
}
