package com.waink.irl.data.recognition

import com.waink.irl.domain.model.NormalizedBoundingBox
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameQualityScorerTest {

    @Test
    fun laplacianSharpness_separatesBlurrySoftAndSharpWithoutPrematureSaturation() {
        val cols = 16
        val rows = 16

        // Flat/blurry uniform gray patch
        val blurry = FloatArray(cols * rows) { 128f }
        val blurryScore = FrameQualityScorer.computeLaplacianSharpness(blurry, cols, rows)

        // Soft / slightly out-of-focus edges (moderate contrast steps)
        val soft = FloatArray(cols * rows) { idx ->
            val r = idx / cols
            val c = idx % cols
            if ((r + c) % 2 == 0) 148f else 108f
        }
        val softScore = FrameQualityScorer.computeLaplacianSharpness(soft, cols, rows)

        // Crisp in-focus high-contrast edges
        val sharp = FloatArray(cols * rows) { idx ->
            val r = idx / cols
            val c = idx % cols
            if ((r + c) % 2 == 0) 235f else 20f
        }
        val sharpScore = FrameQualityScorer.computeLaplacianSharpness(sharp, cols, rows)

        assertTrue("Expected soft ($softScore) > blurry ($blurryScore)", softScore > blurryScore + 0.2f)
        assertTrue("Expected sharp ($sharpScore) > soft ($softScore)", sharpScore > softScore + 0.1f)
    }

    @Test
    fun compositeScore_penalizesFramesCapturedDuringCameraShake() {
        val steady = FrameQualityScorer.compositeScore(
            sharpness = 0.75f,
            framing = 0.85f,
            detectorScore = 0.85f,
            frameMotionDelta = 0.005f
        )
        val shaken = FrameQualityScorer.compositeScore(
            sharpness = 0.75f,
            framing = 0.85f,
            detectorScore = 0.85f,
            frameMotionDelta = 0.14f
        )
        assertTrue("Expected steady ($steady) > shaken ($shaken)", steady > shaken + 0.3f)
    }

    @Test
    fun framingScore_prefersCenteredUnclippedVehicleOverEdgeClippedOrTinyBox() {
        val idealCentered = NormalizedBoundingBox(ymin = 250, xmin = 200, ymax = 700, xmax = 800)
        val edgeClipped = NormalizedBoundingBox(ymin = 250, xmin = 0, ymax = 700, xmax = 500)
        val tinyCorner = NormalizedBoundingBox(ymin = 40, xmin = 40, ymax = 120, xmax = 120)

        val idealScore = FrameQualityScorer.scoreFraming(idealCentered)
        val clippedScore = FrameQualityScorer.scoreFraming(edgeClipped)
        val tinyScore = FrameQualityScorer.scoreFraming(tinyCorner)

        assertTrue(idealScore > clippedScore)
        assertTrue(idealScore > tinyScore)
    }
}
