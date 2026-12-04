package dev.skomlach.biometric.compat.engine

import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.PreparationCallback
import dev.skomlach.biometric.compat.isAuthFlowActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftwarePreparationSequenceTest {
    @Test
    fun deferredUsbPermissionLetsVoicePrepareWithoutDiscardingTheFingerprintRoute() {
        val run = Harness()
        val deferred = mutableListOf<String>()
        run.start(listOf("fingerprint", "voice"), onUserActionDeferred = { deferred += it })
        val fingerprint = run.callbacks.getValue("fingerprint")

        assertFalse(fingerprint.onAwaitingUserAction(30_000L) { error("USB dialog must not start during native UI") })
        fingerprint.onPreparationError(skippable, null)
        fingerprint.onPreparationCanceled()
        run.callbacks.getValue("voice").onPrepared()

        assertEquals(listOf("fingerprint"), deferred)
        assertEquals(listOf("fingerprint", "voice"), run.started)
        assertEquals(listOf("ready"), run.events)

        val retry = Harness()
        retry.start(deferred)
        val resumed = retry.callbacks.getValue("fingerprint")
        assertTrue(resumed.onAwaitingUserAction(30_000L) {})
        resumed.onPrepared()
        assertEquals(listOf("fingerprint"), retry.started)
        assertEquals(listOf("ready"), retry.events)
    }

    @Test
    fun `inactive flow starts no provider and delivers no completion`() {
        val run = Harness()
        run.active = false
        run.start()
        assertEquals(emptyList<String>(), run.started)
        assertEquals(emptyList<String>(), run.events)
    }

    @Test
    fun `late success after cancel cannot start the next provider`() {
        val run = Harness()
        run.start()
        run.active = false
        run.callbacks.getValue("voice").onPrepared()
        assertEquals(listOf("voice"), run.started)
        assertEquals(emptyList<String>(), run.events)
    }

    @Test
    fun `late error after cancel cannot select fallback or report failure`() {
        for (error in listOf(skippable, terminal)) {
            val run = Harness()
            run.start()
            run.active = false
            run.callbacks.getValue("voice").onPreparationError(error, "failure")
            assertEquals(listOf("voice"), run.started)
            assertEquals(emptyList<String>(), run.events)
        }
    }

    @Test
    fun `late cancellation after cancel is ignored`() {
        val run = Harness()
        run.start()
        run.active = false
        run.callbacks.getValue("voice").onPreparationCanceled()
        assertEquals(emptyList<String>(), run.events)
    }

    @Test
    fun `replacement flow remains usable after stale completion`() {
        var generation = 7L
        val old = Harness {
            isAuthFlowActive(7L, generation, inProgress = true, canceled = false)
        }
        old.start()
        generation = 8L
        val replacement = Harness {
            isAuthFlowActive(8L, generation, inProgress = true, canceled = false)
        }
        replacement.start()
        old.callbacks.getValue("voice").onPrepared()
        replacement.callbacks.getValue("voice").onPrepared()
        replacement.callbacks.getValue("fingerprint").onPrepared()
        assertEquals(listOf("voice"), old.started)
        assertEquals(emptyList<String>(), old.events)
        assertEquals(listOf("voice", "fingerprint"), replacement.started)
        assertEquals(listOf("ready"), replacement.events)
    }

    @Test
    fun `cancel inside skip callback prevents fallback lookup`() {
        val run = Harness()
        run.onSkip = { run.active = false }
        run.start()
        run.callbacks.getValue("voice").onPreparationError(skippable, null)
        assertEquals(listOf("voice"), run.started)
        assertEquals(listOf("skip:voice"), run.events)
    }

    @Test
    fun `fallback retains position and completes remaining providers`() {
        val run = Harness()
        run.start()
        run.callbacks.getValue("voice").onPreparationError(skippable, null)
        run.callbacks.getValue("fallback").onPrepared()
        run.callbacks.getValue("fingerprint").onPrepared()
        assertEquals(listOf("voice", "fallback", "fingerprint"), run.started)
        assertEquals(listOf("skip:voice", "fallback:voice", "ready"), run.events)
    }

    @Test
    fun `duplicate and contradictory callbacks cannot advance an attempt twice`() {
        val run = Harness()
        run.start()
        val voice = run.callbacks.getValue("voice")
        voice.onPrepared()
        voice.onPrepared()
        voice.onPreparationError(skippable, null)
        voice.onPreparationCanceled()
        val fingerprint = run.callbacks.getValue("fingerprint")
        fingerprint.onPrepared()
        fingerprint.onPrepared()
        assertEquals(listOf("voice", "fingerprint"), run.started)
        assertEquals(listOf("ready"), run.events)
    }

    @Test
    fun `terminal error and cancellation never advance to next provider`() {
        for (cancel in listOf(false, true)) {
            val run = Harness()
            run.start()
            val voice = run.callbacks.getValue("voice")
            if (cancel) voice.onPreparationCanceled()
            else voice.onPreparationError(terminal, "failure")
            voice.onPrepared()
            assertEquals(listOf("voice"), run.started)
            assertEquals(listOf(if (cancel) "canceled" else "error:$terminal:failure"), run.events)
        }
    }

    @Test
    fun `empty sequence completes an active flow`() {
        val run = Harness()
        run.start(emptyList())
        assertEquals(listOf("ready"), run.events)
    }

    @Test
    fun `preflight runs on worker and provider runs on main including fallback`() {
        val workers = ArrayDeque<Runnable>()
        val main = ArrayDeque<Runnable>()
        val checked = mutableListOf<String>()
        val started = mutableListOf<String>()
        val events = mutableListOf<String>()
        prepareSoftwareSequence(
            modules = listOf("failed"),
            prepare = { module, callback ->
                started += module
                if (module == "failed") error("provider unavailable")
                callback.onPrepared()
            },
            onModuleSkipped = { events += "skip:$it" },
            callback = object : PreparationCallback() {
                override fun onPrepared() { events += "ready" }
            },
            isActive = { true },
            dispatchContinuation = main::addLast,
            dispatchPrepare = main::addLast,
            dispatchPreflight = workers::addLast,
            shouldPrepare = { checked.add(it); true },
            fallbackFor = { "fallback" }
        )

        assertTrue(started.isEmpty())
        workers.removeFirst().run()
        assertEquals(listOf("failed"), checked)
        assertTrue(started.isEmpty())
        main.removeFirst().run()
        assertEquals(listOf("failed"), started)
        assertTrue(events.isEmpty())
        main.removeFirst().run()
        main.removeFirst().run()
        assertEquals(listOf("skip:failed"), events)
        workers.removeFirst().run()
        assertEquals(listOf("failed", "fallback"), checked)
        assertEquals(listOf("failed"), started)
        main.removeFirst().run()
        assertEquals(listOf("failed", "fallback"), started)
        main.removeFirst().run()
        assertEquals(listOf("skip:failed", "ready"), events)
    }

    @Test
    fun `deadline settles sequence once and ignores late provider result`() {
        val main = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        val started = mutableListOf<String>()
        val callbacks = mutableMapOf<String, PreparationCallback>()
        val deadline = Deadline()
        val completion = owner(deadline, events)
        completion.start()
        prepareSoftwareSequence(
            modules = listOf("voice", "face"),
            prepare = { module, callback -> started += module; callbacks[module] = callback },
            onModuleSkipped = {}, callback = completion, isActive = completion::isActive,
            dispatchContinuation = main::addLast, fallbackFor = { null }
        )

        callbacks.getValue("voice").onPrepared()
        val queued = checkNotNull(deadline.task)
        queued.run()
        main.removeFirst().run()
        queued.run()
        assertEquals(listOf("voice"), started)
        assertEquals(listOf("error:${AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_TIMEOUT}"), events)
    }

    @Test
    fun `USB permission can finish after the original prep deadline`() {
        val events = mutableListOf<String>()
        val callbacks = mutableListOf<PreparationCallback>()
        val deadline = Deadline()
        val completion = owner(deadline, events)
        completion.start()
        val originalDeadline = checkNotNull(deadline.task)
        prepareSoftwareSequence(
            modules = listOf("fingerprint", "voice"),
            prepare = { _, callback -> callbacks.add(callback) },
            onModuleSkipped = {}, callback = completion, isActive = completion::isActive,
            onProviderFinished = completion::onProviderFinished, fallbackFor = { null }
        )

        val fingerprint = callbacks.single()
        val cancel = Runnable { events += "release-usb" }
        assertTrue(fingerprint.onAwaitingUserAction(30_000L, cancel))
        assertFalse(fingerprint.onAwaitingUserAction(30_000L, cancel))
        assertEquals(35_000L, deadline.delay)
        originalDeadline.run()
        assertTrue(completion.isActive())
        assertTrue(events.isEmpty())

        fingerprint.onPrepared()
        assertFalse(fingerprint.onAwaitingUserAction(30_000L, cancel))
        assertEquals(5_000L, deadline.delay)
        callbacks.last().onPrepared()
        assertEquals(listOf("release-usb", "ready"), events)
    }

    @Test
    fun `cancel releases only the outstanding permission request and suppresses late results`() {
        val events = mutableListOf<String>()
        val deadline = Deadline()
        val completion = owner(deadline, events)
        completion.start()
        assertTrue(completion.onAwaitingUserAction(30_000L) { events += "release-usb" })
        val queued = checkNotNull(deadline.task)

        completion.cancel()
        completion.onPrepared()
        completion.cancel()
        queued.run()

        assertFalse(completion.isActive())
        assertEquals(listOf("release-usb"), events)
    }

    @Test
    fun `a stalled permission wait expires and releases the request once`() {
        val events = mutableListOf<String>()
        val deadline = Deadline()
        val completion = owner(deadline, events)
        completion.start()
        assertTrue(completion.onAwaitingUserAction(30_000L) { events += "release-usb" })
        checkNotNull(deadline.task).run()
        completion.onPrepared()

        assertEquals(listOf("release-usb", "error:${AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_TIMEOUT}"), events)
    }

    @Test
    fun `deferred preparation cannot request user interaction`() {
        val events = mutableListOf<String>()
        val deadline = Deadline()
        val completion = owner(deadline, events, allowUserInteraction = false)
        completion.start()
        assertFalse(completion.onAwaitingUserAction(30_000L) { events += "must not start USB" })
        assertEquals(5_000L, deadline.delay)
        completion.onPrepared()
        assertEquals(listOf("ready"), events)
    }

    private fun owner(
        deadline: Deadline,
        events: MutableList<String>,
        allowUserInteraction: Boolean = true
    ) = OwnedSoftwarePreparation(object : PreparationCallback() {
        override fun onPrepared() { events += "ready" }
        override fun onPreparationError(errMsgId: Int, errString: CharSequence?) { events += "error:$errMsgId" }
    }, { true }, 5_000L, allowUserInteraction, deadline::post, deadline::remove)

    private class Deadline {
        var task: Runnable? = null
        var delay = 0L

        fun post(task: Runnable, delay: Long) {
            assertTrue(this.task == null)
            this.task = task
            this.delay = delay
        }

        fun remove(task: Runnable) {
            if (this.task === task) this.task = null
        }
    }

    private class Harness(private val ownsFlow: () -> Boolean = { true }) {
        var active = true
        var onSkip: () -> Unit = {}
        val started = mutableListOf<String>()
        val events = mutableListOf<String>()
        val callbacks = mutableMapOf<String, PreparationCallback>()

        fun start(
            modules: List<String> = listOf("voice", "fingerprint"),
            onUserActionDeferred: ((String) -> Unit)? = null
        ) {
            prepareSoftwareSequence(
                modules = modules,
                prepare = { module, callback ->
                    started += module
                    callbacks[module] = callback
                },
                onModuleSkipped = { module -> events += "skip:$module"; onSkip() },
                callback = object : PreparationCallback() {
                    override fun onPrepared() { events += "ready" }
                    override fun onPreparationError(errMsgId: Int, errString: CharSequence?) {
                        events += "error:$errMsgId:$errString"
                    }
                    override fun onPreparationCanceled() { events += "canceled" }
                },
                isActive = { active && ownsFlow() },
                onUserActionDeferred = onUserActionDeferred,
                fallbackFor = { module -> events += "fallback:$module"; "fallback" }
            )
        }
    }

    companion object {
        private const val skippable = AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE
        private const val terminal = AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS
    }
}
