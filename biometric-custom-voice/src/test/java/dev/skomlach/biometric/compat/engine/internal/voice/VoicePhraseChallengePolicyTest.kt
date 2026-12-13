package dev.skomlach.biometric.compat.engine.internal.voice

import dev.skomlach.biometric.compat.custom.VoicePhrasePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePhraseChallengePolicyTest {
    private fun matching(labels: List<String?>, requested: String?) =
        VoicePhrasePolicy.matching(labels, requested) { it }

    @Test
    fun `phrase is required for a mixed template set`() {
        assertTrue(matching(listOf(null, "blue river"), null).isEmpty())
    }

    @Test
    fun `phrase is optional for an all legacy template set`() {
        val legacy = listOf(null, " ", null)
        assertEquals(legacy, matching(legacy, null))
    }

    @Test
    fun `enrolled phrase requires a presented phrase`() {
        assertTrue(matching(listOf("blue river"), null).isEmpty())
    }

    @Test
    fun `matching phrase is accepted`() {
        assertEquals(listOf("blue river"), matching(listOf("blue river"), " blue river "))
    }

    @Test
    fun `different phrase is rejected`() {
        assertTrue(matching(listOf("blue river"), "red river").isEmpty())
    }

    @Test
    fun `legacy template without phrase remains compatible`() {
        assertEquals(listOf(null), matching(listOf(null), null))
        assertTrue(matching(listOf(null), "blue river").isEmpty())
    }
}
