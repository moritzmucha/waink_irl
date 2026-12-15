package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.GeminiModelRanking
import com.waink.irl.data.preferences.GeminiModelSpec
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.ValuationLocalePreference
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min

/**
 * Gemini Vision API client supporting selectable [LatencyProfile] modes:
 * - [LatencyProfile.ACCURATE]: Up to 2048px WebP crop, default model resolution & reasoning.
 * - [LatencyProfile.FAST]: Up to 1024px WebP crop, `MEDIA_RESOLUTION_MEDIUM`, minimal thinking.
 *
 * Both modes share the same clear descriptive prompt & JSON schema (with `modelYearMin`/`Max`
 * parsed locally from `modelYearDisplay`), live model discovery via `/v1beta/models`, and
 * automatic 404 / 400 fallbacks.
 */
class GeminiVehicleRecognitionEngine(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL
) : VehicleRecognitionEngine {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * Pre-warms DNS, TCP, and TLS/HTTP2 in OkHttp's connection pool before the user snaps a photo.
     */
    suspend fun warmUpConnection(apiKey: String) = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return@withContext
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/v1beta/models?pageSize=1")
                .header("x-goog-api-key", trimmed)
                .get()
                .build()
            httpClient.newCall(req).execute().use { /* keep connection alive in pool */ }
        }
    }

    override suspend fun recognize(request: RecognitionRequest): RecognitionOutcome =
        withContext(Dispatchers.IO) {
            val apiKey = request.apiKey.trim()
            if (apiKey.isEmpty()) {
                return@withContext RecognitionOutcome.Failure(
                    message = "Missing Gemini API key. Add your key in Settings or enable Demo Mode."
                )
            }

            val askGeminiForBox = request.frame.localBoundingBox == null
            val frames = request.allFrames
            val prompt = buildRecognitionPrompt(
                locale = request.locale,
                includeBoundingBox = askGeminiForBox,
                frameCount = frames.size
            )
            val encodedImages = frames.map { frame ->
                EncodedImagePart(
                    mimeType = frame.mimeType,
                    base64Data = Base64.getEncoder().encodeToString(frame.imageBytes)
                )
            }
            val requestedModelId = request.model.modelId.removePrefix("models/")

            var attempt = executeWithConfigFallback(
                apiKey = apiKey,
                modelId = requestedModelId,
                prompt = prompt,
                encodedImages = encodedImages,
                request = request
            )

            // If the selected model ID was retired/404, auto-discover an active model for this key and retry once
            if (attempt is AttemptResult.ModelNotFound) {
                val discovered = fetchAvailableModels(apiKey).getOrNull().orEmpty()
                val fallback = pickBestFallbackModel(discovered, excludeId = requestedModelId)
                if (fallback != null) {
                    attempt = executeWithConfigFallback(
                        apiKey = apiKey,
                        modelId = fallback.modelId,
                        prompt = prompt,
                        encodedImages = encodedImages,
                        request = request
                    )
                }
            }

            when (attempt) {
                is AttemptResult.Success -> RecognitionOutcome.Success(attempt.result)
                is AttemptResult.ModelNotFound -> RecognitionOutcome.Failure(attempt.message)
                is AttemptResult.BadRequest -> RecognitionOutcome.Failure(attempt.message)
                is AttemptResult.Failure -> RecognitionOutcome.Failure(attempt.message)
            }
        }

    suspend fun fetchAvailableModels(apiKey: String): Result<List<GeminiModelSpec>> =
        withContext(Dispatchers.IO) {
            val trimmedKey = apiKey.trim()
            if (trimmedKey.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Enter a Gemini API key first."))
            }

            val endpoint = "${baseUrl.trimEnd('/')}/v1beta/models?pageSize=100"
            val httpRequest = Request.Builder()
                .url(endpoint)
                .header("x-goog-api-key", trimmedKey)
                .get()
                .build()

            runCatching {
                httpClient.newCall(httpRequest).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = extractApiErrorMessage(rawBody) ?: "HTTP ${response.code}"
                        error("Could not list Gemini models: $detail")
                    }
                    val envelope = json.decodeFromString(GeminiModelsListResponse.serializer(), rawBody)
                    val discovered = envelope.models
                        .filter { model ->
                            val supportsGenerate = model.supportedGenerationMethods.any {
                                it.equals("generateContent", ignoreCase = true)
                            }
                            supportsGenerate && GeminiModelRanking.isSupportedVisionModel(model.name)
                        }
                        .map { model ->
                            val cleanId = model.name.removePrefix("models/")
                            GeminiModelSpec(
                                modelId = cleanId,
                                displayName = model.displayName?.takeIf { it.isNotBlank() } ?: cleanId,
                                description = model.description?.takeIf { it.isNotBlank() }
                                    ?.take(96)
                                    ?: "Available via your Gemini API key"
                            )
                        }
                    GeminiModelRanking.rankModels(discovered)
                }
            }
        }

    private data class EncodedImagePart(
        val mimeType: String,
        val base64Data: String
    )

    private sealed interface AttemptResult {
        data class Success(val result: VehicleRecognitionResult) : AttemptResult
        data class ModelNotFound(val message: String) : AttemptResult
        data class BadRequest(val message: String) : AttemptResult
        data class Failure(val message: String) : AttemptResult
    }

    private suspend fun executeWithConfigFallback(
        apiKey: String,
        modelId: String,
        prompt: String,
        encodedImages: List<EncodedImagePart>,
        request: RecognitionRequest
    ): AttemptResult {
        val hasOptionalKnobs = request.latencyProfile.mediaResolution != null ||
            request.latencyProfile.useMinimalThinking
        val first = executeGenerateContent(
            apiKey = apiKey,
            modelId = modelId,
            prompt = prompt,
            encodedImages = encodedImages,
            request = request,
            includeOptionalLatencyKnobs = hasOptionalKnobs
        )
        // If a particular model doesn't accept thinkingLevel or mediaResolution, retry cleanly without them
        if (first is AttemptResult.BadRequest && hasOptionalKnobs) {
            return executeGenerateContent(
                apiKey = apiKey,
                modelId = modelId,
                prompt = prompt,
                encodedImages = encodedImages,
                request = request,
                includeOptionalLatencyKnobs = false
            )
        }
        return first
    }

    private suspend fun executeGenerateContent(
        apiKey: String,
        modelId: String,
        prompt: String,
        encodedImages: List<EncodedImagePart>,
        request: RecognitionRequest,
        includeOptionalLatencyKnobs: Boolean
    ): AttemptResult {
        val startNs = System.nanoTime()
        val askGeminiForBox = request.frame.localBoundingBox == null
        val payload = buildRequestPayload(
            prompt = prompt,
            encodedImages = encodedImages,
            modelId = modelId,
            latencyProfile = request.latencyProfile,
            includeBoundingBoxInSchema = askGeminiForBox,
            includeOptionalLatencyKnobs = includeOptionalLatencyKnobs
        )

        val endpoint = "${baseUrl.trimEnd('/')}/v1beta/models/$modelId:generateContent"
        val httpRequest = Request.Builder()
            .url(endpoint)
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            httpClient.newCall(httpRequest).awaitResponse().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

                if (!response.isSuccessful) {
                    val apiError = extractApiErrorMessage(rawBody)
                    return when (response.code) {
                        400 -> AttemptResult.BadRequest(
                            "Gemini rejected the request: ${apiError ?: "check API key & model"}"
                        )
                        401, 403 -> AttemptResult.Failure(
                            "Invalid or unauthorized Gemini API key."
                        )
                        404 -> AttemptResult.ModelNotFound(
                            "Selected model ($modelId) was not found${apiError?.let { ": $it" }.orEmpty()}. Open Settings and tap Refresh Models."
                        )
                        429 -> AttemptResult.Failure(
                            "Gemini API rate limit reached. Try again in a moment."
                        )
                        else -> AttemptResult.Failure(
                            "Gemini API error (${response.code}): ${apiError ?: "unexpected response"}"
                        )
                    }
                }

                val parsed = parseGenerateContentResponse(
                    rawBody = rawBody,
                    locale = request.locale,
                    localBoundingBox = request.frame.localBoundingBox,
                    latencyMs = latencyMs,
                    modelUsed = modelId
                )
                AttemptResult.Success(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            AttemptResult.Failure(
                "Network error while contacting Gemini: ${e.message ?: "check internet connection"}."
            )
        } catch (e: Exception) {
            AttemptResult.Failure(
                "Could not parse vehicle recognition response: ${e.message ?: "unknown error"}."
            )
        }
    }

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            }
        )
    }

    internal fun pickBestFallbackModel(
        available: List<GeminiModelSpec>,
        excludeId: String
    ): GeminiModelSpec? =
        GeminiModelRanking.rankModels(available.filter { it.modelId != excludeId }).firstOrNull()

    internal fun buildRecognitionPrompt(
        locale: ValuationLocalePreference,
        includeBoundingBox: Boolean = false,
        frameCount: Int = 1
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
            6. Always provide estimatedHorsepower (e.g. "502 HP", "2× 900 HP", "180 HP") and zeroToSixty (0-60 mph sprint time like "3.2s" for cars/motorcycles, or cruise/top speed like "140 kt" / "38 kn" for aircraft/watercraft) for the identified model/year; use null only if UNKNOWN.$boxRule
        """.trimIndent()
    }

    private fun buildRequestPayload(
        prompt: String,
        encodedImages: List<EncodedImagePart>,
        modelId: String,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        includeBoundingBoxInSchema: Boolean = false,
        includeOptionalLatencyKnobs: Boolean =
            latencyProfile.mediaResolution != null || latencyProfile.useMinimalThinking
    ): JsonObject = buildJsonObject {
        putJsonArray("contents") {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", prompt) })
                        encodedImages.forEach { image ->
                            add(
                                buildJsonObject {
                                    putJsonObject("inlineData") {
                                        put("mimeType", image.mimeType)
                                        put("data", image.base64Data)
                                    }
                                }
                            )
                        }
                    }
                }
            )
        }
        putJsonObject("generationConfig") {
            put("temperature", 0.1)
            put("responseMimeType", "application/json")
            if (includeOptionalLatencyKnobs) {
                latencyProfile.mediaResolution?.let { put("mediaResolution", it) }
                if (latencyProfile.useMinimalThinking && modelId.lowercase().contains("flash")) {
                    putJsonObject("thinkingConfig") {
                        put("thinkingLevel", "minimal")
                    }
                }
            }
            put("responseSchema", vehicleResponseSchema(includeBoundingBoxInSchema))
        }
    }

    internal fun parseGenerateContentResponse(
        rawBody: String,
        locale: ValuationLocalePreference,
        localBoundingBox: NormalizedBoundingBox? = null,
        latencyMs: Long,
        modelUsed: String
    ): VehicleRecognitionResult {
        val envelope = json.decodeFromString(GeminiGenerateContentResponse.serializer(), rawBody)
        val rawJsonText = envelope.candidates
            .firstOrNull()
            ?.content
            ?.parts
            ?.firstOrNull { !it.text.isNullOrBlank() }
            ?.text
            ?.trim()
            ?: error("Gemini returned an empty response.")

        val cleanJson = stripMarkdownCodeFences(rawJsonText)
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
            provider = RecognitionProvider.GEMINI,
            modelUsed = modelUsed
        )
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

    private fun extractApiErrorMessage(rawBody: String): String? {
        return runCatching {
            val errorEnvelope = json.decodeFromString(GeminiErrorEnvelope.serializer(), rawBody)
            errorEnvelope.error?.message
        }.getOrNull()
    }

    private fun stripMarkdownCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val lastFence = trimmed.lastIndexOf("```")
        if (firstNewline == -1 || lastFence <= firstNewline) return trimmed
        return trimmed.substring(firstNewline + 1, lastFence).trim()
    }

    private fun vehicleResponseSchema(includeBoundingBox: Boolean): JsonObject = buildJsonObject {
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
            listOf(
                "vehicleType",
                "make",
                "model",
                "modelYearDisplay",
                "bodyStyle",
                "estimatedValueLow",
                "estimatedValueMid",
                "estimatedValueHigh",
                "confidence",
                "rarityTier",
                "estimatedHorsepower",
                "zeroToSixty"
            ).forEach { add(JsonPrimitive(it)) }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

@Serializable
private data class GeminiModelsListResponse(
    val models: List<GeminiModelDescriptor> = emptyList()
)

@Serializable
private data class GeminiModelDescriptor(
    val name: String = "",
    val displayName: String? = null,
    val description: String? = null,
    val supportedGenerationMethods: List<String> = emptyList()
)

@Serializable
private data class GeminiGenerateContentResponse(
    val candidates: List<GeminiCandidate> = emptyList()
)

@Serializable
private data class GeminiCandidate(
    val content: GeminiContent? = null
)

@Serializable
private data class GeminiContent(
    val parts: List<GeminiPart> = emptyList()
)

@Serializable
private data class GeminiPart(
    val text: String? = null
)

@Serializable
private data class GeminiErrorEnvelope(
    val error: GeminiErrorDetail? = null
)

@Serializable
private data class GeminiErrorDetail(
    val code: Int? = null,
    val message: String? = null
)

@Serializable
private data class VehicleWirePayload(
    @SerialName("vehicleType") val vehicleType: String = "UNKNOWN",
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
