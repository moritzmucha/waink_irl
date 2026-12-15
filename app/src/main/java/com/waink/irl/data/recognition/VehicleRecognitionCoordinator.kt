package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.domain.model.RecognitionProvider

/**
 * Selects the active recognition engine (Gemini Vision API vs offline Demo Mode) based on
 * current [AppSettings], and exposes connection warmup for low-latency first captures.
 */
class VehicleRecognitionCoordinator(
    private val geminiEngine: GeminiVehicleRecognitionEngine = GeminiVehicleRecognitionEngine(),
    private val demoEngine: VehicleRecognitionEngine = DemoVehicleRecognitionEngine()
) {
    suspend fun warmUpIfNeeded(settings: AppSettings) {
        if (settings.effectiveProvider == RecognitionProvider.GEMINI && settings.hasApiKey) {
            geminiEngine.warmUpConnection(settings.geminiApiKey)
        }
    }

    suspend fun analyzeFrame(
        frame: CapturedFrame,
        settings: AppSettings,
        additionalFrames: List<CapturedFrame> = emptyList()
    ): RecognitionOutcome {
        val request = RecognitionRequest(
            frame = frame,
            additionalFrames = additionalFrames,
            locale = settings.valuationLocale,
            model = settings.geminiModel,
            apiKey = settings.geminiApiKey,
            latencyProfile = settings.latencyProfile
        )

        return when (settings.effectiveProvider) {
            RecognitionProvider.GEMINI -> geminiEngine.recognize(request)
            RecognitionProvider.DEMO -> demoEngine.recognize(request)
        }
    }
}
