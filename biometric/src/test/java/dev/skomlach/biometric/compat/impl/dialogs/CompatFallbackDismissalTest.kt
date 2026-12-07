package dev.skomlach.biometric.compat.impl.dialogs

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class CompatFallbackDismissalTest {
    @Test
    fun fallbackSelectionClosesOnceEvenWhenTheFragmentStateIsSaved() {
        val host = Robolectric.buildActivity(CompatFallbackHostActivity::class.java).setup()
        try {
            val manager = host.get().supportFragmentManager
            val dialog = BiometricPromptCompatDialog.getFragment(false)
            dialog.showNow(manager, "compat")
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            assertTrue(dialog.isActive)

            var selected = 0
            dialog.dismissAfterFallbackSelection {
                host.saveInstanceState(Bundle())
                assertTrue(manager.isStateSaved)
                selected++
            }
            main.idleFor(1, TimeUnit.SECONDS)
            manager.executePendingTransactions()

            assertEquals(1, selected)
            assertFalse(dialog.isAdded)
            assertFalse(dialog.isShowing)
        } finally {
            host.pause().stop().destroy()
        }
    }
}

class CompatFallbackHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(androidx.appcompat.R.style.Theme_AppCompat)
        super.onCreate(savedInstanceState)
    }
}
