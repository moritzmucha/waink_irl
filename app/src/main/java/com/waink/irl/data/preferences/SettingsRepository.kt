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
data class GeminiModelSpec(
    val modelId: String,
    val displayName: String,
    val description: String
) {
    companion object {
        val FLASH_3_5_LITE = GeminiModelSpec(
            modelId = "gemini-3.5-flash-lite",
            displayName = "Gemini 3.5 Flash-Lite",
            description = "Low-latency Flash-Lite model"
        )
        val FLASH_3_8 = GeminiModelSpec(
            modelId = "gemini-3.8-flash",
            displayName = "Gemini 3.8 Flash",
            description = "High-accuracy Flash model"
        )
        val FLASH_LITE_LATEST = GeminiModelSpec(
            modelId = "gemini-flash-lite-latest",
            displayName = "Gemini Flash-Lite (Latest)",
            description = "Auto-updating latest lightweight Flash-Lite model"
        )
        val FLASH_LATEST = GeminiModelSpec(
            modelId = "gemini-flash-latest",
            displayName = "Gemini Flash (Latest)",
            description = "Auto-updating latest stable Flash model"
        )

        val DEFAULT_PRESETS: List<GeminiModelSpec> = listOf(
            FLASH_3_5_LITE,
            FLASH_3_8,
            FLASH_LITE_LATEST,
            FLASH_LATEST
        )

        fun fromId(id: String?, available: List<GeminiModelSpec> = DEFAULT_PRESETS): GeminiModelSpec {
            val cleaned = id?.trim()?.removePrefix("models/").orEmpty()
            if (cleaned.isEmpty()) return FLASH_3_5_LITE
            return available.firstOrNull { it.modelId == cleaned }
                ?: DEFAULT_PRESETS.firstOrNull { it.modelId == cleaned }
                ?: GeminiModelSpec(
                    modelId = cleaned,
                    displayName = cleaned,
                    description = "Custom Gemini model from your API key"
                )
        }
    }
}

data class AppSettings(
    val valuationLocale: ValuationLocalePreference = ValuationLocalePreference(),
    val geminiApiKey: String = BuildConfig.DEFAULT_GEMINI_API_KEY,
    val geminiModel: GeminiModelSpec = GeminiModelSpec.FLASH_3_5_LITE,
    val availableModels: List<GeminiModelSpec> = GeminiModelSpec.DEFAULT_PRESETS,
    val demoModeEnabled: Boolean = BuildConfig.DEFAULT_GEMINI_API_KEY.isBlank(),
    val autoLogSightings: Boolean = true,
    val cameraFlashMode: CameraFlashMode = CameraFlashMode.AUTO,
    val latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
    val captureMode: CaptureMode = CaptureMode.LIVE
) {
    val hasApiKey: Boolean
        get() = geminiApiKey.trim().isNotEmpty()

    val effectiveProvider: RecognitionProvider
        get() = if (demoModeEnabled || !hasApiKey) RecognitionProvider.DEMO else RecognitionProvider.GEMINI
}

class SettingsRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val MARKET_REGION = stringPreferencesKey("market_region")
        val MARKET_CURRENCY = stringPreferencesKey("market_currency")
        val COUPLE_REGION_CURRENCY = booleanPreferencesKey("couple_region_currency")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val CACHED_AVAILABLE_MODELS = stringPreferencesKey("cached_available_models")
        val DEMO_MODE_ENABLED = booleanPreferencesKey("demo_mode_enabled")
        val AUTO_LOG_SIGHTINGS = booleanPreferencesKey("auto_log_sightings")
        val CAMERA_FLASH_MODE = stringPreferencesKey("camera_flash_mode")
        val LATENCY_PROFILE = stringPreferencesKey("latency_profile")
        val CAPTURE_MODE = stringPreferencesKey("capture_mode")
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

            val storedKey = prefs[Keys.GEMINI_API_KEY]
            val resolvedKey = storedKey ?: BuildConfig.DEFAULT_GEMINI_API_KEY
            val demoDefault = resolvedKey.isBlank()

            val cachedModels = prefs[Keys.CACHED_AVAILABLE_MODELS]?.let { raw ->
                runCatching { json.decodeFromString<List<GeminiModelSpec>>(raw) }
                    .getOrNull()
                    ?.let { GeminiModelRanking.rankModels(it) }
                    ?.takeIf { it.isNotEmpty() }
            } ?: GeminiModelSpec.DEFAULT_PRESETS

            AppSettings(
                valuationLocale = ValuationLocalePreference(
                    marketRegion = region,
                    currency = currency,
                    isCoupled = isCoupled
                ),
                geminiApiKey = resolvedKey,
                geminiModel = GeminiModelSpec.fromId(prefs[Keys.GEMINI_MODEL], cachedModels),
                availableModels = cachedModels,
                demoModeEnabled = prefs[Keys.DEMO_MODE_ENABLED] ?: demoDefault,
                autoLogSightings = prefs[Keys.AUTO_LOG_SIGHTINGS] ?: true,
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

    suspend fun setGeminiApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.GEMINI_API_KEY] = trimmed
            // Automatically exit demo mode when the user saves a non-empty key
            if (trimmed.isNotEmpty()) {
                prefs[Keys.DEMO_MODE_ENABLED] = false
            }
        }
    }

    suspend fun setGeminiModel(model: GeminiModelSpec) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.GEMINI_MODEL] = model.modelId
        }
    }

    suspend fun setCachedAvailableModels(models: List<GeminiModelSpec>) {
        context.settingsDataStore.edit { prefs ->
            if (models.isEmpty()) {
                prefs.remove(Keys.CACHED_AVAILABLE_MODELS)
            } else {
                prefs[Keys.CACHED_AVAILABLE_MODELS] = json.encodeToString(models)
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
