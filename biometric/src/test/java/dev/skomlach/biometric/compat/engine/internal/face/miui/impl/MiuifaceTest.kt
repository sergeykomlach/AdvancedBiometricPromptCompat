package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MiuifaceTest {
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
