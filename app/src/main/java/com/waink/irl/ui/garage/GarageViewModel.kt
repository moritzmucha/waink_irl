package com.waink.irl.ui.garage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.waink.irl.WainkApplication
import com.waink.irl.data.export.GalleryExporter
import com.waink.irl.data.local.SightingRepository
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.data.preferences.SettingsRepository
import com.waink.irl.data.recognition.ImagePreprocessor
import com.waink.irl.data.recognition.LocalVehicleDetector
import com.waink.irl.data.recognition.RecognitionOutcome
import com.waink.irl.data.recognition.VehicleRecognitionCoordinator
import com.waink.irl.domain.model.CurrencyFormatter
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.VehicleSighting
import com.waink.irl.domain.model.VehicleType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class GarageFilter(val label: String) {
    ALL("ALL"),
    CARS("CARS"),
    MOTORCYCLES("BIKES"),
    TRUCKS("TRUCKS"),
    AIRCRAFT("AIRCRAFT"),
    WATERCRAFT("BOATS"),
    OTHER("OTHER")
}

sealed interface GarageExportState {
    data object Idle : GarageExportState
    data class Exporting(val completed: Int, val total: Int) : GarageExportState
    data class Completed(val message: String, val isError: Boolean = false) : GarageExportState
}

data class GarageUiState(
    val sightings: List<VehicleSighting> = emptyList(),
    val filter: GarageFilter = GarageFilter.ALL,
    val searchQuery: String = "",
    val totalCount: Int = 0,
    val carCount: Int = 0,
    val motorcycleCount: Int = 0,
    val otherVehicleCount: Int = 0,
    val fleetValueSummary: String = "$0",
    val reappraisingSightingId: Long? = null,
    val reappraiseError: String? = null
)

class GarageViewModel(
    application: Application,
    private val sightingRepository: SightingRepository,
    private val settingsRepository: SettingsRepository,
    private val localDetector: LocalVehicleDetector,
    private val coordinator: VehicleRecognitionCoordinator
) : AndroidViewModel(application) {

    val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    val binnedSightings: StateFlow<List<VehicleSighting>> = sightingRepository.binnedSightingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    init {
        viewModelScope.launch {
            runCatching { sightingRepository.purgeExpiredBin() }
        }
    }

    private val _filter = MutableStateFlow(GarageFilter.ALL)
    private val _searchQuery = MutableStateFlow("")
    private val _reappraisingSightingId = MutableStateFlow<Long?>(null)
    private val _reappraiseError = MutableStateFlow<String?>(null)
    private val _exportState = MutableStateFlow<GarageExportState>(GarageExportState.Idle)
    val exportState: StateFlow<GarageExportState> = _exportState.asStateFlow()
    private var activeReappraiseJob: Job? = null
    private var activeExportJob: Job? = null

    val uiState: StateFlow<GarageUiState> = combine(
        sightingRepository.sightingsFlow,
        _filter,
        _searchQuery,
        _reappraisingSightingId,
        _reappraiseError
    ) { allSightings, filter, query, reappraisingId, errorMsg ->
        val filtered = allSightings.filter { sighting ->
            val matchesType = when (filter) {
                GarageFilter.ALL -> true
                GarageFilter.CARS -> sighting.recognition.vehicleType == VehicleType.CAR
                GarageFilter.MOTORCYCLES -> sighting.recognition.vehicleType == VehicleType.MOTORCYCLE
                GarageFilter.TRUCKS -> sighting.recognition.vehicleType == VehicleType.TRUCK
                GarageFilter.WATERCRAFT -> sighting.recognition.vehicleType == VehicleType.WATERCRAFT
                GarageFilter.AIRCRAFT -> sighting.recognition.vehicleType == VehicleType.AIRCRAFT
                GarageFilter.OTHER -> sighting.recognition.vehicleType == VehicleType.OTHER
            }
            val q = query.trim()
            val matchesQuery = q.isEmpty() ||
                sighting.recognition.make.contains(q, ignoreCase = true) ||
                sighting.recognition.model.contains(q, ignoreCase = true) ||
                (sighting.recognition.trim?.contains(q, ignoreCase = true) == true) ||
                sighting.recognition.modelYearDisplay.contains(q, ignoreCase = true) ||
                sighting.recognition.bodyStyle.contains(q, ignoreCase = true) ||
                sighting.recognition.vehicleType.label.contains(q, ignoreCase = true) ||
                sighting.recognition.marketRegion.displayName.contains(q, ignoreCase = true)

            matchesType && matchesQuery
        }

        val summaryText = computeFleetValueSummary(allSightings)
        val cars = allSightings.count { it.recognition.vehicleType == VehicleType.CAR }
        val motos = allSightings.count { it.recognition.vehicleType == VehicleType.MOTORCYCLE }
        val others = (allSightings.size - cars - motos).coerceAtLeast(0)

        GarageUiState(
            sightings = filtered,
            filter = filter,
            searchQuery = query,
            totalCount = allSightings.size,
            carCount = cars,
            motorcycleCount = motos,
            otherVehicleCount = others,
            fleetValueSummary = summaryText,
            reappraisingSightingId = reappraisingId,
            reappraiseError = errorMsg
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = GarageUiState()
    )

    fun setFilter(filter: GarageFilter) {
        _filter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setMarketRegion(region: MarketRegion) {
        viewModelScope.launch { settingsRepository.setMarketRegion(region) }
    }

    fun setMarketCurrency(currency: MarketCurrency) {
        viewModelScope.launch { settingsRepository.setMarketCurrency(currency) }
    }

    fun setCoupledRegionCurrency(coupled: Boolean) {
        viewModelScope.launch { settingsRepository.setCoupledRegionCurrency(coupled) }
    }

    fun moveToBin(sighting: VehicleSighting, disableConfirmation: Boolean = false) {
        viewModelScope.launch {
            if (disableConfirmation) {
                settingsRepository.setConfirmBeforeDelete(false)
            }
            sightingRepository.moveToBin(sighting.id)
        }
    }

    fun restoreFromBin(sighting: VehicleSighting) {
        viewModelScope.launch {
            sightingRepository.restoreFromBin(sighting.id)
        }
    }

    fun permanentlyDeleteFromBin(sighting: VehicleSighting) {
        viewModelScope.launch {
            sightingRepository.permanentlyDelete(sighting)
        }
    }

    fun emptyBin() {
        viewModelScope.launch {
            sightingRepository.emptyBin()
        }
    }

    fun reappraiseSighting(sighting: VehicleSighting) {
        activeReappraiseJob?.cancel()
        activeReappraiseJob = viewModelScope.launch {
            _reappraiseError.value = null
            _reappraisingSightingId.value = sighting.id
            try {
                val currentSettings = settingsRepository.settingsFlow.first()
                val frame = ImagePreprocessor.loadFrameFromSavedPath(
                    savedPhotoPath = sighting.photoPath,
                    latencyProfile = currentSettings.latencyProfile,
                    localDetector = localDetector
                )
                when (val outcome = coordinator.analyzeFrame(frame, currentSettings)) {
                    is RecognitionOutcome.Success -> {
                        if (outcome.result.isVehicleDetected) {
                            sightingRepository.updateSightingValuation(
                                existingId = sighting.id,
                                photoPath = sighting.photoPath,
                                capturedAtEpochMs = sighting.capturedAtEpochMs,
                                updatedResult = outcome.result
                            )
                        } else {
                            _reappraiseError.value = "No motorized vehicle detected during re-appraisal; previous result kept."
                        }
                    }

                    is RecognitionOutcome.Failure -> {
                        _reappraiseError.value = outcome.message
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _reappraiseError.value = "Re-appraisal failed: ${e.message ?: "unknown error"}"
            } finally {
                _reappraisingSightingId.value = null
            }
        }
    }

    fun cancelReappraise() {
        activeReappraiseJob?.cancel()
        activeReappraiseJob = null
        _reappraisingSightingId.value = null
    }

    fun dismissReappraiseError() {
        _reappraiseError.value = null
    }

    fun exportAllToGallery() {
        if (activeExportJob?.isActive == true) return
        activeExportJob = viewModelScope.launch {
            val allSightings = sightingRepository.sightingsFlow.first()
            if (allSightings.isEmpty()) {
                _exportState.value = GarageExportState.Completed("No photos to export.")
                return@launch
            }
            _exportState.value = GarageExportState.Exporting(0, allSightings.size)
            try {
                val summary = GalleryExporter.exportSightings(
                    context = getApplication(),
                    sightings = allSightings,
                    onProgress = { done, total ->
                        _exportState.value = GarageExportState.Exporting(done, total)
                    }
                )
                _exportState.value = GarageExportState.Completed(
                    message = summary.formatStatusMessage(),
                    isError = summary.exportedCount == 0 && summary.failedCount > 0
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _exportState.value = GarageExportState.Completed(
                    message = "Export failed: ${e.message ?: "unknown error"}",
                    isError = true
                )
            }
        }
    }

    fun dismissExportStatus() {
        if (_exportState.value !is GarageExportState.Exporting) {
            _exportState.value = GarageExportState.Idle
        }
    }

    private fun computeFleetValueSummary(sightings: List<VehicleSighting>): String {
        if (sightings.isEmpty()) return CurrencyFormatter.format(0L, MarketCurrency.USD)
        val byCurrency = sightings.groupBy { it.recognition.currency }
        return if (byCurrency.size == 1) {
            val (currency, items) = byCurrency.entries.first()
            val total = items.sumOf { it.recognition.estimatedValueMid }
            CurrencyFormatter.format(total, currency)
        } else {
            val approxUsd = sightings.sumOf { sighting ->
                val rate = sighting.recognition.currency.approxUnitsPerUsd.coerceAtLeast(0.0001)
                sighting.recognition.estimatedValueMid / rate
            }
            "~${CurrencyFormatter.format(approxUsd.toLong(), MarketCurrency.USD)}"
        }
    }

    companion object {
        fun factory(application: WainkApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val container = application.container
                    return GarageViewModel(
                        application = application,
                        sightingRepository = container.sightingRepository,
                        settingsRepository = container.settingsRepository,
                        localDetector = container.localVehicleDetector,
                        coordinator = container.recognitionCoordinator
                    ) as T
                }
            }
    }
}
