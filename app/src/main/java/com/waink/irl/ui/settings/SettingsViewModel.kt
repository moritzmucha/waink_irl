package com.waink.irl.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.waink.irl.WainkApplication
import com.waink.irl.data.local.SightingRepository
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.data.preferences.CaptureMode
import com.waink.irl.data.preferences.GeminiModelSpec
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.SettingsRepository
import com.waink.irl.data.recognition.GeminiVehicleRecognitionEngine
import com.waink.irl.domain.model.CurrencyConverter
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class SettingsViewModel(
    application: Application,
    private val settingsRepository: SettingsRepository,
    private val sightingRepository: SightingRepository,
    private val geminiEngine: GeminiVehicleRecognitionEngine
) : AndroidViewModel(application) {

    val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    val sightingCount: StateFlow<Int> = sightingRepository.sightingCountFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = 0
    )

    private val _isLoadingModels = MutableStateFlow(false)
    val isLoadingModels: StateFlow<Boolean> = _isLoadingModels.asStateFlow()

    private val _modelsStatusMessage = MutableStateFlow<String?>(null)
    val modelsStatusMessage: StateFlow<String?> = _modelsStatusMessage.asStateFlow()

    private val _pendingCurrencyConversion = MutableStateFlow<MarketCurrency?>(null)
    val pendingCurrencyConversion: StateFlow<MarketCurrency?> = _pendingCurrencyConversion.asStateFlow()

    private val _isConvertingCurrencies = MutableStateFlow(false)
    val isConvertingCurrencies: StateFlow<Boolean> = _isConvertingCurrencies.asStateFlow()

    private val _conversionStatusMessage = MutableStateFlow<String?>(null)
    val conversionStatusMessage: StateFlow<String?> = _conversionStatusMessage.asStateFlow()

    fun setMarketRegion(region: MarketRegion) {
        viewModelScope.launch {
            val before = settingsRepository.settingsFlow.first().valuationLocale
            settingsRepository.setMarketRegion(region)
            val after = settingsRepository.settingsFlow.first().valuationLocale
            maybePromptCurrencyConversion(before.currency, after.currency)
        }
    }

    fun setMarketCurrency(currency: MarketCurrency) {
        viewModelScope.launch {
            val before = settingsRepository.settingsFlow.first().valuationLocale
            settingsRepository.setMarketCurrency(currency)
            val after = settingsRepository.settingsFlow.first().valuationLocale
            maybePromptCurrencyConversion(before.currency, after.currency)
        }
    }

    fun setCoupledRegionCurrency(coupled: Boolean) {
        viewModelScope.launch {
            val before = settingsRepository.settingsFlow.first().valuationLocale
            settingsRepository.setCoupledRegionCurrency(coupled)
            val after = settingsRepository.settingsFlow.first().valuationLocale
            maybePromptCurrencyConversion(before.currency, after.currency)
        }
    }

    private suspend fun maybePromptCurrencyConversion(
        previous: MarketCurrency,
        updated: MarketCurrency
    ) {
        if (previous.code.equals(updated.code, ignoreCase = true)) return
        val sightings = sightingRepository.sightingsFlow.first()
        val hasDifferentCurrency = sightings.any {
            !it.recognition.currency.code.equals(updated.code, ignoreCase = true)
        }
        if (hasDifferentCurrency) {
            _conversionStatusMessage.value = null
            _pendingCurrencyConversion.value = updated
        }
    }

    fun confirmConvertGarageCurrency() {
        val target = _pendingCurrencyConversion.value ?: return
        _pendingCurrencyConversion.value = null
        viewModelScope.launch {
            _isConvertingCurrencies.value = true
            _conversionStatusMessage.value = "Converting Garage values to ${target.code}..."
            val liveRates = CurrencyConverter.fetchUsdRates()
            val updatedCount = sightingRepository.convertAllCurrencies(target, liveRates)
            _isConvertingCurrencies.value = false
            val rateSource = if (liveRates.containsKey(target.code)) "live rates" else "approx. rates"
            _conversionStatusMessage.value =
                "Converted $updatedCount logged ${if (updatedCount == 1) "vehicle" else "vehicles"} to ${target.code} ($rateSource)."
        }
    }

    fun dismissCurrencyConversionPrompt() {
        _pendingCurrencyConversion.value = null
    }

    fun setGeminiApiKey(key: String) {
        viewModelScope.launch {
            settingsRepository.setGeminiApiKey(key)
            if (key.trim().isNotEmpty()) {
                refreshAvailableModelsInternal(key.trim())
            } else {
                settingsRepository.setCachedAvailableModels(emptyList())
                _modelsStatusMessage.value = null
            }
        }
    }

    fun refreshAvailableModels(apiKeyOverride: String? = null) {
        viewModelScope.launch {
            val key = (apiKeyOverride ?: settingsRepository.settingsFlow.first().geminiApiKey).trim()
            refreshAvailableModelsInternal(key)
        }
    }

    private suspend fun refreshAvailableModelsInternal(apiKey: String) {
        if (apiKey.isEmpty()) {
            _modelsStatusMessage.value = "Enter an API key first to fetch live models."
            return
        }
        _isLoadingModels.value = true
        _modelsStatusMessage.value = "Fetching models for your API key..."
        val result = geminiEngine.fetchAvailableModels(apiKey)
        _isLoadingModels.value = false

        result.onSuccess { liveModels ->
            if (liveModels.isEmpty()) {
                _modelsStatusMessage.value = "No generateContent models returned; keeping defaults."
                return
            }
            settingsRepository.setCachedAvailableModels(liveModels)
            val currentModelId = settingsRepository.settingsFlow.first().geminiModel.modelId
            if (liveModels.none { it.modelId == currentModelId }) {
                val recommended = liveModels.first()
                settingsRepository.setGeminiModel(recommended)
                _modelsStatusMessage.value =
                    "Loaded ${liveModels.size} live models • Auto-selected ${recommended.modelId}"
            } else {
                _modelsStatusMessage.value = "Loaded ${liveModels.size} live models from your API key."
            }
        }.onFailure { err ->
            _modelsStatusMessage.value = err.message ?: "Could not fetch live models."
        }
    }

    fun setGeminiModel(model: GeminiModelSpec) {
        viewModelScope.launch { settingsRepository.setGeminiModel(model) }
    }

    fun setDemoModeEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDemoModeEnabled(enabled) }
    }

    fun setAutoLogSightings(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoLogSightings(enabled) }
    }

    fun setLatencyProfile(profile: LatencyProfile) {
        viewModelScope.launch { settingsRepository.setLatencyProfile(profile) }
    }

    fun setCaptureMode(mode: CaptureMode) {
        viewModelScope.launch { settingsRepository.setCaptureMode(mode) }
    }

    fun clearAllSightings() {
        viewModelScope.launch {
            val sightingsDir = File(getApplication<Application>().filesDir, "sightings")
            sightingRepository.clearAll(sightingsDir)
        }
    }

    companion object {
        fun factory(application: WainkApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val container = application.container
                    return SettingsViewModel(
                        application = application,
                        settingsRepository = container.settingsRepository,
                        sightingRepository = container.sightingRepository,
                        geminiEngine = container.geminiEngine
                    ) as T
                }
            }
    }
}
