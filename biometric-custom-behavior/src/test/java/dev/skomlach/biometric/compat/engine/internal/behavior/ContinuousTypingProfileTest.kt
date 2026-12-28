package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test

class ContinuousTypingProfileTest {
    private fun block(seed: Int, slow: Boolean = false): DoubleArray {
        val down = LongArray(50) { i -> 150L * i + (i * 7 + seed) % 29 }
        val up = LongArray(50) { i -> down[i] + (if (slow) 220L else 70L) + (i * 13 + seed) % 25 }
        return requireNotNull(ContinuousTypingProfile.features(down, up))
    }

    @Test fun separateReferenceAndVerificationWindowsDoNotSelfTrain() {
        val profile = ContinuousTypingProfile()
        repeat(11) { assertNull(profile.add(block(it))) }
        assertEquals(ContinuousTypingSignal.BASELINE_READY, profile.add(block(11)))
        repeat(5) { assertNull(profile.add(block(12 + it))) }
        assertEquals(ContinuousTypingSignal.CONSISTENT, profile.add(block(17)))
        repeat(5) { assertNull(profile.add(block(30 + it, true))) }
        assertEquals(ContinuousTypingSignal.RECHECK, profile.add(block(35, true)))
        profile.clear()
        assertNull(profile.add(block(5)))
    }

    private fun visit(seed: Int) = ContinuousTypingProfile().also { profile ->
        repeat(12) { profile.add(block(seed + it)) }
    }

    @Test fun trustedVisitsRequireFreshApprovalTheRightOwnerAndTheOriginalKeyboard() {
        val owner = Any()
        val trusted = TrustedTypingProfile(owner)
        val first = visit(0)
        assertFalse(trusted.enroll(Any(), 7, 1, first) { fail(); true })
        assertFalse(trusted.enroll(owner, 7, 1, first) { false })
        assertFalse(trusted.enroll(owner, 7, 1, visit(0)) { fail(); true })
        assertTrue(trusted.enroll(owner, 7, 2, visit(0)) { true })
        assertFalse(trusted.enroll(owner, 8, 3, visit(12)) { fail(); true })
        assertFalse(trusted.enroll(owner, 7, 3, visit(6)) { true })
        assertFalse(ContinuousTypingProfile().bind(trusted, owner))
        assertTrue(trusted.enroll(owner, 7, 4, visit(12)) { true })
        assertFalse(ContinuousTypingProfile(true).bind(trusted, owner))
        assertFalse(ContinuousTypingProfile().bind(trusted, Any()))
        val check = ContinuousTypingProfile()
        assertTrue(check.bind(trusted, owner))
        assertFalse(trusted.enroll(owner, 7, 5, visit(30)) { fail(); true })
        assertFalse(check.acceptsDevice(8))
        assertTrue(check.acceptsDevice(7))
        val standard = visit(0)
        repeat(5) { i ->
            assertNull(standard.add(block(24 + i)))
            assertNull(check.add(block(24 + i)))
        }
        val expected = standard.add(block(29))
        assertEquals(ContinuousTypingSignal.RECHECK, expected)
        assertEquals(expected, check.add(block(29)))
        assertNotNull(check.personalRisk)
        trusted.close()
        assertNull(check.personalRisk)
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, check.add(block(31)))
        assertFalse(ContinuousTypingProfile().bind(trusted, owner))
    }

    @Test fun onlyCorroboratedDriftCanLowerRiskAndCannotOverrideRecheck() {
        val owner = Any()
        fun window(center: Double, index: Int) = DoubleArray(18) { center }.apply {
            this[0] += (index - 5.5) * 0.00001
        }
        fun reference(center: Double) = ContinuousTypingProfile().also { profile ->
            repeat(12) { profile.add(window(center, it)) }
        }
        fun probe(profile: ContinuousTypingProfile): BehaviorRiskLevel? {
            repeat(5) { assertNull(profile.add(window(0.021, it))) }
            assertEquals(ContinuousTypingSignal.RECHECK, profile.add(window(0.021, 5)))
            return profile.personalRisk
        }
        assertEquals(BehaviorRiskLevel.UNCERTAIN, probe(reference(0.0)))
        for (initial in listOf(0.0, -0.2)) {
            TrustedTypingProfile(owner).use { trusted ->
                assertTrue(trusted.enroll(owner, 7, 1, reference(initial)) { true })
                assertTrue(trusted.enroll(owner, 7, 2, reference(0.018)) { true })
                val monitor = ContinuousTypingProfile()
                assertTrue(monitor.bind(trusted, owner))
                assertEquals(if (initial == 0.0) BehaviorRiskLevel.LOW else BehaviorRiskLevel.UNCERTAIN,
                    probe(monitor))
            }
        }
    }

    @Test fun interruptedConfirmationAndVerificationCannotBecomeTrustedEnrollment() {
        val owner = Any()
        val trusted = TrustedTypingProfile(owner)
        val source = visit(0)
        assertFalse(trusted.enroll(owner, 1, 1, source) { source.clear(); true })
        val late = visit(1)
        late.add(block(13))
        assertFalse(trusted.enroll(owner, 1, 2, late) { fail(); true })
        val concurrent = visit(0)
        assertFalse(trusted.enroll(owner, 1, 3, concurrent) { trusted.close(); true })
        assertEquals(0, trusted.visitCount)
    }

    @Test fun trustIsBoundedAndReplayAcrossVisitsIsUnavailable() {
        val owner = Any()
        val trusted = TrustedTypingProfile(owner)
        for (n in 0..2) {
            val session = visit(n * 12)
            assertTrue(trusted.enroll(owner, 2, n + 1L, session) { true })
            session.clear()
        }
        assertEquals(3, trusted.visitCount)
        assertFalse(trusted.enroll(owner, 2, 4, visit(46)) { fail(); true })
        val monitor = ContinuousTypingProfile()
        assertTrue(monitor.bind(trusted, owner))
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, monitor.add(block(30)))
        monitor.clear()
        assertEquals(3, trusted.visitCount)
        trusted.close()
    }

    @Test fun onlyIntervalsMatterAndOverlappingReleasesKeepTheirSlots() {
        val down = LongArray(50) { 100L * it + it % 2 }
        val up = LongArray(50) { down[it] + if (it % 3 == 0) 190L else 40L + it }
        val features = requireNotNull(ContinuousTypingProfile.features(down, up))
        assertEquals(18, features.size)
        assertEquals(17.0 / 49, features[12], 1e-12)
        assertArrayEquals(features, ContinuousTypingProfile.features(
            LongArray(50) { down[it] + 91000L }, LongArray(50) { up[it] + 91000L }), 1e-12)
        up[1] = down[1]
        assertNull(ContinuousTypingProfile.features(down, up))
    }

    @Test fun repeatedBlocksCannotCreateOrConfirmTheBaseline() {
        val profile = ContinuousTypingProfile()
        repeat(12) { profile.add(block(it)) }
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, profile.add(block(4)))
        profile.clear()
        assertNull(profile.add(block(4)))
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, profile.add(block(4)))
    }

    @Test fun personalRiskIsFrozenAndRequiresEveryWindow() {
        val profile = ContinuousTypingProfile()
        repeat(12) { profile.add(block(it)) }
        assertNull(profile.personalRisk)
        repeat(6) { profile.add(block(it + 12, true)) }
        assertEquals(BehaviorRiskLevel.ELEVATED, profile.personalRisk)
        repeat(5) {
            profile.add(block(it + 30))
            assertNull(profile.personalRisk)
        }
        assertEquals(ContinuousTypingSignal.CONSISTENT, profile.add(block(35)))
        assertEquals(BehaviorRiskLevel.LOW, profile.personalRisk)
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, profile.add(block(35)))
        assertNull(profile.personalRisk)
        profile.clear()
        assertNull(profile.personalRisk)
    }

    @Test fun personalRiskUsesOwnersVariationAndCannotRelaxTheMonitor() {
        val reference = DoubleArray(18)
        fun owner(axis: Int) = PersonalTypingRisk(List(12) { k ->
            DoubleArray(18) { if (it == axis) (k - 5.5) * 0.01 else 0.0 }
        }, reference)
        val probe = DoubleArray(18) { if (it == 0) 0.1 else 0.0 }
        val stable = owner(1)
        val variable = owner(0)
        assertTrue(variable.score(reference, probe) < stable.score(reference, probe))
        assertEquals(BehaviorRiskLevel.LOW, variable.assess(reference, probe))
        assertFalse(ContinuousTypingProfile.matches(reference, probe))
        assertEquals(BehaviorRiskLevel.ELEVATED, variable.assess(reference, DoubleArray(18) { 20.0 }))
        val extreme = DoubleArray(18) { 20.0 }
        assertEquals(BehaviorRiskLevel.ELEVATED,
            variable.assess(reference, extreme, DoubleArray(18) { -20.0 }))
        assertEquals(BehaviorRiskLevel.UNCERTAIN, variable.assess(reference, DoubleArray(18) { Double.NaN }))
    }

    @Test fun onlyAdjacentBorderlineEvidenceCanBeCorroborated() {
        val center = DoubleArray(18)
        val risk = PersonalTypingRisk(List(12) { center }, center)
        val probe = DoubleArray(18) { 0.02 }
        assertEquals(BehaviorRiskLevel.UNCERTAIN, risk.assess(center, probe))
        assertEquals(BehaviorRiskLevel.LOW, risk.assess(center, probe, center))
        assertEquals(BehaviorRiskLevel.UNCERTAIN, risk.assess(center, probe, probe))
    }

    @Test fun shortSentenceStatisticsDoNotRelaxLiveCapture() {
        val down = longArrayOf(0, 85, 174, 265, 365)
        val up = longArrayOf(50, 220, 230, 325, 425)
        val moments = requireNotNull(ContinuousTypingProfile.timingMoments(down, up))
        assertEquals(0.25, moments[12], 1e-12)
        assertEquals(0.4, moments[13], 1e-12)
        assertEquals(0.2, moments[14], 1e-12)
        assertNull(ContinuousTypingProfile.features(down, up))
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, ContinuousTypingProfile().add(down, up))
        assertNull(ContinuousTypingProfile.timingMoments(down.copyOf(4), up.copyOf(4)))
        assertNull(ContinuousTypingProfile.timingMoments(down, up.copyOf(4)))
    }

    @Test fun invalidAndUniformTimingCannotCreateEvidence() {
        val down = LongArray(50) { it * 120L }
        val up = LongArray(50) { down[it] + 80 }
        assertNull(ContinuousTypingProfile.features(down, up))
        assertNull(ContinuousTypingProfile.features(down.copyOf(49), up))
        up[49] = 30_000L
        assertNull(ContinuousTypingProfile.features(down, up))
        val bad = block(5).also { it[0] = Double.NaN }
        assertFalse(ContinuousTypingProfile.matches(block(5), bad))
    }
}
