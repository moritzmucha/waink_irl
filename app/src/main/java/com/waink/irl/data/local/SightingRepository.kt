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

class SightingRepository(
    private val dao: SightingDao
) {
    val sightingsFlow: Flow<List<VehicleSighting>> = dao.observeAll().map { entities ->
        entities.map { it.toDomain() }
    }

    val sightingCountFlow: Flow<Int> = dao.observeCount()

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
        val previousPhotoPath = dao.getById(existingId)?.photoPath
        val entity = SightingEntity.fromDomain(
            id = existingId,
            capturedAtEpochMs = capturedAtEpochMs,
            photoPath = photoPath,
            result = updatedResult
        )
        dao.insert(entity)
        if (previousPhotoPath != null && previousPhotoPath != photoPath) {
            runCatching { File(previousPhotoPath).takeIf { it.exists() }?.delete() }
        }
        entity.toDomain()
    }

    suspend fun deleteSighting(sighting: VehicleSighting) = withContext(Dispatchers.IO) {
        dao.deleteById(sighting.id)
        runCatching { File(sighting.photoPath).takeIf { it.exists() }?.delete() }
    }

    suspend fun deleteById(id: Long) = withContext(Dispatchers.IO) {
        val existing = dao.getById(id)
        dao.deleteById(id)
        existing?.photoPath?.let { path ->
            runCatching { File(path).takeIf { it.exists() }?.delete() }
        }
    }

    /**
     * Deletes only the Garage database record without removing the underlying photo file yet
     * (used when un-logging from an active ResultReady screen that is still displaying the photo;
     * the unlogged file is cleaned up when the user closes the result screen).
     */
    suspend fun deleteRecordOnlyById(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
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
                result = converted.recognition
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
}
