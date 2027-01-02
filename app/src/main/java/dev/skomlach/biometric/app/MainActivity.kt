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

import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import dev.skomlach.biometric.app.databinding.ActivityMainBinding
import dev.skomlach.biometric.app.devtools.LogCat
import dev.skomlach.biometric.app.devtools.Scan4Apis
import dev.skomlach.biometric.app.utils.DemoPromptHost
import dev.skomlach.biometric.app.utils.MailTo
import dev.skomlach.biometric.app.utils.registerDemoPrompt
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.biometric.compat.utils.themes.DarkLightThemes
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.statusbar.StatusBarTools
import dev.skomlach.common.storage.SharedPreferenceProvider
import androidx.core.view.updatePadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
fun Context?.resolveColor(@AttrRes attrRes: Int): Int {
    if (this == null) return Color.BLACK

    val typesValue = TypedValue()

    if (theme.resolveAttribute(attrRes, typesValue, true)) {
        return ContextCompat.getColor(this, typesValue.resourceId)
    }

    return Color.BLACK
}
class MainActivity : AppCompatActivity(), DemoPromptHost {
    override val demoLauncher = registerDemoPrompt()

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private val secureContentOwners = mutableSetOf<Any>()
    private val reports by lazy { DemoReports(this) }

    private val controller: WindowInsetsControllerCompat by lazy {
        WindowInsetsControllerCompat(window, binding.root)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        fitDemoToPane()

        WindowCompat.setDecorFitsSystemWindows(window, false)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = insets.left,
                top = insets.top,
                right = insets.right,
                bottom = insets.bottom
            )
            WindowInsetsCompat.CONSUMED
        }
        setSupportActionBar(binding.toolbar)

        val navController = findNavController(R.id.nav_host_fragment_content_main)
        appBarConfiguration = AppBarConfiguration(navController.graph)
        setupActionBarWithNavController(navController, appBarConfiguration)

        binding.fab.setOnClickListener { reports.scan() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus)
            updateUI()
    }

    override fun onResume() {
        super.onResume()
        updateUI()
    }


    internal fun acquireSecureContent(): AutoCloseable {
        val owner = Any()
        secureContentOwners += owner
        updateUI()
        return AutoCloseable {
            if (secureContentOwners.remove(owner)) updateUI()
        }
    }

    fun updateUI() {
        if (SharedPreferenceProvider.getPreferences("app_settings")
                .getBoolean("checkboxFullscreen", false)
        )
            hideSystemUI()
        else
            showSystemUI()

        if (secureContentOwners.isNotEmpty() || SharedPreferenceProvider.getPreferences("app_settings")
                .getBoolean("checkboxWindowSecure", false)
        ) {
//        prevent screen capturing
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        val color = if (DarkLightThemes.isNightMode(this)) Color.WHITE else Color.BLACK
        StatusBarTools.setNavBarAndStatusBarColors(window,
            resolveColor(com.google.android.material.R.attr.colorSurface),
            color,
            resolveColor(androidx.appcompat.R.attr.colorPrimary))

    }

    fun sendLogs() = reports.sendLogs()

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

    }

    private fun showSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    fun showDialog() {
        val dialogFragment = AppCompactBaseDialogFragment()
        dialogFragment.show(supportFragmentManager, null)
    }

    override fun onSupportNavigateUp(): Boolean {
        val navController = findNavController(R.id.nav_host_fragment_content_main)
        return navController.navigateUp(appBarConfiguration)
                || super.onSupportNavigateUp()
    }
}

internal class DemoReports(private val host: FragmentActivity) : DefaultLifecycleObserver {
    private var scanProgress: ProgressDialog? = null
    private var preview: AlertDialog? = null

    init {
        host.lifecycle.addObserver(this)
    }

    fun scan() = with(host) {
        if (scanProgress != null || preview != null) return@with
        val progress = ProgressDialog(host).apply {
            setTitle(getString(R.string.looking_for_apis))
            setMessage(getString(R.string.please_wait))
            setCancelable(true)
            setCanceledOnTouchOutside(false)
            show()
        }
        scanProgress = progress

        val scan = lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    Scan4Apis().getList()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BiometricLoggerImpl.e(e)
                null
            } finally {
                dismissScanProgress()
            }

            if (!isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (result.isNullOrEmpty()) {
                    Toast.makeText(
                        AndroidContext.appContext,
                        getString(R.string.unexpected_error_happens),
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    showDeviceReport(result)
                }
            }
        }
        progress.setOnCancelListener { scan.cancel() }
    }

    internal fun showDeviceReport(
        result: String,
        send: (FragmentActivity, String, String, String) -> Unit = MailTo::startDeviceReport
    ) = with(host) {
        if (preview != null || isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@with
        val subject = getString(R.string.advanced_biometric_report_subject)
        val recipient = "s.komlach@gmail.com"
        val dialog = AlertDialog.Builder(host)
            .setTitle(subject)
            .setMessage("$recipient\n\n$result")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.send_email) { owner, _ ->
                if (preview === owner && !isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    preview = null
                    send(host, recipient, subject, result)
                }
            }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { if (preview === dialog) preview = null }
        preview = dialog
        dialog.show()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        dismissScanProgress()
        preview?.dismiss()
        preview = null
    }

    private fun dismissScanProgress() {
        val progress = scanProgress
        scanProgress = null
        progress?.dismiss()
    }

    fun sendLogs() = with(host) {
        MailTo.startMailClient(
            this,
            "s.komlach@gmail.com",
            getString(R.string.advanced_biometric_logs_subject),
            LogCat.snapshot()
        )
    }
}
