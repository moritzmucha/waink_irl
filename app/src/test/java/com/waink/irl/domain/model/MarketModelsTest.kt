package com.waink.irl.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketModelsTest {

    @Test
    fun coupledMode_changingRegionUpdatesCurrencyAutomatically() {
        val initial = ValuationLocalePreference(
            marketRegion = MarketRegion.US,
            currency = MarketCurrency.USD,
            isCoupled = true
        )

        val inGermany = initial.withRegion(MarketRegion.DE)
        assertEquals(MarketRegion.DE, inGermany.marketRegion)
        assertEquals(MarketCurrency.EUR, inGermany.currency)
        assertTrue(inGermany.isCoupled)

        val inJapan = inGermany.withRegion(MarketRegion.JP)
        assertEquals(MarketRegion.JP, inJapan.marketRegion)
        assertEquals(MarketCurrency.JPY, inJapan.currency)
        assertTrue(inJapan.isCoupled)
    }

    @Test
    fun independentMode_changingRegionPreservesDisplayCurrency() {
        val decoupled = ValuationLocalePreference(
            marketRegion = MarketRegion.US,
            currency = MarketCurrency.USD,
            isCoupled = true
        ).withCoupled(false)

        assertFalse(decoupled.isCoupled)

        val japanInUsd = decoupled.withRegion(MarketRegion.JP)
        assertEquals(MarketRegion.JP, japanInUsd.marketRegion)
        assertEquals(MarketCurrency.USD, japanInUsd.currency)
        assertFalse(japanInUsd.isCoupled)
        assertTrue(japanInUsd.hudBadgeLabel().contains("JP • USD"))
    }

    @Test
    fun selectingNonDefaultCurrencyWhileCoupled_autoDecouples() {
        val coupled = ValuationLocalePreference(
            marketRegion = MarketRegion.DE,
            currency = MarketCurrency.EUR,
            isCoupled = true
        )

        val deInGbp = coupled.withCurrency(MarketCurrency.GBP)
        assertEquals(MarketRegion.DE, deInGbp.marketRegion)
        assertEquals(MarketCurrency.GBP, deInGbp.currency)
        assertFalse(deInGbp.isCoupled)
    }

    @Test
    fun reEnablingCoupledMode_snapsCurrencyToRegionDefault() {
        val independent = ValuationLocalePreference(
            marketRegion = MarketRegion.UK,
            currency = MarketCurrency.EUR,
            isCoupled = false
        )

        val recoupled = independent.withCoupled(true)
        assertTrue(recoupled.isCoupled)
        assertEquals(MarketRegion.UK, recoupled.marketRegion)
        assertEquals(MarketCurrency.GBP, recoupled.currency)
    }

    @Test
    fun currencyFormatter_formatsPrefixAndSuffixCurrenciesCleanly() {
        assertEquals("$232,000", CurrencyFormatter.format(232_000, MarketCurrency.USD))
        assertEquals("€168,500", CurrencyFormatter.format(168_500, MarketCurrency.EUR))
        assertEquals("¥24,800,000", CurrencyFormatter.format(24_800_000, MarketCurrency.JPY))
        assertEquals("145,000 zł", CurrencyFormatter.format(145_000, MarketCurrency.PLN))
        assertEquals(
            "£28,000 – £34,500",
            CurrencyFormatter.formatRange(28_000, 34_500, MarketCurrency.GBP)
        )
    }

    @Test
    fun catalog_isPopulatedFromIsoStandardsAndAlphabeticallySorted() {
        val regions = MarketCatalog.allRegions
        assertTrue(regions.size >= 200)
        assertTrue(regions.all { it.displayName.isNotBlank() && it.flagEmoji.isNotBlank() })

        val regionNames = regions.map { it.displayName.lowercase() }
        assertEquals(regionNames.sorted(), regionNames)

        val currencies = MarketCatalog.allCurrencies
        assertTrue(currencies.size >= 100)
        val currencyCodes = currencies.map { it.code }
        assertEquals(currencyCodes.sorted(), currencyCodes)

        // Search filters by name and ISO code
        assertTrue(MarketCatalog.searchRegions("JP").any { it.code == "JP" })
        assertTrue(MarketCatalog.searchCurrencies("EUR").any { it.code == "EUR" })
    }
}
