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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class BehaviorProtectedStoreTest {
    @Test fun removalEnumeratesNamesWithoutDecryptingCorruptTemplateValues() {
        val backing = RuntimeEnvironment.getApplication().getSharedPreferences("encrypted-corrupt", Context.MODE_PRIVATE)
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
        val prefs = EncryptedSharedPreferences::class.java.getDeclaredConstructor(
            SharedPreferences::class.java, String::class.java, fenceType, List::class.java, Function0::class.java
        ).newInstance(backing, "behavior-corrupt-value", fence,
            emptyList<() -> SharedPreferenceProvider.EncryptionConfig?>(), config)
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
