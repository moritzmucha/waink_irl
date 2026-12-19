package com.waink.irl.domain.model

enum class VehicleType(val label: String) {
    CAR("CAR"),
    MOTORCYCLE("MOTORCYCLE"),
    TRUCK("TRUCK"),
    WATERCRAFT("WATERCRAFT"),
    AIRCRAFT("AIRCRAFT"),
    OTHER("VEHICLE"),
    UNKNOWN("NO VEHICLE");

    companion object {
        fun fromWire(value: String?): VehicleType {
            return when (value?.trim()?.uppercase()) {
                "CAR", "AUTOMOBILE", "SEDAN", "COUPE", "SUV", "VAN", "PICKUP" -> CAR
                "MOTORCYCLE", "MOTO", "MOTORBIKE", "BIKE", "SCOOTER", "SUPERBIKE" -> MOTORCYCLE
                "TRUCK", "SEMI", "LORRY", "BUS", "COMMERCIAL", "TRACTOR" -> TRUCK
                "WATERCRAFT", "BOAT", "SHIP", "YACHT", "VESSEL", "JETSKI", "SAILBOAT" -> WATERCRAFT
                "AIRCRAFT", "PLANE", "AIRPLANE", "JET", "HELICOPTER", "CHOPPER", "GLIDER" -> AIRCRAFT
                "OTHER", "TRAIN", "LOCOMOTIVE", "ATV", "SNOWMOBILE", "TANK", "VEHICLE" -> OTHER
                else -> UNKNOWN
            }
        }
    }
}

enum class RarityTier(val label: String, val stars: Int) {
    COMMON("STREET", 1),
    UNCOMMON("SPORT", 2),
    RARE("COLLECTOR", 3),
    EXOTIC("EXOTIC", 4),
    LEGENDARY("HYPER / ICON", 5);

    companion object {
        fun fromWire(value: String?): RarityTier {
            return when (value?.trim()?.uppercase()) {
                "LEGENDARY", "HYPER", "ICON" -> LEGENDARY
                "EXOTIC", "SUPERCAR" -> EXOTIC
                "RARE", "COLLECTOR" -> RARE
                "UNCOMMON", "SPORT" -> UNCOMMON
                else -> COMMON
            }
        }
    }
}

/**
 * Normalized bounding box in 0..1000 image coordinates, matching Gemini's native box_2d convention:
 * [ymin, xmin, ymax, xmax].
 */
data class NormalizedBoundingBox(
    val ymin: Int,
    val xmin: Int,
    val ymax: Int,
    val xmax: Int
) {
    fun isValid(): Boolean {
        return xmin in 0..999 &&
            ymin in 0..999 &&
            xmax in (xmin + 20)..1000 &&
            ymax in (ymin + 20)..1000
    }
}

enum class RecognitionProvider(val badgeLabel: String) {
    GEMINI("GEMINI AI"),
    OPENAI("OPENAI"),
    OPENROUTER("OPENROUTER"),
    GROQ("GROQ"),
    CUSTOM("CUSTOM AI"),
    DEMO("DEMO MODE");

    val isLiveCloud: Boolean
        get() = this != DEMO
}

data class VehicleRecognitionResult(
    val vehicleType: VehicleType,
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
    val marketRegion: MarketRegion,
    val currency: MarketCurrency,
    val wasCoupledLocale: Boolean,
    val confidence: Float,
    val rarityTier: RarityTier,
    val estimatedHorsepower: String?,
    val zeroToSixty: String?,
    val boundingBox: NormalizedBoundingBox?,
    val latencyMs: Long,
    val provider: RecognitionProvider,
    val modelUsed: String
) {
    val isVehicleDetected: Boolean
        get() = vehicleType != VehicleType.UNKNOWN && make.isNotBlank() && model.isNotBlank()

    val fullModelTitle: String
        get() = listOfNotNull(
            model.takeIf { it.isNotBlank() },
            trim?.takeIf { it.isNotBlank() && !model.contains(it, ignoreCase = true) }
        ).joinToString(" ")

    val headlineFormattedValue: String
        get() = CurrencyFormatter.format(estimatedValueMid, currency)

    val formattedValueRange: String
        get() = CurrencyFormatter.formatRange(estimatedValueLow, estimatedValueHigh, currency)
}

data class VehicleSighting(
    val id: Long = 0L,
    val capturedAtEpochMs: Long,
    val photoPath: String,
    val recognition: VehicleRecognitionResult,
    val deletedAtEpochMs: Long? = null
)
