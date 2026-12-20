package com.waink.irl.data.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ImagePreprocessorExifTest {

    @Test
    fun isJpegHeader_detectsValidJpegAndRejectsOtherFormats() {
        assertTrue(ImagePreprocessor.isJpegHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte())))
        assertFalse(ImagePreprocessor.isJpegHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))) // PNG
        assertFalse(ImagePreprocessor.isJpegHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))) // too short
        assertFalse(ImagePreprocessor.isJpegHeader(byteArrayOf()))
    }

    @Test
    fun formatExifDateTimeAndSubSec_formatsStandardExifTimestamp() {
        // 2026-06-15T14:30:45.078Z
        val epochMs = 1781533845078L
        assertEquals(
            "2026:06:15 14:30:45",
            ImagePreprocessor.formatExifDateTime(epochMs, TimeZone.getTimeZone("UTC"))
        )
        assertEquals("078", ImagePreprocessor.formatExifSubSec(epochMs))
        assertEquals("000", ImagePreprocessor.formatExifSubSec(1781533845000L))
    }

    @Test
    fun formatExifTimezoneOffset_handlesUtcPositiveNegativeAndHalfHourOffsets() {
        val epochMs = 1781533845078L
        assertEquals("+00:00", ImagePreprocessor.formatExifTimezoneOffset(epochMs, TimeZone.getTimeZone("UTC")))
        assertEquals("+02:00", ImagePreprocessor.formatExifTimezoneOffset(epochMs, TimeZone.getTimeZone("GMT+02:00")))
        assertEquals("-05:00", ImagePreprocessor.formatExifTimezoneOffset(epochMs, TimeZone.getTimeZone("GMT-05:00")))
        assertEquals("+05:30", ImagePreprocessor.formatExifTimezoneOffset(epochMs, TimeZone.getTimeZone("GMT+05:30")))
    }

    @Test
    fun formatExifFocalLengthRational_formatsValidAndRejectsInvalidValues() {
        assertEquals("540/100", ImagePreprocessor.formatExifFocalLengthRational(5.4f))
        assertEquals("681/100", ImagePreprocessor.formatExifFocalLengthRational(6.81f))
        assertNull(ImagePreprocessor.formatExifFocalLengthRational(0f))
        assertNull(ImagePreprocessor.formatExifFocalLengthRational(-2.5f))
        assertNull(ImagePreprocessor.formatExifFocalLengthRational(Float.NaN))
        assertNull(ImagePreprocessor.formatExifFocalLengthRational(Float.POSITIVE_INFINITY))
    }

    @Test
    fun formatExifExposureTimeSeconds_convertsNanosecondsToDecimalSeconds() {
        assertEquals("0.008000", ImagePreprocessor.formatExifExposureTimeSeconds(8_000_000L))
        assertEquals("0.000500", ImagePreprocessor.formatExifExposureTimeSeconds(500_000L))
        assertEquals("1.250000", ImagePreprocessor.formatExifExposureTimeSeconds(1_250_000_000L))
        assertNull(ImagePreprocessor.formatExifExposureTimeSeconds(0L))
        assertNull(ImagePreprocessor.formatExifExposureTimeSeconds(-100L))
    }
}
