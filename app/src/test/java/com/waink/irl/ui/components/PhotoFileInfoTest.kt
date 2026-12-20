package com.waink.irl.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoFileInfoTest {

    @Test
    fun formatByteSize_formatsAcrossUnits() {
        assertEquals("0 B", PhotoFileInfoFormatter.formatByteSize(0L))
        assertEquals("512 B", PhotoFileInfoFormatter.formatByteSize(512L))
        assertEquals("1.5 KB", PhotoFileInfoFormatter.formatByteSize(1_536L))
        assertEquals("412 KB", PhotoFileInfoFormatter.formatByteSize(421_888L))
        assertEquals("3.50 MB", PhotoFileInfoFormatter.formatByteSize(3_670_016L))
        assertEquals("1.50 GB", PhotoFileInfoFormatter.formatByteSize(1_610_612_736L))
    }

    @Test
    fun formatShutterSpeedAndAperture_formatsCameraStyleStrings() {
        assertEquals("1/125 s", PhotoFileInfoFormatter.formatShutterSpeed(0.008))
        assertEquals("1/1000 s", PhotoFileInfoFormatter.formatShutterSpeed(0.001))
        assertEquals("0.5 s", PhotoFileInfoFormatter.formatShutterSpeed(0.5))
        assertEquals("2 s", PhotoFileInfoFormatter.formatShutterSpeed(2.0))
        assertNull(PhotoFileInfoFormatter.formatShutterSpeed(0.0))

        assertEquals("f/1.9", PhotoFileInfoFormatter.formatAperture(1.9))
        assertEquals("f/2", PhotoFileInfoFormatter.formatAperture(2.0))
        assertNull(PhotoFileInfoFormatter.formatAperture(-1.0))
    }

    @Test
    fun parseExifRationalOrDecimal_handlesRationalsDecimalsAndInvalidInput() {
        assertEquals(5.4, PhotoFileInfoFormatter.parseExifRationalOrDecimal("540/100")!!, 0.001)
        assertEquals(1.9, PhotoFileInfoFormatter.parseExifRationalOrDecimal("1.90")!!, 0.001)
        assertNull(PhotoFileInfoFormatter.parseExifRationalOrDecimal("10/0"))
        assertNull(PhotoFileInfoFormatter.parseExifRationalOrDecimal(""))
    }

    @Test
    fun formatCameraDateAndGps_normalizesExifFields() {
        assertEquals("Manufacturer Model X", PhotoFileInfoFormatter.formatCameraLabel("Manufacturer", "Model X"))
        assertEquals("Manufacturer Model X", PhotoFileInfoFormatter.formatCameraLabel("Manufacturer", "Manufacturer Model X"))
        assertEquals(
            "2026-12-20 14:29:12 (+01:00)",
            PhotoFileInfoFormatter.formatExifDateDisplay("2026:12:20 14:29:12", "+01:00")
        )
        assertEquals("2.1 MP", PhotoFileInfoFormatter.formatMegapixels(1920, 1080))
        assertEquals("12.2 MP", PhotoFileInfoFormatter.formatMegapixels(4032, 3024))
        assertEquals("35.6762° N, 139.6503° E", PhotoFileInfoFormatter.formatGpsCoordinates(35.6762, 139.6503))
        assertEquals("33.8688° S, 151.2093° W", PhotoFileInfoFormatter.formatGpsCoordinates(-33.8688, -151.2093))
    }

    @Test
    fun buildGeoMapUri_formatsStandardGeoIntentAndOsmFallback() {
        assertEquals(
            "geo:35.676200,139.650300?q=35.676200,139.650300",
            PhotoFileInfoFormatter.buildGeoMapUri(35.6762, 139.6503)
        )
        assertEquals(
            "geo:35.676200,139.650300?q=35.676200,139.650300(Test%20Coupe)",
            PhotoFileInfoFormatter.buildGeoMapUri(35.6762, 139.6503, "Test Coupe")
        )
        assertEquals(
            "https://www.openstreetmap.org/?mlat=35.676200&mlon=139.650300#map=16/35.676200/139.650300",
            PhotoFileInfoFormatter.buildOpenStreetMapUrl(35.6762, 139.6503)
        )
    }
}
