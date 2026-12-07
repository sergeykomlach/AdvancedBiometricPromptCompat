package dev.skomlach.biometric.compat

import android.app.Activity
import android.os.Build
import android.util.AtomicFile
import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.HostMode
import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.WindowMode
import dev.skomlach.biometric.compat.utils.CheckBiometricUI
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.multiwindow.MultiWindowSupport
import org.json.JSONObject
import java.io.File

/**
 * Explicitly verified presentation contract for this installation and platform runtime.
 * Not learned from authentication success, sensor placement, focus, or elapsed time.
 * Stored outside Android backup; firmware/SystemUI updates invalidate the record.
 */
object FrameworkFingerprintUiProfile {
    enum class WindowMode {
        FULLSCREEN,
        /** Split-screen and all other non-Bubble multi-window modes supported by the integration. */
        MULTI_WINDOW,
        APP_BUBBLE
    }

    internal enum class HostMode(val profileMode: WindowMode? = null) {
        FULLSCREEN(WindowMode.FULLSCREEN),
        MULTI_WINDOW(WindowMode.MULTI_WINDOW),
        APP_BUBBLE(WindowMode.APP_BUBBLE),
        AMBIGUOUS_MULTI_WINDOW,
        UNKNOWN
    }

    private fun file(mode: WindowMode? = null): AtomicFile {
        val suffix = mode?.name?.lowercase()?.let { "-$it" }.orEmpty()
        return AtomicFile(File(AndroidContext.appContext.noBackupFilesDir, "framework-fingerprint-ui$suffix.json"))
    }

    @Suppress("DEPRECATION")
    private fun runtimeKey(): String? = runCatching {
        val context = AndroidContext.appContext
        val pkg = CheckBiometricUI.getBiometricUiPackage(context)
        val info = context.packageManager.getPackageInfo(pkg, 0)
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        listOf("1", Build.FINGERPRINT, Build.VERSION.SDK_INT, pkg, version, info.lastUpdateTime).joinToString("\n")
    }.getOrNull()

    /** An all-window override. Verify the framework UI in each supported host mode before using it. */
    @JvmStatic
    @Synchronized
    fun setVerifiedOwner(owner: AuthenticationUiOwner): Boolean = writeOwner(null, owner)

    /** Record the verified framework UI for one host mode. UNKNOWN removes that mode's record. */
    @JvmStatic
    @Synchronized
    fun setVerifiedOwner(mode: WindowMode, owner: AuthenticationUiOwner): Boolean = writeOwner(mode, owner)

    private fun writeOwner(mode: WindowMode?, owner: AuthenticationUiOwner): Boolean = runCatching {
        val target = file(mode)
        if (owner == AuthenticationUiOwner.UNKNOWN) {
            target.delete()
            return@runCatching true
        }
        val key = runtimeKey() ?: return@runCatching false
        val record = JSONObject().put("runtime", key).put("owner", owner.name)
        val stream = target.startWrite()
        try {
            stream.write(record.toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (error: Throwable) {
            target.failWrite(stream)
            throw error
        }
        true
    }.getOrDefault(false)

    @JvmStatic
    @Synchronized
    fun getVerifiedOwner(): AuthenticationUiOwner = readOwner(null, lazy(::runtimeKey))

    @JvmStatic
    fun getVerifiedOwner(mode: WindowMode): AuthenticationUiOwner = readVerifiedOwners().ownerFor(mode)

    @Synchronized
    internal fun readVerifiedOwners(): VerifiedFrameworkFingerprintUiOwners {
        val runtime = lazy(LazyThreadSafetyMode.NONE, ::runtimeKey)
        return VerifiedFrameworkFingerprintUiOwners(
            allWindows = readOwner(null, runtime),
            byWindow = WindowMode.entries.associateWith { readOwner(it, runtime) }
        )
    }

    private fun readOwner(mode: WindowMode?, runtime: Lazy<String?>): AuthenticationUiOwner = runCatching {
        val record = JSONObject(file(mode).readFully().toString(Charsets.UTF_8))
        resolveRecordedFingerprintUiOwner(runtime.value, record.optString("runtime"), record.optString("owner"))
    }.getOrDefault(AuthenticationUiOwner.UNKNOWN)
}

internal data class VerifiedFrameworkFingerprintUiOwners(
    val allWindows: AuthenticationUiOwner,
    val byWindow: Map<WindowMode, AuthenticationUiOwner>
) {
    fun ownerFor(mode: WindowMode?): AuthenticationUiOwner =
        mode?.let(byWindow::get)?.takeUnless { it == AuthenticationUiOwner.UNKNOWN } ?: allWindows

    fun ownerFor(mode: HostMode): AuthenticationUiOwner {
        if (mode != HostMode.AMBIGUOUS_MULTI_WINDOW) return ownerFor(mode.profileMode)
        val multiWindowOwner = ownerFor(WindowMode.MULTI_WINDOW)
        return multiWindowOwner.takeIf { it == ownerFor(WindowMode.APP_BUBBLE) } ?: AuthenticationUiOwner.UNKNOWN
    }
}

internal fun resolveFrameworkFingerprintWindowMode(
    host: Activity?,
    inBubbleTask: Boolean = false,
    declaredMode: WindowMode? = null
): HostMode = if (host == null) HostMode.UNKNOWN else resolveFrameworkFingerprintWindowMode(
    inMultiWindow = host.isInMultiWindowMode,
    inBubbleTask = MultiWindowSupport.get(host, inBubbleTask).isLaunchedFromBubble,
    inPictureInPicture = host.isInPictureInPictureMode,
    declaredMode = declaredMode
)

internal fun resolveFrameworkFingerprintWindowMode(
    inMultiWindow: Boolean,
    inBubbleTask: Boolean,
    inPictureInPicture: Boolean,
    declaredMode: WindowMode? = null
): HostMode = when {
    inPictureInPicture -> HostMode.UNKNOWN
    inBubbleTask -> HostMode.APP_BUBBLE
    !inMultiWindow -> HostMode.FULLSCREEN
    // Android can reparent an Activity into an App Bubble without changing its launch flag.
    declaredMode == WindowMode.APP_BUBBLE -> HostMode.APP_BUBBLE
    declaredMode == WindowMode.MULTI_WINDOW -> HostMode.MULTI_WINDOW
    else -> HostMode.AMBIGUOUS_MULTI_WINDOW
}

internal fun resolveRecordedFingerprintUiOwner(current: String?, recorded: String?, owner: String?): AuthenticationUiOwner {
    if (current.isNullOrEmpty() || current != recorded) return AuthenticationUiOwner.UNKNOWN
    return AuthenticationUiOwner.entries.firstOrNull { it.name == owner } ?: AuthenticationUiOwner.UNKNOWN
}
