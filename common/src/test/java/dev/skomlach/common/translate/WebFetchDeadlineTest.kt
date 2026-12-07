package dev.skomlach.common.translate

import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class WebFetchDeadlineTest {
    @Test
    fun mainThreadDoesNotSubmitAWebRequest() {
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        val response = WebFetchDeadline.run<String> { error("The request ran on behalf of Main") }
        assertNull(response)
    }

    @Test
    fun workerCallerStillReceivesTheResponse() = runBlocking {
        val response = withContext(Dispatchers.IO) {
            WebFetchDeadline.run { "response" }
        }
        assertEquals("response", response)
    }
}
