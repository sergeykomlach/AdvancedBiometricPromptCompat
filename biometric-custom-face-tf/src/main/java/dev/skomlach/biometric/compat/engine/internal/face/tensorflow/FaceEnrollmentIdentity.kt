package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

/** One enrollment window on the face worker. Always compare to its first usable frame. */
internal class FaceEnrollmentIdentity {
    private var anchor: FloatArray? = null

    fun accepts(embedding: FloatArray, maximumDistance: Float): Boolean {
        val space = FaceEmbeddingSpace.INTEL
        if (embedding.size != space.dimensions || maximumDistance !in 0.5f..1f) {
            clear()
            return false
        }
        val candidate = embedding.copyOf()
        try {
            val first = anchor
            if (!space.prepareEmbedding(candidate) ||
                (first != null && faceEmbeddingDistance(first, candidate) >= maximumDistance)
            ) {
                clear()
                return false
            }
            if (first == null) anchor = candidate
            return true
        } finally {
            if (candidate !== anchor) candidate.fill(0f)
        }
    }

    fun clear() {
        anchor?.fill(0f)
        anchor = null
    }
}
