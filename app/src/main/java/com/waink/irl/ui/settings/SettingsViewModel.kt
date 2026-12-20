package com.waink.irl.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.waink.irl.WainkApplication
import com.waink.irl.data.local.SightingRepository
import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.data.preferences.CaptureMode
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.SettingsRepository
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.data.recognition.VehicleRecognitionCoordinator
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
    private val coordinator: VehicleRecognitionCoordinator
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

    fun setSelectedProvider(provider: AiProvider) {
        _modelsStatusMessage.value = null
        viewModelScope.launch {
            settingsRepository.setSelectedProvider(provider)
        }
    }

    fun saveProviderCredentials(
        provider: AiProvider,
        apiKey: String,
        customBaseUrl: String? = null
    ) {
        viewModelScope.launch {
            val trimmedKey = apiKey.trim()
            val resolvedUrl = if (provider == AiProvider.CUSTOM) {
                val cleanUrl = (customBaseUrl ?: settingsRepository.settingsFlow.first().customBaseUrl).trim()
                settingsRepository.setCustomBaseUrl(cleanUrl)
                cleanUrl
            } else {
                provider.defaultBaseUrl
            }
            settingsRepository.setProviderApiKey(provider, trimmedKey)

            val canFetch = if (provider.requiresApiKey) {
                trimmedKey.isNotEmpty()
            } else {
                resolvedUrl.startsWith("http://") || resolvedUrl.startsWith("https://")
            }

            if (canFetch) {
                refreshAvailableModelsInternal(provider, resolvedUrl, trimmedKey)
            } else {
                settingsRepository.setCachedAvailableModels(provider, emptyList())
                _modelsStatusMessage.value = null
            }
        }
    }

    fun refreshAvailableModels(
        apiKeyOverride: String? = null,
        customBaseUrlOverride: String? = null
    ) {
        viewModelScope.launch {
            val current = settingsRepository.settingsFlow.first()
            val provider = current.selectedProvider
            val key = (apiKeyOverride ?: current.activeApiKey).trim()
            val baseUrl = if (provider == AiProvider.CUSTOM) {
                (customBaseUrlOverride ?: current.customBaseUrl).trim()
            } else {
                provider.defaultBaseUrl
            }
            refreshAvailableModelsInternal(provider, baseUrl, key)
        }
    }

    private suspend fun refreshAvailableModelsInternal(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String
    ) {
        if (provider.requiresApiKey && apiKey.isEmpty()) {
            _modelsStatusMessage.value = "Enter a ${provider.displayName} API key first to fetch live models."
            return
        }
        if (provider == AiProvider.CUSTOM && !baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            _modelsStatusMessage.value = "Enter a valid http:// or https:// Base URL first."
            return
        }

        _isLoadingModels.value = true
        _modelsStatusMessage.value = "Fetching ${provider.shortLabel} models..."
        val result = coordinator.fetchAvailableModels(provider, baseUrl, apiKey)
        _isLoadingModels.value = false

        result.onSuccess { liveModels ->
            if (liveModels.isEmpty()) {
                _modelsStatusMessage.value = "No vision models returned by ${provider.shortLabel}; keeping defaults."
                return
            }
            settingsRepository.setCachedAvailableModels(provider, liveModels)
            val currentModelId = settingsRepository.settingsFlow.first().activeModel.modelId
            if (liveModels.none { it.modelId == currentModelId }) {
                val recommended = liveModels.first()
                settingsRepository.setProviderModel(provider, recommended)
                _modelsStatusMessage.value =
                    "Loaded ${liveModels.size} live models • Auto-selected ${recommended.modelId}"
            } else {
                _modelsStatusMessage.value = "Loaded ${liveModels.size} live models from ${provider.shortLabel}."
            }
        }.onFailure { err ->
            _modelsStatusMessage.value = err.message ?: "Could not fetch live models."
        }
    }

    fun setActiveModel(model: VisionModelSpec) {
        viewModelScope.launch {
            val provider = settingsRepository.settingsFlow.first().selectedProvider
            settingsRepository.setProviderModel(provider, model)
        }
    }

    fun setCustomModelId(modelId: String) {
        val cleaned = modelId.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            val provider = settingsRepository.settingsFlow.first().selectedProvider
            val spec = VisionModelSpec(
                modelId = cleaned,
                displayName = cleaned,
                description = "Custom ${provider.shortLabel} model ID"
            )
            settingsRepository.setProviderModel(provider, spec)
        }
    }

    fun setDemoModeEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDemoModeEnabled(enabled) }
    }

    fun setAutoLogSightings(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoLogSightings(enabled) }
    }

    fun setGeotagPhotos(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setGeotagPhotos(enabled) }
    }

    fun setConfirmBeforeDelete(confirm: Boolean) {
        viewModelScope.launch { settingsRepository.setConfirmBeforeDelete(confirm) }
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
                        coordinator = container.recognitionCoordinator
                    ) as T
                }
            }
    }
}
