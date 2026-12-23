package dev.skomlach.biometric.compat.impl.dialogs

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.View
import androidx.appcompat.app.AppCompatDialog
import dev.skomlach.biometric.compat.R
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 29, 35], application = Application::class, manifest = Config.NONE)
class PlatformHostThemeTest {
    @Test fun dialogInstallsContentWithoutAnAppCompatHost() {
        for (theme in listOf(android.R.style.Theme_Light_NoTitleBar, android.R.style.Theme_Black_NoTitleBar)) {
            val host = ContextThemeWrapper(RuntimeEnvironment.getApplication(), theme)
            val dialog = AppCompatDialog(host, R.style.Theme_BiometricPromptDialog)
            val view = View(dialog.context).apply { id = View.generateViewId() }
            try {
                dialog.setContentView(view)
                assertSame(view, dialog.findViewById<View>(view.id))
            } finally {
                dialog.dismiss()
            }
        }
    }
}
