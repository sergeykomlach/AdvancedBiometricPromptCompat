package dev.skomlach.biometric.app.credential

import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.navigation.findNavController
import dev.skomlach.biometric.app.MainActivity
import dev.skomlach.biometric.app.R
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.custom.SoftwareBiometricProvider
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.ServiceLoader

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class CredentialDemoTest {
    @Test fun launchFromDashboardSwitchInputAndDiscardAllCellsOnCancel() {
        BiometricPromptCompat.apiEnabled(false)
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val host = Robolectric.buildActivity(MainActivity::class.java)
        try {
            val activity = host.get()
            activity.setTheme(R.style.Theme_MyApplication)
            host.setup()
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            fun secure() = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            fun providers() = ServiceLoader.load(SoftwareBiometricProvider::class.java,
                activity.javaClass.classLoader).map { it.javaClass.name }.toSet()
            val registry = providers()
            assertTrue(BehaviorProvider::class.java.name in registry)
            assertFalse(registry.any { it.contains(".credential.") })
            val initial = secure()
            activity.findViewById<View>(R.id.button_credential_demo).performClick()
            idle()
            assertTrue(secure())
            val entry = activity.findViewById<LinearLayout>(R.id.entry)
            val method = activity.findViewById<Spinner>(R.id.method)
            for (position in 0..5) {
                method.setSelection(position)
                idle()
                activity.findViewById<View>(R.id.start).performClick()
                assertFalse(method.isEnabled)
                if (position < 2) {
                    assertEquals(5, entry.childCount)
                } else {
                    val row = entry.getChildAt(0) as LinearLayout
                    assertEquals(if (position == 5) 1 else position + 2, row.childCount)
                    val field = row.getChildAt(0) as EditText
                    assertFalse(field.isSaveEnabled)
                    field.setText("1")
                }
                activity.findViewById<View>(R.id.cancel).performClick()
                assertEquals(0, entry.childCount)
                assertTrue(method.isEnabled)
            }
            // The host checks the example independently of an inconclusive bulk edit.
            val status = activity.findViewById<TextView>(R.id.status)
            val screen = activity.findNavController(R.id.nav_host_fragment_content_main)
            for (value in listOf("wrong", "SampleWord")) {
                activity.findViewById<View>(R.id.start).performClick()
                val row = entry.getChildAt(0) as LinearLayout
                (row.getChildAt(0) as EditText).setText(value)
                activity.findViewById<View>(R.id.verify).performClick()
                idle()
                val expected = if (value == "wrong") activity.getString(R.string.credential_wrong)
                    else activity.getString(R.string.credential_passed, activity.getString(R.string.credential_invalid))
                assertEquals(R.id.CredentialDemoFragment, screen.currentDestination?.id)
                assertEquals(expected, status.text.toString())
                assertEquals(0, entry.childCount)
            }
            assertEquals(registry, providers())
            screen.popBackStack()
            idle()
            assertEquals(initial, secure())
        } finally {
            host.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }
}
