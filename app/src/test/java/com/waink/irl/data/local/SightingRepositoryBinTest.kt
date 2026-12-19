package com.waink.irl.data.local

import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SightingRepositoryBinTest {

    private class FakeSightingDao : SightingDao {
        private var nextId = 1L
        private val state = MutableStateFlow<List<SightingEntity>>(emptyList())

        override fun observeAll(): Flow<List<SightingEntity>> = state.map { rows ->
            rows.filter { it.deletedAtEpochMs == null }.sortedByDescending { it.capturedAtEpochMs }
        }

        override suspend fun getAllOnce(): List<SightingEntity> =
            state.value.filter { it.deletedAtEpochMs == null }.sortedByDescending { it.capturedAtEpochMs }

        override fun observeCount(): Flow<Int> = state.map { rows ->
            rows.count { it.deletedAtEpochMs == null }
        }

        override fun observeBinned(): Flow<List<SightingEntity>> = state.map { rows ->
            rows.filter { it.deletedAtEpochMs != null }.sortedByDescending { it.deletedAtEpochMs }
        }

        override fun observeBinnedCount(): Flow<Int> = state.map { rows ->
            rows.count { it.deletedAtEpochMs != null }
        }

        override suspend fun getBinnedOnce(): List<SightingEntity> =
            state.value.filter { it.deletedAtEpochMs != null }

        override suspend fun getExpiredBinned(cutoffEpochMs: Long): List<SightingEntity> =
            state.value.filter { it.deletedAtEpochMs != null && it.deletedAtEpochMs <= cutoffEpochMs }

        override suspend fun getById(id: Long): SightingEntity? =
            state.value.firstOrNull { it.id == id }

        override suspend fun insert(entity: SightingEntity): Long {
            val id = if (entity.id == 0L) nextId++ else entity.id
            val stored = entity.copy(id = id)
            state.value = state.value.filterNot { it.id == id } + stored
            return id
        }

        override suspend fun insertAll(entities: List<SightingEntity>) {
            entities.forEach { insert(it) }
        }

        override suspend fun moveToBin(id: Long, deletedAtEpochMs: Long) {
            state.value = state.value.map {
                if (it.id == id) it.copy(deletedAtEpochMs = deletedAtEpochMs) else it
            }
        }

        override suspend fun restoreFromBin(id: Long) {
            state.value = state.value.map {
                if (it.id == id) it.copy(deletedAtEpochMs = null) else it
            }
        }

        override suspend fun deleteById(id: Long) {
            state.value = state.value.filterNot { it.id == id }
        }

        override suspend fun deleteAllBinned() {
            state.value = state.value.filter { it.deletedAtEpochMs == null }
        }

        override suspend fun deleteExpiredBinned(cutoffEpochMs: Long) {
            state.value = state.value.filterNot {
                it.deletedAtEpochMs != null && it.deletedAtEpochMs <= cutoffEpochMs
            }
        }

        override suspend fun deleteAll() {
            state.value = emptyList()
        }
    }

    private fun sampleResult(model: String = "911") = VehicleRecognitionResult(
        vehicleType = VehicleType.CAR,
        make = "Porsche",
        model = model,
        trim = null,
        modelYearDisplay = "2023",
        modelYearMin = 2023,
        modelYearMax = 2023,
        bodyStyle = "Coupe",
        estimatedValueLow = 120_000L,
        estimatedValueMid = 135_000L,
        estimatedValueHigh = 150_000L,
        marketRegion = MarketRegion.US,
        currency = MarketCurrency.USD,
        wasCoupledLocale = true,
        confidence = 0.94f,
        rarityTier = RarityTier.EXOTIC,
        estimatedHorsepower = "443 HP",
        zeroToSixty = "3.5s",
        boundingBox = null,
        latencyMs = 800L,
        provider = RecognitionProvider.GEMINI,
        modelUsed = "gemini-3.5-flash-lite"
    )

    @Test
    fun daysRemainingInBin_tracks30DayRetentionWindowAccurately() {
        val deletedAt = 1_700_000_000_000L
        assertEquals(30, SightingRepository.daysRemainingInBin(deletedAt, deletedAt))
        assertEquals(30, SightingRepository.daysRemainingInBin(deletedAt, deletedAt + 1_000L))
        assertEquals(15, SightingRepository.daysRemainingInBin(deletedAt, deletedAt + 15 * SightingRepository.DAY_MS))
        assertEquals(1, SightingRepository.daysRemainingInBin(deletedAt, deletedAt + 29 * SightingRepository.DAY_MS + 1_000L))
        assertEquals(0, SightingRepository.daysRemainingInBin(deletedAt, deletedAt + 30 * SightingRepository.DAY_MS))
        assertEquals(0, SightingRepository.daysRemainingInBin(deletedAt, deletedAt + 45 * SightingRepository.DAY_MS))
    }

    @Test
    fun moveToBinAndRestore_preservesPhotoFileAndTogglesVisibility() = runTest {
        val tempDir = Files.createTempDirectory("waink_bin_test").toFile()
        try {
            val photo = File(tempDir, "car1.jpg").apply { writeText("img") }
            val repo = SightingRepository(FakeSightingDao())
            val saved = repo.logSighting(photo.absolutePath, sampleResult(), capturedAtEpochMs = 1_000L)

            repo.moveToBin(saved.id, nowMs = 5_000L)
            assertEquals(0, repo.sightingsFlow.first().size)
            assertEquals(1, repo.binnedSightingsFlow.first().size)
            assertTrue("Photo must stay on disk while in Bin", photo.exists())

            repo.restoreFromBin(saved.id)
            assertEquals(1, repo.sightingsFlow.first().size)
            assertEquals(0, repo.binnedSightingsFlow.first().size)
            assertTrue(photo.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun purgeExpiredBin_onlyRemovesItemsAtOrPast30DaysAndDeletesTheirPhotos() = runTest {
        val tempDir = Files.createTempDirectory("waink_purge_test").toFile()
        try {
            val expiredPhoto = File(tempDir, "expired.jpg").apply { writeText("old") }
            val recentPhoto = File(tempDir, "recent.jpg").apply { writeText("new") }
            val activePhoto = File(tempDir, "active.jpg").apply { writeText("active") }

            val repo = SightingRepository(FakeSightingDao())
            val nowMs = 1_750_000_000_000L

            val expired = repo.logSighting(expiredPhoto.absolutePath, sampleResult("Old"), capturedAtEpochMs = 1_000L)
            val recent = repo.logSighting(recentPhoto.absolutePath, sampleResult("Recent"), capturedAtEpochMs = 2_000L)
            repo.logSighting(activePhoto.absolutePath, sampleResult("Active"), capturedAtEpochMs = 3_000L)

            repo.moveToBin(expired.id, nowMs = nowMs - 31 * SightingRepository.DAY_MS)
            repo.moveToBin(recent.id, nowMs = nowMs - 10 * SightingRepository.DAY_MS)

            val purgedCount = repo.purgeExpiredBin(nowMs = nowMs)

            assertEquals(1, purgedCount)
            assertFalse("Expired binned photo must be deleted from disk", expiredPhoto.exists())
            assertTrue("Recent binned photo (<30 days) must be kept", recentPhoto.exists())
            assertTrue("Active garage photo must be kept", activePhoto.exists())
            assertEquals(1, repo.sightingsFlow.first().size)
            assertEquals(1, repo.binnedSightingsFlow.first().size)
            assertEquals(recent.id, repo.binnedSightingsFlow.first().first().id)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
