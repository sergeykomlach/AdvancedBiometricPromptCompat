package dev.skomlach.biometric.compat.engine.internal.behavior

import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentId
import dev.skomlach.common.storage.editProtected
import dev.skomlach.common.storage.protectedKeys
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollmentVisibility
import dev.skomlach.common.storage.visitProtectedStrings
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import android.content.SharedPreferences
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkScope
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import android.util.Base64
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import java.nio.charset.StandardCharsets.UTF_8

class BehaviorTemplateStore internal constructor(
    private val models: BehaviorModelRegistry,
    preferences: () -> SharedPreferences
) {
    internal constructor(preferences: () -> SharedPreferences) : this(BehaviorModels.registry, preferences)
    constructor() : this({ getProtectedPreferences(STORAGE_NAME) })

    private val prefs: SharedPreferences by lazy(preferences)

    internal fun newWorkSession() = WORK_SCOPE.newSession()

    internal fun updateLockout(action: () -> Unit) = synchronized(WORK_SCOPE.lock, action)

    internal fun checkAndRememberSample(sample: BehaviorSample, nowMs: Long, isEnrollment: Boolean, source: BehaviorSource? = null) =
        REPLAY_HISTORY.checkAndRemember(sample, nowMs, isEnrollment, source)

    fun hasTemplate(): Boolean = templateNames().isNotEmpty()

    /** Device-wide discovery may stop at the first usable profile. Account queries never cross owners. */
    internal fun hasUsableProfile(devices: BehaviorInputDevices): Boolean {
        var found = false
        visitProfiles { _, record ->
            found = record.account != null && record.source?.let(devices::supports) == true && record.usable()
            !found
        }
        return found
    }

    internal fun enrolledSources(accountId: String): Set<BehaviorSource> = buildSet {
        if (BehaviorAccount.validate(accountId) == null) return@buildSet
        val seen = mutableSetOf<BehaviorSource>()
        visitProfiles { _, record ->
            val source = record.source
            if (record.account != accountId || source == null || source == BehaviorSource.RAW || source.external)
                return@visitProfiles true
            if (!seen.add(source)) throw ProtectedStorageUnavailableException("Ambiguous behavior profile")
            if (record.usable()) add(source)
            true
        }
    }

    private fun Record.usable() = policy == null || (source != null && models.policy(source, samples.first()) == policy)

    fun templateNames(): Collection<String> {
        val ids = prefs.protectedKeys().filter { it.startsWith(TEMPLATE_PREFIX) }
            .map { it.removePrefix(TEMPLATE_PREFIX) }
        return SoftwareBiometricEnrollmentVisibility.visiblePreferenceIds(
            ids, STORAGE_NAME, WORK_SCOPE.lock, prefs, TEMPLATE_PREFIX
        ).sorted()
    }

    /** Exports unscoped legacy data only. Account records stay inside the matcher. */
    fun loadTemplates(): List<Pair<String, BehaviorSample>> = buildList {
        visitProfiles { tag, profile ->
            if (profile.account == null) profile.samples.forEach { add(tag to it) }
            true
        }
    }

    private class Record(val account: String?, val source: BehaviorSource?, val samples: List<BehaviorSample>,
                         val policy: String? = null) {
        fun matches(id: String, input: BehaviorSource, mode: BehaviorMode) =
            account == id && source == input && samples.first().mode == mode
    }

    /** Legacy records have no verifiable owner. They remain readable/removable, never matchable. */
    internal fun references(account: String, source: BehaviorSource, mode: BehaviorMode): List<BehaviorSample> =
        profile(account, source, mode)?.samples.orEmpty()

    internal fun verify(account: String, source: BehaviorSource, probe: BehaviorSample): Boolean? {
        val record = profile(account, source, probe.mode) ?: return null
        return models.verify(record.policy, source, record.samples, probe)
    }

    private fun profile(account: String, source: BehaviorSource, mode: BehaviorMode): Record? {
        var result: Record? = null
        visitProfiles { _, profile ->
            if (profile.matches(account, source, mode)) {
                if (result != null) throw ProtectedStorageUnavailableException("Ambiguous behavior profile")
                result = profile
            }
            true
        }
        return result
    }

    /** Administrative lookup. Call off the UI thread after primary authentication. */
    fun templateNamesForAccount(accountId: String): Set<String> {
        require(BehaviorAccount.validate(accountId) != null)
        return buildSet {
            visitProfiles { id, record ->
                if (record.account == accountId) add(id)
                true
            }
        }
    }

    private fun visitProfiles(visit: (String, Record) -> Boolean) {
        val visible = templateNames().toSet()
        prefs.visitProtectedStrings(TEMPLATE_PREFIX) { key, raw ->
            val id = key.removePrefix(TEMPLATE_PREFIX)
            if (id !in visible) return@visitProtectedStrings true
            visit(id, readRecord(raw))
        }
    }

    /** Unscoped compatibility export. This cannot create or replace an active account profile. */
    fun save(tag: String?, sample: BehaviorSample): String = saveOwned(tag, listOf(sample), null, null)

    /** Explicit non-attested input is isolated from all UI capture sources. */
    fun saveForAccount(accountId: String, samples: List<BehaviorSample>): String {
        require(BehaviorAccount.validate(accountId) != null)
        return saveOwned(null, samples, accountId, BehaviorSource.RAW)
    }

    private fun saveOwned(tag: String?, samples: List<BehaviorSample>, account: String?, source: BehaviorSource?): String {
        val session = newWorkSession()
        return try {
            checkNotNull(save(tag, samples, account, source, session)) { "Behavior enrollment was canceled" }
        } finally {
            session.complete()
        }
    }

    internal fun save(tag: String?, samples: List<BehaviorSample>, account: String?, source: BehaviorSource?,
        session: SoftwareBiometricWorkSession, requireUnbound: Boolean = false): String? = synchronized(SAVE_LOCK) {
        if (!session.isActive) return@synchronized null
        require(if (source == null) account == null && samples.size == 1 else
            BehaviorAccount.validate(account) != null && samples.size in BehaviorMatcher.REQUIRED..MAX_TEMPLATES_PER_TAG)
        val batch = samples.map { input ->
            input.normalizedForMode().let { it.copy(
                keyDownTimesMs = ArrayList(it.keyDownTimesMs), keyUpTimesMs = ArrayList(it.keyUpTimesMs),
                strokePoints = ArrayList(it.strokePoints)) }
        }
        require(batch.all { it.hasValidStructure() && it.hasRequiredDataForMode() &&
            it.qualityIssue(source) == BehaviorQualityIssue.NONE }) { "Invalid behavior enrollment sample" }
        require(source == null || BehaviorMatcher.consistent(batch, source)) { "Unstable behavior profile" }
        val normalized = batch.first()
        val normalizedTag = SoftwareEnrollmentId.forEnrollment(tag)
        val storageKey = TEMPLATE_PREFIX + normalizedTag
        val keys = prefs.protectedKeys().filter { it.startsWith(TEMPLATE_PREFIX) }
        require(keys.size <= MAX_PROFILES && (storageKey in keys || keys.size < MAX_PROFILES)) {
            "Behavior profile capacity exceeded"
        }
        val records = keys.associateWith {
            prefs.getString(it, null)
                ?: throw ProtectedStorageUnavailableException("Invalid behavior enrollment record")
        }
        // Enrollment must not silently repair or bypass a corrupted existing profile.
        val histories = records.mapValues { (_, raw) -> readRecord(raw) }
        val serialized = if (source != null && account != null) {
            // The core owns the staged tag. Never replace a committed record or compete with a pending one.
            require(storageKey !in keys && histories.values.none { it.matches(account, source, normalized.mode) })
            val policy = models.policy(source, normalized)
            // A model installed after capture must not receive uncalibrated references.
            require(!requireUnbound || policy == null) { "Behavior enrollment policy changed" }
            require(policy == null || batch.size == BehaviorMatcher.REQUIRED)
            val prefix = if (policy == null) "v3" else "v4|$policy"
            "$prefix|$account|${source.name}|${serializeTemplates(batch)}"
        } else {
            val existing = histories[storageKey]
            require(existing?.account == null)
            var retained = existing?.samples.orEmpty()
                .filter { it.mode == normalized.mode && it.phrase == normalized.phrase }
                .takeLast(MAX_TEMPLATES_PER_TAG - 1) + normalized
            var encoded = serializeTemplates(retained)
            while (encoded.length > MAX_SERIALIZED_TEMPLATE_CHARS && retained.size > 1) {
                retained = retained.drop(1)
                encoded = serializeTemplates(retained)
            }
            encoded
        }
        require(serialized.length <= MAX_SERIALIZED_TEMPLATE_CHARS) { "Behavior template exceeds storage limit" }
        val otherChars = records.filterKeys { it != storageKey }.values.sumOf { it.length.toLong() }
        require(otherChars + serialized.length <= MAX_TOTAL_TEMPLATE_CHARS) { "Behavior storage capacity exceeded" }
        session.runIfActive {
            prefs.editProtected { putString(storageKey, serialized) }
            normalizedTag
        }
    }

    /** Revoke all matching records, including pending registrations, after primary reauthentication. */
    fun removeForAccount(accountId: String, tag: String? = null) {
        require(BehaviorAccount.validate(accountId) != null)
        require(tag == null || SoftwareEnrollmentId.valid(tag)) { "Expected an exact enrollment ID" }
        // revoke and save's runIfActive share the same commit monitor. Do not invert SAVE_LOCK.
        WORK_SCOPE.revoke {
            if (tag != null) {
                // An unrelated unreadable value must not prevent deletion of a verified profile.
                val key = TEMPLATE_PREFIX + tag
                if (prefs.contains(key) && readRecord(prefs.getString(key, null)).account == accountId) {
                    prefs.editProtected { remove(key) }
                }
                return@revoke
            }
            val selected = mutableListOf<String>()
            prefs.visitProtectedStrings(TEMPLATE_PREFIX) { key, raw ->
                if (readRecord(raw).account == accountId) selected.add(key)
                true
            }
            if (selected.isNotEmpty()) prefs.editProtected { selected.forEach { remove(it) } }
        }
    }

    /** Device-wide administrative reset or rollback of a specific provider-owned staged ID. */
    fun removeExact(id: String) = remove(SoftwareEnrollmentId.exact(id))
    fun removeAll() = remove(null)

    /** Null is the legacy explicit reset. An invalid non-null ID never becomes a reset. */
    fun remove(tag: String?) {
        if (tag != null && !SoftwareEnrollmentId.valid(tag)) return
        WORK_SCOPE.revoke {
            prefs.editProtected {
                if (tag == null) {
                    prefs.protectedKeys().filter { it.startsWith(TEMPLATE_PREFIX) }.forEach { remove(it) }
                } else {
                    remove(TEMPLATE_PREFIX + tag)
                }
            }
        }
    }

    /** Legacy lookup aid only. Use the returned enrollment ID for all new writes and removals. */
    fun sanitizeTag(tag: String?): String? {
        return tag
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            ?.take(MAX_TAG_LENGTH)
    }

    internal fun serializeTemplates(samples: List<BehaviorSample>): String {
        return listOf(FORMAT_VERSION_V2, samples.joinToString("~") { encode(serializeSample(it)) })
            .joinToString("|")
    }

    private fun serializeSample(sample: BehaviorSample): String {
        return listOf(
            sample.mode.name,
            encode(sample.phrase.orEmpty()),
            sample.keyDownTimesMs.joinToString(","),
            sample.keyUpTimesMs.joinToString(","),
            sample.strokePoints.joinToString(";") { point ->
                listOf(
                    point.x,
                    point.y,
                    point.timestampMs,
                    point.pressure ?: -1f,
                    point.size ?: -1f,
                    point.strokeId
                ).joinToString(",")
            }
        ).joinToString("|")
    }

    private fun readRecord(raw: String?): Record {
        fun invalid(): Nothing = throw ProtectedStorageUnavailableException("Invalid behavior enrollment record")
        if (raw == null || raw.length > MAX_SERIALIZED_TEMPLATE_CHARS) invalid()
        val versioned = raw.startsWith("v4|")
        if (!versioned && !raw.startsWith("v3|")) {
            val legacy = deserializeTemplates(raw, null)
            return Record(null, null, legacy.takeIf { it.isNotEmpty() } ?: invalid())
        }
        val fields = (if (versioned) raw.substringAfter('|') else raw).split("|", limit = 4)
        if (fields.size != 4 || !fields[3].startsWith("v2|")) invalid()
        val account = BehaviorAccount.validate(fields[1]) ?: invalid()
        val source = BehaviorSource.entries.firstOrNull { it.name == fields[2] } ?: invalid()
        val samples = deserializeTemplates(fields[3], source)
        if (samples.size < BehaviorMatcher.REQUIRED || samples.any {
                it.mode != samples.first().mode || it.phrase != samples.first().phrase ||
                    it.keyDownTimesMs.size != samples.first().keyDownTimesMs.size
            } || !source.accepts(samples.first().mode)) invalid()
        val policy = if (versioned) fields[0] else null
        if (policy != null && (samples.size != BehaviorMatcher.REQUIRED ||
                !BehaviorModelRegistry.validPolicy(policy, source, samples.first()))) invalid()
        return Record(account, source, samples, policy)
    }

    internal fun deserializeTemplates(raw: String, source: BehaviorSource?): List<BehaviorSample> {
        if (raw.length > MAX_SERIALIZED_TEMPLATE_CHARS) return emptyList()
        val parts = raw.split("|", limit = 2)
        if (parts.size == 2 && parts[0] == FORMAT_VERSION_V2) {
            val entries = parts[1].split("~")
            if (entries.size > MAX_TEMPLATES_PER_TAG) return emptyList()
            return entries.map { encoded ->
                val decoded = decode(encoded) ?: return emptyList()
                deserializeSample(decoded.split("|"), source) ?: return emptyList()
            }
        }
        val legacyParts = raw.split("|")
        return deserializeSample(legacyParts, null)?.let { listOf(it) }.orEmpty()
    }

    private fun deserializeSample(parts: List<String>, source: BehaviorSource?): BehaviorSample? {
        val offset = if (parts.size == 6 && parts[0] == FORMAT_VERSION_V1) 1 else 0
        if (parts.size - offset != 5) return null
        val mode = runCatching { BehaviorMode.valueOf(parts[offset]) }.getOrNull() ?: return null
        val sample = BehaviorSample(
            mode = mode,
            phrase = (decode(parts[offset + 1]) ?: return null).ifBlank { null },
            keyDownTimesMs = parseLongList(parts[offset + 2]) ?: return null,
            keyUpTimesMs = parseLongList(parts[offset + 3]) ?: return null,
            strokePoints = parsePoints(parts[offset + 4]) ?: return null
        )
        return sample.normalizedForMode().takeIf {
            it.hasValidStructure() && it.hasRequiredDataForMode() && it.qualityIssue(source) == BehaviorQualityIssue.NONE
        }
    }

    private fun parseLongList(raw: String): List<Long>? {
        if (raw.isBlank()) return emptyList()
        val values = raw.split(",")
        if (values.size > MAX_TYPING_EVENTS) return null
        return values.map { it.toLongOrNull() ?: return null }
    }

    private fun parsePoints(raw: String): List<BehaviorPoint>? {
        if (raw.isBlank()) return emptyList()
        val entries = raw.split(";")
        if (entries.size > MAX_SIGNATURE_POINTS) return null
        return entries.map { encoded ->
            val values = encoded.split(",")
            if (values.size != 5 && values.size != 6) return null
            val x = values[0].toFloatOrNull() ?: return null
            val y = values[1].toFloatOrNull() ?: return null
            val timestamp = values[2].toLongOrNull() ?: return null
            if (!x.isFinite() ||
                !y.isFinite() ||
                kotlin.math.abs(x) > MAX_COORDINATE_ABS ||
                kotlin.math.abs(y) > MAX_COORDINATE_ABS ||
                timestamp < 0L
            ) {
                return null
            }
            val pressure = values[3].toFloatOrNull() ?: return null
            val size = values[4].toFloatOrNull() ?: return null
            if (!pressure.isFinite() || !size.isFinite() || pressure < -1f || size < -1f ||
                (pressure < 0f && pressure != -1f) || (size < 0f && size != -1f)) return null
            val strokeId = if (values.size == 6) values[5].toIntOrNull() ?: return null else 0
            if (strokeId < 0) return null
            BehaviorPoint(x, y, timestamp, pressure.takeIf { it >= 0f }, size.takeIf { it >= 0f }, strokeId)
        }
    }

    private fun encode(value: String): String {
        return Base64.encodeToString(value.toByteArray(UTF_8), Base64.NO_WRAP)
    }

    private fun decode(value: String): String? {
        return runCatching {
            String(Base64.decode(value, Base64.NO_WRAP), UTF_8)
        }.getOrNull()
    }

    private companion object {
        // Revoke work across all managers and public store instances before deleting enrollment.
        val WORK_SCOPE = SoftwareBiometricWorkScope(nonBlockingCancellation = true)
        val SAVE_LOCK = Any()
        val REPLAY_HISTORY = BehaviorReplayHistory()
        const val STORAGE_NAME = "behavior_templates"
        const val TEMPLATE_PREFIX = "template_"
        const val FORMAT_VERSION_V1 = "v1"
        const val FORMAT_VERSION_V2 = "v2"
        const val MAX_TAG_LENGTH = 80
        const val MAX_PROFILES = 32
        const val MAX_TOTAL_TEMPLATE_CHARS = 2_097_152L
        const val MAX_TEMPLATES_PER_TAG = 5
        const val MAX_SERIALIZED_TEMPLATE_CHARS = 262_144
        const val MAX_TYPING_EVENTS = 512
        const val MAX_SIGNATURE_POINTS = 2048
        const val MAX_COORDINATE_ABS = 100_000f
    }
}
