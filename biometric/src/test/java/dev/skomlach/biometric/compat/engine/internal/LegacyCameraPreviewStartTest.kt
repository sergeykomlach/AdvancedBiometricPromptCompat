package dev.skomlach.biometric.compat.engine.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyCameraPreviewStartTest {
    @Test
    fun `a ready surface starts capture once despite duplicate callbacks and a late timeout`() {
        val cleared = mutableListOf<Boolean>()
        val starts = mutableListOf<Boolean>()
        val waiting = LegacyCameraPreviewStart({ true }, { cleared.add(it) }, { starts.add(it) })

        waiting.ready(true)
        waiting.ready(true)
        waiting.ready(false)
        waiting.cancel()

        assertEquals(listOf(true), cleared)
        assertEquals(listOf(true), starts)
    }

    @Test
    fun `a timeout restores the preview and starts the existing path without a surface`() {
        val cleared = mutableListOf<Boolean>()
        val starts = mutableListOf<Boolean>()
        val waiting = LegacyCameraPreviewStart({ true }, { cleared.add(it) }, { starts.add(it) })

        waiting.ready(false)
        waiting.ready(true)

        assertEquals(listOf(false), cleared)
        assertEquals(listOf(false), starts)
    }

    @Test
    fun `cancellation clears the wait and prevents late surface callbacks from starting capture`() {
        val cleared = mutableListOf<Boolean>()
        val starts = mutableListOf<Boolean>()
        val waiting = LegacyCameraPreviewStart({ true }, { cleared.add(it) }, { starts.add(it) })

        waiting.cancel()
        waiting.ready(true)
        waiting.ready(false)

        assertEquals(listOf(false), cleared)
        assertEquals(emptyList<Boolean>(), starts)
    }

    @Test
    fun `a superseded request cannot start capture when its surface becomes ready`() {
        var active = true
        val cleared = mutableListOf<Boolean>()
        val starts = mutableListOf<Boolean>()
        val waiting = LegacyCameraPreviewStart({ active }, { cleared.add(it) }, { starts.add(it) })

        active = false
        waiting.ready(true)

        assertEquals(listOf(false), cleared)
        assertEquals(emptyList<Boolean>(), starts)
    }
}
