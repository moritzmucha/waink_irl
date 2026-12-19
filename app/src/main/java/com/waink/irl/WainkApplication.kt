package com.waink.irl

import android.app.Application
import com.waink.irl.data.local.SightingRepository
import com.waink.irl.data.local.WainkDatabase
import com.waink.irl.data.preferences.SettingsRepository
import com.waink.irl.data.recognition.DemoVehicleRecognitionEngine
import com.waink.irl.data.recognition.GeminiVehicleRecognitionEngine
import com.waink.irl.data.recognition.LocalVehicleDetector
import com.waink.irl.data.recognition.LocalVehicleEmbedder
import com.waink.irl.data.recognition.OpenAiCompatibleRecognitionEngine
import com.waink.irl.data.recognition.VehicleRecognitionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(application: Application) {
    private val database: WainkDatabase = WainkDatabase.getInstance(application)
    val settingsRepository: SettingsRepository = SettingsRepository(application)
    val sightingRepository: SightingRepository = SightingRepository(database.sightingDao())
    val localVehicleDetector: LocalVehicleDetector = LocalVehicleDetector(application)
    val localVehicleEmbedder: LocalVehicleEmbedder = LocalVehicleEmbedder(application)
    val geminiEngine: GeminiVehicleRecognitionEngine = GeminiVehicleRecognitionEngine()
    val openAiCompatibleEngine: OpenAiCompatibleRecognitionEngine = OpenAiCompatibleRecognitionEngine()
    val recognitionCoordinator: VehicleRecognitionCoordinator = VehicleRecognitionCoordinator(
        geminiEngine = geminiEngine,
        openAiEngine = openAiCompatibleEngine,
        demoEngine = DemoVehicleRecognitionEngine()
    )
}

class WainkApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Automatically purge binned sightings older than 30 days on app launch
        appScope.launch {
            runCatching { container.sightingRepository.purgeExpiredBin() }
        }
    }
}
