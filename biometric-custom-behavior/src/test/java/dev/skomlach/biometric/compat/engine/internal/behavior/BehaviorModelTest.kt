package dev.skomlach.biometric.compat.engine.internal.behavior

import android.content.Context
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class BehaviorModelTest {
    private val prefs = RuntimeEnvironment.getApplication()
        .getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
    private val keys = BehaviorSource.KEYS
    private val digest = "12".repeat(32)
    private val refs = (0..2).map(::typing)

    private fun typing(n: Int): BehaviorSample {
        val down = List(10) { 130L * it + it * it }
        return BehaviorSample(BehaviorMode.TYPING, "0123456789", down,
            down.mapIndexed { i, t -> t + 50 + i * 3 + n }, emptyList())
    }

    private fun signature(delta: Int, rotated: Boolean = false) = BehaviorSample(
        BehaviorMode.SIGNATURE, null, emptyList(), emptyList(),
        (0..60).map { i ->
            val x = 4f * i
            val y = 30f * kotlin.math.sin(i * 0.3f) + delta
            BehaviorPoint(if (rotated) y else x, if (rotated) x else y, i * 10L)
        })

    @Test fun badFirstSignatureCanBeReplacedButNeverCountsTowardThree() {
        val source = BehaviorSource.STYLUS
        val bad = signature(0, true)
        val instantaneous = bad.copy(strokePoints = bad.strokePoints.map { it.copy(timestampMs = 7L) })
        assertNull(BehaviorMatcher.nextEnrollment(emptyList(), instantaneous, source))
        assertNull(BehaviorMatcher.nextEnrollment(listOf(bad), instantaneous, source))
        val good = (1..3).map { signature(it) }
        assertFalse(BehaviorMatcher.consistent(listOf(bad, good.first()), source))
        var batch = listOf(bad)
        for ((i, next) in good.withIndex()) {
            batch = requireNotNull(BehaviorMatcher.nextEnrollment(batch, next, source))
            assertEquals(good.take(i + 1), batch)
        }
        assertTrue(BehaviorMatcher.consistent(batch, source))
        assertNull(BehaviorMatcher.nextEnrollment(batch.take(2), good.first(), source))
        assertNull(BehaviorMatcher.nextEnrollment(batch.take(1), typing(0), source))
    }

    @Test fun partialHandleCannotFinishAfterThirdSampleRolledOver() {
        val token = BehaviorCaptureSessionRegistry.start(100)
        val source = BehaviorSource.FINGER
        val previous = listOf(signature(0), signature(1))
        assertTrue(BehaviorCaptureSessionRegistry.seal(token, signature(2, true), true, 200, "a", source,
            BehaviorMatcher.EnrollmentStep(previous)))
        assertFalse(BehaviorCaptureSessionRegistry.isCompleteEnrollment(token))
        val partial = BehaviorCaptureSessionRegistry.consumeCapture(token.nonce, 300, true)!!
        assertEquals(1, partial.samples.size)
        assertFalse(BehaviorCaptureSessionRegistry.isCompleteEnrollment(token))
        assertNull(BehaviorCaptureSessionRegistry.consumeCapture(token.nonce, 301, true))
    }

    private fun save(store: BehaviorTemplateStore) {
        val work = store.newWorkSession()
        try {
            store.save("tag", refs, "owner", keys, work)
        } finally {
            work.complete()
        }
    }

    private fun models(threshold: Float = 0.7f, result: (FloatArray) -> Float) =
        BehaviorModelRegistry().apply { install(BehaviorChannel.TOUCH_KEYS, digest, threshold, result) }

    @Test fun oldProfileStaysDeterministicAndDoesNotInvokeNewModel() {
        save(BehaviorTemplateStore(BehaviorModelRegistry()) { prefs })
        val before = prefs.all.toMap()
        val store = BehaviorTemplateStore(models { fail("Legacy profile reached ML"); 1f }) { prefs }
        assertEquals(true, store.verify("owner", keys, typing(3)))
        assertEquals(before, prefs.all)
    }

    @Test fun persistedPolicyCannotBeDowngradedOrAppliedToAnotherAccountOrSource() {
        val registry = models { 0.2f }
        save(BehaviorTemplateStore(registry) { prefs })
        val store = BehaviorTemplateStore(registry) { prefs }
        assertEquals(false, store.verify("owner", keys, typing(3)))
        assertNull(store.verify("other", keys, typing(3)))
        assertNull(store.verify("owner", BehaviorSource.HARDWARE, typing(3)))
        assertEquals(setOf(keys), store.enrolledSources("owner"))
        val changed = BehaviorModelRegistry().apply {
            install(BehaviorChannel.TOUCH_KEYS, "ab".repeat(32), 0.7f) { 1f }
        }
        for (other in listOf(BehaviorModelRegistry(), changed, models(0.1f) { 1f })) {
            val unavailable = BehaviorTemplateStore(other) { prefs }
            assertTrue(unavailable.enrolledSources("owner").isEmpty())
            assertEquals(listOf("tag"), unavailable.templateNames().toList())
            assertThrows(IllegalStateException::class.java) {
                unavailable.verify("owner", keys, typing(3))
            }
        }
        val key = prefs.all.keys.single()
        val value = prefs.getString(key, null)!!
        assertTrue(value.startsWith("v4|"))
        prefs.edit().putString(key, value.replaceFirst(digest, "invalid")).commit()
        assertThrows(ProtectedStorageUnavailableException::class.java) { store.verify("owner", keys, typing(3)) }
    }

    @Test fun installedHardwareModelKeepsTheOriginalThreeOrFourAttemptSelection() {
        val registry = BehaviorModelRegistry()
        registry.install(BehaviorChannel.HARDWARE_KEYS, digest, 0.5f) { 0f }
        fun select(attempts: List<BehaviorSample>) =
            attempts.fold(BehaviorMatcher.EnrollmentStep(emptyList())) { step, sample ->
                requireNotNull(registry.advanceEnrollment(step, sample, BehaviorSource.HARDWARE,
                    EnrollmentPolicy.EXTENDED))
            }
        val original = ExtendedEnrollmentTest.original
        assertEquals(original, select(original).samples)
        val slower = listOf(original.first(), ExtendedEnrollmentTest.attempt(1, 90),
            ExtendedEnrollmentTest.attempt(2, 110))
        assertEquals(1, select(slower).additionalSamplesRequired)
        val fourth = ExtendedEnrollmentTest.practice.first()
        assertEquals(slower.drop(1) + fourth, select(slower + fourth).samples)
    }

    @Test fun lateHardwareModelCannotBindAnExtendedSelection() {
        val registry = BehaviorModelRegistry()
        val store = BehaviorTemplateStore(registry) { prefs }
        val session = store.newWorkSession()
        try {
            val attempts = ExtendedEnrollmentTest.original + ExtendedEnrollmentTest.practice
            val result = attempts.foldIndexed(BehaviorMatcher.EnrollmentStep(emptyList())) { index, step, sample ->
                if (index == 4) registry.install(BehaviorChannel.HARDWARE_KEYS, digest, 0.5f) { 1f }
                requireNotNull(registry.advanceEnrollment(step, sample, BehaviorSource.HARDWARE,
                    EnrollmentPolicy.EXTENDED))
            }
            assertTrue(result.extendedSelection)
            assertThrows(IllegalArgumentException::class.java) {
                store.save("late", result.samples, "owner", BehaviorSource.HARDWARE,
                    session, requireUnbound = true)
            }
            assertTrue(prefs.all.isEmpty())
            assertEquals("normal", store.save("normal", ExtendedEnrollmentTest.practice, "owner",
                BehaviorSource.HARDWARE, session))
        } finally {
            session.complete()
        }
    }

    @Test fun combinedRequiresBothSelectedChannelsAndClearsInputs() {
        val source = BehaviorSource.KEYS_STYLUS
        fun combined(n: Int) = typing(n).copy(mode = BehaviorMode.COMBINED, strokePoints = signature(n).strokePoints)
        val batch = (0..2).map(::combined)
        val inputs = mutableListOf<FloatArray>()
        var stylus = 0f
        val registry = models { inputs.add(it); 1f }
        registry.install(BehaviorChannel.STYLUS, digest, 0.6f) { inputs.add(it); stylus }
        val policy = requireNotNull(registry.policy(source, batch.first()))
        assertTrue(BehaviorModelRegistry.validPolicy(policy, source, batch.first()))
        assertFalse(BehaviorModelRegistry.validPolicy(policy, BehaviorSource.HARDWARE_STYLUS, batch.first()))
        assertFalse(registry.verify(policy, source, batch, combined(3)))
        assertEquals(listOf(40, 8), inputs.map { it.size })
        assertTrue(inputs.all { input -> input.all { it == 0f } })
        stylus = 0.6f
        assertTrue(registry.verify(policy, source, batch, combined(3)))
        assertThrows(IllegalStateException::class.java) {
            models { 1f }.verify(policy, source, batch, combined(3))
        }
    }

    @Test fun classifierCanOnlyVetoAndInvalidOutputsAreUnavailable() {
        var calls = 0
        val registry = models { input ->
            calls++
            assertEquals(40, input.size)
            assertTrue(input.all(Float::isFinite))
            1f
        }
        val store = BehaviorTemplateStore(registry) { prefs }
        save(store)
        assertEquals(false, store.verify("owner", keys, typing(4).copy(phrase = "different!")))
        assertEquals(0, calls)
        assertEquals(true, store.verify("owner", keys, typing(4)))
        assertEquals(1, calls)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 1.1f)) {
            assertThrows(IllegalStateException::class.java) {
                BehaviorTemplateStore(models { bad }) { prefs }.verify("owner", keys, typing(4))
            }
        }
        assertThrows(IllegalStateException::class.java) {
            registry.install(BehaviorChannel.TOUCH_KEYS, digest, 0.2f) { 1f }
        }
    }
}
