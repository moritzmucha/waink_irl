package com.waink.irl.data.preferences

import android.content.Context
import androidx.camera.core.ImageCapture
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.waink.irl.BuildConfig
import com.waink.irl.domain.model.MarketCatalog
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.ValuationLocalePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "waink_irl_settings"
)

enum class AiProvider(
    val wireValue: String,
    val displayName: String,
    val shortLabel: String,
    val defaultBaseUrl: String,
    val apiKeyLabel: String,
    val apiKeyPlaceholder: String,
    val requiresApiKey: Boolean,
    val recognitionProvider: RecognitionProvider
) {
    GEMINI(
        wireValue = "GEMINI",
        displayName = "Google Gemini",
        shortLabel = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        apiKeyLabel = "Gemini API key",
        apiKeyPlaceholder = "AIza...",
        requiresApiKey = true,
        recognitionProvider = RecognitionProvider.GEMINI
    ),
    OPENAI(
        wireValue = "OPENAI",
        displayName = "OpenAI",
        shortLabel = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        apiKeyLabel = "OpenAI API key",
        apiKeyPlaceholder = "sk-...",
        requiresApiKey = true,
        recognitionProvider = RecognitionProvider.OPENAI
    ),
    OPENROUTER(
        wireValue = "OPENROUTER",
        displayName = "OpenRouter",
        shortLabel = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        apiKeyLabel = "OpenRouter API key",
        apiKeyPlaceholder = "sk-or-...",
        requiresApiKey = true,
        recognitionProvider = RecognitionProvider.OPENROUTER
    ),
    GROQ(
        wireValue = "GROQ",
        displayName = "Groq",
        shortLabel = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        apiKeyLabel = "Groq API key",
        apiKeyPlaceholder = "gsk_...",
        requiresApiKey = true,
        recognitionProvider = RecognitionProvider.GROQ
    ),
    CUSTOM(
        wireValue = "CUSTOM",
        displayName = "Custom endpoint",
        shortLabel = "Custom",
        defaultBaseUrl = "http://192.168.1.100:11434/v1",
        apiKeyLabel = "API key (optional for local)",
        apiKeyPlaceholder = "Optional bearer token...",
        requiresApiKey = false,
        recognitionProvider = RecognitionProvider.CUSTOM
    );

    companion object {
        fun fromWire(value: String?): AiProvider =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: GEMINI
    }
}

enum class CaptureMode(
    val wireValue: String,
    val displayName: String,
    val description: String
) {
    LIVE(
        wireValue = "LIVE",
        displayName = "Live HUD",
        description = "Continuously tracks centered vehicles, refines across angles, and saves the sharpest frame"
    ),
    PHOTO(
        wireValue = "PHOTO",
        displayName = "Photo",
        description = "Manual shutter capture and analysis of a single photo"
    );

    companion object {
        fun fromWire(value: String?): CaptureMode =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: LIVE
    }
}

enum class LatencyProfile(
    val wireValue: String,
    val displayName: String,
    val description: String,
    val maxCroppedInferenceEdgePx: Int,
    val maxFallbackInferenceEdgePx: Int,
    val liveStreamTargetHeightPx: Int,
    val inferenceWebpQuality: Int,
    val mediaResolution: String?,
    val useMinimalThinking: Boolean
) {
    ACCURATE(
        wireValue = "ACCURATE",
        displayName = "Accurate",
        description = "1080p live stream, sends up to 2048px, default vision resolution & reasoning",
        maxCroppedInferenceEdgePx = 2048,
        maxFallbackInferenceEdgePx = 1024,
        liveStreamTargetHeightPx = 1080,
        inferenceWebpQuality = 78,
        mediaResolution = null,
        useMinimalThinking = false
    ),
    FAST(
        wireValue = "FAST",
        displayName = "Fast",
        description = "720p live stream, sends up to 1024px, medium vision resolution, minimal reasoning",
        maxCroppedInferenceEdgePx = 1024,
        maxFallbackInferenceEdgePx = 1024,
        liveStreamTargetHeightPx = 720,
        inferenceWebpQuality = 74,
        mediaResolution = "MEDIA_RESOLUTION_MEDIUM",
        useMinimalThinking = true
    );

    companion object {
        fun fromWire(value: String?): LatencyProfile =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: ACCURATE
    }
}

enum class CameraFlashMode(val wireValue: String) {
    AUTO("AUTO"),
    ON("ON"),
    OFF("OFF");

    fun next(): CameraFlashMode = when (this) {
        AUTO -> ON
        ON -> OFF
        OFF -> AUTO
    }

    fun toCameraXFlashMode(): Int = when (this) {
        AUTO -> ImageCapture.FLASH_MODE_AUTO
        ON -> ImageCapture.FLASH_MODE_ON
        OFF -> ImageCapture.FLASH_MODE_OFF
    }

    companion object {
        fun fromWire(value: String?): CameraFlashMode =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: AUTO
    }
}

@Serializable
data class VisionModelSpec(
    val modelId: String,
    val displayName: String,
    val description: String
) {
    companion object {
        // Gemini presets
        val GEMINI_FLASH_3_5_LITE = VisionModelSpec(
            modelId = "gemini-3.5-flash-lite",
            displayName = "Gemini 3.5 Flash-Lite",
            description = "Low-latency Flash-Lite model"
        )
        val GEMINI_FLASH_3_8 = VisionModelSpec(
            modelId = "gemini-3.8-flash",
            displayName = "Gemini 3.8 Flash",
            description = "High-accuracy Flash model"
        )
        val GEMINI_FLASH_LITE_LATEST = VisionModelSpec(
            modelId = "gemini-flash-lite-latest",
            displayName = "Gemini Flash-Lite (Latest)",
            description = "Auto-updating latest lightweight Flash-Lite model"
        )
        val GEMINI_FLASH_LATEST = VisionModelSpec(
            modelId = "gemini-flash-latest",
            displayName = "Gemini Flash (Latest)",
            description = "Auto-updating latest stable Flash model"
        )

        // OpenAI presets
        val OPENAI_GPT_4_1_MINI = VisionModelSpec(
            modelId = "gpt-4.1-mini",
            displayName = "GPT-4.1 mini",
            description = "Fast, cost-effective OpenAI vision model"
        )
        val OPENAI_GPT_4_1 = VisionModelSpec(
            modelId = "gpt-4.1",
            displayName = "GPT-4.1",
            description = "High-accuracy OpenAI flagship vision model"
        )
        val OPENAI_GPT_4O_MINI = VisionModelSpec(
            modelId = "gpt-4o-mini",
            displayName = "GPT-4o mini",
            description = "Compact multimodal OpenAI model"
        )
        val OPENAI_GPT_4O = VisionModelSpec(
            modelId = "gpt-4o",
            displayName = "GPT-4o",
            description = "Omni multimodal OpenAI model"
        )

        // OpenRouter presets
        val OPENROUTER_GEMINI_FLASH = VisionModelSpec(
            modelId = "google/gemini-2.5-flash",
            displayName = "Gemini 2.5 Flash",
            description = "Fast multimodal vision via OpenRouter"
        )
        val OPENROUTER_GPT_4_1_MINI = VisionModelSpec(
            modelId = "openai/gpt-4.1-mini",
            displayName = "GPT-4.1 mini",
            description = "OpenAI mini vision via OpenRouter"
        )
        val OPENROUTER_CLAUDE_HAIKU = VisionModelSpec(
            modelId = "anthropic/claude-haiku-4.5",
            displayName = "Claude Haiku 4.5",
            description = "Fast Anthropic vision model via OpenRouter"
        )
        val OPENROUTER_QWEN_VL = VisionModelSpec(
            modelId = "qwen/qwen2.5-vl-72b-instruct",
            displayName = "Qwen 2.5 VL 72B",
            description = "Strong open-weight vehicle vision via OpenRouter"
        )

        // Groq presets
        val GROQ_LLAMA_4_SCOUT = VisionModelSpec(
            modelId = "meta-llama/llama-4-scout-17b-16e-instruct",
            displayName = "Llama 4 Scout 17B",
            description = "Ultra-low-latency multimodal vision on Groq"
        )
        val GROQ_LLAMA_4_MAVERICK = VisionModelSpec(
            modelId = "meta-llama/llama-4-maverick-17b-128e-instruct",
            displayName = "Llama 4 Maverick 17B",
            description = "Higher-capacity Llama 4 vision on Groq"
        )

        // Custom OpenAI-compatible presets (Ollama / LM Studio / vLLM / Fireworks / xAI)
        val CUSTOM_QWEN_VL = VisionModelSpec(
            modelId = "qwen2.5vl:7b",
            displayName = "Qwen 2.5 VL 7B",
            description = "Popular local Ollama vision model"
        )
        val CUSTOM_GEMMA_3 = VisionModelSpec(
            modelId = "gemma3:12b",
            displayName = "Gemma 3 12B",
            description = "Multimodal local vision model"
        )
        val CUSTOM_LLAMA_VISION = VisionModelSpec(
            modelId = "llama3.2-vision:11b",
            displayName = "Llama 3.2 Vision 11B",
            description = "Local vision model via Ollama / LM Studio"
        )

        fun defaultPresets(provider: AiProvider): List<VisionModelSpec> = when (provider) {
            AiProvider.GEMINI -> listOf(
                GEMINI_FLASH_3_5_LITE,
                GEMINI_FLASH_3_8,
                GEMINI_FLASH_LITE_LATEST,
                GEMINI_FLASH_LATEST
            )
            AiProvider.OPENAI -> listOf(
                OPENAI_GPT_4_1_MINI,
                OPENAI_GPT_4_1,
                OPENAI_GPT_4O_MINI,
                OPENAI_GPT_4O
            )
            AiProvider.OPENROUTER -> listOf(
                OPENROUTER_GEMINI_FLASH,
                OPENROUTER_GPT_4_1_MINI,
                OPENROUTER_CLAUDE_HAIKU,
                OPENROUTER_QWEN_VL
            )
            AiProvider.GROQ -> listOf(
                GROQ_LLAMA_4_SCOUT,
                GROQ_LLAMA_4_MAVERICK
            )
            AiProvider.CUSTOM -> listOf(
                CUSTOM_QWEN_VL,
                CUSTOM_GEMMA_3,
                CUSTOM_LLAMA_VISION
            )
        }

        fun defaultModel(provider: AiProvider): VisionModelSpec = defaultPresets(provider).first()

        fun fromId(
            provider: AiProvider,
            id: String?,
            available: List<VisionModelSpec> = defaultPresets(provider)
        ): VisionModelSpec {
            val cleaned = id?.trim()?.removePrefix("models/").orEmpty()
            if (cleaned.isEmpty()) return defaultModel(provider)
            return available.firstOrNull { it.modelId == cleaned }
                ?: defaultPresets(provider).firstOrNull { it.modelId == cleaned }
                ?: VisionModelSpec(
                    modelId = cleaned,
                    displayName = cleaned,
                    description = "Custom ${provider.shortLabel} model"
                )
        }
    }
}

data class AppSettings(
    val valuationLocale: ValuationLocalePreference = ValuationLocalePreference(),
    val selectedProvider: AiProvider = AiProvider.GEMINI,
    val activeApiKey: String = BuildConfig.DEFAULT_GEMINI_API_KEY,
    val customBaseUrl: String = AiProvider.CUSTOM.defaultBaseUrl,
    val activeModel: VisionModelSpec = VisionModelSpec.GEMINI_FLASH_3_5_LITE,
    val availableModels: List<VisionModelSpec> = VisionModelSpec.defaultPresets(AiProvider.GEMINI),
    val demoModeEnabled: Boolean = BuildConfig.DEFAULT_GEMINI_API_KEY.isBlank(),
    val autoLogSightings: Boolean = true,
    val geotagPhotos: Boolean = false,
    val confirmBeforeDelete: Boolean = true,
    val cameraFlashMode: CameraFlashMode = CameraFlashMode.AUTO,
    val latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
    val captureMode: CaptureMode = CaptureMode.LIVE
) {
    val activeBaseUrl: String
        get() = if (selectedProvider == AiProvider.CUSTOM) {
            customBaseUrl.trim().ifEmpty { AiProvider.CUSTOM.defaultBaseUrl }
        } else {
            selectedProvider.defaultBaseUrl
        }

    val isProviderConfigured: Boolean
        get() = if (selectedProvider.requiresApiKey) {
            activeApiKey.trim().isNotEmpty()
        } else {
            activeBaseUrl.startsWith("http://") || activeBaseUrl.startsWith("https://")
        }

    val effectiveProvider: RecognitionProvider
        get() = if (demoModeEnabled || !isProviderConfigured) {
            RecognitionProvider.DEMO
        } else {
            selectedProvider.recognitionProvider
        }
}

class SettingsRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val MARKET_REGION = stringPreferencesKey("market_region")
        val MARKET_CURRENCY = stringPreferencesKey("market_currency")
        val COUPLE_REGION_CURRENCY = booleanPreferencesKey("couple_region_currency")
        val SELECTED_AI_PROVIDER = stringPreferencesKey("selected_ai_provider")
        val CUSTOM_BASE_URL = stringPreferencesKey("custom_base_url")
        val DEMO_MODE_ENABLED = booleanPreferencesKey("demo_mode_enabled")
        val AUTO_LOG_SIGHTINGS = booleanPreferencesKey("auto_log_sightings")
        val GEOTAG_PHOTOS = booleanPreferencesKey("geotag_photos")
        val CONFIRM_BEFORE_DELETE = booleanPreferencesKey("confirm_before_delete")
        val CAMERA_FLASH_MODE = stringPreferencesKey("camera_flash_mode")
        val LATENCY_PROFILE = stringPreferencesKey("latency_profile")
        val CAPTURE_MODE = stringPreferencesKey("capture_mode")

        fun apiKeyFor(provider: AiProvider) =
            if (provider == AiProvider.GEMINI) {
                stringPreferencesKey("gemini_api_key")
            } else {
                stringPreferencesKey("provider_api_key_${provider.wireValue.lowercase()}")
            }

        fun modelFor(provider: AiProvider) =
            if (provider == AiProvider.GEMINI) {
                stringPreferencesKey("gemini_model")
            } else {
                stringPreferencesKey("provider_model_${provider.wireValue.lowercase()}")
            }

        fun cachedModelsFor(provider: AiProvider) =
            if (provider == AiProvider.GEMINI) {
                stringPreferencesKey("cached_available_models")
            } else {
                stringPreferencesKey("provider_cached_models_${provider.wireValue.lowercase()}")
            }
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val region = prefs[Keys.MARKET_REGION]?.let { MarketRegion.fromCode(it) } ?: MarketCatalog.deviceDefaultRegion()
            val isCoupled = prefs[Keys.COUPLE_REGION_CURRENCY] ?: true
            val currency = if (isCoupled) {
                region.defaultCurrency
            } else {
                MarketCurrency.fromCode(prefs[Keys.MARKET_CURRENCY] ?: region.defaultCurrency.code)
            }

            val provider = AiProvider.fromWire(prefs[Keys.SELECTED_AI_PROVIDER])
            val storedKey = prefs[Keys.apiKeyFor(provider)]
            val resolvedKey = storedKey ?: if (provider == AiProvider.GEMINI) BuildConfig.DEFAULT_GEMINI_API_KEY else ""
            val customUrl = prefs[Keys.CUSTOM_BASE_URL]?.takeIf { it.isNotBlank() } ?: AiProvider.CUSTOM.defaultBaseUrl

            val demoDefault = provider.requiresApiKey && resolvedKey.isBlank()

            val cachedModels = prefs[Keys.cachedModelsFor(provider)]?.let { raw ->
                runCatching { json.decodeFromString<List<VisionModelSpec>>(raw) }
                    .getOrNull()
                    ?.let { VisionModelRanking.rankModels(provider, it) }
                    ?.takeIf { it.isNotEmpty() }
            } ?: VisionModelSpec.defaultPresets(provider)

            val activeModel = VisionModelSpec.fromId(
                provider = provider,
                id = prefs[Keys.modelFor(provider)],
                available = cachedModels
            )

            AppSettings(
                valuationLocale = ValuationLocalePreference(
                    marketRegion = region,
                    currency = currency,
                    isCoupled = isCoupled
                ),
                selectedProvider = provider,
                activeApiKey = resolvedKey,
                customBaseUrl = customUrl,
                activeModel = activeModel,
                availableModels = cachedModels,
                demoModeEnabled = prefs[Keys.DEMO_MODE_ENABLED] ?: demoDefault,
                autoLogSightings = prefs[Keys.AUTO_LOG_SIGHTINGS] ?: true,
                geotagPhotos = prefs[Keys.GEOTAG_PHOTOS] ?: false,
                confirmBeforeDelete = prefs[Keys.CONFIRM_BEFORE_DELETE] ?: true,
                cameraFlashMode = CameraFlashMode.fromWire(prefs[Keys.CAMERA_FLASH_MODE]),
                latencyProfile = LatencyProfile.fromWire(prefs[Keys.LATENCY_PROFILE]),
                captureMode = CaptureMode.fromWire(prefs[Keys.CAPTURE_MODE])
            )
        }

    suspend fun setMarketRegion(region: MarketRegion) {
        context.settingsDataStore.edit { prefs ->
            val isCoupled = prefs[Keys.COUPLE_REGION_CURRENCY] ?: true
            prefs[Keys.MARKET_REGION] = region.code
            if (isCoupled) {
                prefs[Keys.MARKET_CURRENCY] = region.defaultCurrency.code
            }
        }
    }

    suspend fun setMarketCurrency(currency: MarketCurrency) {
        context.settingsDataStore.edit { prefs ->
            val region = prefs[Keys.MARKET_REGION]?.let { MarketRegion.fromCode(it) } ?: MarketCatalog.deviceDefaultRegion()
            val isCoupled = prefs[Keys.COUPLE_REGION_CURRENCY] ?: true
            prefs[Keys.MARKET_CURRENCY] = currency.code
            if (isCoupled && currency != region.defaultCurrency) {
                prefs[Keys.COUPLE_REGION_CURRENCY] = false
            }
        }
    }

    suspend fun setCoupledRegionCurrency(coupled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.COUPLE_REGION_CURRENCY] = coupled
            if (coupled) {
                val region = prefs[Keys.MARKET_REGION]?.let { MarketRegion.fromCode(it) } ?: MarketCatalog.deviceDefaultRegion()
                prefs[Keys.MARKET_CURRENCY] = region.defaultCurrency.code
            }
        }
    }

    suspend fun setSelectedProvider(provider: AiProvider) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.SELECTED_AI_PROVIDER] = provider.wireValue
        }
    }

    suspend fun setProviderApiKey(provider: AiProvider, apiKey: String) {
        val trimmed = apiKey.trim()
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.apiKeyFor(provider)] = trimmed
            if (trimmed.isNotEmpty() || !provider.requiresApiKey) {
                prefs[Keys.DEMO_MODE_ENABLED] = false
            }
        }
    }

    suspend fun setCustomBaseUrl(baseUrl: String) {
        val trimmed = baseUrl.trim().trimEnd('/')
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_BASE_URL] = trimmed
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                prefs[Keys.DEMO_MODE_ENABLED] = false
            }
        }
    }

    suspend fun setProviderModel(provider: AiProvider, model: VisionModelSpec) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.modelFor(provider)] = model.modelId
        }
    }

    suspend fun setCachedAvailableModels(provider: AiProvider, models: List<VisionModelSpec>) {
        context.settingsDataStore.edit { prefs ->
            val key = Keys.cachedModelsFor(provider)
            if (models.isEmpty()) {
                prefs.remove(key)
            } else {
                prefs[key] = json.encodeToString(models)
            }
        }
    }

    suspend fun setDemoModeEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.DEMO_MODE_ENABLED] = enabled
        }
    }

    suspend fun setAutoLogSightings(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.AUTO_LOG_SIGHTINGS] = enabled
        }
    }

    suspend fun setGeotagPhotos(enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.GEOTAG_PHOTOS] = enabled
        }
    }

    suspend fun setConfirmBeforeDelete(confirm: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.CONFIRM_BEFORE_DELETE] = confirm
        }
    }

    suspend fun setCameraFlashMode(mode: CameraFlashMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.CAMERA_FLASH_MODE] = mode.wireValue
        }
    }

    suspend fun setLatencyProfile(profile: LatencyProfile) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.LATENCY_PROFILE] = profile.wireValue
        }
    }

    suspend fun setCaptureMode(mode: CaptureMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.CAPTURE_MODE] = mode.wireValue
        }
    }
}
