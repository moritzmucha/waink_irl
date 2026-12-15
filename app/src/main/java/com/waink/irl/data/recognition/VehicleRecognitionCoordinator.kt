package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.domain.model.RecognitionProvider

/**
 * Selects the active recognition engine (Gemini, OpenAI-compatible providers, or offline Demo Mode)
 * based on current [AppSettings], handles live `/models` discovery, and warms up connection pools.
 */
class VehicleRecognitionCoordinator(
    private val geminiEngine: GeminiVehicleRecognitionEngine = GeminiVehicleRecognitionEngine(),
    private val openAiEngine: OpenAiCompatibleRecognitionEngine = OpenAiCompatibleRecognitionEngine(),
    private val demoEngine: VehicleRecognitionEngine = DemoVehicleRecognitionEngine()
) {
    suspend fun warmUpIfNeeded(settings: AppSettings) {
        when (settings.effectiveProvider) {
            RecognitionProvider.GEMINI -> geminiEngine.warmUpConnection(settings.activeApiKey)
            RecognitionProvider.OPENAI,
            RecognitionProvider.OPENROUTER,
            RecognitionProvider.GROQ,
            RecognitionProvider.CUSTOM -> openAiEngine.warmUpConnection(settings.activeBaseUrl, settings.activeApiKey)
            RecognitionProvider.DEMO -> Unit
        }
    }

    suspend fun fetchAvailableModels(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String
    ): Result<List<VisionModelSpec>> = when (provider) {
        AiProvider.GEMINI -> geminiEngine.fetchAvailableModels(apiKey)
        AiProvider.OPENAI,
        AiProvider.OPENROUTER,
        AiProvider.GROQ,
        AiProvider.CUSTOM -> openAiEngine.fetchAvailableModels(provider, baseUrl, apiKey)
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
            provider = settings.selectedProvider,
            model = settings.activeModel,
            apiKey = settings.activeApiKey,
            baseUrl = settings.activeBaseUrl,
            latencyProfile = settings.latencyProfile
        )

        return when (settings.effectiveProvider) {
            RecognitionProvider.GEMINI -> geminiEngine.recognize(request)
            RecognitionProvider.OPENAI,
            RecognitionProvider.OPENROUTER,
            RecognitionProvider.GROQ,
            RecognitionProvider.CUSTOM -> openAiEngine.recognize(request)
            RecognitionProvider.DEMO -> demoEngine.recognize(request)
        }
    }
}
