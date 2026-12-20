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
class BehaviorProfileTest {
    private val prefs = RuntimeEnvironment.getApplication()
        .getSharedPreferences(UUID.randomUUID().toString(), Context.MODE_PRIVATE)
    private val store = BehaviorTemplateStore { prefs }
    private val type = BehaviorMode.TYPING
    private val raw = BehaviorSource.RAW
    private val refs = (0..2).map { n ->
        BehaviorSample(type, "abcde", listOf(0L, 150L, 320L, 480L, 690L),
            listOf(65L, 220L, 390L, 565L, 775L).map { it + n }, emptyList())
    }

    @Test fun scopedReadNeverSearchesLegacyOrNeighboringAccounts() {
        store.save("alice", refs[0])
        assertTrue(store.references("alice", raw, type).isEmpty())
        val first = store.saveForAccount("alice", refs)
        val second = store.saveForAccount("bob", refs)
        val reopened = BehaviorTemplateStore { prefs }
        assertEquals(setOf(first), reopened.templateNamesForAccount("alice"))
        assertEquals(setOf(second), reopened.templateNamesForAccount("bob"))
        assertEquals(refs, reopened.references("alice", raw, type))
        assertTrue(reopened.references("alice", BehaviorSource.KEYS, type).isEmpty())
        assertTrue(reopened.references("Alice", raw, type).isEmpty())
        assertTrue(reopened.references("bob", raw, BehaviorMode.COMBINED).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { store.saveForAccount("alice", refs) }
        assertThrows(IllegalArgumentException::class.java) { store.save(first, refs.first()) }
        assertEquals(listOf("alice" to refs[0]), reopened.loadTemplates())
        reopened.removeForAccount("alice", second)
        assertEquals(setOf(second), reopened.templateNamesForAccount("bob"))
        store.removeForAccount("alice")
        assertTrue(reopened.references("alice", raw, type).isEmpty())
        assertEquals(refs, reopened.references("bob", raw, type))
    }

    @Test fun accountRemovalIncludesUnpublishedEnrollmentsAndRevokesPendingWriters() {
        val staged = "__abpc_enroll_v1_" + "a".repeat(32) + "_1"
        val writer = store.newWorkSession()
        val queued = store.newWorkSession()
        assertEquals(staged, store.save(staged, refs, "alice", raw, writer))
        writer.complete()
        assertTrue(prefs.contains("template_$staged"))
        assertThrows(IllegalArgumentException::class.java) { store.removeForAccount("alice", " $staged ") }
        assertTrue(prefs.contains("template_$staged"))
        store.removeForAccount("alice")
        assertFalse(prefs.contains("template_$staged"))
        assertNull(store.save("late", refs, "alice", raw, queued))
        assertFalse(prefs.contains("template_late"))
    }

    @Test fun incompleteDuplicateOrInconsistentEnrollmentWritesNothing() {
        val original = refs.first()
        val slower = original.copy(keyDownTimesMs = original.keyDownTimesMs.map { it * 4 },
            keyUpTimesMs = original.keyUpTimesMs.map { it * 4 })
        for (invalid in listOf(refs.take(1), refs.take(2), refs + original, refs + slower,
                refs + original.copy(phrase = "other"))) {
            assertThrows(IllegalArgumentException::class.java) { store.saveForAccount("alice", invalid) }
        }
        for (id in listOf("", " ", " alice", "alice|evil", "alice/other", "a".repeat(81))) {
            assertThrows(IllegalArgumentException::class.java) { store.saveForAccount(id, refs) }
        }
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun corruptedContextCannotBecomeUnscopedData() {
        val id = store.saveForAccount("account", refs)
        val key = "template_$id"
        val encoded = prefs.getString(key, null)!!
        assertTrue(prefs.edit().putString(key, encoded.replace("|RAW|", "|UNKNOWN|")).commit())
        assertThrows(ProtectedStorageUnavailableException::class.java) { store.references("account", raw, type) }
        store.remove(id)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun measuredTimingAndTextChangesAreDistinctModels() {
        val probe = refs[0].copy(keyUpTimesMs = refs[0].keyUpTimesMs.map { it + 55L })
        val measured = BehaviorMatcher.score(refs, probe, raw)
        assertFalse(BehaviorMatcher.matches(measured, probe, raw))
        val text = refs.map { it.copy(keyDownTimesMs = it.keyUpTimesMs) }
        assertEquals(1f, BehaviorMatcher.typingScore(text, probe, true), 0.0001f)
        assertFalse(BehaviorMatcher.consistent(text, BehaviorSource.TEXT))
        assertEquals(BehaviorQualityIssue.NONE, text[0].qualityIssue(BehaviorSource.TEXT))
        assertNotEquals(BehaviorQualityIssue.NONE, text[0].qualityIssue())
        assertFalse(BehaviorMatcher.matches(BehaviorMatcher.score(refs.take(1), probe, raw), probe, raw))
    }

    @Test fun combinedDoesNotCompensateForWeakChannels() {
        val probe = refs.first().copy(mode = BehaviorMode.COMBINED)
        val source = BehaviorSource.KEYS_FINGER
        assertFalse(BehaviorMatcher.matches(BehaviorScore(.87f, .75f, .97f), probe, source))
        assertFalse(BehaviorMatcher.matches(BehaviorScore(.86f, 1f, .75f), probe, source))
        assertTrue(BehaviorMatcher.matches(BehaviorScore(.95f, .95f, .95f), probe, source))
        assertFalse(BehaviorMatcher.matches(BehaviorScore(.95f, .95f, .95f), probe, BehaviorSource.TEXT))
    }

    @Test fun combinedMatcherRequiresBothIndependentScoresOnRealTraces() {
        fun path(i: Int) = (0..35).map { BehaviorPoint(3f * it, (it % 7) * 9f + i, it * 10L) }
        val profiles = refs.mapIndexed { i, sample -> sample.copy(mode = BehaviorMode.COMBINED,
            strokePoints = path(i)) }
        val source = BehaviorSource.KEYS_FINGER
        assertTrue(BehaviorMatcher.consistent(profiles, source))
        val probe = profiles[0].copy(strokePoints = path(4))
        fun accepts(p: BehaviorSample) = BehaviorMatcher.matches(BehaviorMatcher.score(profiles, p, source), p, source)
        assertTrue(accepts(probe))
        val poorTiming = probe.copy(keyUpTimesMs = probe.keyUpTimesMs.map { it + 55L })
        val scores = BehaviorMatcher.score(profiles, poorTiming, source)
        assertTrue(requireNotNull(scores.typing) * .45f + requireNotNull(scores.signature) * .55f >= .83f)
        assertFalse(accepts(poorTiming))
        assertFalse(accepts(probe.copy(strokePoints = path(5).map { it.copy(x = -it.x) })))
        assertFalse(BehaviorMatcher.consistent(profiles + probe, source))
    }

    @Test fun fingerAndStylusProfilesNeverCross() {
        val paths = (0..2).map { n ->
            BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(),
                (0..35).map { BehaviorPoint(3f * it, (it % 7) * 9f + n, it * 10L) })
        }
        for (source in listOf(BehaviorSource.FINGER, BehaviorSource.STYLUS)) {
            val session = store.newWorkSession()
            try {
                assertEquals(source.name, store.save(source.name, paths, "acct", source, session))
            } finally { session.complete() }
            if (source == BehaviorSource.FINGER)
                assertTrue(store.references("acct", BehaviorSource.STYLUS, BehaviorMode.SIGNATURE).isEmpty())
            assertEquals(paths, store.references("acct", source, BehaviorMode.SIGNATURE))
        }
    }
}
