package com.waink.irl.domain.model

import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import kotlin.math.roundToLong

data class MarketCurrency(
    val code: String,
    val symbol: String,
    val displayName: String,
    val approxUnitsPerUsd: Double,
    val symbolSuffix: Boolean = false
) {
    companion object {
        val USD: MarketCurrency get() = MarketCatalog.currencyByCode("USD")
        val EUR: MarketCurrency get() = MarketCatalog.currencyByCode("EUR")
        val GBP: MarketCurrency get() = MarketCatalog.currencyByCode("GBP")
        val JPY: MarketCurrency get() = MarketCatalog.currencyByCode("JPY")
        val PLN: MarketCurrency get() = MarketCatalog.currencyByCode("PLN")

        val entries: List<MarketCurrency> get() = MarketCatalog.allCurrencies

        fun fromCode(code: String?): MarketCurrency = MarketCatalog.currencyByCode(code)
    }
}

data class MarketRegion(
    val code: String,
    val displayName: String,
    val flagEmoji: String,
    val defaultCurrency: MarketCurrency,
    val demoPriceFactorVsUs: Double,
    val valuationContext: String,
    val isSupranational: Boolean = false
) {
    companion object {
        val US: MarketRegion get() = MarketCatalog.regionByCode("US")
        val DE: MarketRegion get() = MarketCatalog.regionByCode("DE")
        val UK: MarketRegion get() = MarketCatalog.regionByCode("GB")
        val JP: MarketRegion get() = MarketCatalog.regionByCode("JP")
        val EU: MarketRegion get() = MarketCatalog.regionByCode("EU")
        val GLOBAL: MarketRegion get() = MarketCatalog.regionByCode("GLOBAL")

        val entries: List<MarketRegion> get() = MarketCatalog.allRegions

        fun fromCode(code: String?): MarketRegion = MarketCatalog.regionByCode(code)
    }
}

/**
 * Comprehensive, alphabetically sorted catalog of ISO 3166-1 countries (plus Global Average & EU)
 * and ISO 4217 currencies.
 */
object MarketCatalog {

    private data class CurrencyOverride(
        val symbol: String,
        val approxUnitsPerUsd: Double,
        val symbolSuffix: Boolean = false,
        val displayNameOverride: String? = null
    )

    private val currencyOverrides: Map<String, CurrencyOverride> = mapOf(
        "USD" to CurrencyOverride("$", 1.0),
        "EUR" to CurrencyOverride("€", 0.92),
        "GBP" to CurrencyOverride("£", 0.79),
        "JPY" to CurrencyOverride("¥", 152.0),
        "CHF" to CurrencyOverride("CHF ", 0.88),
        "CAD" to CurrencyOverride("CA$", 1.38),
        "AUD" to CurrencyOverride("A$", 1.54),
        "NZD" to CurrencyOverride("NZ$", 1.68),
        "TWD" to CurrencyOverride("NT$", 32.5, displayNameOverride = "New Taiwan Dollar"),
        "SGD" to CurrencyOverride("S$", 1.34),
        "THB" to CurrencyOverride("฿", 34.5),
        "HKD" to CurrencyOverride("HK$", 7.78),
        "KRW" to CurrencyOverride("₩", 1390.0),
        "CNY" to CurrencyOverride("CN¥", 7.22),
        "MYR" to CurrencyOverride("RM ", 4.45),
        "IDR" to CurrencyOverride("Rp ", 15_900.0),
        "PHP" to CurrencyOverride("₱", 58.0),
        "VND" to CurrencyOverride("₫", 25_400.0, symbolSuffix = true),
        "INR" to CurrencyOverride("₹", 84.5),
        "AED" to CurrencyOverride("AED ", 3.67),
        "SAR" to CurrencyOverride("SAR ", 3.75),
        "QAR" to CurrencyOverride("QAR ", 3.64),
        "ILS" to CurrencyOverride("₪", 3.65),
        "TRY" to CurrencyOverride("₺", 34.8),
        "PLN" to CurrencyOverride(" zł", 4.02, symbolSuffix = true),
        "CZK" to CurrencyOverride(" Kč", 23.4, symbolSuffix = true),
        "HUF" to CurrencyOverride(" Ft", 385.0, symbolSuffix = true),
        "RON" to CurrencyOverride(" lei", 4.58, symbolSuffix = true),
        "SEK" to CurrencyOverride(" kr", 10.65, symbolSuffix = true),
        "NOK" to CurrencyOverride(" kr", 11.0, symbolSuffix = true),
        "DKK" to CurrencyOverride(" kr", 6.86, symbolSuffix = true),
        "ISK" to CurrencyOverride(" kr", 138.0, symbolSuffix = true),
        "BRL" to CurrencyOverride("R$", 5.80),
        "MXN" to CurrencyOverride("MX$", 19.8),
        "ARS" to CurrencyOverride("AR$", 1010.0),
        "CLP" to CurrencyOverride("CL$", 965.0),
        "COP" to CurrencyOverride("CO$", 4350.0),
        "ZAR" to CurrencyOverride("R ", 18.1),
        "UAH" to CurrencyOverride("₴", 41.5),
        "RUB" to CurrencyOverride("₽", 98.0)
    )

    private val regionalMarketHighlights: Map<String, Pair<Double, String>> = mapOf(
        "US" to (1.00 to "United States retail, dealer, and enthusiast auction market (e.g. Autotrader, Bring a Trailer, CycleTrader)."),
        "AT" to (1.12 to "Austrian automotive & motorcycle market (e.g. willhaben, AutoScout24 AT), accounting for Austrian NoVA registration tax and VAT."),
        "DE" to (1.04 to "German automotive & motorcycle market (e.g. mobile.de, AutoScout24 DE), including local VAT and enthusiast demand."),
        "CH" to (1.12 to "Swiss car and motorcycle market (e.g. AutoScout24.ch)."),
        "GB" to (0.94 to "United Kingdom RHD car and motorcycle market (e.g. AutoTrader UK, PistonHeads)."),
        "NL" to (1.18 to "Dutch car and motorcycle market (e.g. AutoTrack, Marktplaats), reflecting Dutch BPM vehicle registration tax."),
        "NO" to (1.16 to "Norwegian vehicle market (e.g. Finn.no), reflecting local EV incentives and ICE registration taxes."),
        "DK" to (1.35 to "Danish vehicle market (e.g. Bilbasen), reflecting high Danish vehicle registration duties."),
        "FR" to (1.06 to "French car and motorcycle market (e.g. leboncoin, La Centrale), including local malus ecological tax on high-emission vehicles."),
        "IT" to (1.05 to "Italian car and motorcycle market (e.g. AutoScout24 IT, Subito), including superbollo luxury tax effects."),
        "JP" to (0.86 to "Japanese domestic vehicle & auction market (e.g. Goo-net, CarSensor, USS auctions)."),
        "SG" to (2.40 to "Singapore car and motorcycle market (e.g. Sgcarmart), including Certificate of Entitlement (COE), ARF, and local duties."),
        "AU" to (1.10 to "Australian RHD vehicle and motorcycle market (e.g. carsales.com.au, bikesales.com.au)."),
        "CA" to (0.98 to "Canadian retail and private-party market (e.g. AutoTrader.ca)."),
        "AE" to (0.96 to "UAE / Dubai GCC-spec luxury and used vehicle market (e.g. Dubizzle, Dubicars).")
    )

    private val excludedPseudoCurrencies = setOf(
        "XAU", "XAG", "XPT", "XPD", "XBA", "XBB", "XBC", "XBD", "XDR", "XSU", "XTS", "XUA", "XXX"
    )

    val allCurrencies: List<MarketCurrency> by lazy {
        val byCode = linkedMapOf<String, MarketCurrency>()

        Currency.getAvailableCurrencies().forEach { jvmCurrency ->
            val code = jvmCurrency.currencyCode.uppercase(Locale.US)
            if (code.length != 3 || code in excludedPseudoCurrencies) return@forEach
            val override = currencyOverrides[code]
            val rawSymbol = override?.symbol ?: jvmCurrency.getSymbol(Locale.US).let { sym ->
                if (sym == code) "$code " else sym
            }
            val displayName = override?.displayNameOverride
                ?: runCatching { jvmCurrency.getDisplayName(Locale.ENGLISH) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                ?: code

            byCode[code] = MarketCurrency(
                code = code,
                symbol = rawSymbol,
                displayName = displayName,
                approxUnitsPerUsd = override?.approxUnitsPerUsd ?: 1.0,
                symbolSuffix = override?.symbolSuffix ?: false
            )
        }

        // Guarantee every curated currency exists even on minimal JVMs
        currencyOverrides.forEach { (code, override) ->
            if (code !in byCode) {
                byCode[code] = MarketCurrency(
                    code = code,
                    symbol = override.symbol,
                    displayName = override.displayNameOverride ?: code,
                    approxUnitsPerUsd = override.approxUnitsPerUsd,
                    symbolSuffix = override.symbolSuffix
                )
            }
        }

        byCode.values.sortedBy { it.code }
    }

    private val currencyMap: Map<String, MarketCurrency> by lazy {
        allCurrencies.associateBy { it.code }
    }

    val allRegions: List<MarketRegion> by lazy {
        val countries = mutableListOf<MarketRegion>()

        Locale.getISOCountries().forEach { rawCode ->
            val code = rawCode.uppercase(Locale.US)
            if (code.length != 2) return@forEach

            val displayName = Locale("", code).getDisplayCountry(Locale.ENGLISH).trim()
            if (displayName.isBlank() || displayName.equals(code, ignoreCase = true)) return@forEach

            val defaultCurrencyCode = runCatching {
                Currency.getInstance(Locale("", code)).currencyCode
            }.getOrNull() ?: "USD"
            val defaultCurrency = currencyMap[defaultCurrencyCode] ?: currencyByCode("USD")

            val highlight = regionalMarketHighlights[code]
            val demoFactor = highlight?.first ?: 1.00
            val contextText = highlight?.second
                ?: "$displayName local car and motorcycle retail, dealer, and private-party market (accounting for local taxes, duties, and demand)."

            countries += MarketRegion(
                code = code,
                displayName = displayName,
                flagEmoji = countryCodeToFlagEmoji(code),
                defaultCurrency = defaultCurrency,
                demoPriceFactorVsUs = demoFactor,
                valuationContext = contextText,
                isSupranational = false
            )
        }

        val supranational = listOf(
            MarketRegion(
                code = "EU",
                displayName = "European Union",
                flagEmoji = "\uD83C\uDDEA\uD83C\uDDFA",
                defaultCurrency = currencyByCode("EUR"),
                demoPriceFactorVsUs = 1.06,
                valuationContext = "Pan-European Union used and collector vehicle market (e.g. AutoScout24 EU average).",
                isSupranational = true
            ),
            MarketRegion(
                code = "GLOBAL",
                displayName = "Global Average",
                flagEmoji = "\uD83C\uDF10",
                defaultCurrency = currencyByCode("USD"),
                demoPriceFactorVsUs = 1.00,
                valuationContext = "Global international collector and retail average market value.",
                isSupranational = true
            )
        )

        (countries + supranational).sortedBy { it.displayName.lowercase(Locale.ENGLISH) }
    }

    private val regionMap: Map<String, MarketRegion> by lazy {
        allRegions.associateBy { it.code }
    }

    fun currencyByCode(code: String?): MarketCurrency {
        val normalized = code?.trim()?.uppercase(Locale.US)
        return currencyMap[normalized] ?: currencyMap["USD"]!!
    }

    fun regionByCode(code: String?): MarketRegion {
        val normalized = code?.trim()?.uppercase(Locale.US)
        return regionMap[normalized] ?: regionMap["US"]!!
    }

    /**
     * Detects the user's device locale country (falling back to US if unavailable).
     */
    fun deviceDefaultRegion(): MarketRegion {
        val deviceCountry = Locale.getDefault().country.uppercase(Locale.US)
        return regionMap[deviceCountry] ?: regionMap["US"]!!
    }

    fun searchRegions(query: String): List<MarketRegion> {
        val q = query.trim()
        if (q.isEmpty()) return allRegions
        return allRegions.filter { region ->
            region.displayName.contains(q, ignoreCase = true) ||
                region.code.equals(q, ignoreCase = true) ||
                (region.code == "GB" && q.equals("UK", ignoreCase = true)) ||
                region.defaultCurrency.code.contains(q, ignoreCase = true)
        }
    }

    fun searchCurrencies(query: String): List<MarketCurrency> {
        val q = query.trim()
        if (q.isEmpty()) return allCurrencies
        return allCurrencies.filter { currency ->
            currency.code.contains(q, ignoreCase = true) ||
                currency.displayName.contains(q, ignoreCase = true) ||
                currency.symbol.trim().contains(q, ignoreCase = true)
        }
    }

    internal fun countryCodeToFlagEmoji(isoCountryCode: String): String {
        val upper = isoCountryCode.uppercase(Locale.US)
        if (upper.length != 2 || upper.any { it !in 'A'..'Z' }) return "\uD83C\uDF10"
        val first = Character.toChars(0x1F1E6 + (upper[0] - 'A'))
        val second = Character.toChars(0x1F1E6 + (upper[1] - 'A'))
        return String(first) + String(second)
    }
}

/**
 * Represents the user's chosen valuation market region and display currency.
 *
 * When [isCoupled] is true, changing [marketRegion] automatically sets [currency] to
 * [MarketRegion.defaultCurrency]. When [isCoupled] is false, the user can evaluate market value
 * in one region (e.g., Japan or Taiwan) while displaying the estimated value in any currency (e.g., EUR or USD).
 */
data class ValuationLocalePreference(
    val marketRegion: MarketRegion = MarketCatalog.deviceDefaultRegion(),
    val currency: MarketCurrency = marketRegion.defaultCurrency,
    val isCoupled: Boolean = true
) {
    fun withRegion(newRegion: MarketRegion): ValuationLocalePreference {
        return if (isCoupled) {
            copy(
                marketRegion = newRegion,
                currency = newRegion.defaultCurrency
            )
        } else {
            copy(marketRegion = newRegion)
        }
    }

    fun withCurrency(newCurrency: MarketCurrency): ValuationLocalePreference {
        return if (isCoupled && newCurrency != marketRegion.defaultCurrency) {
            copy(
                currency = newCurrency,
                isCoupled = false
            )
        } else {
            copy(currency = newCurrency)
        }
    }

    fun withCoupled(coupled: Boolean): ValuationLocalePreference {
        return if (coupled) {
            copy(
                isCoupled = true,
                currency = marketRegion.defaultCurrency
            )
        } else {
            copy(isCoupled = false)
        }
    }

    /** Compact HUD badge text, e.g. "US • USD" or "JP • EUR". */
    fun hudBadgeLabel(): String = "${marketRegion.flagEmoji} ${marketRegion.code} • ${currency.code}"

    /** Detailed subtitle for the valuation HUD card. */
    fun marketCaption(): String {
        return if (currency == marketRegion.defaultCurrency) {
            "${marketRegion.displayName.uppercase(Locale.US)} MARKET (${currency.code})"
        } else {
            "${marketRegion.displayName.uppercase(Locale.US)} MARKET • DISPLAYED IN ${currency.code}"
        }
    }
}

object CurrencyFormatter {
    fun format(amount: Long, currency: MarketCurrency): String {
        val numberFormat = NumberFormat.getIntegerInstance(Locale.US)
        val formattedNumber = numberFormat.format(amount)
        return if (currency.symbolSuffix) {
            "$formattedNumber${currency.symbol}"
        } else {
            "${currency.symbol}$formattedNumber"
        }
    }

    fun formatRange(low: Long, high: Long, currency: MarketCurrency): String {
        return "${format(low, currency)} – ${format(high, currency)}"
    }

    /**
     * Rounds a converted value to clean market-estimate increments (e.g., nearest 100 or 500 or 1,000)
     * so demo valuations look natural in any currency.
     */
    fun roundToMarketStep(rawAmount: Double): Long {
        if (rawAmount <= 0.0) return 0L
        val step = when {
            rawAmount < 10_000 -> 100.0
            rawAmount < 100_000 -> 500.0
            rawAmount < 1_000_000 -> 1_000.0
            rawAmount < 10_000_000 -> 10_000.0
            else -> 100_000.0
        }
        return (rawAmount / step).roundToLong() * step.toLong()
    }
}
