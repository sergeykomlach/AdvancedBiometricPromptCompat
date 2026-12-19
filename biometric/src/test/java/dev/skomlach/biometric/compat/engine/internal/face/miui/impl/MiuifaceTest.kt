package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

import android.os.Parcel
import android.graphics.RectF
import android.os.Binder
import android.os.CancellationSignal
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MiuifaceTest {
    @Test fun rejectedEnrollmentReportsOneErrorAndReleasesCancellation() {
        val calls = mutableListOf<Int>()
        val service = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                calls += code
                return false
            }
        }
        val manager = MiuiFaceManagerImpl()
        manager.javaClass.getDeclaredField("mMiuiFaceService").apply {
            isAccessible = true
            set(manager, service)
        }
        val errors = mutableListOf<Int>()
        val callback = object : IMiuiFaceManager.EnrollmentCallback() {
            override fun onEnrollmentError(errMsgId: Int, errString: CharSequence?) {
                errors += errMsgId
            }
        }
        val signal = CancellationSignal()
        manager.enroll(null, signal, 0, callback, null, null, RectF(), 500)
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
