package com.waink.irl.domain.model

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CurrencyConverterTest {

    private fun sampleSighting(
        low: Long = 90_000L,
        mid: Long = 100_000L,
        high: Long = 110_000L,
        currency: MarketCurrency = MarketCurrency.USD
    ): VehicleSighting = VehicleSighting(
        id = 1L,
        capturedAtEpochMs = 1_700_000_000_000L,
        photoPath = "/tmp/sample.jpg",
        recognition = VehicleRecognitionResult(
            vehicleType = VehicleType.CAR,
            make = "Porsche",
            model = "911 Carrera",
            trim = null,
            modelYearDisplay = "2022",
            modelYearMin = 2022,
            modelYearMax = 2022,
            bodyStyle = "Coupe",
            estimatedValueLow = low,
            estimatedValueMid = mid,
            estimatedValueHigh = high,
            marketRegion = MarketRegion.US,
            currency = currency,
            wasCoupledLocale = true,
            confidence = 0.95f,
            rarityTier = RarityTier.RARE,
            estimatedHorsepower = "379 HP",
            zeroToSixty = "4.0s",
            boundingBox = null,
            latencyMs = 900L,
            provider = RecognitionProvider.GEMINI,
            modelUsed = "gemini-flash-latest"
        )
    )

    @Test
    fun convertSighting_convertsValuesUsingProvidedLiveRatesAndPreservesOrdering() {
        val original = sampleSighting(low = 90_000L, mid = 100_000L, high = 110_000L, currency = MarketCurrency.USD)
        val rates = mapOf("USD" to 1.0, "EUR" to 0.90)

        val converted = CurrencyConverter.convertSighting(original, MarketCurrency.EUR, rates)

        assertEquals(MarketCurrency.EUR, converted.recognition.currency)
        assertEquals(81_000L, converted.recognition.estimatedValueLow)
        assertEquals(90_000L, converted.recognition.estimatedValueMid)
        assertEquals(99_000L, converted.recognition.estimatedValueHigh)
        assertTrue(converted.recognition.estimatedValueLow <= converted.recognition.estimatedValueMid)
        assertTrue(converted.recognition.estimatedValueMid <= converted.recognition.estimatedValueHigh)
    }

    @Test
    fun convertSighting_skipsSightingAlreadyInTargetCurrency() {
        val original = sampleSighting(currency = MarketCurrency.EUR)
        val result = CurrencyConverter.convertSighting(original, MarketCurrency.EUR)
        assertSame(original, result)
    }

    @Test
    fun convertSighting_fallsBackToBuiltInRatesWhenLiveRatesUnavailable() {
        val original = sampleSighting(low = 45_000L, mid = 50_000L, high = 55_000L, currency = MarketCurrency.USD)
        val converted = CurrencyConverter.convertSighting(original, MarketCurrency.JPY, emptyMap())

        assertEquals(MarketCurrency.JPY, converted.recognition.currency)
        assertTrue(converted.recognition.estimatedValueMid > 5_000_000L)
        assertTrue(converted.recognition.estimatedValueLow <= converted.recognition.estimatedValueMid)
        assertTrue(converted.recognition.estimatedValueMid <= converted.recognition.estimatedValueHigh)
    }

    @Test
    fun fetchUsdRates_parsesOpenErApiResponse() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"result":"success","rates":{"USD":1.0,"EUR":0.91,"JPY":154.2}}""")
            )
            val rates = CurrencyConverter.fetchUsdRates(url = server.url("/latest/USD").toString())
            assertEquals(0.91, rates["EUR"] ?: 0.0, 0.001)
            assertEquals(154.2, rates["JPY"] ?: 0.0, 0.001)
        } finally {
            server.shutdown()
        }
    }
}
