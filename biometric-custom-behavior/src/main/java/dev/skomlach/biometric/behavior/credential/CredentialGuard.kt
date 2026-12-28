package dev.skomlach.biometric.behavior.credential

import android.os.Looper
import android.os.SystemClock
import android.widget.EditText
import androidx.annotation.MainThread
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorAccount
import dev.skomlach.common.storage.SharedPreferenceProvider
import dev.skomlach.common.storage.editProtected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.util.WeakHashMap

/** Kotlin import for the existing verdict. The JVM type stays unchanged for existing clients. */
typealias BehaviorVerdict = dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorVerdict

enum class CredentialProfileState { EMPTY, LEARNING, READY, UNSTABLE, UNAVAILABLE }

class CredentialProfileStatus internal constructor(
    val state: CredentialProfileState,
    val trustedVisits: Int
) {
    /** A frozen but unstable profile requires an explicit reset, not more samples. */
    val remainingVisits: Int? get() = if (state == CredentialProfileState.UNAVAILABLE) null
        else CredentialGuard.REQUIRED_VISITS - trustedVisits
}

/** Timing evidence for the host. No verdict authenticates the user or starts another flow. */
class CredentialAssessment internal constructor(
    val status: CredentialStatus,
    val trustedVisits: Int,
    /** Discard the entire result. The originating attempt expired or lost ownership. */
    val isStale: Boolean
) {
    internal constructor(status: CredentialStatus, trustedVisits: Int) : this(status, trustedVisits, false)

    val verdict: BehaviorVerdict get() = when (status) {
        CredentialStatus.FAMILIAR -> BehaviorVerdict.RECOGNIZED
        CredentialStatus.UNUSUAL -> BehaviorVerdict.REJECTED
        else -> BehaviorVerdict.INSUFFICIENT_DATA
    }
}

internal interface CredentialStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun erase(keys: List<String>)
}

private object ProtectedCredentials : CredentialStore {
    private val preferences get() = SharedPreferenceProvider.getProtectedPreferences("behavior.credential.v1")
    override fun read(key: String) = preferences.getString(key, null)
    override fun write(key: String, value: String) = preferences.editProtected { putString(key, value) }
    override fun erase(keys: List<String>) = preferences.editProtected { keys.forEach { remove(it) } }
}

/**
 * One guard per unlock operation, shared across retries and entry screens. Use opaque, local,
 * non-secret IDs. Never pass the credential, its hash or an email. The host owns consent,
 * credential checks, follow-up actions and the final unlock.
 * [isCurrent] must check consent, account, credential revision and session on the main thread.
 */
@MainThread
class CredentialGuard internal constructor(
    owner: String, revision: String,
    internal val isCurrent: () -> Boolean,
    internal val store: CredentialStore,
    internal val clock: () -> Long
) : AutoCloseable {
    companion object {
        const val REQUIRED_VISITS: Int = CredentialRhythm.VISITS
        // Main-thread registry. An idle scope must not keep a host or its views alive.
        private val guards = WeakHashMap<CredentialGuard, Unit>()
        private val erasing = mutableSetOf<String>()
    }
    constructor(owner: String, revision: String, isCurrent: () -> Boolean) :
        this(owner, revision, isCurrent, ProtectedCredentials, SystemClock::elapsedRealtime)

    init {
        require(BehaviorAccount.validate(owner) != null && BehaviorAccount.validate(revision) != null)
    }

    private val prefix = "$owner:$revision:"
    @Volatile internal var revoked = false
        private set
    private var active: CredentialTypingSession? = null
    private var closed = false

    init {
        check(Looper.myLooper() == Looper.getMainLooper())
        guards[this] = Unit
    }

    internal fun key(channel: CredentialChannel, cells: Boolean = false) =
        prefix + channel.name + if (cells) ":cells" else ""

    private fun available() = !closed && isCurrent() && !closed && prefix !in erasing

    fun begin(channel: CredentialChannel): CredentialTypingSession {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(available())
        active?.close()
        return CredentialTypingSession(this, channel, key(channel)).also { active = it }
    }

    fun bindPin(vararg fields: EditText): CredentialTypingSession =
        bind(CredentialChannel.pin(fields.size), fields)

    fun bindPassword(field: EditText): CredentialTypingSession = bind(CredentialChannel.EDITOR, arrayOf(field))

    private fun bind(channel: CredentialChannel, fields: Array<out EditText>): CredentialTypingSession {
        val session = begin(channel)
        try {
            session.bind(*fields)
            return session
        } catch (failure: Throwable) {
            session.close()
            throw failure
        }
    }

    internal fun current(session: CredentialTypingSession) = available() && active === session

    /** Read the keypad, password editor or physical keyboard profile without starting capture. */
    suspend fun getProfileStatus(channel: CredentialChannel): CredentialProfileStatus =
        profileStatus(channel, cells = false)

    /** Separate single-character fields have a different rhythm from keypad presses. */
    suspend fun getPinFieldsProfileStatus(size: Int): CredentialProfileStatus =
        profileStatus(CredentialChannel.pin(size), cells = true)

    private suspend fun profileStatus(channel: CredentialChannel, cells: Boolean): CredentialProfileStatus {
        check(Looper.myLooper() == Looper.getMainLooper())
        val model = if (available()) readProfile(channel, key(channel, cells))?.second else null
        if (model == null || !available()) return CredentialProfileStatus(CredentialProfileState.UNAVAILABLE, 0)
        val state = when {
            model.visits == 0 -> CredentialProfileState.EMPTY
            !model.frozen -> CredentialProfileState.LEARNING
            model.ready -> CredentialProfileState.READY
            else -> CredentialProfileState.UNSTABLE
        }
        return CredentialProfileStatus(state, model.visits)
    }

    internal suspend fun readProfile(channel: CredentialChannel, key: String) = withContext(Dispatchers.IO) {
        try {
            val raw = synchronized(store) { store.read(key) }
            raw to CredentialRhythm.decode(channel, raw)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    /** Revoke the current scope, including other pending captures, before dropping this revision. */
    suspend fun forget() {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(erasing.add(prefix))
        try {
            guards.keys.toList().filter { it.prefix == prefix && it.store === store }.forEach {
                it.revoked = true
                it.close()
            }
            val keys = CredentialChannel.entries.flatMap {
                if (it.digits == 0) listOf(key(it)) else listOf(key(it), key(it, cells = true))
            }
            withContext(Dispatchers.IO + NonCancellable) {
                synchronized(store) { store.erase(keys) }
            }
        } finally {
            erasing.remove(prefix)
        }
    }

    override fun close() {
        closed = true
        active?.close()
        active = null
    }
}
