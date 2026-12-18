package dev.skomlach.common.storage

import android.content.SharedPreferences
import android.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class LegacyPreferenceCompatibilityTest {
    // Synthetic Android ID and bio_hash. The released rc-23 name writer and 1.1.0 value
    // writer produced these records independently of the implementation under test.
    private val old = SharedPreferenceProvider.EncryptionConfig(
        "a12345b6789cdef0".reversed().toByteArray(), ByteArray(128) { (127 - it).toByte() }
    )
    private val fn1 = "e_Yzk4NzZiNTQzMjFhNDZV6p_zxXo-na81xUkl4Nk2MZDhWYoPnnDs9w"
    private val fn2 = "e2_Wto0XMP_0xZkThvhe13exavbG8sP_LOMGpyfN12_pyqjvFu8tcWERA"
    private val value = "QEmpPqqPkpRsr8GFmX7lLA==:CKqf2TNVf/o19Ox4C4Sqy+o4iAUoNR4gSXGDsPM44ro=:" +
        "JYtErYEMbcKlgLC0oIf2KqH/jH22vAPWZeiPzqQKdxc="

    private fun ProtectedPreferenceFixture.reader(backing: SharedPreferences = raw) =
        EncryptedSharedPreferences(backing, id, fence, listOf({ old }), { config })

    @Test fun credentialFileMigratesOnFirstEditAndOnlyAfterADurableCommit() {
        val f = ProtectedPreferenceFixture()
        val ce = ProtectedPreferenceFixture()
        ce.raw.edit().putString(fn1, value).commit()
        val reader = f.reader().withCredentialSource { ce.raw to ce.fence }
        assertEquals(setOf("ключ😀"), reader.keySet())
        assertTrue(f.raw.all.isEmpty())
        assertEquals(value, ce.raw.getString(fn1, null))
        assertTrue(reader.edit().putInt("new", 42).commit())
        assertTrue(ce.raw.all.isEmpty())
        assertEquals(PreferenceMigrationFence.COMMITTED, f.fence.value)
        f.simulateProcessRestart()
        val reopened = f.open().withCredentialSource { error("Unexpected credential lookup") }
        assertEquals(mapOf("ключ😀" to "дані 🐝", "new" to 42), reopened.all)
        f.raw.edit().clear().commit()
        f.simulateProcessRestart()
        assertThrows(ProtectedStorageUnavailableException::class.java) {
            f.reader().withCredentialSource { error("Downgrade") }.all
        }
    }

    @Test fun firstClearRetiresAuthenticatedCredentialSourceAndKeepsOnlyNewWrites() {
        val f = ProtectedPreferenceFixture()
        val ce = ProtectedPreferenceFixture()
        ce.raw.edit().putString(fn1, value).commit()
        val prefs = f.reader().withCredentialSource { ce.raw to ce.fence }
        assertTrue(prefs.edit().clear().putString("new", "keep").commit())
        assertTrue(ce.raw.all.isEmpty())
        assertEquals(PreferenceMigrationFence.COMMITTED, f.fence.value)
        f.simulateProcessRestart()
        assertEquals(mapOf("new" to "keep"), f.open().all)
    }

    @Test fun firstClearPreservesCredentialSourceOnTargetFailureAndRetriesOnlyTheSameSnapshot() {
        val f = ProtectedPreferenceFixture()
        val ce = ProtectedPreferenceFixture()
        ce.raw.edit().putString(fn1, value).commit()
        val failed = object : SharedPreferences by f.raw {
            override fun edit() = object : SharedPreferences.Editor by f.raw.edit() {
                override fun commit() = false
            }
        }
        assertThrows(ProtectedStorageUnavailableException::class.java) {
            f.reader(failed).withCredentialSource { ce.raw to ce.fence }.edit().clear().commit()
        }
        assertEquals(value, ce.raw.getString(fn1, null))
        assertTrue(f.raw.all.isEmpty())
        f.simulateProcessRestart()
        val prefs = f.reader().withCredentialSource { ce.raw to ce.fence }
        ce.raw.edit().putString("", value).commit()
        assertThrows(ProtectedStorageUnavailableException::class.java) { prefs.edit().clear().commit() }
        assertEquals(2, ce.raw.all.size)
        ce.raw.edit().remove("").commit()
        assertTrue(prefs.edit().clear().commit())
        assertTrue(ce.raw.all.isEmpty())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun damagedOrAlreadyMigratedCredentialSourceCannotBeImportedOrCleared() {
        for (committed in listOf(false, true)) {
            val f = ProtectedPreferenceFixture()
            val ce = ProtectedPreferenceFixture()
            ce.raw.edit().putString(fn1, if (committed) value else "bad").commit()
            if (committed) ce.fence.value = PreferenceMigrationFence.COMMITTED
            val before = ce.raw.all.toMap()
            val prefs = f.reader().withCredentialSource { ce.raw to ce.fence }
            assertThrows(ProtectedStorageUnavailableException::class.java) { prefs.all }
            assertThrows(ProtectedStorageUnavailableException::class.java) {
                prefs.edit().remove("ключ😀").commit()
            }
            assertThrows(ProtectedStorageUnavailableException::class.java) { prefs.edit().clear().commit() }
            assertEquals(before, ce.raw.all)
            assertTrue(f.raw.all.isEmpty())
            assertNull(f.fence.value)
        }
    }

    @Test fun unrelatedCredentialPreferencesRemainUntouched() {
        val f = ProtectedPreferenceFixture()
        val ce = ProtectedPreferenceFixture()
        ce.raw.edit().putString("theme", "dark").putString("e_mail", "test").commit()
        val prefs = f.reader().withCredentialSource { ce.raw to ce.fence }
        assertTrue(prefs.keySet().isEmpty())
        assertTrue(prefs.edit().clear().commit())
        assertTrue(prefs.all.isEmpty())
        assertEquals(mapOf("theme" to "dark", "e_mail" to "test"), ce.raw.all)
    }

    @Test fun clearingCurrentOrCommittedDataCannotReopenCredentialStorage() {
        val f = ProtectedPreferenceFixture()
        f.raw.edit().putString("__esp_v3_format__", "damaged").commit()
        val prefs = f.reader().withCredentialSource { error("Unexpected credential lookup") }
        assertTrue(prefs.edit().clear().commit())
        f.raw.edit().clear().commit()
        f.simulateProcessRestart()
        val reset = f.reader().withCredentialSource { error("Downgrade") }
        assertTrue(reset.edit().clear().commit())
        assertTrue(reset.all.isEmpty())
    }

    @Test fun interruptionAfterTargetWritePreservesBothCopiesAndResumesOnlyFromV3() {
        val f = ProtectedPreferenceFixture()
        val ce = ProtectedPreferenceFixture()
        ce.raw.edit().putString(fn1, value).commit()
        f.fence.failComplete = true
        assertThrows(ProtectedStorageUnavailableException::class.java) {
            f.reader().withCredentialSource { ce.raw to ce.fence }.all
        }
        assertEquals(value, ce.raw.getString(fn1, null))
        val target = f.raw.all.toMap()
        assertTrue(target.containsKey("__esp_v3_format__"))
        f.simulateProcessRestart()
        f.fence.failComplete = false
        assertEquals("дані 🐝", f.open().withCredentialSource { error("No rollback") }.getString("ключ😀", null))
        assertEquals(target, f.raw.all)
        assertEquals(PreferenceMigrationFence.COMMITTED, f.fence.value)
    }

    @Test fun fn1CannotBePairedWithAnAuthenticatedValueFromAnotherKey() {
        val f = ProtectedPreferenceFixture()
        f.legacyString("", "unrelated")
        f.raw.edit().putString(fn1, f.raw.getString("", null)).remove("").commit()
        assertThrows(ProtectedStorageUnavailableException::class.java) { f.reader().all }
        assertNull(f.fence.value)
    }

    @Test fun releasedNamesAndValuesMigrateOnceAndNeverRollBack() {
        for (name in listOf(fn1, fn2)) {
            val f = ProtectedPreferenceFixture()
            f.raw.edit().putString(name, value).commit()
            assertEquals(mapOf("ключ😀" to "дані 🐝"), f.reader().all)
            assertEquals(PreferenceMigrationFence.COMMITTED, f.fence.value)
            val migrated = f.raw.all.toMap()
            assertTrue(migrated.keys.any { it.startsWith("e3_") })
            assertFalse(migrated.containsKey(name))
            f.simulateProcessRestart()
            assertEquals("дані 🐝", f.open().getString("ключ😀", null))
            assertEquals(migrated, f.raw.all)
            f.raw.edit().clear().putString(name, value).commit()
            f.simulateProcessRestart()
            assertThrows(ProtectedStorageUnavailableException::class.java) { f.reader().all }
        }
    }

    @Test fun publishedV3ReadsWithoutLegacyLookupOrRewrite() {
        // Captured with the unmodified common 2.4.rc-53 classes and synthetic material above.
        val f = ProtectedPreferenceFixture()
        f.raw.edit()
            .putString("__esp_v3_format__", "v3_fDeqhKVKQBfxTfwgiujcLywuaf4b01XSsge7tEY=")
            .putString("e3_zwfWAZ7numVWVP5z6aM2xI7GGJpRiy0ie065pOC4nwyQDYZiCw==",
                "v3_bMqsLrOC93AzfDu+YqErR7icHMkV/ARULzm7IIqubjMMah617wZHWK66Ji8=")
            .commit()
        val original = f.raw.all.toMap()
        f.fence.value = PreferenceMigrationFence.COMMITTED
        val reader = EncryptedSharedPreferences(f.raw, "published-rc53-capture", f.fence,
            listOf({ error("Unexpected legacy lookup") }), { old })
        assertEquals(mapOf("hello" to "valid v3"), reader.all)
        assertEquals(original, f.raw.all)
    }

    @Test fun damagedRecordsAndAmbiguousNamesLeaveTheWholeFileIntact() {
        val fields = value.split(':')
        val corrupt = fields.indices.map { i ->
            fields.toMutableList().apply { this[i] = "A" + this[i].drop(1) }.joinToString(":")
        }
        val packed = Base64.decode(fn1.substring(2), Base64.URL_SAFE)
        packed[packed.lastIndex] = (packed.last().toInt() xor 1).toByte()
        val badName = "e_" + Base64.encodeToString(packed, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val cases = (corrupt + listOf(value + ":", value + "!", "a:b:c")).map { mapOf(fn1 to it) } +
            listOf(mapOf(badName to value), mapOf(fn1.replace("e_", "e2_") to value),
                mapOf(fn1 to value, fn2 to value))
        for (records in cases) {
            val f = ProtectedPreferenceFixture()
            f.legacyString("valid", "keep")
            records.forEach { (name, v) -> f.raw.edit().putString(name, v).commit() }
            val before = f.raw.all.toMap()
            assertThrows(ProtectedStorageUnavailableException::class.java) { f.reader().all }
            assertEquals(before, f.raw.all)
            assertNull(f.fence.value)
        }
    }
}
