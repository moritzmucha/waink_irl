package com.waink.irl.data.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalVehicleEmbedderTest {

    @Test
    fun cosineSimilarity_computesExpectedScoresForIdenticalOrthogonalAndOppositeVectors() {
        val v = floatArrayOf(0.6f, 0.8f, 0f)
        val sameScaled = floatArrayOf(3f, 4f, 0f)
        val orthogonal = floatArrayOf(0f, 0f, 1f)
        val opposite = floatArrayOf(-0.6f, -0.8f, 0f)

        assertEquals(1f, LocalVehicleEmbedder.cosineSimilarity(v, sameScaled), 1e-5f)
        assertEquals(0f, LocalVehicleEmbedder.cosineSimilarity(v, orthogonal), 1e-5f)
        assertEquals(-1f, LocalVehicleEmbedder.cosineSimilarity(v, opposite), 1e-5f)
    }

    @Test
    fun cosineSimilarity_handlesEmptyZeroAndMismatchedVectorsSafely() {
        assertEquals(0f, LocalVehicleEmbedder.cosineSimilarity(floatArrayOf(), floatArrayOf()), 1e-6f)
        assertEquals(0f, LocalVehicleEmbedder.cosineSimilarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)), 1e-6f)
        assertEquals(0f, LocalVehicleEmbedder.cosineSimilarity(floatArrayOf(1f, 2f), floatArrayOf(1f)), 1e-6f)
    }

    @Test
    fun isSameVehicle_respectsSimilarityThreshold() {
        val anchor = floatArrayOf(1f, 0f, 0f)
        val sameAngle = floatArrayOf(0.8f, 0.6f, 0f) // cos = 0.8
        val differentVehicle = floatArrayOf(0.3f, 0.9539f, 0f) // cos ~ 0.3

        assertTrue(
            LocalVehicleEmbedder.isSameVehicle(
                anchor = anchor,
                candidate = sameAngle,
                threshold = LocalVehicleEmbedder.POST_OCCLUSION_SIMILARITY_THRESHOLD
            )
        )
        assertFalse(
            LocalVehicleEmbedder.isSameVehicle(
                anchor = anchor,
                candidate = differentVehicle,
                threshold = LocalVehicleEmbedder.POST_OCCLUSION_SIMILARITY_THRESHOLD
            )
        )
    }
}
