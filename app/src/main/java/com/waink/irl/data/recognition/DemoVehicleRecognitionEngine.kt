package com.waink.irl.data.recognition

import com.waink.irl.domain.model.CurrencyFormatter
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleType
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * Offline demo recognition engine so the app works immediately out of the box without a Gemini API key.
 *
 * Cycles through realistic car and motorcycle sightings and dynamically computes market-adjusted
 * valuations in the user's selected region & currency (supporting both coupled and independent modes).
 */
class DemoVehicleRecognitionEngine(
    private val simulatedDelayMs: Long = 420L
) : VehicleRecognitionEngine {

    private val counter = AtomicInteger(0)

    override suspend fun recognize(request: RecognitionRequest): RecognitionOutcome {
        if (simulatedDelayMs > 0L) {
            delay(simulatedDelayMs)
        }

        val sample = DEMO_CATALOG[counter.getAndIncrement() % DEMO_CATALOG.size]
        val locale = request.locale

        // Apply regional market differential (e.g. JDM icon is cheaper in Japan, pricier in US/EU)
        val regionFactor = sample.regionOverrides[locale.marketRegion.code]
            ?: locale.marketRegion.demoPriceFactorVsUs

        val regionalUsdMid = sample.usMarketMidUsd * regionFactor
        val currencyMultiplier = locale.currency.approxUnitsPerUsd

        val mid = CurrencyFormatter.roundToMarketStep(regionalUsdMid * currencyMultiplier)
        val low = CurrencyFormatter.roundToMarketStep(regionalUsdMid * 0.90 * currencyMultiplier)
        val high = CurrencyFormatter.roundToMarketStep(regionalUsdMid * 1.12 * currencyMultiplier)

        val result = VehicleRecognitionResult(
            vehicleType = sample.vehicleType,
            make = sample.make,
            model = sample.model,
            trim = sample.trim,
            modelYearDisplay = sample.yearDisplay,
            modelYearMin = sample.yearMin,
            modelYearMax = sample.yearMax,
            bodyStyle = sample.bodyStyle,
            estimatedValueLow = low,
            estimatedValueMid = mid,
            estimatedValueHigh = high,
            marketRegion = locale.marketRegion,
            currency = locale.currency,
            wasCoupledLocale = locale.isCoupled,
            confidence = sample.confidence,
            rarityTier = sample.rarityTier,
            estimatedHorsepower = sample.horsepower,
            zeroToSixty = sample.zeroToSixty,
            boundingBox = sample.boundingBox,
            latencyMs = if (simulatedDelayMs > 0L) simulatedDelayMs else 12L,
            provider = RecognitionProvider.DEMO,
            modelUsed = "demo-catalog-v1"
        )
        return RecognitionOutcome.Success(result)
    }

    private data class DemoSample(
        val vehicleType: VehicleType,
        val make: String,
        val model: String,
        val trim: String?,
        val yearDisplay: String,
        val yearMin: Int,
        val yearMax: Int,
        val bodyStyle: String,
        val usMarketMidUsd: Double,
        val confidence: Float,
        val rarityTier: RarityTier,
        val horsepower: String,
        val zeroToSixty: String,
        val shortNote: String,
        val boundingBox: NormalizedBoundingBox,
        val regionOverrides: Map<String, Double> = emptyMap()
    )

    companion object {
        private val DEMO_CATALOG = listOf(
            DemoSample(
                vehicleType = VehicleType.CAR,
                make = "Porsche",
                model = "911 GT3 (992)",
                trim = "Touring",
                yearDisplay = "2023",
                yearMin = 2023,
                yearMax = 2023,
                bodyStyle = "Sports Coupe",
                usMarketMidUsd = 232_000.0,
                confidence = 0.96f,
                rarityTier = RarityTier.EXOTIC,
                horsepower = "502 HP",
                zeroToSixty = "3.2s",
                shortNote = "strong collector demand for manual GT3s",
                boundingBox = NormalizedBoundingBox(ymin = 250, xmin = 120, ymax = 720, xmax = 880),
                regionOverrides = mapOf(
                    "DE" to 0.96,
                    "CH" to 1.08,
                    "GB" to 0.92
                )
            ),
            DemoSample(
                vehicleType = VehicleType.MOTORCYCLE,
                make = "Ducati",
                model = "Panigale V4 S",
                trim = "Corse",
                yearDisplay = "2024",
                yearMin = 2024,
                yearMax = 2024,
                bodyStyle = "Superbike",
                usMarketMidUsd = 31_500.0,
                confidence = 0.94f,
                rarityTier = RarityTier.RARE,
                horsepower = "215 HP",
                zeroToSixty = "2.6s",
                shortNote = "flagship Italian V4 superbike with Öhlins Smart EC",
                boundingBox = NormalizedBoundingBox(ymin = 280, xmin = 180, ymax = 760, xmax = 830),
                regionOverrides = mapOf(
                    "EU" to 0.95,
                    "DE" to 0.96,
                    "JP" to 1.05
                )
            ),
            DemoSample(
                vehicleType = VehicleType.CAR,
                make = "Nissan",
                model = "Skyline GT-R",
                trim = "V-Spec II (BNR34)",
                yearDisplay = "2000–2002",
                yearMin = 2000,
                yearMax = 2002,
                bodyStyle = "JDM Coupe",
                usMarketMidUsd = 198_000.0,
                confidence = 0.93f,
                rarityTier = RarityTier.LEGENDARY,
                horsepower = "280 HP",
                zeroToSixty = "4.8s",
                shortNote = "25-year import eligibility drives US/EU auction premiums",
                boundingBox = NormalizedBoundingBox(ymin = 270, xmin = 110, ymax = 730, xmax = 890),
                regionOverrides = mapOf(
                    "JP" to 0.78,
                    "AU" to 0.88,
                    "US" to 1.08
                )
            ),
            DemoSample(
                vehicleType = VehicleType.MOTORCYCLE,
                make = "Kawasaki",
                model = "Ninja ZX-10R",
                trim = "KRT Edition",
                yearDisplay = "2022–2024",
                yearMin = 2022,
                yearMax = 2024,
                bodyStyle = "Supersport",
                usMarketMidUsd = 16_800.0,
                confidence = 0.91f,
                rarityTier = RarityTier.UNCOMMON,
                horsepower = "203 HP",
                zeroToSixty = "2.8s",
                shortNote = "clean-title liter-class sportbike pricing",
                boundingBox = NormalizedBoundingBox(ymin = 300, xmin = 160, ymax = 750, xmax = 840)
            ),
            DemoSample(
                vehicleType = VehicleType.CAR,
                make = "BMW",
                model = "M3 Touring (G81)",
                trim = "Competition xDrive",
                yearDisplay = "2023–2025",
                yearMin = 2023,
                yearMax = 2025,
                bodyStyle = "Performance Wagon",
                usMarketMidUsd = 104_000.0,
                confidence = 0.95f,
                rarityTier = RarityTier.RARE,
                horsepower = "503 HP",
                zeroToSixty = "3.6s",
                shortNote = "high enthusiast resale value in European markets",
                boundingBox = NormalizedBoundingBox(ymin = 260, xmin = 100, ymax = 740, xmax = 900),
                regionOverrides = mapOf(
                    "DE" to 0.94,
                    "GB" to 0.92
                )
            ),
            DemoSample(
                vehicleType = VehicleType.CAR,
                make = "Mazda",
                model = "MX-5 Miata (ND2)",
                trim = "Club",
                yearDisplay = "2019–2023",
                yearMin = 2019,
                yearMax = 2023,
                bodyStyle = "Roadster",
                usMarketMidUsd = 24_500.0,
                confidence = 0.92f,
                rarityTier = RarityTier.COMMON,
                horsepower = "181 HP",
                zeroToSixty = "5.7s",
                shortNote = "steady enthusiast roadster depreciation curve",
                boundingBox = NormalizedBoundingBox(ymin = 290, xmin = 140, ymax = 720, xmax = 860)
            ),
            DemoSample(
                vehicleType = VehicleType.TRUCK,
                make = "Mercedes-Benz",
                model = "Unimog U 4023",
                trim = "Expedition 4x4",
                yearDisplay = "2020–2024",
                yearMin = 2020,
                yearMax = 2024,
                bodyStyle = "Off-Road Utility Truck",
                usMarketMidUsd = 265_000.0,
                confidence = 0.93f,
                rarityTier = RarityTier.EXOTIC,
                horsepower = "231 HP",
                zeroToSixty = "56 mph",
                shortNote = "portal-axle overland chassis holds value globally",
                boundingBox = NormalizedBoundingBox(ymin = 220, xmin = 110, ymax = 760, xmax = 890)
            ),
            DemoSample(
                vehicleType = VehicleType.AIRCRAFT,
                make = "Cessna",
                model = "172S Skyhawk",
                trim = "G1000 NXi",
                yearDisplay = "2019–2023",
                yearMin = 2019,
                yearMax = 2023,
                bodyStyle = "Single-Engine Prop",
                usMarketMidUsd = 485_000.0,
                confidence = 0.95f,
                rarityTier = RarityTier.EXOTIC,
                horsepower = "180 HP",
                zeroToSixty = "124 kt",
                shortNote = "strong flight-school and private-pilot demand",
                boundingBox = NormalizedBoundingBox(ymin = 250, xmin = 100, ymax = 730, xmax = 900)
            ),
            DemoSample(
                vehicleType = VehicleType.WATERCRAFT,
                make = "Riva",
                model = "Aquariva Super",
                trim = "33 ft Runabout",
                yearDisplay = "2018–2024",
                yearMin = 2018,
                yearMax = 2024,
                bodyStyle = "Luxury Runabout",
                usMarketMidUsd = 690_000.0,
                confidence = 0.94f,
                rarityTier = RarityTier.LEGENDARY,
                horsepower = "2× 370 HP",
                zeroToSixty = "41.5 kn",
                shortNote = "hand-built mahogany Italian icon",
                boundingBox = NormalizedBoundingBox(ymin = 280, xmin = 100, ymax = 740, xmax = 900)
            )
        )
    }
}
