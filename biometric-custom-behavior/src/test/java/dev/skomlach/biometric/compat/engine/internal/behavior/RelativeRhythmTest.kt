package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelativeRhythmTest {
    private val flat = listOf(4.0, 4.0, 4.0, 4.0)
    private val shifted = listOf(3.5, 4.5, 4.0, 4.0)

    @Test fun tempoAndOutOfChannelChangesDoNotChangeTheShape() {
        val shape = RelativeRhythm(listOf(shifted, shifted, shifted), shifted, 0..2)
        assertEquals(0.0, shape.error(listOf(3.0, 4.0, 3.5, 9.0)), 1e-12)
        assertEquals(1.0 / 3, shape.error(flat), 1e-12)
    }

    @Test fun reliabilityDependsOnEnrollmentAndSurvivesAnOverallPaceChange() {
        val steady = RelativeRhythm(listOf(flat, flat, flat), flat, 0..3)
        val references = listOf(flat, flat, shifted)
        val variable = RelativeRhythm(references, flat, 0..3)
        val faster = RelativeRhythm(references.mapIndexed { i, row ->
            row.map { it - 0.2 * i }
        }, flat, 0..3)
        assertEquals(0.25, steady.error(shifted), 1e-12)
        // Two positions have range 0.5 and two have range zero after centering.
        assertEquals(0.5 * 0.12 / (0.62 + 0.12), variable.error(shifted), 1e-12)
        assertEquals(variable.error(shifted), faster.error(shifted), 1e-12)
        assertTrue(variable.error(shifted.reversed()) > steady.error(shifted.reversed()))
    }
}
