package dev.skomlach.biometric.app

import android.app.AlertDialog
import android.app.Application
import android.os.Looper
import android.view.WindowManager
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DemoReportsTest {
    @Test fun exactPreviewNeedsExplicitApprovalFromAResumedHost() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val shared = mutableListOf<String>()
        val reports = DemoReports(owner.get())
        val body = "system / framework.jar  android.hardware.face.Face"
        fun preview(): AlertDialog {
            reports.showDeviceReport(body) { _, _, _, content -> shared += content }
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(requireNotNull(dialog.findViewById<TextView>(android.R.id.message)).text.endsWith(body))
            assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            return dialog
        }
        try {
            preview().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(shared.isEmpty())
            preview().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(body), shared)
            val paused = preview()
            owner.pause()
            paused.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(body), shared)
        } finally {
            owner.stop().destroy()
        }
    }
}
