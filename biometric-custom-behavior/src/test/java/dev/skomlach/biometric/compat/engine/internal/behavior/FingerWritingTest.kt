package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class FingerWritingTest {
    private val owner = Any()
    private val tool = HandwritingTool.FINGER
    private val channel = BehaviorChannel.FINGER

    private fun trace(n: Int) = List(81) { i ->
        BehaviorPoint(i * 3f, (sin(i * PI / 15) * (44 + n * 0.1)).toFloat(),
            10L * i + i * n / 80, 0.5f + i / 500f, 0.05f + i / 800f)
    }

    private fun batch(start: Int) = List(3) { trace(start + it) }

    private fun sample(points: List<BehaviorPoint>) =
        BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), points)

    private fun profile() = requireNotNull(BehaviorChallenge.enrollFingerWriting(owner, batch(1)))

    private fun trustedProfile() = profile().also {
        assertTrue(it.addTrustedFingerSession(owner, 1, batch(4)) { true })
    }

    @Test fun suitabilityUsesOnlyTrustedEnrollmentAndExpiresWithProfile() {
        val challenge = profile()
        assertEquals(FingerProfileSuitability.REPEATABLE, challenge.fingerSuitability)
        val changed = batch(4).map { row -> row.mapIndexed { i, p ->
            p.copy(strokeId = if (i < 40) 0 else 1)
        } }
        assertFalse(challenge.addTrustedFingerSession(owner, 1, changed) { false })
        assertEquals(FingerProfileSuitability.REPEATABLE, challenge.fingerSuitability)
        assertTrue(challenge.addTrustedFingerSession(owner, 2, changed) {
            assertNull(challenge.fingerSuitability)
            true
        })
        assertEquals(FingerProfileSuitability.UNSTABLE, challenge.fingerSuitability)
        assertTrue(challenge.addTrustedFingerSession(owner, 3, batch(7)) { true })
        assertEquals(FingerProfileSuitability.UNSTABLE, challenge.fingerSuitability)
        assertEquals(BehaviorVerdict.RECOGNIZED, challenge.observe(sample(trace(10)), channel))
        assertEquals(FingerProfileSuitability.UNSTABLE, challenge.fingerSuitability)
        challenge.close()
        assertNull(challenge.fingerSuitability)
    }

    @Test fun differentTemposCannotBeHiddenByIdenticalShapes() {
        val samples = batch(1).mapIndexed { i, row ->
            row.map { it.copy(timestampMs = it.timestampMs * (1L shl i), pressure = null, size = null) }
        }
        requireNotNull(BehaviorChallenge.enrollFingerWriting(owner, samples)).use {
            assertEquals(FingerProfileSuitability.UNSTABLE, it.fingerSuitability)
        }
        requireNotNull(BehaviorChallenge.enrollSignature(tool, batch(1))).use {
            assertNull(it.fingerSuitability)
        }
        trustedProfile().use {
            assertEquals(FingerProfileSuitability.REPEATABLE, it.fingerSuitability)
            assertNull(it.observe(sample(trace(1)), channel))
            assertNull(it.fingerSuitability)
        }
    }

    @Test fun oneTimedIntervalCannotEstablishRepeatableMotion() {
        val sparse = batch(1).map { row ->
            row.mapIndexed { i, p -> p.copy(timestampMs = if (i == row.lastIndex) 800L else 0L) }
        }
        requireNotNull(BehaviorChallenge.enrollFingerWriting(owner, sparse)).use {
            assertEquals(FingerProfileSuitability.INSUFFICIENT_DATA, it.fingerSuitability)
        }
    }

    private fun nearMiss(n: Int) = sample(trace(n).mapIndexed { i, point ->
        point.copy(strokeId = if (i < 40) 0 else 1, size = .09f + point.size!! * .16f)
    })

    @Test fun sequenceNeedsIndependentCapturesAndDoesNotPromoteRecovery() {
        val a = nearMiss(10)
        val b = nearMiss(11)
        val ordinary = trustedProfile().use { it.observe(b, channel) }
        assertNotEquals(BehaviorVerdict.RECOGNIZED, ordinary)
        trustedProfile().use {
            assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, it.observeFingerSequence(a, channel))
            assertTrue(it.awaitingFingerConfirmation)
            assertFalse(it.fingerSequenceRecoverySuggested)
            assertEquals(ordinary, it.observeFingerSequence(b, channel))
            assertFalse(it.awaitingFingerConfirmation)
            assertTrue(it.fingerSequenceRecoverySuggested)
            assertFalse(it.recoverySuggested)
            assertNotNull(it.observe(nearMiss(12), channel))
            assertFalse(it.fingerSequenceRecoverySuggested)
        }
    }

    @Test fun sequenceEndsOnReplayCancellationSourceChangeAndOrdinaryObservation() {
        val a = nearMiss(10)
        val replay = sample(a.strokePoints.map { it.copy(size = .3f, timestampMs = it.timestampMs + 500) })
        for ((input, source) in listOf(replay to channel, nearMiss(11) to BehaviorChannel.STYLUS,
            sample(emptyList()) to channel)) {
            trustedProfile().use {
                it.observeFingerSequence(a, channel)
                assertTrue(it.awaitingFingerConfirmation)
                assertNull(it.observeFingerSequence(input, source))
                assertFalse(it.awaitingFingerConfirmation)
                assertFalse(it.fingerSequenceRecoverySuggested)
                assertNull(it.observeFingerSequence(nearMiss(12), channel))
            }
        }
        val profile = trustedProfile()
        profile.observeFingerSequence(a, channel)
        profile.observe(nearMiss(11), channel)
        assertFalse(profile.awaitingFingerConfirmation)
        profile.observeFingerSequence(nearMiss(12), channel)
        assertTrue(profile.awaitingFingerConfirmation)
        assertFalse(profile.fingerSequenceRecoverySuggested)
        profile.close()
        assertFalse(profile.awaitingFingerConfirmation)
    }

    @Test fun pairCannotMixTrustedVisitsOrOverrideImitationGuards() {
        fun reading(vararg costs: Double, risk: BehaviorRiskLevel? = BehaviorRiskLevel.LOW) =
            BehaviorChallenge.Assessment(false, .7, .8, risk,
                BehaviorChallenge.FingerAssessment(.26, costs.min(), costs.toList(), costs.toList()))
        val a = reading(.27, .38)
        assertFalse(a.confirmedBy(reading(.38, .27)))
        assertFalse(a.confirmedBy(reading(.27, .38, risk = null)))
        assertFalse(a.confirmedBy(reading(.27, .38, risk = BehaviorRiskLevel.ELEVATED)))
        assertFalse(a.confirmedBy(reading(.36, .38)))
        assertFalse(reading(.325).confirmedBy(reading(.325)))
        assertTrue(a.confirmedBy(reading(.35, .38)))
        assertFalse(a.confirmedBy(reading(.35, .38, risk = BehaviorRiskLevel.UNCERTAIN)))
        assertFalse(a.confirmedBy(BehaviorChallenge.Assessment(false, .7, .8)))
        val stable = BehaviorChallenge.FingerAssessment(.27, .28, listOf(.28), listOf(.24))
        val personalized = BehaviorChallenge.Assessment(false, .7, .8, BehaviorRiskLevel.UNCERTAIN, stable)
        assertTrue(personalized.personalRecovery)
        assertTrue(personalized.confirmedBy(reading(.32, risk = BehaviorRiskLevel.UNCERTAIN)))
        assertFalse(personalized.confirmedBy(reading(.32, risk = BehaviorRiskLevel.UNCERTAIN), false))
        assertFalse(BehaviorChallenge.Assessment(false, .7, .8, BehaviorRiskLevel.ELEVATED, stable).personalRecovery)
        val veto = BehaviorChallenge.FingerAssessment(.5, .5, listOf(.5), listOf(.24))
        val elevated = BehaviorChallenge.Assessment(false, .7, .8, BehaviorRiskLevel.LOW, veto)
        assertFalse(elevated.canConfirm)
        assertFalse(elevated.personalRecovery)
        assertFalse(personalized.confirmedBy(elevated))
    }

    @Test fun variableAreaGetsLessWeightWithoutRemovingItsContributionOrLearningFromProbes() {
        fun contact(points: List<BehaviorPoint>) = sample(points).let {
            requireNotNull(SignatureDynamics(it).fingerContact(it))
        }
        val first = batch(1).map(::contact)
        val later = batch(4).map { points -> contact(points.map { it.copy(size = .1f + .1f * it.size!!) }) }
        val weights = SignatureDynamics.FingerContact.stability(first, later)
        assertTrue(weights.size in 0.5..0.99)
        assertTrue(weights.pressure > weights.size && weights.motion > weights.size)
        assertEquals(3.0, weights.size + weights.pressure + weights.motion, 1e-9)
        val costs = first[0].costs(later[0], weights)
        assertTrue(costs.personal > .1 && costs.personal < costs.original)
        trustedProfile().use {
            val prior = requireNotNull(it.study(nearMiss(10))?.contact).personal
            it.study(nearMiss(15))
            assertEquals(prior, it.study(nearMiss(10))?.contact?.personal)
        }
    }

    @Test fun strongContactCannotDismissElevatedImitationRiskOrChangeRecognition() {
        val contact = BehaviorChallenge.FingerAssessment(0.20, 0.21)
        val result = BehaviorChallenge.Assessment(false, 0.72, 0.67, BehaviorRiskLevel.UNCERTAIN, contact)
        assertEquals(BehaviorRiskLevel.LOW, result.fingerRisk)
        assertEquals(BehaviorVerdict.REJECTED, result.safeVerdict)
        for (motion in listOf(BehaviorRiskLevel.ELEVATED, null)) {
            assertEquals(BehaviorRiskLevel.UNCERTAIN,
                BehaviorChallenge.Assessment(false, 0.72, 0.67, motion, contact).fingerRisk)
        }
    }

    @Test fun malformedSamplesAndReplaysWithDifferentSensorValuesCannotGiveEvidence() {
        val captures = batch(1).take(2) + listOf(trace(1).map { it.copy(pressure = 0.2f) })
        assertNull(BehaviorChallenge.enrollFingerWriting(owner, captures))
        for (invalid in listOf(trace(4).map { it.copy(size = Float.NaN) }, trace(4).reversed())) {
            val profile = profile()
            assertNull(profile.observe(sample(invalid), channel))
            assertNull(profile.fingerRisk)
            assertNull(profile.observe(sample(trace(5)), channel))
        }
    }

    @Test fun relativeContactAndGeometrySurviveIndependentSensorGainsAndTimeOrigin() {
        val raw = trace(4)
        val scaled = raw.map { it.copy(x = it.x * 2 + 50, y = it.y * 2 - 12,
            timestampMs = it.timestampMs + 5_000_000_000L, pressure = it.pressure!! / 2, size = it.size!! * 4) }
        val probe = sample(raw)
        val transformed = sample(scaled)
        val a = requireNotNull(SignatureDynamics(probe).fingerContact(probe))
        val b = requireNotNull(SignatureDynamics(transformed).fingerContact(transformed))
        assertEquals(0.0, a.distance(b), 1e-5)
        profile().use {
            assertNotNull(it.observe(transformed, channel))
            assertNull(it.fingerRisk)
            assertFalse(it.recoverySuggested)
        }
    }

    @Test fun reorderedContactWithTheSameMeanAndSpreadChangesTheJointComparison() {
        val raw = trace(4)
        fun contact(points: List<BehaviorPoint>) = sample(points).let {
            requireNotNull(SignatureDynamics(it).fingerContact(it))
        }
        val a = contact(raw)
        val area = contact(raw.mapIndexed { i, p -> p.copy(size = raw[80 - i].size) })
        val pressure = contact(raw.mapIndexed { i, p -> p.copy(pressure = raw[80 - i].pressure) })
        assertTrue(a.distance(area) > 0.01)
        assertTrue(a.distance(pressure) > 0.01)
        val flatStrokes = sample(raw.mapIndexed { i, p -> p.copy(strokeId = i / 27, size = 0.1f * (1 + i / 27)) })
        assertNull(SignatureDynamics(flatStrokes).fingerContact(flatStrokes))
        assertEquals(Double.POSITIVE_INFINITY,
            a.distance(contact(raw.map { it.copy(timestampMs = 2 * it.timestampMs) })), 0.0)
    }

    @Test fun noEvidenceFromMissingFlatOrBinaryReadingsAndNoChangeToOrdinaryVerdicts() {
        val raw = trace(4)
        for (points in listOf(raw.map { it.copy(size = null) }, raw.map { it.copy(pressure = 1f) },
            raw.mapIndexed { i, p -> p.copy(size = if (i % 2 == 0) 0.1f else 0.2f) },
            raw.mapIndexed { i, p -> if (i == 5) p.copy(pressure = null) else p })) {
            profile().use { enhanced ->
                assertTrue(enhanced.addTrustedFingerSession(owner, 1, batch(5)) { true })
                requireNotNull(BehaviorChallenge.enrollSignature(tool, batch(1))).use { ordinary ->
                    val verdict = requireNotNull(ordinary.observe(sample(points), channel))
                    assertEquals(verdict, enhanced.observe(sample(points), channel))
                    assertNull(enhanced.fingerRisk)
                    assertFalse(enhanced.recoverySuggested)
                }
            }
        }
        val unmeasured = batch(1).map { row -> row.map { it.copy(size = null, pressure = null) } }
        requireNotNull(BehaviorChallenge.enrollFingerWriting(owner, unmeasured)).use {
            assertFalse(it.addTrustedFingerSession(owner, 1, batch(4)) { fail(); true })
            assertNotNull(it.observe(sample(raw.map { p -> p.copy(size = null, pressure = null) }), channel))
            assertNull(it.fingerRisk)
        }
    }

    @Test fun independentGrantsAreBoundedAndCannotBeReusedOrBypassed() {
        profile().use { challenge ->
            assertFalse(challenge.addTrustedSession(tool, batch(4)))
            assertFalse(challenge.addTrustedFingerSession(Any(), 1, batch(4)) { fail(); true })
            assertFalse(challenge.addTrustedFingerSession(owner, 1, batch(4)) { false })
            assertFalse(challenge.addTrustedFingerSession(owner, 1, batch(4)) { fail(); true })
            assertTrue(challenge.addTrustedFingerSession(owner, 2, batch(4)) {
                assertFalse(challenge.addTrustedFingerSession(owner, 3, batch(7)) { fail(); true })
                true
            })
            assertFalse(challenge.addTrustedFingerSession(owner, 3, batch(4)) { true })
            assertTrue(challenge.addTrustedFingerSession(owner, 4, batch(7)) { true })
            assertFalse(challenge.addTrustedFingerSession(owner, 5, batch(10)) { fail(); true })
            assertNull(challenge.observe(sample(trace(7).map { it.copy(size = 1f) }), channel))
        }
    }

    @Test fun aSingleVisitCannotSuggestRecoveryEvenWithStrongContact() {
        profile().use { single ->
            assertNotNull(single.observe(sample(trace(9)), channel))
            assertNull(single.fingerRisk)
            assertFalse(single.recoverySuggested)
        }
        profile().use { two ->
            assertTrue(two.addTrustedFingerSession(owner, 1, batch(4)) { true })
            val control = requireNotNull(BehaviorChallenge.enrollSignature(tool, batch(1)))
            control.use {
                for (n in 8..11) {
                    val probe = sample(trace(n))
                    val original = requireNotNull(control.observe(probe, channel))
                    assertEquals(original, two.observe(probe, channel))
                    assertEquals(BehaviorRiskLevel.LOW, two.fingerRisk)
                }
            }
        }
    }

    @Test fun agreementWithTheFirstVisitCannotHideDifferentContactInTheSecondVisit() {
        val different = batch(4).map { row ->
            row.map { it.copy(size = 0.09f + it.size!! * 0.03f) }
        }
        profile().use { two ->
            assertTrue(two.addTrustedFingerSession(owner, 1, different) { true })
            val probe = sample(trace(9))
            val comparison = requireNotNull(two.study(probe)?.contact)
            assertTrue(comparison.first < 0.25)
            assertTrue(requireNotNull(comparison.supported) > 0.25)
            assertNotNull(two.observe(probe, channel))
            assertNotEquals(BehaviorRiskLevel.LOW, two.fingerRisk)
            assertFalse(two.recoverySuggested)
        }
    }

    @Test fun invalidVisitCannotPartiallyEnrollAndObservationSealsTheProfile() {
        profile().use { challenge ->
            val bad = batch(4).take(2) + listOf(trace(6).map { it.copy(size = 0f) })
            assertFalse(challenge.addTrustedFingerSession(owner, 1, bad) { true })
            assertTrue(challenge.addTrustedFingerSession(owner, 2, batch(4)) { true })
            assertNotNull(challenge.observe(sample(trace(9)), channel))
            assertEquals(BehaviorRiskLevel.LOW, challenge.fingerRisk)
            assertFalse(challenge.addTrustedFingerSession(owner, 3, batch(10)) { fail(); true })
            assertNull(challenge.observe(sample(trace(9).map { it.copy(pressure = 0.5f) }), channel))
            assertNull(challenge.fingerRisk)
        }
    }

    @Test fun withdrawalOrObservationDuringConfirmationCannotCommitTheVisit() {
        for (close in listOf(true, false)) profile().use { profile ->
            assertFalse(profile.addTrustedFingerSession(owner, 1, batch(4)) {
                if (close) profile.close() else assertNotNull(profile.observe(sample(trace(7)), channel))
                true
            })
            if (close) assertNull(profile.observe(sample(trace(8)), channel))
            else assertNotNull(profile.observe(sample(trace(4)), channel))
        }
    }

    @Test fun modelVetoRetainsAuthorityAndToolChangesTerminateCapture() {
        val models = BehaviorModelRegistry()
        var calls = 0
        models.install(channel, "31".repeat(32), 0.5f) { calls++; 0f }
        requireNotNull(BehaviorChallenge.enrollFingerWriting(owner, batch(1), models)).use {
            assertNull(it.fingerSuitability)
            assertEquals(0, calls)
            assertFalse(it.addTrustedFingerSession(owner, 1, batch(4)) { fail(); true })
            assertEquals(BehaviorVerdict.REJECTED, it.observe(sample(trace(4)), channel))
            assertEquals(BehaviorVerdict.REJECTED, it.observeFingerSequence(sample(trace(5)), channel))
            assertEquals(2, calls)
            assertEquals(BehaviorVerdict.REJECTED, it.observeFingerSequence(nearMiss(12), channel))
            assertEquals(2, calls)
            assertFalse(it.personalFingerRecoverySuggested)
            assertFalse(it.awaitingFingerConfirmation)
            assertFalse(it.fingerSequenceRecoverySuggested)
            assertNull(it.fingerRisk)
            assertFalse(it.recoverySuggested)
        }
        val profile = profile()
        assertNull(profile.observe(sample(trace(5)), BehaviorChannel.STYLUS))
        assertNull(profile.observe(sample(trace(6)), channel))
    }
}
