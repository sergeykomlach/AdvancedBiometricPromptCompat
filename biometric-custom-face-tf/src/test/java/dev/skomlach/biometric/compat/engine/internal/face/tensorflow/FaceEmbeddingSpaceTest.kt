package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceEmbeddingSpaceTest {
    private val intel = FaceEmbeddingSpace.INTEL

    @Test
    fun gpuDistanceNearTheMatchLockoutOrIdentityBoundaryRequiresCpu() {
        val maximum = 0.98f
        val grace = 0.10f
        assertTrue(intelMatchNeedsCpu(0.97995f, 1.3f, maximum, grace))
        assertTrue(intelMatchNeedsCpu(1.08005f, 1.3f, maximum, grace))
        assertTrue(intelMatchNeedsCpu(0.6f, 0.60015f, maximum, grace))
        assertFalse(intelMatchNeedsCpu(0.6f, 0.601f, maximum, grace))
        assertFalse(intelMatchNeedsCpu(1.3f, Float.POSITIVE_INFINITY, maximum, grace))
    }

    @Test
    fun rgbChannelNormalizationAndUnitVectorsFollowTheIntelContract() {
        assertEquals(-1f, intel.normalizeChannel(0), 0f)
        assertEquals(1f, intel.normalizeChannel(255), 0f)
        assertEquals(1f / 255f, intel.normalizeChannel(128), 0.000001f)

        val query = FloatArray(256).also { it[0] = 3f; it[1] = 4f }
        val profile = FloatArray(256).also { it[0] = 6f; it[1] = 8f }
        assertTrue(intel.prepareEmbedding(query))
        assertTrue(intel.prepareEmbedding(profile))
        assertEquals(0.6f, query[0], 0.000001f)
        assertEquals(0.8f, query[1], 0.000001f)
        assertTrue(query.contentEquals(profile))
    }

    @Test
    fun invalidModelOutputsDoNotProduceUsableIntelEmbeddings() {
        assertFalse(intel.prepareEmbedding(FloatArray(192) { 1f }))
        assertFalse(intel.prepareEmbedding(FloatArray(256)))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFalse(intel.prepareEmbedding(FloatArray(256) { bad }))
        }
    }

    @Test
    fun intelMembershipRejectsForeignOrMalformedProfilesWithoutChangingLegacyMembership() {
        fun payload(values: List<Any>, marker: String?): String = JSONObject().put(
            "face_1",
            JSONObject()
                .put("id", "old_id")
                .put("title", "Face")
                .put("distance", 0.0)
                .put("location", JSONObject(mapOf("left" to 0, "top" to 0, "right" to 0, "bottom" to 0)))
                .put(FACE_EMBEDDING_MODEL_KEY, marker)
                .put("extra", JSONArray().put(JSONArray(values)))
        ).toString()

        val legacy = payload(List(192) { 1.0 }, null)
        val expected = setOf("face_1")
        assertEquals(expected, readStoredFaceEnrollmentIds(legacy))
        assertFalse(hasUsableIntelFaceEnrollment(legacy, true))

        val valid = payload(List(256) { 1.0 }, intel.modelId)
        assertEquals(expected, readIntelFaceEnrollmentIds(valid))
        assertFalse(hasUsableIntelFaceEnrollment(valid, false))
        assertTrue(hasUsableIntelFaceEnrollment(valid, true))
        assertFalse(hasUsableIntelFaceEnrollment(valid.replace("face_1", "  "), true))
        assertFalse(hasUsableIntelFaceEnrollment(payload(List(256) { 1.0 }, "different-model"), true))
        assertFalse(hasUsableIntelFaceEnrollment(payload(List(256) { "1.0" }, intel.modelId), true))
        assertFalse(hasUsableIntelFaceEnrollment(payload(List(256) { 0.0 }, intel.modelId), true))
        assertFalse(hasUsableIntelFaceEnrollment(payload(List(192) { 1.0 }, intel.modelId), true))
    }
}
