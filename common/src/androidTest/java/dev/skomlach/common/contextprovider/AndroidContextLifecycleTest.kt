package dev.skomlach.common.contextprovider

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.startup.AppInitializer
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadActivityFirst : FirstAccessActivity()
class ObserveResumeFirst : FirstAccessActivity()
class ObserveConfigurationFirst : FirstAccessActivity()

abstract class FirstAccessActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var observed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Do not read appInstance or appContext before the property under test.
        when (this) {
            is ReadActivityFirst -> observed = AndroidContext.activity == null
            is ObserveResumeFirst -> AndroidContext.resumedActivityLiveData.observe(this) {
                if (it === this) observed = true
            }
            is ObserveConfigurationFirst -> AndroidContext.configurationLiveData.observe(this) {
                observed = true
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        main.post {
            // Discard the initial LiveData value and dispatch a distinct configuration.
            if (this is ObserveConfigurationFirst) {
                observed = false
                application.onConfigurationChanged(Configuration(resources.configuration).apply {
                    fontScale += 0.1f
                })
            }
            // Configuration notifications use postValue on the main queue.
            main.post {
                val result = Bundle().apply {
                    putInt("pid", Process.myPid())
                    putBoolean("startup", AppInitializer.getInstance(application)
                        .isEagerlyInitialized(AndroidContextInitializer::class.java))
                    putBoolean("observed", observed)
                    putBoolean("tracked", AndroidContext.activity === this@FirstAccessActivity)
                }
                IntentCompat.getParcelableExtra(intent, "reply", ResultReceiver::class.java)
                    ?.send(RESULT_OK, result)
                finish()
            }
        }
    }
}

class AndroidContextLifecycleTest {
    @Test fun activityReadBeforeResumeTracksTheHost() = checkFirstAccess(ReadActivityFirst::class.java)

    @Test fun resumeObserverReceivesTheFirstHost() = checkFirstAccess(ObserveResumeFirst::class.java)

    @Test fun configurationObserverReceivesChanges() = checkFirstAccess(ObserveConfigurationFirst::class.java)

    private fun checkFirstAccess(activity: Class<out FirstAccessActivity>) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val replies = ArrayBlockingQueue<Bundle>(1)
        val reply = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (resultData != null) replies.offer(resultData)
            }
        }
        context.startActivity(Intent(context, activity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("reply", reply))
        val result = requireNotNull(replies.poll(15, TimeUnit.SECONDS)) { "No reply from ${activity.simpleName}" }
        assertNotEquals(Process.myPid(), result.getInt("pid"))
        assertFalse("Startup ran in the probe process", result.getBoolean("startup", true))
        assertTrue("Missing first lifecycle event", result.getBoolean("observed"))
        assertTrue("Resumed host was not tracked", result.getBoolean("tracked"))
    }
}
