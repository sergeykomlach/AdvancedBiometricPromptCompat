package dev.skomlach.common.contextprovider

import android.system.Os
import dev.skomlach.common.misc.ExecutorHelper
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.CopyOnWriteArraySet

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [AndroidContextPermissionsTest.RecordingOs::class])
class AndroidContextPermissionsTest {
    @Implements(Os::class)
    class RecordingOs {
        companion object {
            val changedPaths = CopyOnWriteArraySet<String>()

            @JvmStatic
            @Implementation
            fun chmod(path: String, mode: Int) {
                changedPaths.add(path)
            }
        }
    }

    @Test
    fun firstContextLookupLeavesTheHostApplicationDirectoryAlone() {
        val application = RuntimeEnvironment.getApplication()
        RecordingOs.changedPaths.clear()
        assertSame(application, AndroidContext.appContext)
        // The old implementation scheduled chmod on this executor at first access.
        runBlocking {
            withTimeout(2_000) { ExecutorHelper.scope.coroutineContext.job.children.toList().joinAll() }
        }
        assertFalse(application.applicationInfo.dataDir in RecordingOs.changedPaths)
    }
}
