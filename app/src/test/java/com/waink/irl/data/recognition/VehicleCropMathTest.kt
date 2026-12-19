package com.waink.irl.data.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleCropMathTest {

    @Test
    fun selectBestVehicleCrop_prefersCenterTargetAndAppliesPaddedHighResProjection() {
        val candidates = listOf(
            // Larger, higher-confidence foreground truck off to the left
            LocalVehicleCandidate(
                label = "truck",
                score = 0.98f,
                left = 0f,
                top = 60f,
                right = 340f,
                bottom = 440f
            ),
            // Smaller, lower-confidence car dead-center on the viewfinder crosshair (320, 225)
            LocalVehicleCandidate(
                label = "car",
                score = 0.72f,
                left = 200f,
                top = 150f,
                right = 440f,
                bottom = 330f
            )
        )

        val selection = VehicleCropMath.selectBestVehicleCrop(
            candidates = candidates,
            detectWidth = 640,
            detectHeight = 480,
            targetWidth = 2400,
            targetHeight = 1800,
            paddingFraction = 0.10f
        )

        assertNotNull(selection)
        assertEquals("car", selection!!.label)
        val crop = selection.cropRect
        // Raw center car in 2400x1800 is [750..1650] (w=900) x [562.5..1237.5] (h=675)
        // With 10% padding: left~660, right~1740 (w~1080), top~495, bottom~1305 (h~810)
        assertTrue(crop.left in 650..670)
        assertTrue(crop.width in 1070..1090)
        assertTrue(crop.top in 490..500)
        assertTrue(crop.height in 800..820)

        // Normalized box matches the exact padded cropRect uploaded to the vision model (0..1000)
        assertEquals(275, selection.normalizedVehicleBox.xmin)
        assertEquals(725, selection.normalizedVehicleBox.xmax)
        assertEquals(275, selection.normalizedVehicleBox.ymin)
        assertEquals(725, selection.normalizedVehicleBox.ymax)
    }

    @Test
    fun selectBestVehicleCrop_rejectsBicyclesAndNonVehicles() {
        val candidates = listOf(
            LocalVehicleCandidate("bicycle", 0.95f, 100f, 100f, 400f, 350f),
            LocalVehicleCandidate("bird", 0.99f, 200f, 150f, 360f, 300f),
            LocalVehicleCandidate("person", 0.90f, 150f, 50f, 350f, 400f)
        )

        val selection = VehicleCropMath.selectBestVehicleCrop(
            candidates = candidates,
            detectWidth = 640,
            detectHeight = 480,
            targetWidth = 2400,
            targetHeight = 1800
        )

        assertNull(selection)
    }

    @Test
    fun selectBestVehicleCrop_clampsPaddingWithinImageBounds() {
        val candidates = listOf(
            LocalVehicleCandidate("truck", 0.88f, 5f, 5f, 635f, 475f)
        )

        val selection = VehicleCropMath.selectBestVehicleCrop(
            candidates = candidates,
            detectWidth = 640,
            detectHeight = 480,
            targetWidth = 1920,
            targetHeight = 1440
        )

        assertNotNull(selection)
        val crop = selection!!.cropRect
        assertEquals(0, crop.left)
        assertEquals(0, crop.top)
        assertEquals(1920, crop.left + crop.width)
        assertEquals(1440, crop.top + crop.height)
        assertEquals(0, selection.normalizedVehicleBox.xmin)
        assertEquals(0, selection.normalizedVehicleBox.ymin)
        assertEquals(1000, selection.normalizedVehicleBox.xmax)
        assertEquals(1000, selection.normalizedVehicleBox.ymax)
    }
}
