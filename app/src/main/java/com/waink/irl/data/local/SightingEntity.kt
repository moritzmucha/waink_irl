package com.waink.irl.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleSighting
import com.waink.irl.domain.model.VehicleType

@Entity(tableName = "vehicle_sightings")
data class SightingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val capturedAtEpochMs: Long,
    val photoPath: String,
    val vehicleType: String,
    val make: String,
    val model: String,
    val trim: String?,
    val modelYearDisplay: String,
    val modelYearMin: Int?,
    val modelYearMax: Int?,
    val bodyStyle: String,
    val estimatedValueLow: Long,
    val estimatedValueMid: Long,
    val estimatedValueHigh: Long,
    val marketRegionCode: String,
    val currencyCode: String,
    val wasCoupledLocale: Boolean,
    val confidence: Float,
    val rarityTier: String,
    val estimatedHorsepower: String?,
    val zeroToSixty: String?,
    val boxYmin: Int?,
    val boxXmin: Int?,
    val boxYmax: Int?,
    val boxXmax: Int?,
    val latencyMs: Long,
    val provider: String,
    val modelUsed: String,
    val deletedAtEpochMs: Long? = null
) {
    fun toDomain(): VehicleSighting {
        val box = if (boxYmin != null && boxXmin != null && boxYmax != null && boxXmax != null) {
            NormalizedBoundingBox(boxYmin, boxXmin, boxYmax, boxXmax).takeIf { it.isValid() }
        } else {
            null
        }
        val resolvedProvider = runCatching { RecognitionProvider.valueOf(provider) }
            .getOrDefault(RecognitionProvider.GEMINI)

        return VehicleSighting(
            id = id,
            capturedAtEpochMs = capturedAtEpochMs,
            photoPath = photoPath,
            deletedAtEpochMs = deletedAtEpochMs,
            recognition = VehicleRecognitionResult(
                vehicleType = VehicleType.fromWire(vehicleType),
                make = make,
                model = model,
                trim = trim,
                modelYearDisplay = modelYearDisplay,
                modelYearMin = modelYearMin,
                modelYearMax = modelYearMax,
                bodyStyle = bodyStyle,
                estimatedValueLow = estimatedValueLow,
                estimatedValueMid = estimatedValueMid,
                estimatedValueHigh = estimatedValueHigh,
                marketRegion = MarketRegion.fromCode(marketRegionCode),
                currency = MarketCurrency.fromCode(currencyCode),
                wasCoupledLocale = wasCoupledLocale,
                confidence = confidence,
                rarityTier = RarityTier.fromWire(rarityTier),
                estimatedHorsepower = estimatedHorsepower,
                zeroToSixty = zeroToSixty,
                boundingBox = box,
                latencyMs = latencyMs,
                provider = resolvedProvider,
                modelUsed = modelUsed
            )
        )
    }

    companion object {
        fun fromDomain(
            capturedAtEpochMs: Long,
            photoPath: String,
            result: VehicleRecognitionResult,
            id: Long = 0L,
            deletedAtEpochMs: Long? = null
        ): SightingEntity {
            return SightingEntity(
                id = id,
                capturedAtEpochMs = capturedAtEpochMs,
                photoPath = photoPath,
                vehicleType = result.vehicleType.name,
                make = result.make,
                model = result.model,
                trim = result.trim,
                modelYearDisplay = result.modelYearDisplay,
                modelYearMin = result.modelYearMin,
                modelYearMax = result.modelYearMax,
                bodyStyle = result.bodyStyle,
                estimatedValueLow = result.estimatedValueLow,
                estimatedValueMid = result.estimatedValueMid,
                estimatedValueHigh = result.estimatedValueHigh,
                marketRegionCode = result.marketRegion.code,
                currencyCode = result.currency.code,
                wasCoupledLocale = result.wasCoupledLocale,
                confidence = result.confidence,
                rarityTier = result.rarityTier.name,
                estimatedHorsepower = result.estimatedHorsepower,
                zeroToSixty = result.zeroToSixty,
                boxYmin = result.boundingBox?.ymin,
                boxXmin = result.boundingBox?.xmin,
                boxYmax = result.boundingBox?.ymax,
                boxXmax = result.boundingBox?.xmax,
                latencyMs = result.latencyMs,
                provider = result.provider.name,
                modelUsed = result.modelUsed,
                deletedAtEpochMs = deletedAtEpochMs
            )
        }
    }
}
