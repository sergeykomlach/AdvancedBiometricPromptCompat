package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkScope
import java.util.concurrent.atomic.AtomicReference

/** The SDK allocates up to 2048 bytes. Extraction may supply a shorter payload.
 * Historical v1 records contain the complete output buffer. Never truncate or pad an input. */
internal object ZkTemplate {
    const val CAPACITY = 2048
    private const val MAX_BASE64_LENGTH = (CAPACITY + 2) / 3 * 4
    private val BASE64 = Regex("[A-Za-z0-9+/]+={0,2}")

    fun validSize(size: Int) = size in 1..CAPACITY

    fun checked(bytes: ByteArray): ByteArray {
        require(validSize(bytes.size)) { "Invalid fingerprint template size" }
        return bytes
    }

    fun decode(value: String, decodeBase64: (String) -> ByteArray): ByteArray {
        require(value.length in 4..MAX_BASE64_LENGTH && value.length % 4 == 0 &&
            BASE64.matches(value)) { "Invalid encoded fingerprint template" }
        return checked(decodeBase64(value))
    }
}

/** Routes vendor callbacks to the native worker without carrying them into a later session. */
internal class ZkFingerCaptureSession(
    onInvalidated: (ZkFingerCaptureSession) -> Unit = {},
    private val operation: SoftwareBiometricWorkSession =
        SoftwareBiometricWorkScope(nonBlockingCancellation = true).newSession(),
    private val enqueue: (() -> Unit) -> Unit
) {
    private val delivery = SoftwareBiometricWorkSession()
    private val invalidationCallback = AtomicReference<((ZkFingerCaptureSession) -> Unit)?>(onInvalidated)

    val isActive: Boolean get() = operation.isActive

    // Bind at registration time; never look up the manager's mutable current session
    // from a vendor callback (the vendor can invoke it after close()).
    fun <T> bind(consume: (T) -> Unit): (T) -> Unit = { value -> post { consume(value) } }

    fun bind(action: () -> Unit): () -> Unit = { post(action) }

    fun bindTemplate(onInvalid: () -> Unit = {}, consume: (ByteArray) -> Unit): (ByteArray?) -> Unit =
        { template -> postTemplate(template, onInvalid, consume) }

    fun post(action: () -> Unit) {
        if (!isActive) return
        enqueue { if (isActive) action() }
    }

    fun postTemplate(template: ByteArray?, onInvalid: () -> Unit = {}, consume: (ByteArray) -> Unit) {
        if (!isActive) return
        if (template == null || !ZkTemplate.validSize(template.size)) {
            post(onInvalid)
            return
        }
        // Vendor SDKs may reuse the callback buffer as soon as extractOK returns.
        val snapshot = template.copyOf()
        post { consume(snapshot) }
    }

    /** Native inference stays outside this monitor; only short state commits belong inside. */
    fun <T> commit(action: () -> T): T? = operation.runIfActive(action)

    /** SDK cleanup may precede delivery of the terminal result that caused it. */
    fun stopCapture() { operation.cancel() }

    fun postCallback(enqueueResult: (() -> Unit) -> Unit, terminal: Boolean = false, action: () -> Unit) {
        if (!delivery.isActive) return
        enqueueResult {
            if (terminal) {
                if (delivery.complete()) {
                    invalidationCallback.set(null)
                    action()
                }
            } else if (delivery.isActive) {
                action()
            }
        }
    }

    /** Cancel/remove/replacement revokes both future commits and already queued callbacks. */
    fun invalidate(): Boolean {
        operation.cancel()
        val revoked = delivery.cancel()
        if (revoked) invalidationCallback.getAndSet(null)?.invoke(this)
        return revoked
    }
}
