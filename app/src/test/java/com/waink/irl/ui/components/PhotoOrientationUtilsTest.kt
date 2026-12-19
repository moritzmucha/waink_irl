package com.waink.irl.ui.components

import android.view.OrientationEventListener
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoOrientationUtilsTest {

    @Test
    fun deviceOrientationDegreesToSurfaceRotation_mapsAllQuadrantsAndUnknown() {
        assertNull(deviceOrientationDegreesToSurfaceRotation(OrientationEventListener.ORIENTATION_UNKNOWN))

        // Upright portrait
        assertEquals(Surface.ROTATION_0, deviceOrientationDegreesToSurfaceRotation(0))
        assertEquals(Surface.ROTATION_0, deviceOrientationDegreesToSurfaceRotation(35))
        assertEquals(Surface.ROTATION_0, deviceOrientationDegreesToSurfaceRotation(330))

        // Clockwise 90° (reverse landscape) -> Surface.ROTATION_270
        assertEquals(Surface.ROTATION_270, deviceOrientationDegreesToSurfaceRotation(45))
        assertEquals(Surface.ROTATION_270, deviceOrientationDegreesToSurfaceRotation(90))
        assertEquals(Surface.ROTATION_270, deviceOrientationDegreesToSurfaceRotation(134))

        // Upside down -> Surface.ROTATION_180
        assertEquals(Surface.ROTATION_180, deviceOrientationDegreesToSurfaceRotation(135))
        assertEquals(Surface.ROTATION_180, deviceOrientationDegreesToSurfaceRotation(180))
        assertEquals(Surface.ROTATION_180, deviceOrientationDegreesToSurfaceRotation(224))

        // Counter-clockwise 90° (standard landscape) -> Surface.ROTATION_90
        assertEquals(Surface.ROTATION_90, deviceOrientationDegreesToSurfaceRotation(225))
        assertEquals(Surface.ROTATION_90, deviceOrientationDegreesToSurfaceRotation(270))
        assertEquals(Surface.ROTATION_90, deviceOrientationDegreesToSurfaceRotation(314))
    }

    @Test
    fun exifAdjustedAspectRatio_swapsAxesForQuarterTurnOrientations() {
        assertEquals(4f / 3f, exifAdjustedAspectRatio(1600, 1200, ExifInterface.ORIENTATION_NORMAL)!!, 0.0001f)
        assertEquals(4f / 3f, exifAdjustedAspectRatio(1600, 1200, ExifInterface.ORIENTATION_ROTATE_180)!!, 0.0001f)
        assertEquals(3f / 4f, exifAdjustedAspectRatio(1600, 1200, ExifInterface.ORIENTATION_ROTATE_90)!!, 0.0001f)
        assertEquals(3f / 4f, exifAdjustedAspectRatio(1600, 1200, ExifInterface.ORIENTATION_ROTATE_270)!!, 0.0001f)
        assertEquals(3f / 4f, exifAdjustedAspectRatio(1600, 1200, ExifInterface.ORIENTATION_TRANSPOSE)!!, 0.0001f)
        assertEquals(3f / 4f, exifAdjustedAspectRatio(1600, 1200, ExifInterface.ORIENTATION_TRANSVERSE)!!, 0.0001f)
        assertNull(exifAdjustedAspectRatio(0, 1200, ExifInterface.ORIENTATION_NORMAL))
    }

    @Test
    fun shouldFitPhotoToViewport_fitsMismatchedOrientationsAndCropsMatchingOnes() {
        // Landscape photo on portrait screen -> Fit
        assertTrue(shouldFitPhotoToViewport(4f / 3f, 1080f, 2400f))
        // Portrait photo on landscape screen -> Fit
        assertTrue(shouldFitPhotoToViewport(3f / 4f, 2400f, 1080f))
        // Portrait photo on portrait screen -> Crop
        assertFalse(shouldFitPhotoToViewport(3f / 4f, 1080f, 2400f))
        // Landscape photo on landscape screen -> Crop
        assertFalse(shouldFitPhotoToViewport(4f / 3f, 2400f, 1080f))
        // Square photo -> Crop
        assertFalse(shouldFitPhotoToViewport(1f, 1080f, 2400f))
    }

    @Test
    fun computeImageProjection_producesExactFitAndCropRects() {
        // 4:3 landscape photo fitted inside 1080x2400 portrait screen -> 1080x810 centered vertically
        val fitLandscapeOnPortrait = computeImageProjection(
            imageAspectRatio = 4f / 3f,
            containerWidth = 1080f,
            containerHeight = 2400f,
            useFit = true
        )
        assertEquals(1080f, fitLandscapeOnPortrait.renderedWidth, 0.01f)
        assertEquals(810f, fitLandscapeOnPortrait.renderedHeight, 0.01f)
        assertEquals(0f, fitLandscapeOnPortrait.offsetX, 0.01f)
        assertEquals(795f, fitLandscapeOnPortrait.offsetY, 0.01f)

        // 3:4 portrait photo cropped inside 1080x2400 portrait screen -> 1800x2400 centered horizontally
        val cropPortraitOnPortrait = computeImageProjection(
            imageAspectRatio = 3f / 4f,
            containerWidth = 1080f,
            containerHeight = 2400f,
            useFit = false
        )
        assertEquals(1800f, cropPortraitOnPortrait.renderedWidth, 0.01f)
        assertEquals(2400f, cropPortraitOnPortrait.renderedHeight, 0.01f)
        assertEquals(-360f, cropPortraitOnPortrait.offsetX, 0.01f)
        assertEquals(0f, cropPortraitOnPortrait.offsetY, 0.01f)
    }

    @Test
    fun rotateNormalizedBox_roundTripsAcrossAllQuarterTurns() {
        val original = NormalizedBoundingBox(ymin = 210, xmin = 140, ymax = 730, xmax = 820)

        for (deg in listOf(0, 90, 180, 270)) {
            val rotated = rotateNormalizedBox(original, deg)
            val restored = rotateNormalizedBox(rotated, (360 - deg) % 360)
            assertEquals("Round-trip failed for $deg°", original, restored)

            // A point inside the box must stay inside the rotated box and round-trip back identically
            val px = 410
            val py = 360
            val (rx, ry) = rotateNormalizedPoint(px, py, deg)
            assertTrue("Rotated point X outside box for $deg°", rx in rotated.xmin..rotated.xmax)
            assertTrue("Rotated point Y outside box for $deg°", ry in rotated.ymin..rotated.ymax)
            val (restoredX, restoredY) = rotateNormalizedPoint(rx, ry, (360 - deg) % 360)
            assertEquals("Point X round-trip failed for $deg°", px, restoredX)
            assertEquals("Point Y round-trip failed for $deg°", py, restoredY)
        }

        // Portrait display (0°, back camera sensorToDisplayDeg = 90°):
        // - Standard landscape (top pointing left, ROTATION_90): display->physical = 270° CW -> total (90+270)%360 = 0° (raw sensor is already upright)
        // - Reverse landscape (top pointing right, ROTATION_270): display->physical = 90° CW -> total (90+90)%360 = 180°
        // - Upside-down portrait (ROTATION_180): display->physical = 180° CW -> total (90+180)%360 = 270°
        assertEquals(0, relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_0))
        assertEquals(270, relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_90))
        assertEquals(180, relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_180))
        assertEquals(90, relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_270))
        assertEquals(0, relativePhysicalRotationDegrees(Surface.ROTATION_90, Surface.ROTATION_90))

        // Verify total rotation matches CameraX back-camera formula (90 - physicalDeg + 360) % 360
        val sensorToPortraitDisplay = 90
        assertEquals(90, (sensorToPortraitDisplay + relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_0)) % 360)
        assertEquals(0, (sensorToPortraitDisplay + relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_90)) % 360)
        assertEquals(270, (sensorToPortraitDisplay + relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_180)) % 360)
        assertEquals(180, (sensorToPortraitDisplay + relativePhysicalRotationDegrees(Surface.ROTATION_0, Surface.ROTATION_270)) % 360)
    }

    @Test
    fun formatLiveBannerTitle_showsSingleBuildYearAndMakeModelWithoutPrice() {
        val singleYear = VehicleRecognitionResult(
            vehicleType = VehicleType.CAR,
            make = "Porsche",
            model = "911 GT3",
            trim = null,
            modelYearDisplay = "2023",
            modelYearMin = 2023,
            modelYearMax = 2023,
            bodyStyle = "Coupe",
            estimatedValueLow = 210_000L,
            estimatedValueMid = 230_000L,
            estimatedValueHigh = 250_000L,
            marketRegion = MarketRegion.US,
            currency = MarketCurrency.USD,
            wasCoupledLocale = true,
            confidence = 0.95f,
            rarityTier = RarityTier.EXOTIC,
            estimatedHorsepower = "502 HP",
            zeroToSixty = "3.2s",
            boundingBox = null,
            latencyMs = 950L,
            provider = RecognitionProvider.GEMINI,
            modelUsed = "gemini-3.5-flash-lite"
        )
        assertEquals("2023 PORSCHE 911 GT3", formatLiveBannerTitle(singleYear))

        val yearRange = singleYear.copy(modelYearDisplay = "2020-2024", modelYearMin = 2020, modelYearMax = 2024)
        assertEquals("2022 PORSCHE 911 GT3", formatLiveBannerTitle(yearRange))
    }
}
