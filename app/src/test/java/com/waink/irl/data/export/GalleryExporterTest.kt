package com.waink.irl.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class GalleryExporterTest {

    @Test
    fun buildExportFilename_formatsTimestampAndSanitizesLabel() {
        // 2026-06-15T14:30:45Z
        val epochMs = 1781533845000L
        val utc = TimeZone.getTimeZone("UTC")

        assertEquals(
            "WAiNK_irl_20260615_143045_Test_Coupe_GT.jpg",
            GalleryExporter.buildExportFilename(epochMs, "Test / Coupe: GT!", utc)
        )
        assertEquals(
            "WAiNK_irl_20260615_143045.jpg",
            GalleryExporter.buildExportFilename(epochMs, null, utc)
        )
        assertEquals(
            "WAiNK_irl_20260615_143045.jpg",
            GalleryExporter.buildExportFilename(epochMs, "   ---   ", utc)
        )
    }

    @Test
    fun sanitizeFilenameSegment_capsLengthAndAvoidsTrailingUnderscore() {
        val longName = "Very Long Vehicle Name With Many Words And Special Characters 1234567890"
        val sanitized = GalleryExporter.sanitizeFilenameSegment(longName)
        assertTrue(sanitized.length <= 48)
        assertTrue(!sanitized.endsWith("_"))
        assertTrue(sanitized.matches(Regex("[A-Za-z0-9_]+")))
    }

    @Test
    fun bulkExportSummary_formatsClearHumanMessages() {
        assertEquals(
            "Exported 3 photos to Pictures/WAiNK_irl.",
            BulkExportSummary(exportedCount = 3, skippedAlreadyExportedCount = 0, failedCount = 0).formatStatusMessage()
        )
        assertEquals(
            "Exported 1 new photo (5 already saved).",
            BulkExportSummary(exportedCount = 1, skippedAlreadyExportedCount = 5, failedCount = 0).formatStatusMessage()
        )
        assertEquals(
            "All 4 photos already in Pictures/WAiNK_irl.",
            BulkExportSummary(exportedCount = 0, skippedAlreadyExportedCount = 4, failedCount = 0).formatStatusMessage()
        )
        assertEquals(
            "Exported 2 photos, 1 failed.",
            BulkExportSummary(exportedCount = 2, skippedAlreadyExportedCount = 0, failedCount = 1).formatStatusMessage()
        )
    }
}
