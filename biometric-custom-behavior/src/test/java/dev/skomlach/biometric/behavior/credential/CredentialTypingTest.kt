package dev.skomlach.biometric.behavior.credential

import android.app.Activity
import android.widget.EditText
import android.widget.LinearLayout
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class CredentialTypingTest {
    private var now = 1_000L
    private var current = true
    private val profiles = mutableMapOf<String, String>()
    private val store = object : CredentialStore {
        override fun read(key: String) = profiles[key]
        override fun write(key: String, value: String) { profiles[key] = value }
        override fun erase(keys: List<String>) { keys.forEach { profiles.remove(it) } }
    }

    private fun guard(owner: String = "local") =
        CredentialGuard(owner, "v1", { current }, store) { now }

    private fun sample(guard: CredentialGuard, interval: Long = 180): CredentialTypingSession {
        val input = guard.begin(CredentialChannel.PIN_6)
        repeat(6) { now += interval + it * 12; input.acceptedPress() }
        return input
    }

    private suspend fun enroll() {
        repeat(6) { index ->
            val attempt = sample(guard())
            assertFalse(attempt.confirmTrusted())
            val result = attempt.finish()
            assertEquals(CredentialStatus.LEARNING, result.status)
            assertEquals(index, result.trustedVisits)
            assertTrue(attempt.confirmTrusted())
            assertFalse(attempt.confirmTrusted())
        }
    }

    @Test fun eachAttemptReportsItsOwnVerdictWithoutChangingTheProfile() = runBlocking {
        enroll()
        val original = profiles.toMap()
        val active = guard()
        val unusual = sample(active, 800)
        assertEquals(BehaviorVerdict.REJECTED, unusual.finish().verdict)
        assertFalse(unusual.confirmTrusted())
        assertEquals(BehaviorVerdict.RECOGNIZED, sample(active).finish().verdict)
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, sample(guard("other")).finish().verdict)
        assertEquals(original, profiles)
        active.forget()
        assertTrue(profiles.isEmpty())
    }

    @Test fun finishingWithoutExplicitHostConfirmationNeverEnrolls() = runBlocking {
        val guard = guard()
        val first = sample(guard)
        first.finish()
        val second = sample(guard)
        assertFalse(first.confirmTrusted())
        assertEquals(0, second.finish().trustedVisits)
        second.close()
        assertFalse(second.confirmTrusted())
        assertTrue(profiles.isEmpty())
    }

    @Test fun oneSubscriptionTracksFourToSixCellsAndReleasesAll() = runBlocking {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = LinearLayout(activity)
        activity.setContentView(row)
        for (size in 4..6) {
            val cells = Array(size) { EditText(activity).also(row::addView) }
            val channel = CredentialChannel.pin(size)
            val session = guard().begin(channel)
            session.bind(*cells)
            assertTrue(runCatching { guard().begin(channel).bind(*cells) }.isFailure)
            cells.forEachIndexed { i, cell -> now += 160 + i * 10; cell.setText("0") }
            assertEquals(CredentialStatus.LEARNING, session.finish().status)
            assertTrue(session.confirmTrusted())
            cells.forEach { it.text.clear() }
            val next = guard().begin(channel)
            next.bind(*cells)
            now += 160
            cells.last().setText("1")
            assertEquals(CredentialStatus.INVALID_INPUT, next.finish().status)
            next.close()
            row.removeAllViews()
        }
    }

    @Test fun profileQueriesAreReadOnlyAndNeverReplaceActiveCapture() = runBlocking {
        val active = guard()
        val channel = CredentialChannel.PIN_6
        val fresh = active.getProfileStatus(channel)
        assertEquals(CredentialProfileState.EMPTY, fresh.state)
        assertEquals(6, fresh.remainingVisits)
        assertTrue(profiles.isEmpty())
        val first = sample(active)
        assertEquals(0, active.getProfileStatus(channel).trustedVisits)
        first.finish()
        assertTrue(first.confirmTrusted())
        assertEquals(CredentialProfileState.LEARNING, active.getProfileStatus(channel).state)
        repeat(5) {
            val next = sample(active)
            next.finish()
            assertTrue(next.confirmTrusted())
        }
        val ready = active.getProfileStatus(channel)
        assertEquals(CredentialProfileState.READY, ready.state)
        assertEquals(0, ready.remainingVisits)
        assertEquals(0, active.getPinFieldsProfileStatus(6).trustedVisits)
        active.forget()
        assertEquals(CredentialProfileState.UNAVAILABLE, active.getProfileStatus(channel).state)
        assertEquals(CredentialProfileState.EMPTY, guard().getProfileStatus(channel).state)
    }

    @Test fun convenienceBindingsReuseTheSameProfileAndSubscriptions() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val guard = guard()
        for (n in 4..6) {
            val cells = Array(n) { EditText(app) }
            val input = guard.bindPin(*cells)
            cells.forEachIndexed { i, cell -> now += 150 + i * 10; cell.setText("0") }
            assertEquals(CredentialStatus.LEARNING, input.finish().status)
            assertTrue(input.confirmTrusted())
            assertEquals(1, guard.getPinFieldsProfileStatus(n).trustedVisits)
            assertEquals(0, guard.getProfileStatus(CredentialChannel.pin(n)).trustedVisits)
            cells.forEach { it.text.clear() }
            guard.begin(CredentialChannel.pin(n)).bind(*cells).close()
        }
        val editor = EditText(app)
        val input = guard.bindPassword(editor)
        repeat(10) { now += 100 + it * 2; editor.append("x") }
        assertEquals(CredentialStatus.LEARNING, input.finish().status)
        assertTrue(input.confirmTrusted())
        assertEquals(1, guard.getProfileStatus(CredentialChannel.EDITOR).trustedVisits)
        guard.forget()
        assertTrue(profiles.isEmpty())
    }

    @Test fun staleInputAndAnUnreadableProfileAreDistinguishable() = runBlocking {
        val active = guard()
        val input = sample(active)
        ShadowSystemClock.advanceBy(Duration.ofMillis(30_001))
        assertTrue(input.finish().isStale)
        assertFalse(input.confirmTrusted())
        profiles["local:v1:PIN_6"] = "broken"
        val result = sample(active).finish()
        assertFalse(result.isStale)
        assertEquals(CredentialStatus.UNAVAILABLE, result.status)
        val status = active.getProfileStatus(CredentialChannel.PIN_6)
        assertEquals(CredentialProfileState.UNAVAILABLE, status.state)
        assertNull(status.remainingVisits)
        assertEquals("broken", profiles["local:v1:PIN_6"])
    }

    @Test fun frozenUnstableProfileNeedsExplicitReenrollment() = runBlocking {
        val active = guard()
        repeat(6) {
            val s = sample(active, if (it % 2 == 0) 100 else 800)
            s.finish()
            assertTrue(s.confirmTrusted())
        }
        val status = active.getProfileStatus(CredentialChannel.PIN_6)
        assertEquals(CredentialProfileState.UNSTABLE, status.state)
        assertEquals(6, status.trustedVisits)
        assertEquals(0, status.remainingVisits)
    }

    @Test fun pasteAndCorrectionNeverTrain() = runBlocking {
        for (change in listOf(0, 1)) {
            val input = guard().begin(CredentialChannel.EDITOR)
            if (change == 0) input.onEdit(0, 0, 10) else {
                input.onEdit(0, 0, 1)
                input.onEdit(0, 1, 0)
            }
            assertEquals(CredentialStatus.INVALID_INPUT, input.finish().status)
            assertFalse(input.confirmTrusted())
        }
    }

    @Test fun detachedCellClosesTheGroupWithoutReplacingExistingListeners() = runBlocking {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = LinearLayout(host)
        host.setContentView(row)
        val fields = Array(4) { EditText(host).also(row::addView) }
        var notified = 0
        fields.first().setOnClickListener { notified++ }
        val first = guard().begin(CredentialChannel.PIN_4)
        assertTrue(runCatching { first.bind(fields[0], fields[0], fields[2], fields[3]) }.isFailure)
        first.bind(*fields)
        fields.first().performClick()
        row.removeView(fields[1])
        assertEquals(1, notified)
        assertTrue(runCatching { first.finish() }.isFailure)
        row.addView(fields[1], 1)
        guard().begin(CredentialChannel.PIN_4).bind(*fields).close()
    }

    @Test fun corruptProfileReturnsInsufficientEvidenceAndRemainsUnchanged() = runBlocking {
        val key = "local:v1:PIN_6"
        profiles[key] = "1|6|NaN|1"
        val input = sample(guard())
        val result = input.finish()
        assertEquals(CredentialStatus.UNAVAILABLE, result.status)
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, result.verdict)
        assertFalse(input.confirmTrusted())
        assertEquals("1|6|NaN|1", profiles[key])
    }

    @Test fun ownerChangeRevokesThePendingSample() = runBlocking {
        val input = sample(guard())
        input.finish()
        current = false
        assertFalse(input.confirmTrusted())
        current = true
        assertFalse(input.confirmTrusted())
        assertTrue(profiles.isEmpty())
    }

    @Test fun forgettingFencesPendingVisitsForThisOwnerOnly() = runBlocking {
        val other = sample(guard("second"))
        val pending = sample(guard())
        pending.finish()
        other.finish()
        guard().forget()
        assertFalse(pending.confirmTrusted())
        assertTrue(other.confirmTrusted())
        assertEquals(setOf("second:v1:PIN_6"), profiles.keys)
    }

    @Test fun fieldGroupNeverUsesTheKeypadProfile() = runBlocking {
        enroll()
        val session = guard().begin(CredentialChannel.PIN_6)
        val cells = Array(6) { EditText(org.robolectric.RuntimeEnvironment.getApplication()) }
        session.bind(*cells)
        cells.forEachIndexed { i, field -> now += 180 + i * 12; field.setText("0") }
        assertEquals(0, session.finish().trustedVisits)
        session.close()
    }

    @Test fun staleOrEditedEntryCannotBeEnrolled() = runBlocking {
        val active = guard()
        val first = sample(active)
        first.finish()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        assertFalse(first.confirmTrusted())
        val second = sample(active)
        second.finish()
        second.acceptedDelete()
        assertFalse(second.confirmTrusted())
        assertTrue(profiles.isEmpty())
    }

    @Test fun retiredReadCannotAffectTheReplacement() = runBlocking {
        enroll()
        val active = guard()
        val retired = active.begin(CredentialChannel.PIN_4)
        repeat(4) { now += 180 + it * 10; retired.acceptedPress() }
        val (reading, replacement) = synchronized(store) {
            async(start = CoroutineStart.UNDISPATCHED) { retired.finish() } to sample(active)
        }
        assertTrue(reading.await().isStale)
        assertFalse(retired.confirmTrusted())
        assertEquals(BehaviorVerdict.RECOGNIZED, replacement.finish().verdict)
    }

    @Test fun cancelledAssessmentLeavesNoPendingVisit() = runBlocking {
        val input = sample(guard())
        // Hold the same lock as readProfile so cancellation always precedes completion.
        val reading = synchronized(store) {
            launch(start = CoroutineStart.UNDISPATCHED) { input.finish() }.also { it.cancel() }
        }
        reading.join()
        assertTrue(reading.isCancelled)
        assertFalse(input.confirmTrusted())
        assertTrue(profiles.isEmpty())
    }

    @Test fun retirementWhileWaitingForStorageRevokesOnlyThePendingVisit() = runBlocking {
        for (action in listOf("close", "replace", "owner", "forget", "unsubscribe", "cancel")) {
            current = true
            val active = guard(action)
            val input = sample(active)
            assertEquals(CredentialStatus.LEARNING, input.finish().status)
            val saving = synchronized(store) {
                async(start = CoroutineStart.UNDISPATCHED) { input.confirmTrusted() }.also {
                    when (action) {
                        "close" -> active.close()
                        "replace" -> sample(active)
                        "owner" -> current = false
                        "forget" -> launch(start = CoroutineStart.UNDISPATCHED) { active.forget() }
                        "unsubscribe" -> input.close()
                        "cancel" -> it.cancel()
                    }
                }
            }
            if (action == "cancel") saving.join() else assertFalse(action, saving.await())
            assertTrue(action, profiles.isEmpty())
            active.close()
        }
    }

    @Test fun trustedVisitExpiresWhileWaitingForTheStore() = runBlocking {
        val input = sample(guard())
        assertEquals(CredentialStatus.LEARNING, input.finish().status)
        val saving = synchronized(store) {
            async(start = CoroutineStart.UNDISPATCHED) { input.confirmTrusted() }.also {
                ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(1))
            }
        }
        assertFalse(saving.await())
        assertTrue(profiles.isEmpty())
    }

    @Test fun concurrentLearningAttemptsCannotOverwriteEachOther() = runBlocking {
        val a = sample(guard())
        val b = sample(guard())
        a.finish()
        b.finish()
        assertTrue(a.confirmTrusted())
        assertFalse(b.confirmTrusted())
        assertEquals(1, sample(guard()).finish().trustedVisits)
    }

    @Test fun manualNotificationsCannotSupplyEventsForBoundFields() = runBlocking {
        for (count in listOf(1, 4)) {
            val session = guard().begin(if (count == 1) CredentialChannel.EDITOR else CredentialChannel.PIN_4)
            session.bind(*Array(count) { EditText(org.robolectric.RuntimeEnvironment.getApplication()) })
            repeat(if (count == 1) 10 else 4) {
                now += 120 + it * 10
                if (count == 1) session.onEdit(it, 0, 1) else session.acceptedPress()
            }
            assertEquals(CredentialStatus.INVALID_INPUT, session.finish().status)
            session.close()
        }
    }

    @Test fun editingPasswordDoesNotRequireAnEditTextAndCannotSaveRejectedOrFrozenSamples() = runBlocking {
        repeat(7) { index ->
            val attempt = guard().begin(CredentialChannel.EDITOR)
            repeat(10) { now += 115 + it * 4; attempt.onEdit(it, 0, 1) }
            val evidence = attempt.finish()
            assertEquals(index, evidence.trustedVisits)
            if (index == 6) assertEquals(BehaviorVerdict.RECOGNIZED, evidence.verdict)
            assertEquals(index < 6, attempt.confirmTrusted())
        }
        val ambiguous = guard().begin(CredentialChannel.EDITOR)
        repeat(10) { now += 115 + it * 4; ambiguous.onEdit(it, 0, 1) }
        ambiguous.excludeFromMatching()
        assertEquals(CredentialStatus.INVALID_INPUT, ambiguous.finish().status)
    }

    @Test fun allChannelsRejectUniformOrMissingTimingsAndCompareLikeWithLike() {
        for (channel in CredentialChannel.entries) {
            val n = if (channel.digits == 0) 10 else channel.digits
            val holds = LongArray(n) { 65 + it * 3L }
            val downs = LongArray(n) { it * 100L + it * it }
            assertNull(CredentialRhythm.features(channel, LongArray(n) { it * 150L }, holds, n))
            assertNull(CredentialRhythm.features(channel, downs, holds, n + 1))
            val sample = requireNotNull(CredentialRhythm.features(channel, downs, holds, n))
            var model = CredentialRhythm.decode(channel, null)
            repeat(6) { model = model.add(sample) }
            assertEquals(CredentialStatus.FAMILIAR, CredentialRhythm.decode(channel, model.encode()).assess(sample))
            val slower = requireNotNull(CredentialRhythm.features(channel, LongArray(n) { downs[it] * 4 }, holds, n))
            assertEquals(CredentialStatus.UNUSUAL, model.assess(slower))
        }
    }
}
