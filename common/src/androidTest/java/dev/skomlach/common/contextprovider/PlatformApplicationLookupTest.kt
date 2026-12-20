package dev.skomlach.common.contextprovider

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlatformApplicationLookupTest {
    @Test
    fun appGlobalsReturnsProcessApplicationWhenCurrentApplicationIsMissing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val expected = instrumentation.targetContext.applicationContext as Application
        var attempts = 0
        val lookup = platformApplicationLookup {
            attempts++
            throw NoSuchMethodException("ActivityThread.currentApplication")
        }

        // Startup may already have populated AndroidContext's process-wide cache.
        val reference = ApplicationReference(lookup, {}, { throw it })
        var resolved: Application? = null
        instrumentation.runOnMainSync { resolved = reference.getOrNull() }

        assertEquals(1, attempts)
        assertSame(expected, resolved)
        assertSame(expected, reference.getOrNull())
    }
}
