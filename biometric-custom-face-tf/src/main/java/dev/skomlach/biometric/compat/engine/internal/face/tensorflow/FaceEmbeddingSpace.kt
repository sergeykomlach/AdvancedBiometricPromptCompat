package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.sqrt

internal const val FACE_EMBEDDING_MODEL_KEY = "embedding_model"
internal const val MAX_FACE_EMBEDDING_ARRAYS = 4

internal enum class FaceEmbeddingSpace(
    val storageName: String,
    val dimensions: Int,
    val modelId: String? = null
) {
    LEGACY(TFLiteObjectDetectionAPIModel.STORAGE_NAME, 192),
    INTEL(TFLiteObjectDetectionAPIModel.INTEL_STORAGE_NAME, 256, "intel-face-reidentification-retail-0095-v1");

    fun normalizeChannel(channel: Int): Float =
        if (this == INTEL) (channel - 127.5f) / 127.5f else (channel - 128f) / 128f

    /** The Intel cosine score and normalized Euclidean distance rank the same candidates. */
    fun prepareEmbedding(values: FloatArray): Boolean {
        if (values.size != dimensions) return false
        var squaredNorm = 0.0
        for (value in values) {
            if (!value.isFinite()) return false
            squaredNorm += value.toDouble() * value
        }
        if (this == LEGACY) return true
        if (squaredNorm <= 0.0) return false
        val norm = sqrt(squaredNorm)
        for (index in values.indices) {
            values[index] = (values[index] / norm).toFloat()
        }
        return true
    }

    fun readEmbeddings(template: JSONObject): Array<FloatArray>? {
        if (modelId != null && template.opt(FACE_EMBEDDING_MODEL_KEY) != modelId) {
            throw JSONException("Unexpected face embedding model")
        }
        if (this == LEGACY && !template.has("extra")) return null
        val arrays = template.getJSONArray("extra")
        if (arrays.length() > MAX_FACE_EMBEDDING_ARRAYS || (this == INTEL && arrays.length() == 0)) {
            throw JSONException("Invalid number of face embeddings")
        }
        return Array(arrays.length()) { index -> readEmbedding(arrays.getJSONArray(index)) }
    }

    private fun readEmbedding(array: JSONArray): FloatArray {
        if (array.length() != dimensions) throw JSONException("Unexpected face embedding size")
        val values = FloatArray(dimensions) { index ->
            if (this == INTEL) {
                val number = array.get(index) as? Number ?: throw JSONException("Invalid face embedding value")
                number.toFloat()
            } else array.getDouble(index).toFloat()
        }
        if (!prepareEmbedding(values)) throw JSONException("Invalid face embedding")
        return values
    }
}
