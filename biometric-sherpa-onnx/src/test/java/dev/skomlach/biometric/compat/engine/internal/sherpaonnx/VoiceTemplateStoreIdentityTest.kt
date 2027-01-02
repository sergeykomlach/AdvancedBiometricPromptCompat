package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import android.content.SharedPreferences
import dev.skomlach.biometric.compat.custom.VoicePhrasePolicy
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VoiceTemplateStoreIdentityTest {
    @Test fun onlyExactStorageIdsCanMergeOrDeleteProfiles() {
        val writer = VoiceTemplateStore({ memoryPreferences() }, Engine())
        val names = listOf("a b", "a:b", "підпис", "a".repeat(80) + "x", "a".repeat(80) + "y")
        val ids = names.map { writer.save(it, null, embedding(1f, 0f)) }
        assertEquals(names.size, ids.distinct().size)
        writer.save("a_b", null, embedding(1f, 0f))
        (names + listOf("", " ")).forEach { name ->
            writer.remove(name)
            assertThrows(IllegalArgumentException::class.java) { writer.removeExact(name) }
        }
        assertEquals((ids + "a_b").toSet(), writer.templateNames().toSet())
        writer.removeExact(ids.first())
        assertEquals((ids.drop(1) + "a_b").toSet(), writer.templateNames().toSet())
        writer.removeAll()
        assertTrue(writer.templateNames().isEmpty())
    }

    @Test fun retainsTheProviderStorageNamespace() {
        assertEquals("sherpa_onnx_voice_templates", VOICE_TEMPLATE_STORAGE_NAME)
    }

    @Test fun mixedProfileCannotMatchTheLegacyRecordingInPlaceOfTheRequestedPhrase() {
        val preferences = memoryPreferences()
        val writer = VoiceTemplateStore({ preferences }, Engine())
        val legacy = embedding(1f, 0f)
        writer.save("user", null, legacy)
        writer.saveAll("user", "blue river", List(4) { embedding(0f, 1f) })
        val restored = VoiceTemplateStore({ preferences }, null).loadTemplates("voice-consensus-v2:model-a")
        assertEquals(6, restored.size)
        fun candidates(phrase: String?) = VoicePhrasePolicy.matching(restored, phrase, VoiceTemplate::phrase)
        assertTrue(candidates(null).isEmpty())
        assertTrue(candidates("red river").isEmpty())
        val exact = candidates("  blue river  ")
        assertEquals(5, exact.size)
        assertTrue(exact.all { it.phrase == "blue river" })
        assertEquals(0.5f, matchVoiceTemplates(exact, legacy, emptyList(), 3), 0f)
    }

    @Test fun gmmFrameDimensionIsBoundedBeforeReplacingTheProfile() {
        val preferences = memoryPreferences()
        val writer = VoiceTemplateStore({ preferences }, Engine())
        fun frames(width: Int) = List(24) { index -> FloatArray(width) { index / 100f } }
        val sample = embedding(1f, 0f)
        writer.saveAll("user", "valid", listOf(sample), listOf(frames(128)))
        val old = preferences.all
        assertThrows(IllegalArgumentException::class.java) {
            writer.saveAll("user", "valid", listOf(sample), listOf(frames(129)))
        }
        assertEquals(old, preferences.all)
        val loaded = VoiceTemplateStore({ preferences }, null).loadTemplates()
        assertEquals(128, loaded.single().gmmModel!!.means.single().size)
        assertEquals(VoiceMatchMethod.GMM, matchVoiceTemplatesDetailed(loaded, sample, frames(128), 3).method)
        assertEquals(0f, matchVoiceTemplates(loaded, sample, frames(129), 3), 0f)
        assertEquals(0f, matchVoiceTemplates(loaded, sample, emptyList(), 3), 0f)
    }

    @Test fun malformedGmmCannotLeaveItsSiblingEmbeddingsEligibleForCosine() {
        val preferences = memoryPreferences()
        val reader = VoiceTemplateStore({ preferences }, null)
        fun encode(raw: String) = java.util.Base64.getEncoder().encodeToString(raw.toByteArray())
        val record = encode("blue river") + "|1,0,0,0,0,0,0,0"
        val unsupported = List(129) { "1" }.joinToString(",")
        for (model in listOf("1;$unsupported;$unsupported;0;1", "1;1,bad;1;0;1")) {
            val raw = "v2|" + encode("$record|") + "~" + encode("$record|" + encode(model))
            preferences.edit().putString("template_user", raw).commit()
            assertTrue(reader.loadTemplates().isEmpty())
            assertEquals(raw, preferences.getString("template_user", null))
        }
        preferences.edit().putString("template_user", "v1|" + encode("|1,0,0,0,0,0,0,0")).commit()
        val legacy = reader.loadTemplates()
        assertEquals(1, legacy.size)
        assertNull(legacy.single().gmmModel)
        assertEquals(legacy, VoicePhrasePolicy.matching(legacy, null, VoiceTemplate::phrase))
    }

    @Test fun roundTripRetainsFiveTemplatesPerPhraseAndOtherPhrases() {
        val preferences = memoryPreferences()
        val writer = VoiceTemplateStore({ preferences }, Engine())
        writer.save("user", "first", embedding(1f, 0f))
        writer.saveAll("user", "second", List(4) { embedding(0f, 1f) })
        val reader = VoiceTemplateStore({ preferences }, null)
        val restored = reader.loadTemplates("voice-consensus-v2:model-a")
        assertEquals(mapOf("first" to 1, "second" to 5), restored.groupingBy { it.phrase }.eachCount())
        writer.save("user", "second", embedding(0f, 1f))
        assertEquals(6, reader.loadTemplates().size)
    }

    @Test fun publicPhraseLabelsMatchThePromptBoundary() {
        val preferences = memoryPreferences()
        val writer = VoiceTemplateStore({ preferences }, Engine())
        val label = "x".repeat(256)
        assertEquals(label, VoicePhrasePolicy.requestLabel("  $label  "))
        assertThrows(IllegalArgumentException::class.java) { VoicePhrasePolicy.requestLabel(label + "x") }
        writer.save("user", "  $label  ", embedding(1f, 0f))
        assertThrows(IllegalArgumentException::class.java) {
            writer.save("user", label + "x", embedding(0f, 1f))
        }
        assertEquals(label, writer.loadTemplates().single().phrase)
        assertTrue(VoicePhrasePolicy.matching(writer.loadTemplates(), label + "x", VoiceTemplate::phrase).isEmpty())
    }

    @Test fun oversizedWriteDoesNotReplaceAnExistingReadableProfile() {
        val preferences = memoryPreferences()
        val writer = VoiceTemplateStore({ preferences }, Engine())
        val recordings = List(4) { FloatArray(1024) { 1f } }
        // Each batch plus centroid takes about 75 KiB after serialization.
        repeat(3) { writer.saveAll("user", "phrase-$it", recordings) }
        val before = preferences.all
        assertThrows(IllegalArgumentException::class.java) {
            writer.saveAll("user", "too much", recordings)
        }
        assertEquals(before, preferences.all)
        assertEquals(15, VoiceTemplateStore({ preferences }, null).loadTemplates().size)
    }

    @Test fun publicEnrollmentStartedBeforeRemovalCannotRestoreProfile() {
        val preferences = memoryPreferences()
        val maintenance = VoiceTemplateStore({ preferences }, null)
        val engine = Engine().apply { onAvailability = { maintenance.remove(null) } }
        val activeStore = VoiceTemplateStore({ preferences }, engine)
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            activeStore.save("user", null, embedding(1f, 0f))
        }
        assertTrue(activeStore.templateNames().isEmpty())
    }


    @Test fun otherStoreRemovalRevokesQueuedSuccessAndLateEnrollmentCommit() {
        val preferences = memoryPreferences()
        val engine = Engine()
        val activeStore = VoiceTemplateStore({ preferences }, engine)
        val maintenanceStore = VoiceTemplateStore({ preferences }, null)
        activeStore.save("user", null, embedding(1f, 0f))
        val session = activeStore.newWorkSession()
        val queue = java.util.ArrayDeque<() -> Unit>()
        val events = mutableListOf<String>()
        val delivery = dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback(
            session, object : dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.AuthenticationResult?) {
                    events += "success"
                }
                override fun onAuthenticationCancelled() { events += "cancel" }
            }
        ) { queue.addLast(it) }
        delivery.onAuthenticationSucceeded(null)

        maintenanceStore.remove("user")

        val commit = session.runIfActive {
            activeStore.saveTrained("user", listOf(VoiceTemplate("user", null, embedding(1f, 0f))),
                "voice-consensus-v2:model-a")
        }
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertNull("Removed enrollment must not be resurrected by another instance", commit)
        assertEquals(listOf("cancel"), events)
        assertTrue(activeStore.templateNames().isEmpty())
        assertFalse(session.isActive)
    }

    @Test fun removalBeforeCallbackBindingStillDeliversCancellation() {
        val preferences = memoryPreferences()
        val activeStore = VoiceTemplateStore({ preferences }, Engine())
        val session = activeStore.newWorkSession()
        VoiceTemplateStore({ preferences }, null).remove(null)
        val events = mutableListOf<String>()
        val delivery = dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback(
            session, object : dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.AuthenticationCallback() {
                override fun onAuthenticationCancelled() { events += "cancel" }
                override fun onAuthenticationSucceeded(result: dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.AuthenticationResult?) {
                    events += "success"
                }
            }
        ) { it() }
        delivery.onAuthenticationSucceeded(null)
        assertEquals(listOf("cancel"), events)
        val replacement = activeStore.newWorkSession()
        assertTrue(replacement.isActive)
        replacement.cancel()
    }
    @Test fun concurrentReenrollmentCannotLabelOldPayloadWithNewIdentity() {
        val payloadRead = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val writing = CountDownLatch(1)
        var intercept = false
        val preferences = memoryPreferences { key ->
            if (intercept && Thread.currentThread().name == "template-reader" && key == "template_user") {
                payloadRead.countDown()
                check(releaseRead.await(5, TimeUnit.SECONDS))
            }
        }
        val oldEngine = Engine()
        val newEngine = Engine().apply { identity = "model-b" }
        val readerStore = VoiceTemplateStore({ preferences }, oldEngine)
        val writerStore = VoiceTemplateStore({ preferences }, newEngine)
        readerStore.save("user", null, embedding(1f, 0f))
        intercept = true
        var loaded: List<VoiceTemplate>? = null
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val reader = Thread({
            try { loaded = readerStore.loadTemplates("voice-consensus-v2:model-b") }
            catch (error: Throwable) { errors.add(error) }
        }, "template-reader")
        val writer = Thread({
            writing.countDown()
            try { writerStore.save("user", null, embedding(0f, 1f)) }
            catch (error: Throwable) { errors.add(error) }
        }, "template-writer")
        reader.start()
        try {
            assertTrue(payloadRead.await(5, TimeUnit.SECONDS))
            writer.start()
            assertTrue(writing.await(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (writer.isAlive && writer.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertTrue(!writer.isAlive || writer.state == Thread.State.BLOCKED)
        } finally {
            releaseRead.countDown()
            reader.join(5_000)
            if (writer.state != Thread.State.NEW) writer.join(5_000)
        }
        assertFalse(reader.isAlive)
        assertFalse(writer.isAlive)
        assertTrue(errors.toString(), errors.isEmpty())
        assertEquals(emptyList<VoiceTemplate>(), loaded)
        assertEquals(2, readerStore.templateNames().size)
        assertArrayEquals(embedding(0f, 1f),
            readerStore.loadTemplates("voice-consensus-v2:model-b").single().embedding, 0.0001f)
    }

    @Test fun boundPublicSaveProducesAnAuthenticatableProfileAndPreservesItOnUnboundWrite() {
        val preferences = memoryPreferences()
        val engine = Engine()
        val bound = VoiceTemplateStore({ preferences }, engine)
        assertEquals("user", bound.save("user", null, embedding(1f, 0f)))
        assertEquals(VoiceEnrollmentStatus.READY, bound.enrollmentStatus("voice-consensus-v2:model-a"))
        assertEquals(1, bound.loadTemplates("voice-consensus-v2:model-a").size)
        val before = preferences.all
        val unbound = VoiceTemplateStore({ preferences }, null)
        assertThrows(IllegalStateException::class.java) {
            unbound.saveAll("user", null, listOf(embedding(0f, 1f)))
        }
        assertEquals(before, preferences.all)
    }

    @Test fun absentOrUnpreparedIdentityFailsBeforeAnyStorageWrite() {
        val preferences = memoryPreferences()
        val engine = Engine()
        val store = VoiceTemplateStore({ preferences }, engine)
        engine.identity = null
        assertThrows(IllegalStateException::class.java) {
            store.save(null, null, embedding(1f, 0f))
        }
        engine.identity = "model-a"
        engine.available = false
        assertThrows(IllegalStateException::class.java) {
            store.save(null, null, embedding(1f, 0f))
        }
        assertTrue(preferences.all.isEmpty())
    }

    @Test fun modelChangeRequiresReenrollmentWithoutDeletingOldProfiles() {
        val preferences = memoryPreferences()
        val engine = Engine()
        val store = VoiceTemplateStore({ preferences }, engine)
        store.save("old", null, embedding(1f, 0f))
        engine.identity = "model-b"
        assertEquals(VoiceEnrollmentStatus.REENROLLMENT_REQUIRED,
            store.enrollmentStatus("voice-consensus-v2:model-b"))
        store.save("new", null, embedding(0f, 1f))
        assertEquals(listOf("new", "old"), store.templateNames().toList())
        assertEquals(listOf("new"), store.templateNames("voice-consensus-v2:model-b").toList())
    }

    private fun embedding(first: Float, second: Float) =
        floatArrayOf(first, second, 0f, 0f, 0f, 0f, 0f, 0f)

    private class Engine : VoiceEngine, VoiceTemplateIdentityProvider {
        var onAvailability: () -> Unit = {}
        var identity: String? = "model-a"
        var available = true
        override val templateIdentity get() = identity
        override fun isAvailable(): Boolean { onAvailability(); return available }
        override fun extractEmbedding(sample: VoiceSample): VoiceEmbeddingResult? = null
    }

    // Only the Android persistence boundary is fake: production training, serialization,
    // identity filtering and public store entry points are exercised unchanged.
    private fun memoryPreferences(afterStringRead: (String) -> Unit = {}): SharedPreferences {
        val values = linkedMapOf<String, Any>()
        return Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getAll" -> values.toMap()
                "getString" -> {
                    val value = values[args!![0]] ?: args[1]
                    afterStringRead(args[0] as String)
                    value
                }
                "contains" -> values.containsKey(args!![0])
                "edit" -> {
                    val writes = linkedMapOf<String, Any?>()
                    Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(SharedPreferences.Editor::class.java)) { editor, editMethod, editArgs ->
                        when (editMethod.name) {
                            "putString" -> { writes[editArgs!![0] as String] = editArgs[1]; editor }
                            "remove" -> { writes[editArgs!![0] as String] = null; editor }
                            "commit" -> {
                                writes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                                true
                            }
                            else -> error("Unexpected editor call: ${editMethod.name}")
                        }
                    }
                }
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
    }
}
