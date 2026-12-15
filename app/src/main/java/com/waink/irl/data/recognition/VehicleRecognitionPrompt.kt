package com.waink.irl.data.recognition

import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.ValuationLocalePreference
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.max
import kotlin.math.min

/**
 * Shared vehicle identification prompt, structured JSON schema, and response parser used across
 * all vision engines ([GeminiVehicleRecognitionEngine], [OpenAiCompatibleRecognitionEngine]).
 */
object VehicleRecognitionPrompt {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun buildPrompt(
        locale: ValuationLocalePreference,
        includeBoundingBox: Boolean = false,
        frameCount: Int = 1,
        includeJsonFormatReminder: Boolean = false
    ): String {
        val region = locale.marketRegion
        val currency = locale.currency
        val couplingNote = if (currency == region.defaultCurrency) {
            "Assess current real-world market value in ${region.displayName} (${region.valuationContext}) and express all prices as whole-number integers in ${currency.displayName} (${currency.code})."
        } else {
            "IMPORTANT: Assess the vehicle's current real-world market value specifically in the ${region.displayName} market (${region.valuationContext}), reflecting ${region.displayName} supply/demand/taxes/specs, and then convert that regional value into ${currency.displayName} (${currency.code}) as whole-number integers."
        }
        val boxRule = if (includeBoundingBox) {
            "\n            7. If a vehicle is visible, include boundingBox as [ymin, xmin, ymax, xmax] normalized on a 0..1000 scale around the primary vehicle."
        } else {
            ""
        }
        val introLine = if (frameCount > 1) {
            "You are given $frameCount frames showing the SAME primary motorized vehicle from slightly different angles/moments. Combine visual clues across ALL frames (grille, badges, roofline, taillights, trim details) to identify that single vehicle as accurately as possible."
        } else {
            "Examine the image and identify the primary motorized vehicle shown (car, motorcycle/motorbike, truck/bus/commercial vehicle, boat/ship/watercraft, plane/helicopter/aircraft, or specialty motorized vehicle such as a tractor, ATV, snowmobile, or train). If multiple vehicles are visible, always identify the one closest to the center of the image."
        }
        val jsonReminder = if (includeJsonFormatReminder) {
            val boxField = if (includeBoundingBox) """, "boundingBox": [ymin, xmin, ymax, xmax] or null""" else ""
            """

            Respond ONLY with a valid JSON object matching these exact keys (no markdown fences, no commentary):
            {"vehicleType":"CAR|MOTORCYCLE|TRUCK|WATERCRAFT|AIRCRAFT|OTHER|UNKNOWN","make":"string","model":"string","trim":"string or null","modelYearDisplay":"string","bodyStyle":"string","estimatedValueLow":0,"estimatedValueMid":0,"estimatedValueHigh":0,"confidence":0.0,"rarityTier":"COMMON|UNCOMMON|RARE|EXOTIC|LEGENDARY","estimatedHorsepower":"string or null","zeroToSixty":"string or null"$boxField}
            """.trimIndent()
        } else {
            ""
        }

        return """
            You are an elite multi-domain vehicle appraiser and visual identifier covering all motorized land, sea, and air vehicles.
            $introLine

            Rules:
            1. Classify vehicleType as one of: CAR, MOTORCYCLE, TRUCK, WATERCRAFT, AIRCRAFT, OTHER, or UNKNOWN.
               - Use CAR for passenger cars, sports cars, SUVs, vans, and light pickup trucks.
               - Use MOTORCYCLE for motorcycles, superbikes, scooters, mopeds, and motorbikes.
               - Use TRUCK for heavy commercial trucks, semis, buses, utility/construction vehicles, and agricultural tractors.
               - Use WATERCRAFT for boats, yachts, ships, sailboats, and personal watercraft.
               - Use AIRCRAFT for airplanes, jets, helicopters, gliders, and rotorcraft.
               - Use OTHER for trains, ATVs, snowmobiles, or other motorized vehicles.
               - Use UNKNOWN ONLY if no motorized vehicle is visible (for example: bicycles, birds, animals, people, buildings, or everyday objects).
            2. Identify the exact make/manufacturer, model, optional trim/variant, bodyStyle (e.g., Coupe, SUV, Superbike, Semi Truck, Motor Yacht, Single-Engine Prop, Attack Helicopter), and modelYearDisplay (exact year like "2023" or narrow production range like "2020-2022" if visually identical across years).
            3. $couplingNote
            4. Provide estimatedValueLow, estimatedValueMid (typical clean-condition current market value), and estimatedValueHigh in ${currency.code}. Ensure low <= mid <= high. If UNKNOWN, set values to 0.
            5. Classify rarityTier as COMMON, UNCOMMON, RARE, EXOTIC, or LEGENDARY.
            6. Always provide estimatedHorsepower (e.g. "502 HP", "2× 900 HP", "180 HP") and zeroToSixty (0-60 mph sprint time like "3.2s" for cars/motorcycles, or cruise/top speed like "140 kt" / "38 kn" for aircraft/watercraft) for the identified model/year; use null only if UNKNOWN.$boxRule$jsonReminder
        """.trimIndent()
    }

    /**
     * Standard JSON Schema (Draft-07 / OpenAI strict `json_schema` compatible, lowercase types
     * with `additionalProperties: false` and all properties listed in `required`).
     */
    fun openAiJsonSchema(includeBoundingBox: Boolean): JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        putJsonObject("properties") {
            putJsonObject("vehicleType") {
                put("type", "string")
                put(
                    "enum",
                    JsonArray(
                        listOf("CAR", "MOTORCYCLE", "TRUCK", "WATERCRAFT", "AIRCRAFT", "OTHER", "UNKNOWN")
                            .map(::JsonPrimitive)
                    )
                )
            }
            putJsonObject("make") { put("type", "string") }
            putJsonObject("model") { put("type", "string") }
            putJsonObject("trim") {
                put("type", JsonArray(listOf("string", "null").map(::JsonPrimitive)))
            }
            putJsonObject("modelYearDisplay") { put("type", "string") }
            putJsonObject("bodyStyle") { put("type", "string") }
            putJsonObject("estimatedValueLow") { put("type", "integer") }
            putJsonObject("estimatedValueMid") { put("type", "integer") }
            putJsonObject("estimatedValueHigh") { put("type", "integer") }
            putJsonObject("confidence") { put("type", "number") }
            putJsonObject("rarityTier") {
                put("type", "string")
                put(
                    "enum",
                    JsonArray(
                        listOf("COMMON", "UNCOMMON", "RARE", "EXOTIC", "LEGENDARY")
                            .map(::JsonPrimitive)
                    )
                )
            }
            putJsonObject("estimatedHorsepower") {
                put("type", JsonArray(listOf("string", "null").map(::JsonPrimitive)))
            }
            putJsonObject("zeroToSixty") {
                put("type", JsonArray(listOf("string", "null").map(::JsonPrimitive)))
            }
            if (includeBoundingBox) {
                putJsonObject("boundingBox") {
                    put("type", JsonArray(listOf("array", "null").map(::JsonPrimitive)))
                    putJsonObject("items") { put("type", "integer") }
                }
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("vehicleType"))
            add(JsonPrimitive("make"))
            add(JsonPrimitive("model"))
            add(JsonPrimitive("trim"))
            add(JsonPrimitive("modelYearDisplay"))
            add(JsonPrimitive("bodyStyle"))
            add(JsonPrimitive("estimatedValueLow"))
            add(JsonPrimitive("estimatedValueMid"))
            add(JsonPrimitive("estimatedValueHigh"))
            add(JsonPrimitive("confidence"))
            add(JsonPrimitive("rarityTier"))
            add(JsonPrimitive("estimatedHorsepower"))
            add(JsonPrimitive("zeroToSixty"))
            if (includeBoundingBox) {
                add(JsonPrimitive("boundingBox"))
            }
        }
    }

    /**
     * Gemini-dialect OpenAPI schema (uppercase types + `nullable: true`).
     */
    fun geminiResponseSchema(includeBoundingBox: Boolean): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            putJsonObject("vehicleType") {
                put("type", "STRING")
                put(
                    "enum",
                    JsonArray(
                        listOf("CAR", "MOTORCYCLE", "TRUCK", "WATERCRAFT", "AIRCRAFT", "OTHER", "UNKNOWN")
                            .map(::JsonPrimitive)
                    )
                )
            }
            putJsonObject("make") { put("type", "STRING") }
            putJsonObject("model") { put("type", "STRING") }
            putJsonObject("trim") { put("type", "STRING"); put("nullable", true) }
            putJsonObject("modelYearDisplay") { put("type", "STRING") }
            putJsonObject("bodyStyle") { put("type", "STRING") }
            putJsonObject("estimatedValueLow") { put("type", "INTEGER") }
            putJsonObject("estimatedValueMid") { put("type", "INTEGER") }
            putJsonObject("estimatedValueHigh") { put("type", "INTEGER") }
            putJsonObject("confidence") { put("type", "NUMBER") }
            putJsonObject("rarityTier") {
                put("type", "STRING")
                put(
                    "enum",
                    JsonArray(
                        listOf("COMMON", "UNCOMMON", "RARE", "EXOTIC", "LEGENDARY")
                            .map(::JsonPrimitive)
                    )
                )
            }
            putJsonObject("estimatedHorsepower") { put("type", "STRING"); put("nullable", true) }
            putJsonObject("zeroToSixty") { put("type", "STRING"); put("nullable", true) }
            if (includeBoundingBox) {
                putJsonObject("boundingBox") {
                    put("type", "ARRAY")
                    put("nullable", true)
                    putJsonObject("items") { put("type", "INTEGER") }
                }
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("vehicleType"))
            add(JsonPrimitive("make"))
            add(JsonPrimitive("model"))
            add(JsonPrimitive("modelYearDisplay"))
            add(JsonPrimitive("bodyStyle"))
            add(JsonPrimitive("estimatedValueLow"))
            add(JsonPrimitive("estimatedValueMid"))
            add(JsonPrimitive("estimatedValueHigh"))
            add(JsonPrimitive("confidence"))
            add(JsonPrimitive("rarityTier"))
            add(JsonPrimitive("estimatedHorsepower"))
            add(JsonPrimitive("zeroToSixty"))
        }
    }

    fun parseModelJsonText(
        rawModelText: String,
        locale: ValuationLocalePreference,
        localBoundingBox: NormalizedBoundingBox?,
        latencyMs: Long,
        provider: RecognitionProvider,
        modelUsed: String
    ): VehicleRecognitionResult {
        val cleanJson = extractJsonObject(rawModelText)
        val wire = json.decodeFromString(VehicleWirePayload.serializer(), cleanJson)

        val vehicleType = VehicleType.fromWire(wire.vehicleType)
        val clampedLow = max(0L, wire.estimatedValueLow)
        val clampedMid = max(0L, wire.estimatedValueMid)
        val clampedHigh = max(0L, wire.estimatedValueHigh)

        val normalizedLow = min(clampedLow, if (clampedMid > 0) clampedMid else clampedLow)
        val normalizedHigh = max(clampedHigh, max(clampedMid, normalizedLow))
        val normalizedMid = when {
            clampedMid > 0L -> clampedMid.coerceIn(normalizedLow, normalizedHigh)
            normalizedHigh > 0L -> (normalizedLow + normalizedHigh) / 2L
            else -> 0L
        }

        val box = localBoundingBox?.takeIf { it.isValid() }
            ?: wire.boundingBox?.takeIf { it.size == 4 }?.let { coords ->
                NormalizedBoundingBox(
                    ymin = coords[0].coerceIn(0, 1000),
                    xmin = coords[1].coerceIn(0, 1000),
                    ymax = coords[2].coerceIn(0, 1000),
                    xmax = coords[3].coerceIn(0, 1000)
                ).takeIf { it.isValid() }
            }

        val yearDisplay = wire.modelYearDisplay.trim().ifEmpty { "Unknown Year" }
        val years = Regex("\\d{4}").findAll(yearDisplay).map { it.value.toInt() }.toList()

        return VehicleRecognitionResult(
            vehicleType = vehicleType,
            make = wire.make.trim(),
            model = wire.model.trim(),
            trim = wire.trim?.trim()?.takeIf { it.isNotEmpty() },
            modelYearDisplay = yearDisplay,
            modelYearMin = years.minOrNull(),
            modelYearMax = years.maxOrNull(),
            bodyStyle = wire.bodyStyle.trim().ifEmpty {
                when (vehicleType) {
                    VehicleType.MOTORCYCLE -> "Motorcycle"
                    VehicleType.TRUCK -> "Truck"
                    VehicleType.WATERCRAFT -> "Watercraft"
                    VehicleType.AIRCRAFT -> "Aircraft"
                    else -> "Vehicle"
                }
            },
            estimatedValueLow = normalizedLow,
            estimatedValueMid = normalizedMid,
            estimatedValueHigh = normalizedHigh,
            marketRegion = locale.marketRegion,
            currency = locale.currency,
            wasCoupledLocale = locale.isCoupled,
            confidence = wire.confidence.coerceIn(0f, 1f),
            rarityTier = RarityTier.fromWire(wire.rarityTier),
            estimatedHorsepower = normalizeHorsepower(wire.estimatedHorsepower),
            zeroToSixty = normalizeSpeedMetric(wire.zeroToSixty, vehicleType),
            boundingBox = box,
            latencyMs = latencyMs,
            provider = provider,
            modelUsed = modelUsed
        )
    }

    private fun extractJsonObject(text: String): String {
        val stripped = stripMarkdownCodeFences(text)
        val firstBrace = stripped.indexOf('{')
        val lastBrace = stripped.lastIndexOf('}')
        if (firstBrace != -1 && lastBrace > firstBrace) {
            return stripped.substring(firstBrace, lastBrace + 1)
        }
        return stripped
    }

    private fun stripMarkdownCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val lastFence = trimmed.lastIndexOf("```")
        if (firstNewline == -1 || lastFence <= firstNewline) return trimmed
        return trimmed.substring(firstNewline + 1, lastFence).trim()
    }

    private fun normalizeHorsepower(raw: String?): String? {
        val cleaned = raw?.trim()?.takeIf { isMeaningfulSpec(it) } ?: return null
        return if (cleaned.any { it.isLetter() }) cleaned else "$cleaned HP"
    }

    private fun normalizeSpeedMetric(raw: String?, vehicleType: VehicleType): String? {
        val cleaned = raw?.trim()?.takeIf { isMeaningfulSpec(it) } ?: return null
        if (vehicleType == VehicleType.CAR || vehicleType == VehicleType.MOTORCYCLE) {
            val withoutPrefix = cleaned
                .replace(Regex("(?i)^0\\s*[-–to]+\\s*(60|100)(\\s*(mph|km/h|kph))?\\s*(in|:)?\\s*"), "")
                .trim()
            val normalizedSec = withoutPrefix
                .replace(Regex("(?i)\\s*(seconds|second|secs|sec)\\.?$"), "s")
                .trim()
            return if (normalizedSec.matches(Regex("^\\d+(\\.\\d+)?(\\s*[-–]\\s*\\d+(\\.\\d+)?)?$"))) {
                "${normalizedSec}s"
            } else {
                normalizedSec
            }
        }
        return cleaned
    }

    private fun isMeaningfulSpec(value: String): Boolean {
        val lower = value.lowercase()
        return lower.isNotEmpty() &&
            lower != "null" &&
            lower != "n/a" &&
            lower != "na" &&
            lower != "none" &&
            lower != "unknown" &&
            lower != "-"
    }

    @Serializable
    private data class VehicleWirePayload(
        val vehicleType: String = "UNKNOWN",
        val make: String = "",
        val model: String = "",
        val trim: String? = null,
        val modelYearDisplay: String = "",
        val bodyStyle: String = "",
        val estimatedValueLow: Long = 0L,
        val estimatedValueMid: Long = 0L,
        val estimatedValueHigh: Long = 0L,
        val confidence: Float = 0.0f,
        val rarityTier: String = "COMMON",
        val estimatedHorsepower: String? = null,
        val zeroToSixty: String? = null,
        val boundingBox: List<Int>? = null
    )
}
