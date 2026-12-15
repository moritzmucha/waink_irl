package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.VisionModelRanking
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.domain.model.VehicleRecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Generic OpenAI-compatible Chat Completions Vision engine supporting:
 * - **OpenAI** (`api.openai.com/v1`)
 * - **OpenRouter** (`openrouter.ai/api/v1` — Claude, Grok, GPT, Qwen-VL, Llama Vision, Mistral, etc.)
 * - **Groq** (`api.groq.com/openai/v1` — Llama 4 Scout/Maverick)
 * - **Custom endpoints** (Ollama, LM Studio, vLLM, Fireworks, Together, xAI, etc.)
 *
 * Features multi-image `image_url` data URIs, progressive structured-output fallback
 * (`json_schema` -> `json_object` -> prompt-enforced JSON), OkHttp coroutine cancellation,
 * and live `/models` discovery.
 */
class OpenAiCompatibleRecognitionEngine(
    private val httpClient: OkHttpClient = GeminiVehicleRecognitionEngine.defaultHttpClient()
) : VehicleRecognitionEngine {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private enum class ResponseFormatMode {
        STRICT_JSON_SCHEMA,
        JSON_OBJECT,
        PROMPT_ONLY
    }

    suspend fun warmUpConnection(baseUrl: String, apiKey: String) = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        if (cleanBase.isEmpty()) return@withContext
        runCatching {
            val builder = Request.Builder()
                .url("$cleanBase/models")
                .get()
            if (apiKey.isNotBlank()) {
                builder.header("Authorization", "Bearer ${apiKey.trim()}")
            }
            httpClient.newCall(builder.build()).execute().use { /* warm DNS/TLS/HTTP2 pool */ }
        }
    }

    override suspend fun recognize(request: RecognitionRequest): RecognitionOutcome =
        withContext(Dispatchers.IO) {
            val provider = request.provider
            val apiKey = request.apiKey.trim()
            val cleanBase = normalizeBaseUrl(request.baseUrl.ifBlank { provider.defaultBaseUrl })

            if (cleanBase.isEmpty()) {
                return@withContext RecognitionOutcome.Failure(
                    message = "Enter a valid ${provider.displayName} Base URL (http:// or https://) in Settings."
                )
            }
            if (provider.requiresApiKey && apiKey.isEmpty()) {
                return@withContext RecognitionOutcome.Failure(
                    message = "Missing ${provider.displayName} API key. Add your key in Settings or enable Demo Mode."
                )
            }

            val modelId = request.model.modelId.trim()
            if (modelId.isEmpty()) {
                return@withContext RecognitionOutcome.Failure(
                    message = "Select or enter a vision model ID in Settings."
                )
            }

            val askForBox = request.frame.localBoundingBox == null
            val encodedImages = request.allFrames.map { frame ->
                EncodedImage(
                    mimeType = frame.mimeType,
                    base64Data = Base64.getEncoder().encodeToString(frame.imageBytes)
                )
            }

            // Progressive fallback: strict json_schema -> json_object -> plain prompt-enforced JSON
            var attempt = executeChatCompletion(
                baseUrl = cleanBase,
                apiKey = apiKey,
                provider = provider,
                modelId = modelId,
                encodedImages = encodedImages,
                askForBox = askForBox,
                formatMode = ResponseFormatMode.STRICT_JSON_SCHEMA,
                request = request
            )

            if (attempt is AttemptResult.BadRequest) {
                attempt = executeChatCompletion(
                    baseUrl = cleanBase,
                    apiKey = apiKey,
                    provider = provider,
                    modelId = modelId,
                    encodedImages = encodedImages,
                    askForBox = askForBox,
                    formatMode = ResponseFormatMode.JSON_OBJECT,
                    request = request
                )
            }

            if (attempt is AttemptResult.BadRequest) {
                attempt = executeChatCompletion(
                    baseUrl = cleanBase,
                    apiKey = apiKey,
                    provider = provider,
                    modelId = modelId,
                    encodedImages = encodedImages,
                    askForBox = askForBox,
                    formatMode = ResponseFormatMode.PROMPT_ONLY,
                    request = request
                )
            }

            when (attempt) {
                is AttemptResult.Success -> RecognitionOutcome.Success(attempt.result)
                is AttemptResult.BadRequest -> RecognitionOutcome.Failure(attempt.message)
                is AttemptResult.Failure -> RecognitionOutcome.Failure(attempt.message)
            }
        }

    suspend fun fetchAvailableModels(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String
    ): Result<List<VisionModelSpec>> = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl.ifBlank { provider.defaultBaseUrl })
        val trimmedKey = apiKey.trim()

        if (cleanBase.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid Base URL first."))
        }
        if (provider.requiresApiKey && trimmedKey.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Enter a ${provider.displayName} API key first.")
            )
        }

        val builder = Request.Builder()
            .url("$cleanBase/models")
            .get()
        if (trimmedKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $trimmedKey")
        }
        if (provider == AiProvider.OPENROUTER) {
            builder.header("X-Title", "WAiNK_irl")
        }

        runCatching {
            httpClient.newCall(builder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = extractErrorMessage(rawBody) ?: "HTTP ${response.code}"
                    error("Could not list ${provider.shortLabel} models: $detail")
                }

                val envelope = json.decodeFromString(OpenAiModelsListResponse.serializer(), rawBody)
                val discovered = envelope.data
                    .filter { model ->
                        VisionModelRanking.isSupportedVisionModel(
                            provider = provider,
                            modelId = model.id,
                            inputModalities = model.architecture?.inputModalities
                        )
                    }
                    .map { model ->
                        val title = model.name?.takeIf { it.isNotBlank() } ?: model.id
                        val desc = model.description
                            ?.replace(Regex("\\s+"), " ")
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?.take(96)
                            ?: "Available via ${provider.displayName}"
                        VisionModelSpec(
                            modelId = model.id,
                            displayName = title,
                            description = desc
                        )
                    }
                VisionModelRanking.rankModels(provider, discovered)
            }
        }
    }

    private data class EncodedImage(
        val mimeType: String,
        val base64Data: String
    )

    private sealed interface AttemptResult {
        data class Success(val result: VehicleRecognitionResult) : AttemptResult
        data class BadRequest(val message: String) : AttemptResult
        data class Failure(val message: String) : AttemptResult
    }

    private suspend fun executeChatCompletion(
        baseUrl: String,
        apiKey: String,
        provider: AiProvider,
        modelId: String,
        encodedImages: List<EncodedImage>,
        askForBox: Boolean,
        formatMode: ResponseFormatMode,
        request: RecognitionRequest
    ): AttemptResult {
        val startNs = System.nanoTime()
        val prompt = VehicleRecognitionPrompt.buildPrompt(
            locale = request.locale,
            includeBoundingBox = askForBox,
            frameCount = encodedImages.size,
            includeJsonFormatReminder = formatMode != ResponseFormatMode.STRICT_JSON_SCHEMA
        )

        val payload = buildChatPayload(
            modelId = modelId,
            prompt = prompt,
            encodedImages = encodedImages,
            includeBoundingBox = askForBox,
            formatMode = formatMode
        )

        val reqBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        if (apiKey.isNotEmpty()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        if (provider == AiProvider.OPENROUTER) {
            reqBuilder.header("X-Title", "WAiNK_irl")
        }

        return try {
            httpClient.newCall(reqBuilder.build()).awaitResponse().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

                if (!response.isSuccessful) {
                    val detail = extractErrorMessage(rawBody)
                    return when (response.code) {
                        400, 422 -> AttemptResult.BadRequest(
                            "${provider.shortLabel} rejected the request: ${detail ?: "check model & parameters"}"
                        )
                        401, 403 -> AttemptResult.Failure(
                            "Invalid or unauthorized ${provider.displayName} API key."
                        )
                        404 -> AttemptResult.Failure(
                            "Model ($modelId) or endpoint not found on ${provider.shortLabel}${detail?.let { ": $it" }.orEmpty()}."
                        )
                        429 -> AttemptResult.Failure(
                            "${provider.shortLabel} rate limit reached. Try again in a moment."
                        )
                        else -> AttemptResult.Failure(
                            "${provider.shortLabel} API error (${response.code}): ${detail ?: "unexpected response"}"
                        )
                    }
                }

                val textContent = extractAssistantText(rawBody)
                    ?: error("${provider.shortLabel} returned an empty response.")

                val parsed = VehicleRecognitionPrompt.parseModelJsonText(
                    rawModelText = textContent,
                    locale = request.locale,
                    localBoundingBox = request.frame.localBoundingBox,
                    latencyMs = latencyMs,
                    provider = provider.recognitionProvider,
                    modelUsed = modelId
                )
                AttemptResult.Success(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            AttemptResult.Failure(
                "Network error contacting ${provider.shortLabel}: ${e.message ?: "check connection or endpoint URL"}."
            )
        } catch (e: Exception) {
            AttemptResult.Failure(
                "Could not parse ${provider.shortLabel} response: ${e.message ?: "unknown error"}."
            )
        }
    }

    private fun buildChatPayload(
        modelId: String,
        prompt: String,
        encodedImages: List<EncodedImage>,
        includeBoundingBox: Boolean,
        formatMode: ResponseFormatMode
    ): JsonObject = buildJsonObject {
        put("model", modelId)
        put("temperature", 0.1)
        putJsonArray("messages") {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", prompt)
                            }
                        )
                        encodedImages.forEach { image ->
                            add(
                                buildJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") {
                                        put("url", "data:${image.mimeType};base64,${image.base64Data}")
                                        put("detail", "auto")
                                    }
                                }
                            )
                        }
                    }
                }
            )
        }
        when (formatMode) {
            ResponseFormatMode.STRICT_JSON_SCHEMA -> {
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", "vehicle_recognition")
                        put("strict", true)
                        put("schema", VehicleRecognitionPrompt.openAiJsonSchema(includeBoundingBox))
                    }
                }
            }
            ResponseFormatMode.JSON_OBJECT -> {
                putJsonObject("response_format") {
                    put("type", "json_object")
                }
            }
            ResponseFormatMode.PROMPT_ONLY -> Unit
        }
    }

    private fun extractAssistantText(rawBody: String): String? {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val choices = root["choices"]?.jsonArray ?: return null
        val message = choices.firstOrNull()?.jsonObject?.get("message")?.jsonObject ?: return null
        val content: JsonElement = message["content"] ?: return null
        return when (content) {
            is JsonPrimitive -> content.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            else -> {
                // Handle content array form [{"type":"text","text":"..."}]
                runCatching {
                    content.jsonArray
                        .mapNotNull { part -> part.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                        .joinToString("\n")
                        .trim()
                        .takeIf { it.isNotEmpty() }
                }.getOrNull()
            }
        }
    }

    private fun extractErrorMessage(rawBody: String): String? {
        return runCatching {
            val root = json.parseToJsonElement(rawBody).jsonObject
            val err = root["error"]
            when (err) {
                is JsonPrimitive -> err.contentOrNull
                is JsonObject -> err["message"]?.jsonPrimitive?.contentOrNull
                else -> root["message"]?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull()
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return ""
        return trimmed
            .removeSuffix("/chat/completions")
            .removeSuffix("/models")
            .trimEnd('/')
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

@Serializable
private data class OpenAiModelsListResponse(
    val data: List<OpenAiModelDescriptor> = emptyList()
)

@Serializable
private data class OpenAiModelDescriptor(
    val id: String = "",
    val name: String? = null,
    val description: String? = null,
    val architecture: OpenRouterArchitecture? = null
)

@Serializable
private data class OpenRouterArchitecture(
    @SerialName("input_modalities")
    val inputModalities: List<String>? = null
)
