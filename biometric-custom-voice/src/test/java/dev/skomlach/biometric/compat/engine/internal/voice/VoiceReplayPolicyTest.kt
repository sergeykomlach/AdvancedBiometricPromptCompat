package dev.skomlach.biometric.compat.engine.internal.voice

import dev.skomlach.biometric.compat.custom.VoiceReplayHistory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class VoiceReplayPolicyTest {
    @Test
    fun identicalPcmProducesSameFingerprint() {
        val first = VoiceSample(16_000, FloatArray(128) { it / 100f }, null, null)
        val second = VoiceSample(16_000, FloatArray(128) { it / 100f }, null, null)

        assertEquals(fingerprintVoiceSample(first), fingerprintVoiceSample(second))
    }

    @Test
    fun changedPcmProducesDifferentFingerprint() {
        val first = VoiceSample(16_000, FloatArray(128) { it / 100f }, null, null)
        val second = VoiceSample(16_000, FloatArray(128) { (it + 1) / 100f }, null, null)

        assertNotEquals(fingerprintVoiceSample(first), fingerprintVoiceSample(second))
    }

    @Test
    fun allEnrollmentRecordingsRemainBlockedUntilTheirOwnExpiry() {
        var now = 8_000L
        val history = VoiceReplayHistory { now }
        assertTrue(history.admit(listOf(1L, 2L, 3L), isEnrollment = true))
        now += 29_999
        assertTrue(history.admit(listOf(4L), isEnrollment = false))
        for (value in 1L..3L) assertFalse(history.admit(listOf(value), isEnrollment = false))
        now++
        assertTrue(history.admit(listOf(1L, 2L, 3L), isEnrollment = false))
        assertFalse(history.admit(listOf(4L), isEnrollment = false))
    }

    @Test
    fun rejectsMixedReplaysAtomicallyAndKeepsProviderHistoriesIndependent() {
        val history = VoiceReplayHistory { 10_000L }
        assertFalse(history.admit(listOf(1L, 1L), isEnrollment = true))
        assertFalse(history.admit(listOf(1L, null), isEnrollment = true))
        assertTrue(history.admit(listOf(1L), isEnrollment = false))
        assertFalse(history.admit(listOf(2L, 1L), isEnrollment = false))
        assertTrue(history.admit(listOf(2L), isEnrollment = false))
        assertFalse(history.admit(listOf(1L), isEnrollment = false))
        assertTrue(VoiceReplayHistory { 10_000L }.admit(listOf(1L), isEnrollment = false))
    }

    @Test fun capacityRejectsNewEntriesWithoutEvictingFreshRecordings() {
        var now = 0L
        val history = VoiceReplayHistory { now }
        repeat(256) { assertTrue(history.admit(listOf(it.toLong()), isEnrollment = false)) }
        assertFalse(history.admit(listOf(256L), isEnrollment = false))
        assertFalse(history.admit(listOf(0L), isEnrollment = false))
        now = 30_000L
        assertTrue(history.admit(listOf(256L), isEnrollment = false))
    }
}
