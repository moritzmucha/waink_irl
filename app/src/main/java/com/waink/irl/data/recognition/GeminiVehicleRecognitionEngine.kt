package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.VisionModelRanking
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.ValuationLocalePreference
import com.waink.irl.domain.model.VehicleRecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

/**
 * Google Gemini Vision REST API client supporting selectable [LatencyProfile] modes:
 * - [LatencyProfile.ACCURATE]: Up to 2048px WebP crop, default model resolution & reasoning.
 * - [LatencyProfile.FAST]: Up to 1024px WebP crop, `MEDIA_RESOLUTION_MEDIUM`, minimal thinking.
 *
 * Uses [VehicleRecognitionPrompt] for unified prompt/schema/parsing, live model discovery via
 * `/v1beta/models`, and automatic 404 / 400 fallbacks.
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
            val prompt = VehicleRecognitionPrompt.buildPrompt(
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

    suspend fun fetchAvailableModels(apiKey: String): Result<List<VisionModelSpec>> =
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
                            supportsGenerate && VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, model.name)
                        }
                        .map { model ->
                            val cleanId = model.name.removePrefix("models/")
                            VisionModelSpec(
                                modelId = cleanId,
                                displayName = model.displayName?.takeIf { it.isNotBlank() } ?: cleanId,
                                description = model.description?.takeIf { it.isNotBlank() }
                                    ?.take(96)
                                    ?: "Available via your Gemini API key"
                            )
                        }
                    VisionModelRanking.rankModels(AiProvider.GEMINI, discovered)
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

    internal fun pickBestFallbackModel(
        available: List<VisionModelSpec>,
        excludeId: String
    ): VisionModelSpec? =
        VisionModelRanking.rankModels(
            provider = AiProvider.GEMINI,
            models = available.filter { it.modelId != excludeId }
        ).firstOrNull()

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
            put("responseSchema", VehicleRecognitionPrompt.geminiResponseSchema(includeBoundingBoxInSchema))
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

        return VehicleRecognitionPrompt.parseModelJsonText(
            rawModelText = rawJsonText,
            locale = locale,
            localBoundingBox = localBoundingBox,
            latencyMs = latencyMs,
            provider = RecognitionProvider.GEMINI,
            modelUsed = modelUsed
        )
    }

    private fun extractApiErrorMessage(rawBody: String): String? {
        return runCatching {
            val errorEnvelope = json.decodeFromString(GeminiErrorEnvelope.serializer(), rawBody)
            errorEnvelope.error?.message
        }.getOrNull()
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

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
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
