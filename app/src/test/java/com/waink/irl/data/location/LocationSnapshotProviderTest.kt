package com.waink.irl.data.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSnapshotProviderTest {

    @Test
    fun geoTag_isValidRejectsNullIslandAndOutOfRangeCoordinates() {
        assertTrue(GeoTag(latitude = 37.7749, longitude = -122.4194).isValid())
        assertFalse(GeoTag(latitude = 0.0, longitude = 0.0).isValid())
        assertFalse(GeoTag(latitude = 95.0, longitude = 10.0).isValid())
        assertFalse(GeoTag(latitude = 10.0, longitude = -190.0).isValid())
        assertFalse(GeoTag(latitude = Double.NaN, longitude = 10.0).isValid())
    }

    @Test
    fun selectBetterFix_prefersSignificantlyNewerOrMoreAccurateFix() {
        val baseTime = 1_700_000_000_000L
        val olderAccurate = GeoTag(10.0, 20.0, accuracyMeters = 5f, timestampMs = baseTime)
        val nearbyCoarse = GeoTag(10.1, 20.1, accuracyMeters = 80f, timestampMs = baseTime + 20_000L)
        val nearbyFiner = GeoTag(10.2, 20.2, accuracyMeters = 3f, timestampMs = baseTime + 20_000L)
        val muchNewerCoarse = GeoTag(10.3, 20.3, accuracyMeters = 50f, timestampMs = baseTime + 120_000L)

        // Within 60 s window, higher accuracy wins
        assertSame(olderAccurate, LocationSnapshotProvider.selectBetterFix(olderAccurate, nearbyCoarse))
        assertSame(nearbyFiner, LocationSnapshotProvider.selectBetterFix(olderAccurate, nearbyFiner))

        // More than 60 s newer wins even if coarser
        assertSame(muchNewerCoarse, LocationSnapshotProvider.selectBetterFix(olderAccurate, muchNewerCoarse))
    }

    @Test
    fun isRecent_enforcesMaxFixAge() {
        val now = 1_700_000_000_000L
        assertTrue(LocationSnapshotProvider.isRecent(now - 30_000L, now))
        assertTrue(LocationSnapshotProvider.isRecent(now - LocationSnapshotProvider.MAX_FIX_AGE_MS, now))
        assertFalse(LocationSnapshotProvider.isRecent(now - LocationSnapshotProvider.MAX_FIX_AGE_MS - 1L, now))
        assertFalse(LocationSnapshotProvider.isRecent(0L, now))
        assertEquals(10L * 60L * 1000L, LocationSnapshotProvider.MAX_FIX_AGE_MS)
    }
}
