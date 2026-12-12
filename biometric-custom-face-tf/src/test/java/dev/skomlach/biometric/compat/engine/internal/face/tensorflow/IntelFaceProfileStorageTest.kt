package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Bundle
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.IFrameProvider
import dev.skomlach.common.storage.SharedPreferenceProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class IntelFaceProfileStorageTest {
    @Test
    fun registrationAndRollbackPreserveLegacyProfilesUntilExplicitRemoval() {
        val context = RuntimeEnvironment.getApplication()
        val legacy = context.getSharedPreferences("legacy-face-profile-test", Context.MODE_PRIVATE)
        val intel = context.getSharedPreferences("intel-face-profile-test", Context.MODE_PRIVATE)
        val legacyJson = """{"sameName":{"id":"previousModel"}}"""
        val lockoutCount = "permanent_lockout_count"
        legacy.edit().putString(REGISTERED_TEMPLATES_PREF_KEY, legacyJson)
            .putInt(lockoutCount, Int.MAX_VALUE).commit()
        intel.edit().putString("metadata", "keep").commit()

        @Suppress("UNCHECKED_CAST")
        val cache = SharedPreferenceProvider::class.java.getDeclaredField("protectedPreferencesCache")
            .apply { isAccessible = true }.get(null) as ConcurrentMap<String, SharedPreferences>
        val legacyNamespace = TFLiteObjectDetectionAPIModel.STORAGE_NAME
        val intelNamespace = TFLiteObjectDetectionAPIModel.INTEL_STORAGE_NAME
        val previousLegacy = cache.put(legacyNamespace, legacy)
        val previousIntel = cache.put(intelNamespace, intel)
        val model = TFLiteObjectDetectionAPIModel::class.java.getDeclaredConstructor(
            FaceEmbeddingSpace::class.java,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType
        ).apply { isAccessible = true }.newInstance(FaceEmbeddingSpace.INTEL, 0.98f, 0.08f)

        fun recognition(dimensions: Int) =
            SimilarityClassifier.Recognition("id", "Face", 0f, RectF()).also {
                it.extra = arrayOf(FloatArray(dimensions) { 1f })
            }

        try {
            assertTrue(TFLiteObjectDetectionAPIModel.hasLegacyStoredTemplates())
            assertTrue(model.getEnrolls().isEmpty())
            val manager = TensorFlowFaceUnlockManager(context).apply {
                setFrameProvider(object : IFrameProvider {
                    override fun start(
                        faceDetector: FaceDetector,
                        frameListener: (Bitmap, List<Face>) -> Unit,
                        errorListener: (Int, String) -> Unit
                    ) = Unit

                    override fun stop() = Unit
                    override fun isHardwareSupported() = true
                })
            }
            assertTrue(manager.requiresDeviceCredentialForEnrollment())
            assertNull(manager.getLockoutError())
            intel.edit().putInt(lockoutCount, Int.MAX_VALUE).commit()
            assertEquals(CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT, manager.getLockoutError())
            manager.resetPermanentLockOut()
            assertNull(manager.getLockoutError())
            assertThrows(IllegalArgumentException::class.java) {
                model.registerNew("sameName", recognition(192))
            }
            assertFalse(intel.contains(REGISTERED_TEMPLATES_PREF_KEY))
            val crop = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(model.registerNew("sameName", recognition(256).also { it.crop = crop }))
            } finally {
                crop.recycle()
            }
            assertFalse(intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null).orEmpty().contains("\"crop\""))
            assertEquals(setOf("sameName"), readIntelFaceEnrollmentIds(intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null)))

            manager.remove(manager.getEnrollBundle("sameName"))
            assertTrue(model.getEnrolls().isEmpty())
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            assertTrue(model.registerNew("sameName", recognition(256)))
            manager.remove(Bundle().apply { putBoolean(TensorFlowFaceUnlockManager.IS_ENROLLMENT_KEY, true) })
            assertEquals(setOf("sameName"), model.getEnrolls())
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            assertEquals(Int.MAX_VALUE, legacy.getInt(lockoutCount, 0))

            manager.remove(Bundle().apply { putString(TensorFlowFaceUnlockManager.ENROLLMENT_TAG_KEY, "sameName") })
            assertTrue(model.getEnrolls().isEmpty())
            assertFalse(manager.requiresDeviceCredentialForEnrollment())
            assertEquals(Int.MAX_VALUE, legacy.getInt(lockoutCount, 0))

            legacy.edit().putString(REGISTERED_TEMPLATES_PREF_KEY, legacyJson).commit()
            assertTrue(model.registerNew("sameName", recognition(256)))
            manager.remove(null)
            assertFalse(intel.contains(REGISTERED_TEMPLATES_PREF_KEY))
            assertEquals("keep", intel.getString("metadata", null))
            assertFalse(legacy.contains(REGISTERED_TEMPLATES_PREF_KEY))
            assertFalse(manager.requiresDeviceCredentialForEnrollment())
            assertFalse(legacy.contains(lockoutCount))
        } finally {
            if (previousLegacy == null) cache.remove(legacyNamespace) else cache[legacyNamespace] = previousLegacy
            if (previousIntel == null) cache.remove(intelNamespace) else cache[intelNamespace] = previousIntel
        }
    }

    @Test
    fun corruptedLegacyPayloadStillRequiresIndependentConfirmation() {
        assertTrue(hasLegacyFaceEnrollmentState("not readable as JSON"))
        assertTrue(hasLegacyFaceEnrollmentState("""{"previous":{"id":"face"}}"""))
        assertFalse(hasLegacyFaceEnrollmentState("{}"))
        assertFalse(hasLegacyFaceEnrollmentState(null))
    }
}
