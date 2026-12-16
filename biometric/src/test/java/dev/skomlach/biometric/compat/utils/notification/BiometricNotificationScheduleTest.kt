package dev.skomlach.biometric.compat.utils.notification

import android.app.Notification
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_FACE
import dev.skomlach.biometric.compat.BiometricType.BIOMETRIC_FINGERPRINT
import dev.skomlach.biometric.compat.R
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 30, 31, 35])
class BiometricNotificationContentTest {
    @Test
    fun notificationKeepsLocalGuidanceWithoutDelegatingAnyAction() {
        val notification = BiometricNotificationManager.createNotification(BIOMETRIC_FINGERPRINT)
        assertNull(notification.deleteIntent)
        assertNull(notification.contentIntent)
        assertTrue(notification.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertEquals(AndroidContext.appContext.getString(R.string.biometriccompat_biometric_dialog_default_title),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue(!notification.extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank())
    }
}

class BiometricNotificationScheduleTest {
    private val queue = mutableListOf<Pair<Runnable, Long>>()
    private val posted = mutableListOf<BiometricType>()
    private val schedule = BiometricNotificationSchedule(
        post = { task, delay -> queue.add(task to delay) },
        remove = { task -> queue.removeAll { it.first === task } }
    )

    @Test
    fun dismissalBeforeFirstPostAlsoRejectsDequeuedWork() {
        schedule.start(setOf(BIOMETRIC_FACE), null, { true }) { posted.add(it) }
        val dequeued = queue.single().first
        schedule.cancelAll()
        assertTrue(queue.isEmpty())
        dequeued.run()
        assertTrue(posted.isEmpty())
    }

    @Test
    fun multiWindowRepeatOmitsFinishedFactorAndReleasesRequest() {
        schedule.start(setOf(BIOMETRIC_FACE, BIOMETRIC_FINGERPRINT), 500L, { true }) { posted.add(it) }
        assertEquals(listOf(0L, 500L), queue.map { it.second })
        queue.removeAt(0).first.run()
        schedule.cancel(BIOMETRIC_FACE)
        val repeat = queue.single().first
        repeat.run()
        assertTrue(queue.isEmpty())
        repeat.run()
        assertEquals(listOf(BIOMETRIC_FACE, BIOMETRIC_FINGERPRINT, BIOMETRIC_FINGERPRINT), posted)
    }

    @Test
    fun replacedAndInactiveOwnersCannotPost() {
        schedule.start(setOf(BIOMETRIC_FACE), 500L, { true }) { posted.add(it) }
        val old = queue.first().first
        var active = true
        schedule.start(setOf(BIOMETRIC_FINGERPRINT), 500L, { active }) { posted.add(it) }
        old.run()
        queue.removeAt(0).first.run()
        active = false
        queue.single().first.run()
        assertTrue(queue.isEmpty())
        assertEquals(listOf(BIOMETRIC_FINGERPRINT), posted)
    }
}
