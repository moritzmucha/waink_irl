package com.waink.irl.data.local

import com.waink.irl.domain.model.CurrencyConverter
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleSighting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil

class SightingRepository(
    private val dao: SightingDao
) {
    val sightingsFlow: Flow<List<VehicleSighting>> = dao.observeAll().map { entities ->
        entities.map { it.toDomain() }
    }

    val sightingCountFlow: Flow<Int> = dao.observeCount()

    val binnedSightingsFlow: Flow<List<VehicleSighting>> = dao.observeBinned().map { entities ->
        entities.map { it.toDomain() }
    }

    val binnedCountFlow: Flow<Int> = dao.observeBinnedCount()

    suspend fun logSighting(
        photoPath: String,
        result: VehicleRecognitionResult,
        capturedAtEpochMs: Long = System.currentTimeMillis()
    ): VehicleSighting = withContext(Dispatchers.IO) {
        val entity = SightingEntity.fromDomain(
            capturedAtEpochMs = capturedAtEpochMs,
            photoPath = photoPath,
            result = result
        )
        val newId = dao.insert(entity)
        entity.copy(id = newId).toDomain()
    }

    suspend fun updateSightingValuation(
        existingId: Long,
        photoPath: String,
        capturedAtEpochMs: Long,
        updatedResult: VehicleRecognitionResult
    ): VehicleSighting = withContext(Dispatchers.IO) {
        val existing = dao.getById(existingId)
        val previousPhotoPath = existing?.photoPath
        val entity = SightingEntity.fromDomain(
            id = existingId,
            capturedAtEpochMs = capturedAtEpochMs,
            photoPath = photoPath,
            result = updatedResult,
            deletedAtEpochMs = existing?.deletedAtEpochMs
        )
        dao.insert(entity)
        if (previousPhotoPath != null && previousPhotoPath != photoPath) {
            runCatching { File(previousPhotoPath).takeIf { it.exists() }?.delete() }
        }
        entity.toDomain()
    }

    /**
     * Soft-deletes a sighting by moving it into the Bin (retaining its photo file for 30 days).
     */
    suspend fun moveToBin(
        id: Long,
        nowMs: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        dao.moveToBin(id = id, deletedAtEpochMs = nowMs)
    }

    /**
     * Restores a binned sighting back into the active Garage log.
     */
    suspend fun restoreFromBin(id: Long) = withContext(Dispatchers.IO) {
        dao.restoreFromBin(id)
    }

    /**
     * Permanently deletes a single sighting from the database and removes its photo file.
     */
    suspend fun permanentlyDelete(sighting: VehicleSighting) = withContext(Dispatchers.IO) {
        dao.deleteById(sighting.id)
        runCatching { File(sighting.photoPath).takeIf { it.exists() }?.delete() }
    }

    /**
     * Permanently removes all items currently in the Bin and deletes their photo files.
     */
    suspend fun emptyBin() = withContext(Dispatchers.IO) {
        val binned = dao.getBinnedOnce()
        dao.deleteAllBinned()
        binned.forEach { entity ->
            runCatching { File(entity.photoPath).takeIf { it.exists() }?.delete() }
        }
    }

    /**
     * Permanently deletes any binned sightings older than [BIN_RETENTION_DAYS] (30 days) along
     * with their photo files on disk. Returns the number of expired sightings purged.
     */
    suspend fun purgeExpiredBin(nowMs: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val cutoff = binExpirationCutoffMs(nowMs)
        val expired = dao.getExpiredBinned(cutoff)
        if (expired.isEmpty()) return@withContext 0
        dao.deleteExpiredBinned(cutoff)
        expired.forEach { entity ->
            runCatching { File(entity.photoPath).takeIf { it.exists() }?.delete() }
        }
        expired.size
    }

    suspend fun convertAllCurrencies(
        targetCurrency: MarketCurrency,
        usdRates: Map<String, Double> = emptyMap()
    ): Int = withContext(Dispatchers.IO) {
        val all = dao.getAllOnce().map { it.toDomain() }
        val toUpdate = all.filter { !it.recognition.currency.code.equals(targetCurrency.code, ignoreCase = true) }
        if (toUpdate.isEmpty()) return@withContext 0

        val convertedEntities = toUpdate.map { sighting ->
            val converted = CurrencyConverter.convertSighting(sighting, targetCurrency, usdRates)
            SightingEntity.fromDomain(
                id = converted.id,
                capturedAtEpochMs = converted.capturedAtEpochMs,
                photoPath = converted.photoPath,
                result = converted.recognition,
                deletedAtEpochMs = sighting.deletedAtEpochMs
            )
        }
        dao.insertAll(convertedEntities)
        convertedEntities.size
    }

    suspend fun clearAll(sightingsDir: File) = withContext(Dispatchers.IO) {
        dao.deleteAll()
        runCatching {
            sightingsDir.listFiles()?.forEach { it.delete() }
        }
    }

    companion object {
        const val BIN_RETENTION_DAYS: Int = 30
        const val DAY_MS: Long = 24L * 60L * 60L * 1000L
        const val BIN_RETENTION_MS: Long = BIN_RETENTION_DAYS * DAY_MS

        fun binExpirationCutoffMs(nowMs: Long): Long = nowMs - BIN_RETENTION_MS

        /**
         * Returns the number of days remaining (`0..30`) before a binned sighting is automatically
         * purged, rounding partial days upward so `"30d left"` displays right after deletion and
         * `"1d left"` displays on the final day.
         */
        fun daysRemainingInBin(deletedAtEpochMs: Long, nowMs: Long): Int {
            val remainingMs = (deletedAtEpochMs + BIN_RETENTION_MS) - nowMs
            if (remainingMs <= 0L) return 0
            return ceil(remainingMs.toDouble() / DAY_MS.toDouble())
                .toInt()
                .coerceIn(1, BIN_RETENTION_DAYS)
        }
    }
}
