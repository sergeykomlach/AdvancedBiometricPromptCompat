package dev.skomlach.biometric.compat.engine.internal.behavior

import android.content.Context
import android.content.SharedPreferences
import dev.skomlach.common.storage.EncryptedSharedPreferences
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class BehaviorProtectedStoreTest {
    private val identity = UUID.randomUUID().toString()
    private val backing = RuntimeEnvironment.getApplication().getSharedPreferences(identity, Context.MODE_PRIVATE)
    private val prefs: SharedPreferences by lazy {
        val config = { SharedPreferenceProvider.EncryptionConfig(ByteArray(32) { (it + 1).toByte() }, ByteArray(128) { (it + 2).toByte() }) }
        val fenceType = Class.forName("dev.skomlach.common.storage.PreferenceMigrationFence")
        var fenceState: String? = null
        val fence = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(fenceType)) { _, method, args ->
            when (method.name) {
                "state" -> fenceState
                "begin" -> { fenceState = args!![0] as String; null }
                "complete" -> { fenceState = "committed"; null }
                else -> null
            }
        }
        EncryptedSharedPreferences::class.java.getDeclaredConstructor(
            SharedPreferences::class.java, String::class.java, fenceType, List::class.java, Function0::class.java
        ).newInstance(backing, identity, fence,
            emptyList<() -> SharedPreferenceProvider.EncryptionConfig?>(), config)
    }

    @Test fun exactAccountRemovalIsIndependentOfCorruptNeighbors() {
        val store = BehaviorTemplateStore { prefs }
        val samples = (0..2).map { n ->
            BehaviorSample(BehaviorMode.TYPING, "abcde", listOf(0L, 150L, 320L, 480L, 690L),
                listOf(65L, 220L, 390L, 565L, 775L).map { it + n }, emptyList())
        }
        val broken = store.saveForAccount("bob", samples)
        val encryptedKey = backing.all.keys.single { it.startsWith("e3_") }
        val healthy = store.saveForAccount("alice", samples)
        val original = checkNotNull(prefs.getString("template_$healthy", null))
        assertTrue(backing.edit().putString(encryptedKey, "not-valid-ciphertext").commit())

        assertThrows(ProtectedStorageUnavailableException::class.java) { store.removeForAccount("bob", broken) }
        assertThrows(ProtectedStorageUnavailableException::class.java) { store.removeForAccount("alice") }
        store.removeForAccount("bob", healthy)
        assertEquals(original, prefs.getString("template_$healthy", null))
        store.removeForAccount("alice", healthy)
        assertFalse(prefs.contains("template_$healthy"))
        store.removeForAccount("alice", healthy)
        assertTrue(prefs.contains("template_$broken"))
        assertEquals("not-valid-ciphertext", backing.getString(encryptedKey, null))
    }

    @Test fun removalEnumeratesNamesWithoutDecryptingCorruptTemplateValues() {
        assertTrue(prefs.edit().putString("template_broken", "will-be-corrupted").commit())
        val encryptedKey = backing.all.keys.single { it.startsWith("e3_") }
        assertTrue(prefs.edit().putString("other", "kept").commit())
        assertTrue(backing.edit().putString(encryptedKey, "not-valid-ciphertext").commit())
        assertThrows(ProtectedStorageUnavailableException::class.java) {
            prefs.getString("template_broken", null)
        }
        assertTrue(prefs.contains("template_broken"))
        BehaviorTemplateStore { prefs }.remove(null)
        assertFalse(prefs.contains("template_broken"))
        assertEquals("kept", prefs.getString("other", null))
    }
}
