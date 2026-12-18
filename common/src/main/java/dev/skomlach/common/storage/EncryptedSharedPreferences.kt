/*
 *  Copyright (c) 2025 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.common.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.preference.PreferenceManager
import android.util.Base64
import androidx.collection.ArraySet
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.spec.InvalidKeySpecException
import java.util.concurrent.ConcurrentHashMap
import java.util.WeakHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.text.Charsets.UTF_8

// Some older Android UTF-8 decoders leave unpaired surrogates in a string built from
// random bytes. Keep the historical input for every provider that accepts it.
@JvmSynthetic
internal inline fun <T> derivePreferenceKeys(password: String, derive: (String) -> T): T {
    try {
        return derive(password)
    } catch (failure: InvalidKeySpecException) {
        val repaired = buildString(password.length) {
            var index = 0
            while (index < password.length) {
                val point = Character.codePointAt(password, index)
                if (point in 0xD800..0xDFFF) append('\uFFFD') else appendCodePoint(point)
                index += Character.charCount(point)
            }
        }
        if (repaired == password) throw failure
        return derive(repaired)
    }
}

// The original 48-byte derivation also supplies the root of the v3 key hierarchy.
private class PreferenceKeys(config: SharedPreferenceProvider.EncryptionConfig) {
    val integrityKey: SecretKeySpec
    val legacyKey: SecretKeySpec
    val nameKey = SecretKeySpec((config.password + config.salt).copyOf(32).reversedArray(), "AES")
    val fn1Nonce = (config.password.reversedArray() + config.salt.reversedArray()).copyOf(12).reversedArray()

    init {
        val material = derivePreferenceKeys(String(config.password.reversedArray(), UTF_8)) { password ->
            val chars = password.toCharArray()
            val spec = PBEKeySpec(chars, config.salt.reversedArray(), 10_000, 384)
            chars.fill('\u0000')
            try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
        try {
            require(material.size == 48)
            legacyKey = SecretKeySpec(material, 0, 16, "AES")
            integrityKey = SecretKeySpec(material, 16, 32, "HmacSHA256")
        } finally {
            material.fill(0)
        }
    }
}

// Android's Base64 decoder silently skips non-alphabet characters. Only accept writer output.
private fun String.decodeLegacyBase64(flags: Int): ByteArray =
    Base64.decode(this, flags).also { require(Base64.encodeToString(it, flags) == this) }

private class LegacyName(physical: String) {
    val fn1 = physical.startsWith("e_")
    private val packed: ByteArray

    init {
        require(fn1 || physical.startsWith("e2_"))
        packed = physical.substring(if (fn1) 2 else 3)
            .decodeLegacyBase64(Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        require(packed.size > 12 + 16) // Empty names were stored as the empty string.
    }

    fun open(keys: PreferenceKeys): String? {
        // FNv1 reused a deterministic IV. Recognize it only on input, never use it to write.
        if (fn1 && !MessageDigest.isEqual(keys.fn1Nonce, packed.copyOfRange(0, 12))) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val bytes = try {
            cipher.init(Cipher.DECRYPT_MODE, keys.nameKey, GCMParameterSpec(128, packed, 0, 12))
            cipher.updateAAD((if (fn1) "FNv1" else "FNv2").toByteArray(UTF_8))
            cipher.doFinal(packed, 12, packed.size - 12)
        } catch (_: GeneralSecurityException) {
            return null
        }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }
}

private class LegacyValue(encoded: String) {
    private val iv: ByteArray
    private val tag: ByteArray
    private val ciphertext: ByteArray

    init {
        val fields = encoded.split(':', limit = 4)
        require(fields.size == 3)
        iv = fields[0].decodeLegacyBase64(Base64.NO_WRAP)
        tag = fields[1].decodeLegacyBase64(Base64.NO_WRAP)
        ciphertext = fields[2].decodeLegacyBase64(Base64.NO_WRAP)
        require(iv.size == 16 && tag.size == 32 && ciphertext.isNotEmpty() && ciphertext.size % 16 == 0)
    }

    fun open(keys: PreferenceKeys): ByteArray? {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(keys.integrityKey)
        mac.update(iv)
        if (!MessageDigest.isEqual(mac.doFinal(ciphertext), tag)) return null
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, keys.legacyKey, IvParameterSpec(iv))
        return cipher.doFinal(ciphertext)
    }
}

class EncryptedSharedPreferences private constructor(
    private val mSharedPreferences: SharedPreferences,
    private val storageIdentity: String,
    private val migrationFence: PreferenceMigrationFence,
    legacyEncryptionConfigs: List<() -> SharedPreferenceProvider.EncryptionConfig?>,
    primaryKeys: Lazy<PreferenceKeys>
) : SharedPreferences {
    internal constructor(
        mSharedPreferences: SharedPreferences,
        storageIdentity: String,
        migrationFence: PreferenceMigrationFence,
        legacyEncryptionConfigs: List<() -> SharedPreferenceProvider.EncryptionConfig?>,
        encryptionConfig: () -> SharedPreferenceProvider.EncryptionConfig?
    ) : this(mSharedPreferences, storageIdentity, migrationFence, legacyEncryptionConfigs, lazy {
        PreferenceKeys(encryptionConfig()
            ?: throw ProtectedStorageUnavailableException("Protected preference primary key is unavailable"))
    })

    constructor(context: Context, sharedPrefFilename: String? = null) : this(
        if (sharedPrefFilename.isNullOrEmpty()) PreferenceManager.getDefaultSharedPreferences(context)
        else context.getSharedPreferences(sharedPrefFilename, Context.MODE_PRIVATE),
        fileIdentity(context, sharedPrefFilename),
        KeyStorePreferenceMigrationFence(fileIdentity(context, sharedPrefFilename)),
        listOf({ SharedPreferenceProvider.EncryptionConfig.existingLegacyDeviceIdInstance },
            { SharedPreferenceProvider.EncryptionConfig.existingLegacyFileInstance }),
        keystoreKeys
    )

    private class StoreState {
        var failure: ProtectedStorageUnavailableException? = null
        var committed = false
    }

    companion object {
        private const val NULL_VALUE = "__NULL__"
        private const val HEADER = "__esp_v3_format__"
        private val states = ConcurrentHashMap<String, StoreState>()

        // Only the process-wide Keystore config is shared. File binding, migration and failures
        // remain per store. Kotlin lazy serializes derivation and retries after an exception.
        private val keystoreKeys = lazy { PreferenceKeys(SharedPreferenceProvider.EncryptionConfig.keystoreOnlyInstance) }

        @JvmSynthetic
        internal fun warmUpKeystoreKeys() {
            keystoreKeys.value
        }

        internal fun fileIdentity(context: Context, filename: String?): String {
            val directory = ContextCompat.getDataDir(context)
                ?: throw ProtectedStorageUnavailableException("Cannot identify protected preference file")
            return directory.canonicalPath + "/shared_prefs/" +
                (filename?.takeIf { it.isNotEmpty() } ?: "${context.packageName}_preferences") + ".xml"
        }
    }

    private val state = states.getOrPut(storageIdentity) { StoreState() }
    private val listeners = WeakHashMap<SharedPreferences.OnSharedPreferenceChangeListener, Unit>()
    private val primary by primaryKeys
    private val cipher by lazy { BoundPreferenceCipher(primary.integrityKey, storageIdentity) }
    private var authenticatedNames: Map<String?, String>? = null
    private var credentialSource: (() -> Pair<SharedPreferences, PreferenceMigrationFence>)? = null

    // Only the provider changed storage directories. Explicit context constructors stay isolated.
    @JvmSynthetic
    internal fun withCredentialSource(source: () -> Pair<SharedPreferences, PreferenceMigrationFence>) = apply {
        credentialSource = source
    }

    private val legacy = legacyEncryptionConfigs.map { provider -> lazy { provider()?.let(::PreferenceKeys) } }
    private val configs get() = sequence {
        yield(primary)
        legacy.forEach { config -> config.value?.let { yield(it) } }
    }

    private inline fun <T> locked(action: () -> T): T = synchronized(state) {
        state.failure?.let { throw it }
        try {
            // No backing-store access or legacy fallback before the primary key is available.
            primary
            action()
        } catch (error: ProtectedStorageUnavailableException) { throw error }
        catch (error: Exception) { throw ProtectedStorageUnavailableException("Cannot access protected preferences", error) }
    }

    private fun fenceState(): String? = if (state.committed) PreferenceMigrationFence.COMMITTED
        else migrationFence.state()

    private fun snapshotDigest(snapshot: Map<String, *>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(BoundPreferenceCipher.encodeFields("ProtectedPreferenceSnapshot3", snapshot.size.toString()))
        snapshot.toSortedMap().forEach { (key, value) ->
            val fields = if (value is Set<*>) arrayOf(key, "set", *value.map { it as String }.sorted().toTypedArray())
                else arrayOf(key, value?.javaClass?.name, value?.toString())
            digest.update(ByteBuffer.allocate(4).putInt(fields.size).array())
            digest.update(BoundPreferenceCipher.encodeFields(*fields))
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private class Snapshot(
        val data: Map<String, *>,
        val versioned: Boolean,
        val credentialStore: SharedPreferences? = null
    )

    private fun snapshot(clear: Boolean = false): Snapshot {
        val snapshot = mSharedPreferences.all
        val fence = fenceState()
        // A reset may discard a damaged target. Before the very first write, however,
        // the provider can still own a credential-protected file that must be authenticated.
        if (clear && (snapshot.isNotEmpty() || fence == PreferenceMigrationFence.COMMITTED))
            return Snapshot(snapshot, false)
        if (snapshot.containsKey(HEADER)) {
            cipher.verifyHeader(snapshot[HEADER] as? String
                ?: throw ProtectedStorageUnavailableException("Invalid protected preference header"))
            if (fence != PreferenceMigrationFence.COMMITTED) {
                // Recover only a fully authenticated v3 snapshot after a process interruption.
                names(snapshot).forEach { (key, physical) ->
                    decodeObject(cipher.decryptValue(key, storedValue(snapshot, physical)))
                }
                if (fence == null) migrationFence.begin(snapshotDigest(snapshot))
                migrationFence.complete()
            }
            state.committed = true
            return Snapshot(snapshot, true)
        }
        if (fence == PreferenceMigrationFence.COMMITTED)
            throw ProtectedStorageUnavailableException("Protected preference downgrade rejected")
        // rc-23 used credential-protected preferences. Never merge two stores or retry a
        // different snapshot, and never fall back to that directory after a v3 commit.
        val source = if (snapshot.isEmpty()) credentialSource?.invoke() else null
        val previous = source?.first?.all
        val legacy = if (previous != null && previous.any { (name, value) ->
                // A short, unrelated key such as "e_mail" is not sufficient to claim a CE file.
                (name.startsWith("e_") && name.length >= 41) ||
                    (value is String && value.length >= 94 && value[24] == ':' && value[69] == ':')
            }) {
            check(source.second.state() == null) { "Credential preferences already migrated" }
            check(previous.keys.all { it.isEmpty() || it.startsWith("e_") }) { "Mixed credential preferences" }
            Snapshot(previous, false, source.first)
        } else Snapshot(snapshot, false)
        if (fence != null && (!clear || legacy.credentialStore != null) && fence != snapshotDigest(legacy.data))
            throw ProtectedStorageUnavailableException("Interrupted preference migration source changed")
        return legacy
    }

    private fun names(snapshot: Map<String, *>): Map<String?, String> {
        authenticatedNames?.let { cached ->
            if (cached.size == snapshot.size - 1 && cached.values.all(snapshot::containsKey)) return cached
        }
        val result = LinkedHashMap<String?, String>()
        for (physical in snapshot.keys) {
            if (physical == HEADER) continue
            val key = cipher.decryptName(physical)
            if (result.containsKey(key)) throw ProtectedStorageUnavailableException("Ambiguous protected preference name")
            result[key] = physical
        }
        authenticatedNames = result
        return result
    }

    private class LegacyEntry(val physical: String, val fn1Keys: PreferenceKeys?)

    private fun legacyNames(snapshot: Map<String, *>): Map<String?, LegacyEntry> {
        val result = LinkedHashMap<String?, LegacyEntry>()
        for (physical in snapshot.keys) {
            val (decoded, keys) = if (physical.isEmpty()) "" to null else {
                val name = LegacyName(physical)
                configs.firstNotNullOfOrNull { config ->
                    name.open(config)?.let { it to config.takeIf { name.fn1 } }
                } ?: throw ProtectedStorageUnavailableException("Cannot decrypt legacy preference name")
            }
            val key = decoded.takeUnless { it == NULL_VALUE }
            if (result.put(key, LegacyEntry(physical, keys)) != null)
                throw ProtectedStorageUnavailableException("Ambiguous protected preference name")
        }
        return result
    }

    private fun storedValue(snapshot: Map<String, *>, physical: String): String = snapshot[physical] as? String
        ?: throw ProtectedStorageUnavailableException("Invalid protected preference value")

    private fun legacyValue(snapshot: Map<String, *>, entry: LegacyEntry): ByteArray {
        val value = LegacyValue(storedValue(snapshot, entry.physical))
        // FNv1 always wrote a pair with one key set. FNv2 could update an existing alias
        // with a new primary value key while retaining its older encrypted name.
        val candidates = if (entry.fn1Keys != null) sequenceOf(entry.fn1Keys) else configs
        return candidates.firstNotNullOfOrNull(value::open)?.also(::decodeObject)
            ?: throw ProtectedStorageUnavailableException("Cannot decrypt legacy preference value")
    }

    /** One durable replacement, then an irreversible Keystore fence; no legacy plaintext escapes first. */
    private fun migrate(source: Snapshot, updates: Map<String?, ByteArray?> = emptyMap(), clear: Boolean = false) {
        val snapshot = source.data
        val values = LinkedHashMap<String?, ByteArray>()
        if (!clear || source.credentialStore != null) {
            for ((key, entry) in legacyNames(snapshot)) {
                val retain = !clear && key !in updates
                // Authenticate every record before retiring a file in the other directory.
                if (!retain && source.credentialStore == null) continue
                val bytes = legacyValue(snapshot, entry)
                if (retain) values[key] = bytes
            }
        }
        updates.forEach { (key, bytes) -> if (bytes != null) values[key] = bytes }
        val replacement = values.entries.associate { cipher.encryptName(it.key) to cipher.encryptValue(it.key, it.value) } +
            (HEADER to cipher.header())
        val fence = fenceState()
        if (fence == null || (!clear && fence != PreferenceMigrationFence.COMMITTED))
            migrationFence.begin(snapshotDigest(snapshot))
        persist {
            clear()
            replacement.forEach { (key, value) -> putString(key, value) }
        }
        migrationFence.complete()
        state.committed = true
        // Retire only the exact encrypted source, after both durable operations succeeded.
        source.credentialStore?.let { store ->
            if (store.all == snapshot) {
                val editor = store.edit()
                snapshot.keys.forEach(editor::remove)
                check(editor.commit()) { "Cannot remove migrated credential preferences" }
            }
        }
    }

    private fun persist(action: SharedPreferences.Editor.() -> Unit) {
        try {
            val editor = mSharedPreferences.edit()
            editor.action()
            if (!editor.commit()) throw ProtectedStorageUnavailableException("Protected preference commit failed")
        } catch (error: Exception) {
            val failure = ProtectedStorageUnavailableException("Protected preference persistence failed; restart to reload disk state", error)
            // A failed commit may already have modified SharedPreferences' memory map. Block every wrapper.
            state.failure = failure
            throw failure
        }
    }

    private fun migratedSnapshot(): Map<String, *> {
        val source = snapshot()
        if (source.versioned) return source.data
        migrate(source)
        return mSharedPreferences.all
    }

    private fun getDecryptedObject(key: String?): Any? = locked {
        val snapshot = migratedSnapshot()
        val physical = names(snapshot)[key] ?: return@locked null
        decodeObject(cipher.decryptValue(key, storedValue(snapshot, physical)))
    }

    override fun getAll(): MutableMap<String?, in Any?> = locked {
        val snapshot = migratedSnapshot()
        names(snapshot).mapValuesTo(LinkedHashMap()) { (key, physical) ->
            decodeObject(cipher.decryptValue(key, storedValue(snapshot, physical)))
        }
    }

    internal fun visitStrings(prefix: String, visit: (String, String?) -> Boolean) {
        val (snapshot, index) = locked {
            val snapshot = migratedSnapshot()
            snapshot to names(snapshot)
        }
        for (name in index.keys.filterNotNull().filter { it.startsWith(prefix) }.sorted()) {
            val value = locked {
                decodeObject(cipher.decryptValue(name, storedValue(snapshot, index.getValue(name)))) as? String
            }
            if (!visit(name, value)) return
        }
    }

    /** Names remain available for explicit removal of corrupt values; no read-side migration here. */
    fun keySet(): Set<String?> = locked {
        val source = snapshot()
        if (source.versioned) names(source.data).keys.toSet() else legacyNames(source.data).keys.toSet()
    }

    override fun getString(key: String?, defValue: String?): String? {
        val value = getDecryptedObject(key)
        return (if (value is String) value else defValue)
    }

    override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? {

        val value = getDecryptedObject(key)
        val returnValues = if (value is Set<*>) {
            @Suppress("UNCHECKED_CAST")
            value as Set<String>
        } else {
            ArraySet()
        }
        return returnValues.ifEmpty { defValues }
    }

    override fun getInt(key: String?, defValue: Int): Int {
        val value = getDecryptedObject(key)
        return (if (value is Int) value else defValue)
    }

    override fun getLong(key: String?, defValue: Long): Long {
        val value = getDecryptedObject(key)
        return (if (value is Long) value else defValue)
    }

    override fun getFloat(key: String?, defValue: Float): Float {
        val value = getDecryptedObject(key)
        return (if (value is Float) value else defValue)
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        val value = getDecryptedObject(key)
        return (if (value is Boolean) value else defValue)
    }

    override fun contains(key: String?): Boolean = keySet().contains(key)
    override fun edit(): SharedPreferences.Editor = locked { Editor() }
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        synchronized(listeners) { listeners[listener] = Unit }
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    private inner class Editor : SharedPreferences.Editor {
        private val updates = LinkedHashMap<String?, ByteArray?>()
        private var clearRequested = false
        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            val stringBytes = (value ?: NULL_VALUE).toByteArray(StandardCharsets.UTF_8)
            val stringByteLength = stringBytes.size
            val buffer = ByteBuffer.allocate(
                (Integer.BYTES + Integer.BYTES + stringByteLength)
            )
            buffer.putInt(if (value == NULL_VALUE) EncryptedType.LITERAL_STRING.id else EncryptedType.STRING.id)
            buffer.putInt(stringByteLength)
            buffer.put(stringBytes)
            putEncryptedObject(key, buffer.array())
            return this
        }

        override fun putStringSet(
            key: String?, values: MutableSet<String>?
        ): SharedPreferences.Editor {
            val localValues = values ?: setOf(NULL_VALUE)
            val byteValues: MutableList<ByteArray> = ArrayList(localValues.size)
            var totalBytes = localValues.size * Integer.BYTES
            for (strValue in localValues) {
                val byteValue = strValue.toByteArray(StandardCharsets.UTF_8)
                byteValues.add(byteValue)
                totalBytes += byteValue.size
            }
            totalBytes += Integer.BYTES
            val buffer = ByteBuffer.allocate(totalBytes)
            val type = if (values?.size == 1 && NULL_VALUE in values) {
                EncryptedType.LITERAL_STRING_SET
            } else {
                EncryptedType.STRING_SET
            }
            buffer.putInt(type.id)
            for (bytes in byteValues) {
                buffer.putInt(bytes.size)
                buffer.put(bytes)
            }
            putEncryptedObject(key, buffer.array())
            return this
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
            val buffer = ByteBuffer.allocate(Integer.BYTES + Integer.BYTES)
            buffer.putInt(EncryptedType.INT.id)
            buffer.putInt(value)
            putEncryptedObject(key, buffer.array())
            return this
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
            val buffer = ByteBuffer.allocate(Integer.BYTES + java.lang.Long.BYTES)
            buffer.putInt(EncryptedType.LONG.id)
            buffer.putLong(value)
            putEncryptedObject(key, buffer.array())
            return this
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
            val buffer = ByteBuffer.allocate(Integer.BYTES + java.lang.Float.BYTES)
            buffer.putInt(EncryptedType.FLOAT.id)
            buffer.putFloat(value)
            putEncryptedObject(key, buffer.array())
            return this
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            val buffer = ByteBuffer.allocate(Integer.BYTES + java.lang.Byte.BYTES)
            buffer.putInt(EncryptedType.BOOLEAN.id)
            buffer.put(if (value) 1.toByte() else 0.toByte())
            putEncryptedObject(key, buffer.array())
            return this
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply { updates[key] = null }
        override fun clear(): SharedPreferences.Editor = apply { clearRequested = true }
        private fun putEncryptedObject(key: String?, value: ByteArray?) { updates[key] = value }

        override fun commit(): Boolean {
            val changed = locked {
                val source = snapshot(clearRequested)
                if (!source.versioned) migrate(source, updates, clearRequested)
                else {
                    val aliases = names(source.data)
                    val puts = updates.filterValues { it != null }.map { (key, bytes) ->
                        (aliases[key] ?: cipher.encryptName(key)) to cipher.encryptValue(key, bytes!!)
                    }
                    persist {
                        updates.filterValues { it == null }.keys.forEach { key -> aliases[key]?.let(::remove) }
                        puts.forEach { (key, value) -> putString(key, value) }
                    }
                }
                val changed = updates.keys.toList()
                updates.clear()
                clearRequested = false
                changed
            }
            notifyListeners(changed)
            return true
        }

        // Protected mutations must be durable before publishing state or notifying consumers.
        override fun apply() { commit() }
    }

    private fun notifyListeners(changed: List<String?>) {
        if (changed.isEmpty()) return
        val snapshot = synchronized(listeners) { listeners.keys.toList() }
        if (snapshot.isEmpty()) return
        val delivery = Runnable {
            for (listener in snapshot) {
                for (key in changed) listener.onSharedPreferenceChanged(this, key)
            }
        }
        val mainLooper = Looper.getMainLooper()
        if (Looper.myLooper() == mainLooper) delivery.run() else Handler(mainLooper).post(delivery)
    }

    private fun decodeObject(value: ByteArray): Any? {
        val buffer = ByteBuffer.wrap(value)
        fun text(): String {
            val size = buffer.int
            require(size >= 0 && size <= buffer.remaining())
            val bytes = ByteArray(size).also(buffer::get)
            return Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        }
        val type = buffer.int
        val decoded: Any? = when (type) {
            EncryptedType.STRING.id -> text().takeUnless { it == NULL_VALUE }
            EncryptedType.LITERAL_STRING.id -> text()
            EncryptedType.STRING_SET.id, EncryptedType.LITERAL_STRING_SET.id ->
                LinkedHashSet<String>().apply { while (buffer.hasRemaining()) add(text()) }
                    .takeUnless { type == EncryptedType.STRING_SET.id && it.size == 1 && it.single() == NULL_VALUE }
            EncryptedType.INT.id -> buffer.int
            EncryptedType.LONG.id -> buffer.long
            EncryptedType.FLOAT.id -> buffer.float
            EncryptedType.BOOLEAN.id ->
                buffer.get().also { require(it == 0.toByte() || it == 1.toByte()) } == 1.toByte()
            else -> throw ProtectedStorageUnavailableException("Unknown protected preference value type")
        }
        require(!buffer.hasRemaining()) { "Trailing protected preference data" }
        return decoded
    }

    private enum class EncryptedType(val id: Int) {
        STRING(0), STRING_SET(1), INT(2), LONG(3), FLOAT(4), BOOLEAN(5),
        // The original tags remain readable and still denote null for the old sentinel payload.
        LITERAL_STRING(6), LITERAL_STRING_SET(7)
    }
}
