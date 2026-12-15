package com.waink.irl.domain.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Converts logged vehicle valuations to a new display currency using live USD-base exchange rates
 * (when reachable) with seamless fallback to [MarketCurrency.approxUnitsPerUsd].
 */
object CurrencyConverter {

    private const val LIVE_RATES_URL = "https://open.er-api.com/v6/latest/USD"

    private val json = Json { ignoreUnknownKeys = true }

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchUsdRates(
        httpClient: OkHttpClient = defaultHttpClient,
        url: String = LIVE_RATES_URL
    ): Map<String, Double> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching emptyMap()
                val body = response.body?.string().orEmpty()
                val parsed = json.decodeFromString(OpenErApiResponse.serializer(), body)
                parsed.rates
            }
        }.getOrDefault(emptyMap())
    }

    fun convertSighting(
        sighting: VehicleSighting,
        targetCurrency: MarketCurrency,
        usdRates: Map<String, Double> = emptyMap()
    ): VehicleSighting {
        val current = sighting.recognition
        if (current.currency.code.equals(targetCurrency.code, ignoreCase = true)) {
            return sighting
        }

        val sourcePerUsd = (usdRates[current.currency.code] ?: current.currency.approxUnitsPerUsd)
            .coerceAtLeast(0.0001)
        val targetPerUsd = (usdRates[targetCurrency.code] ?: targetCurrency.approxUnitsPerUsd)
            .coerceAtLeast(0.0001)
        val factor = targetPerUsd / sourcePerUsd

        val convertedLow = CurrencyFormatter.roundToMarketStep(current.estimatedValueLow * factor)
        val convertedMid = CurrencyFormatter.roundToMarketStep(current.estimatedValueMid * factor)
        val convertedHigh = CurrencyFormatter.roundToMarketStep(current.estimatedValueHigh * factor)

        val normalizedLow = min(convertedLow, convertedMid)
        val normalizedHigh = max(convertedHigh, convertedMid)
        val normalizedMid = convertedMid.coerceIn(normalizedLow, normalizedHigh)

        return sighting.copy(
            recognition = current.copy(
                estimatedValueLow = normalizedLow,
                estimatedValueMid = normalizedMid,
                estimatedValueHigh = normalizedHigh,
                currency = targetCurrency,
                wasCoupledLocale = targetCurrency.code == current.marketRegion.defaultCurrency.code
            )
        )
    }

    @Serializable
    private data class OpenErApiResponse(
        val rates: Map<String, Double> = emptyMap()
    )
}
