package com.waink.irl.data.recognition

import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.ValuationLocalePreference
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoVehicleRecognitionEngineTest {

    @Test
    fun demoEngine_pricesVehiclesInRequestedRegionAndCurrency() = runTest {
        val engine = DemoVehicleRecognitionEngine(simulatedDelayMs = 0L)
        val locale = ValuationLocalePreference(
            marketRegion = MarketRegion.JP,
            currency = MarketCurrency.EUR,
            isCoupled = false
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(0), 100, 100),
                locale = locale
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(RecognitionProvider.DEMO, result.provider)
        assertEquals(MarketRegion.JP, result.marketRegion)
        assertEquals(MarketCurrency.EUR, result.currency)
        assertTrue(result.estimatedValueLow <= result.estimatedValueMid)
        assertTrue(result.estimatedValueMid <= result.estimatedValueHigh)
        assertTrue(result.estimatedValueMid > 0L)
    }
}
