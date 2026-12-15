package com.waink.irl.ui.scanner

import com.waink.irl.data.preferences.CameraFlashMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraLensResolverTest {

    @Test
    fun logicalMultiCamera_discoversUwWideAndPhysicalTeleStops() {
        val system = CameraLensResolver.buildZoomSystem(
            listOf(
                DiscoveredBackCamera(
                    cameraId = "0",
                    isPrimaryBack = true,
                    minZoomRatio = 0.5f,
                    maxZoomRatio = 10.0f,
                    equiv35mmFocalLength = 24f,
                    physicalSubCameraEquiv35mm = listOf(12f, 24f, 120f) // 0.5x, 1x, 5x
                )
            )
        )

        val labels = system.lenses.map { it.label }
        assertEquals(listOf("0.5×", "1×", "2×", "5×"), labels)
        assertEquals("1×", system.defaultLens.label)
        assertEquals("0", system.primaryCameraId)

        // Pinching from 1x to 5.2x stays on logical camera "0" and highlights 5x
        val zoomedIn = CameraLensResolver.resolveZoom(system, system.defaultLens, 5.2f)
        assertEquals("0", zoomedIn.cameraIdToBind)
        assertEquals("5×", zoomedIn.activeLens.label)
        assertEquals(5.2f, zoomedIn.nativeZoomRatio, 0.01f)

        // Pinching down to 0.6x highlights 0.5x UW stop
        val zoomedOut = CameraLensResolver.resolveZoom(system, system.defaultLens, 0.6f)
        assertEquals("0", zoomedOut.cameraIdToBind)
        assertEquals("0.5×", zoomedOut.activeLens.label)
        assertEquals(0.6f, zoomedOut.nativeZoomRatio, 0.01f)
    }

    @Test
    fun discreteMultiCamera_autoSwitchesPhysicalLensesOnPinchZoom() {
        val system = CameraLensResolver.buildZoomSystem(
            listOf(
                DiscoveredBackCamera(
                    cameraId = "0",
                    isPrimaryBack = true,
                    minZoomRatio = 1.0f,
                    maxZoomRatio = 6.0f,
                    equiv35mmFocalLength = 26f
                ),
                DiscoveredBackCamera(
                    cameraId = "2",
                    isPrimaryBack = false,
                    minZoomRatio = 1.0f,
                    maxZoomRatio = 4.0f,
                    equiv35mmFocalLength = 15.6f // 0.6x discrete ultra-wide
                ),
                DiscoveredBackCamera(
                    cameraId = "3",
                    isPrimaryBack = false,
                    minZoomRatio = 1.0f,
                    maxZoomRatio = 5.0f,
                    equiv35mmFocalLength = 78f // 3x discrete telephoto
                )
            )
        )

        val labels = system.lenses.map { it.label }
        assertTrue(labels.contains("0.6×"))
        assertTrue(labels.contains("1×"))
        assertTrue(labels.contains("3×"))

        // Pinching out below 0.94x switches from main ("0") to discrete UW ("2")
        val uwResolved = CameraLensResolver.resolveZoom(system, system.defaultLens, 0.7f)
        assertEquals("2", uwResolved.cameraIdToBind)
        assertEquals("0.6×", uwResolved.activeLens.label)
        assertEquals(0.7f / 0.6f, uwResolved.nativeZoomRatio, 0.05f)

        // Pinching in past 3.06x switches from main ("0") to discrete telephoto ("3")
        val teleResolved = CameraLensResolver.resolveZoom(system, system.defaultLens, 3.6f)
        assertEquals("3", teleResolved.cameraIdToBind)
        assertEquals("3×", teleResolved.activeLens.label)
        assertEquals(1.2f, teleResolved.nativeZoomRatio, 0.05f)
    }

    @Test
    fun nextLensAfter_cyclesCleanlyAcrossExposedLenses() {
        val system = CameraLensResolver.buildZoomSystem(
            listOf(
                DiscoveredBackCamera(
                    cameraId = "0",
                    isPrimaryBack = true,
                    minZoomRatio = 0.5f,
                    maxZoomRatio = 4.0f,
                    equiv35mmFocalLength = 24f
                )
            )
        )

        val first = system.defaultLens // 1x
        val second = system.nextLensAfter(first) // 2x
        val third = system.nextLensAfter(second) // 0.5x
        val backToFirst = system.nextLensAfter(third) // 1x

        assertEquals("1×", first.label)
        assertEquals("2×", second.label)
        assertEquals("0.5×", third.label)
        assertEquals(first.id, backToFirst.id)
    }

    @Test
    fun flashMode_cyclesAndParsesWireValues() {
        assertEquals(CameraFlashMode.ON, CameraFlashMode.AUTO.next())
        assertEquals(CameraFlashMode.OFF, CameraFlashMode.ON.next())
        assertEquals(CameraFlashMode.AUTO, CameraFlashMode.OFF.next())
        assertEquals(CameraFlashMode.OFF, CameraFlashMode.fromWire("OFF"))
        assertEquals(CameraFlashMode.AUTO, CameraFlashMode.fromWire(null))
    }
}
