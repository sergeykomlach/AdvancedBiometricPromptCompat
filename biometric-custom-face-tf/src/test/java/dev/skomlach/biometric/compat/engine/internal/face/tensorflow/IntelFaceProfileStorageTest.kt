package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Bundle
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.IFrameProvider
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class IntelFaceProfileStorageTest {
    @Test
    fun onlyPublishedIntelEnrollmentRetiresLegacyTemplatesWithoutResettingLockouts() {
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
            fun readPublishedSnapshot() {
                val task = FutureTask { manager.getEnrollmentSnapshot() }
                Thread(task).start()
                assertTrue(task.get(5, TimeUnit.SECONDS) is
                    dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment.Available)
            }
            assertFalse(manager.requiresDeviceCredentialForEnrollment())
            assertTrue(manager.getEnrolls().isEmpty())
            assertFalse(manager.hasEnrolledBiometric())
            assertFalse(intel.contains(REGISTERED_TEMPLATES_PREF_KEY))
            assertNull(manager.getLockoutError())
            intel.edit().putInt(lockoutCount, Int.MAX_VALUE).commit()
            assertEquals(CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT, manager.getLockoutError())
            manager.resetPermanentLockOut()
            assertNull(manager.getLockoutError())
            assertThrows(IllegalArgumentException::class.java) {
                model.registerNew("sameName", recognition(192))
            }
            assertFalse(intel.contains(REGISTERED_TEMPLATES_PREF_KEY))
            val transaction = UUID.randomUUID().toString().replace("-", "")
            // The library's process-wide Application can outlive an individual Robolectric
            // test. Use the actual commit reader's directory to avoid abandoned-ID recovery.
            val marker = File(AndroidContext.appContext.noBackupFilesDir, "biometric-enrollments/$transaction")
            marker.parentFile!!.mkdirs()
            marker.writeText("incomplete")
            val staged = "__abpc_enroll_v1_${transaction}_1"
            val crop = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(model.registerNew(staged, recognition(256).also { it.crop = crop }))
            } finally {
                crop.recycle()
            }
            assertFalse(intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null).orEmpty().contains("\"crop\""))
            assertEquals(setOf(staged), readIntelFaceEnrollmentIds(intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null)))
            assertTrue(manager.getEnrolls().isEmpty())
            readPublishedSnapshot()
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            assertFalse(manager.requiresDeviceCredentialForEnrollment())

            manager.remove(manager.getEnrollBundle(staged))
            assertTrue(model.getEnrolls().isEmpty())
            assertTrue(manager.getEnrolls().isEmpty())
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            // An earlier Intel profile must not authorize cleanup for an uncommitted replacement.
            assertTrue(model.registerNew("sameName", recognition(256)))
            shadowOf(context.packageManager).addPermissionInfo(PermissionInfo().apply {
                name = Manifest.permission.CAMERA
                protectionLevel = PermissionInfo.PROTECTION_DANGEROUS
            })
            shadowOf(context).grantPermissions(Manifest.permission.CAMERA)
            assertTrue(manager.hasEnrolledBiometric())
            shadowOf(context).denyPermissions(Manifest.permission.CAMERA)
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.CAMERA))
            assertFalse(dev.skomlach.common.permissions.PermissionUtils.INSTANCE.hasSelfPermissions(Manifest.permission.CAMERA))
            assertTrue(manager.hasEnrolledBiometric())
            readPublishedSnapshot()
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            intel.edit().putInt("failed_attempts", 2).commit()
            val replacement = "__abpc_enroll_v1_${transaction}_2"
            assertTrue(model.registerNew(replacement, recognition(256)))
            assertEquals(setOf(replacement), intel.getStringSet("legacy_cleanup_ids", null))
            manager.remove(Bundle().apply { putBoolean(TensorFlowFaceUnlockManager.IS_ENROLLMENT_KEY, true) })
            manager.remove(Bundle())
            manager.remove(Bundle().apply { putString(TensorFlowFaceUnlockManager.ENROLLMENT_TAG_KEY, " ") })
            val first = manager.getEnrollBundle("same/name").getString(TensorFlowFaceUnlockManager.ENROLLMENT_TAG_KEY)
            val second = manager.getEnrollBundle("same:name").getString(TensorFlowFaceUnlockManager.ENROLLMENT_TAG_KEY)
            assertTrue(first != null && second != null && first != second)
            assertEquals(setOf("sameName"), model.getEnrolls())
            readPublishedSnapshot()
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            marker.writeText(replacement)
            assertTrue(TFLiteObjectDetectionAPIModel.hasPendingLegacyCleanup())
            var attemptedDelete = false
            cache[legacyNamespace] = object : SharedPreferences by legacy {
                override fun edit(): SharedPreferences.Editor {
                    attemptedDelete = true
                    throw ProtectedStorageUnavailableException()
                }
            }
            readPublishedSnapshot()
            assertTrue(attemptedDelete)
            assertEquals(legacyJson, legacy.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            assertEquals(setOf(replacement), intel.getStringSet("legacy_cleanup_ids", null))
            cache[legacyNamespace] = legacy
            readPublishedSnapshot()
            assertFalse(legacy.contains(REGISTERED_TEMPLATES_PREF_KEY))
            assertFalse(TFLiteObjectDetectionAPIModel.hasPendingLegacyCleanup())
            assertEquals(setOf("sameName", replacement), manager.getEnrolls().toSet())
            // Session cleanup must discard the decoded copy without changing storage.
            val payload = intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null)
            @Suppress("UNCHECKED_CAST")
            val templates = TFLiteObjectDetectionAPIModel::class.java.getDeclaredField("templateCache")
                .apply { isAccessible = true }.get(model) as FaceTemplateCache<Map<String?, SimilarityClassifier.Recognition?>>
            val cached = templates.snapshot().getValue(replacement)?.extra as Array<*>
            val vector = cached.single() as FloatArray
            assertTrue(vector.any { it != 0f })
            model.clearCaptureData()
            assertTrue(vector.all { it == 0f })
            assertEquals(payload, intel.getString(REGISTERED_TEMPLATES_PREF_KEY, null))
            assertEquals(setOf("sameName", replacement), model.getEnrolls())
            assertEquals(2, intel.getInt("failed_attempts", 0))
            assertEquals(Int.MAX_VALUE, legacy.getInt(lockoutCount, 0))

            manager.remove(manager.getEnrollBundle(replacement))
            legacy.edit().putString(REGISTERED_TEMPLATES_PREF_KEY, legacyJson).commit()
            manager.remove(Bundle().apply { putString(TensorFlowFaceUnlockManager.ENROLLMENT_TAG_KEY, "sameName") })
            assertTrue(model.getEnrolls().isEmpty())
            assertFalse(TFLiteObjectDetectionAPIModel.hasLegacyStoredTemplates())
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
    fun unreadableLegacyPayloadStillIndicatesReenrollment() {
        assertTrue(hasLegacyFaceEnrollmentState("not readable as JSON"))
        assertTrue(hasLegacyFaceEnrollmentState("""{"previous":{"id":"face"}}"""))
        assertFalse(hasLegacyFaceEnrollmentState("{}"))
        assertFalse(hasLegacyFaceEnrollmentState(null))
    }
}
