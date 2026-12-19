package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

import android.os.Parcel
import android.graphics.RectF
import android.os.Binder
import android.os.CancellationSignal
import android.os.IBinder
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MiuifaceTest {
    private class EnrollmentService : Binder() {
        val authenticationStarted = CountDownLatch(1)
        val authenticationCancelled = CountDownLatch(1)
        val tokens = mutableListOf<IBinder>()
        val receivers = mutableListOf<IBinder>()
        val cancellations = mutableListOf<IBinder>()

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface("miui.face.FaceService")
            val token = requireNotNull(data.readStrongBinder())
            when (code) {
                3 -> authenticationStarted.countDown()
                4 -> authenticationCancelled.countDown()
                5 -> {
                    tokens += token
                    data.createByteArray()
                    data.readInt()
                    receivers += requireNotNull(data.readStrongBinder())
                }
                6 -> cancellations += token
                else -> return false
            }
            reply?.writeNoException()
            if (code == 3) reply?.writeInt(0)
            return true
        }

        fun error(index: Int, error: Int) = event(index, 205) {
            writeInt(error)
            writeInt(0)
            writeLong(42)
        }

        fun progress(index: Int, remaining: Int) = event(index, 201) {
            writeLong(42)
            writeInt(3)
            writeInt(remaining)
            writeInt(7)
        }

        private fun event(index: Int, code: Int, payload: Parcel.() -> Unit) {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken("receiver.FaceService")
                data.payload()
                assertTrue(receivers[index].transact(code, data, null, 0))
            } finally {
                data.recycle()
            }
        }
    }

    private fun managerWith(service: IBinder) = MiuiFaceManagerImpl().also { manager ->
        MiuiFaceManagerImpl::class.java.getDeclaredField("mMiuiFaceService").apply {
            isAccessible = true
            set(manager, service)
        }
    }

    private fun MiuiFaceManagerImpl.startEnrollment(errors: MutableList<Int>): CancellationSignal {
        val signal = CancellationSignal()
        val callback = object : IMiuiFaceManager.EnrollmentCallback() {
            override fun onEnrollmentError(errMsgId: Int, errString: CharSequence?) {
                errors += errMsgId
            }
        }
        enroll(null, signal, 0, callback, null, null, RectF(), 500)
        return signal
    }

    @Implements(CancellationSignal::class)
    class SignalShadow {
        @RealObject lateinit var signal: CancellationSignal
        var beforeClear: (() -> Unit)? = null

        @Implementation
        fun setOnCancelListener(listener: CancellationSignal.OnCancelListener?) {
            if (listener == null) beforeClear?.invoke()
            Shadow.directlyOn<Unit, CancellationSignal>(signal, CancellationSignal::class.java, "setOnCancelListener",
                ClassParameter.from(CancellationSignal.OnCancelListener::class.java, listener))
        }
    }

    @Test @Config(shadows = [SignalShadow::class])
    fun enrollmentCleanupCannotDetachAuthenticationOnReusedSignal() {
        val service = EnrollmentService()
        val manager = managerWith(service)
        val errors = mutableListOf<Int>()
        val signal = manager.startEnrollment(errors)
        val start = FutureTask {
            manager.authenticate(signal, 0, object : IMiuiFaceManager.AuthenticationCallback() {}, null, 500)
        }
        Shadow.extract<SignalShadow>(signal).beforeClear = {
            // Pause the actual terminal cleanup after it has retired the enrollment.
            // Let authentication finish registration or block on the cleanup thread's monitor.
            val worker = Thread(start).apply { isDaemon = true; start() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!start.isDone) {
                if (worker.state == Thread.State.BLOCKED &&
                    worker.stackTrace.firstOrNull()?.methodName == "authenticate") break
                check(System.nanoTime() < deadline) { "Authentication registration stalled" }
                worker.join(5)
            }
        }
        service.error(0, 2003)
        shadowOf(Looper.getMainLooper()).idle()
        start.get(3, TimeUnit.SECONDS)
        assertEquals(listOf(2003), errors)
        assertTrue(service.authenticationStarted.await(3, TimeUnit.SECONDS))
        signal.cancel()
        assertTrue("Authentication must receive cancellation", service.authenticationCancelled.await(3, TimeUnit.SECONDS))
    }

    @Test fun queuedAndLateErrorsCannotReachReplacement() {
        val service = EnrollmentService()
        val manager = managerWith(service)
        val errors = mutableListOf<Int>()
        manager.startEnrollment(errors)
        service.error(0, 2001)
        val current = manager.startEnrollment(errors)
        service.error(0, 2002)
        service.error(1, 2003)
        service.error(1, 2003)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(2003), errors)
        val before = service.cancellations.toList()
        current.cancel()
        assertEquals(before, service.cancellations)
    }

    @Test fun onlyCurrentSignalCanCancelItsOwnEnrollment() {
        val service = EnrollmentService()
        val manager = managerWith(service)
        val errors = mutableListOf<Int>()
        val old = manager.startEnrollment(errors)
        val current = manager.startEnrollment(errors)
        val before = service.cancellations.toList()
        old.cancel()
        assertEquals(before, service.cancellations)
        assertNotSame(service.tokens[0], service.tokens[1])
        current.cancel()
        assertEquals(before + service.tokens[1], service.cancellations)
        service.error(1, 2003)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty())
    }

    @Test fun onlyFinalProgressRetiresTheMatchingEnrollment() {
        val service = EnrollmentService()
        val manager = managerWith(service)
        val errors = mutableListOf<Int>()
        manager.startEnrollment(errors)
        service.progress(0, 1)
        service.error(0, 2001)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(2001), errors)
        val current = manager.startEnrollment(errors)
        service.progress(1, 0)
        service.error(1, 2002)
        shadowOf(Looper.getMainLooper()).idle()
        current.cancel()
        assertEquals(listOf(2001), errors)
        assertTrue(service.cancellations.isEmpty())
    }

    @Test fun rejectedEnrollmentReportsOneErrorAndReleasesCancellation() {
        val calls = mutableListOf<Int>()
        val service = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                calls += code
                return false
            }
        }
        val errors = mutableListOf<Int>()
        val signal = managerWith(service).startEnrollment(errors)
        signal.cancel()
        assertEquals(listOf(5), calls)
        assertEquals(listOf(2100), errors)
    }

    @Test fun parcelPreservesMissingEmptyAndNamedTemplates() {
        for (name in listOf(null, "", "Face")) {
            val parcel = Parcel.obtain()
            try {
                Miuiface(name, 3, 4, 5).writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                val result = Miuiface.CREATOR.createFromParcel(parcel)
                assertEquals(name, result.name)
                assertEquals(3, result.groupId)
                assertEquals(4, result.miuifaceId)
                assertEquals(5L, result.deviceId)
            } finally {
                parcel.recycle()
            }
        }
    }
}
