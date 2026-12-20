package dev.skomlach.biometric.compat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import androidx.startup.AppInitializer
import androidx.test.platform.app.InstrumentationRegistry
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.contextprovider.AndroidContextInitializer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first lookup in this process must work without passing an Application to the library. */
class AndroidContextFallbackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val started = AppInitializer.getInstance(app)
            .isEagerlyInitialized(AndroidContextInitializer::class.java)
        val resolved = AndroidContext.appInstance
        setResultExtras(Bundle().apply {
            putInt("pid", Process.myPid())
            putBoolean("startup", started)
            putBoolean("resolved", resolved === app && AndroidContext.appContext === app)
        })
    }
}

class AndroidContextFallbackTest {
    @Test fun resolvesApplicationInAProcessWithoutStartupProviders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val done = CountDownLatch(1)
        var reply: Bundle? = null
        val result = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                reply = getResultExtras(false)
                done.countDown()
            }
        }
        context.sendOrderedBroadcast(
            Intent(context, AndroidContextFallbackReceiver::class.java),
            null, result, null, 0, null, null
        )
        assertTrue("No reply from the secondary process", done.await(15, TimeUnit.SECONDS))
        val extras = requireNotNull(reply)
        assertNotEquals(Process.myPid(), extras.getInt("pid"))
        assertFalse("Startup populated the cache", extras.getBoolean("startup", true))
        assertTrue("Private API did not return the process Application", extras.getBoolean("resolved"))
    }
}
