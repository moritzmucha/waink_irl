package com.waink.irl.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionModelRankingTest {

    private fun spec(id: String) = VisionModelSpec(
        modelId = id,
        displayName = id,
        description = ""
    )

    @Test
    fun geminiFilter_excludesNonVisionImageAndTranscriptionModels() {
        assertTrue(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "gemini-3.5-flash-lite"))
        assertTrue(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "models/gemini-flash-latest"))
        assertTrue(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "gemini-2.5-pro"))

        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "gemini-nano-banana-3"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "nano-banana-pro-preview"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "gemini-2.5-flash-image"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "gemini-2.5-flash-tts"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "gemini-2.5-flash-transcribe"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "text-embedding-004"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "imagen-3.0-generate-002"))
        assertFalse(VisionModelRanking.isSupportedVisionModel(AiProvider.GEMINI, "veo-2.0-generate-001"))
    }

    @Test
    fun geminiRanking_ordersByGenerationStabilityAndVisionSuitability() {
        val raw = listOf(
            spec("gemini-2.0-flash-001"),
            spec("gemini-2.5-pro"),
            spec("gemini-2.0-flash-exp"),
            spec("gemini-2.5-flash-preview-09-2025"),
            spec("gemini-flash-latest"),
            spec("gemini-2.5-flash"),
            spec("gemini-2.5-flash-lite"),
            spec("gemini-3-flash-preview"),
            spec("gemini-3.8-flash"),
            spec("gemini-flash-lite-latest"),
            spec("gemini-3.5-flash-lite"),
            spec("gemini-2.5-flash-image"),
            spec("gemini-3.5-flash-lite")
        )

        val rankedIds = VisionModelRanking.rankModels(AiProvider.GEMINI, raw).map { it.modelId }

        assertFalse(rankedIds.contains("gemini-2.5-flash-image"))
        assertEquals(rankedIds.distinct(), rankedIds)
        assertEquals(
            listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.8-flash",
                "gemini-flash-lite-latest",
                "gemini-flash-latest"
            ),
            rankedIds.take(4)
        )
        assertTrue(rankedIds.indexOf("gemini-3-flash-preview") < rankedIds.indexOf("gemini-2.5-flash-lite"))
        assertTrue(rankedIds.indexOf("gemini-2.5-flash") < rankedIds.indexOf("gemini-2.5-pro"))
        assertTrue(rankedIds.indexOf("gemini-2.5-pro") < rankedIds.indexOf("gemini-2.0-flash-001"))
    }

    @Test
    fun openAiFilterAndRanking_excludesNonVisionAndPrioritizesLatestMiniAndFlagship() {
        val raw = listOf(
            spec("text-embedding-3-large"),
            spec("whisper-1"),
            spec("gpt-4o-mini-tts"),
            spec("gpt-4o-transcribe"),
            spec("dall-e-3"),
            spec("gpt-4.1-mini-2025-04-14"),
            spec("gpt-4o"),
            spec("gpt-4.1"),
            spec("gpt-4.1-mini"),
            spec("gpt-4o-mini")
        )

        val rankedIds = VisionModelRanking.rankModels(AiProvider.OPENAI, raw).map { it.modelId }

        assertFalse(rankedIds.contains("text-embedding-3-large"))
        assertFalse(rankedIds.contains("whisper-1"))
        assertFalse(rankedIds.contains("gpt-4o-mini-tts"))
        assertFalse(rankedIds.contains("gpt-4o-transcribe"))
        assertFalse(rankedIds.contains("dall-e-3"))

        assertEquals(
            listOf("gpt-4.1-mini", "gpt-4.1", "gpt-4o-mini", "gpt-4o"),
            rankedIds.take(4)
        )
        assertTrue(rankedIds.indexOf("gpt-4o") < rankedIds.indexOf("gpt-4.1-mini-2025-04-14"))
    }

    @Test
    fun openRouterFilter_usesInputModalitiesWhenProvided() {
        assertTrue(
            VisionModelRanking.isSupportedVisionModel(
                provider = AiProvider.OPENROUTER,
                modelId = "anthropic/claude-haiku-4.5",
                inputModalities = listOf("text", "image")
            )
        )
        assertFalse(
            VisionModelRanking.isSupportedVisionModel(
                provider = AiProvider.OPENROUTER,
                modelId = "deepseek/deepseek-chat",
                inputModalities = listOf("text")
            )
        )
    }

    @Test
    fun customProvider_allowsLocalModelsAndRanksMultimodalFirst() {
        val raw = listOf(
            spec("nomic-embed-text"),
            spec("mistral:7b"),
            spec("qwen2.5vl:7b"),
            spec("gemma3:12b")
        )
        val rankedIds = VisionModelRanking.rankModels(AiProvider.CUSTOM, raw).map { it.modelId }
        assertFalse(rankedIds.contains("nomic-embed-text"))
        assertTrue(rankedIds.indexOf("qwen2.5vl:7b") < rankedIds.indexOf("mistral:7b"))
        assertTrue(rankedIds.indexOf("gemma3:12b") < rankedIds.indexOf("mistral:7b"))
    }

    @Test
    fun defaultPresets_everyProviderHasNonEmptyValidPresets() {
        AiProvider.entries.forEach { provider ->
            val presets = VisionModelSpec.defaultPresets(provider)
            assertTrue("Expected non-empty presets for $provider", presets.isNotEmpty())
            assertEquals(presets.first(), VisionModelSpec.defaultModel(provider))
        }
        assertEquals(VisionModelSpec.GEMINI_FLASH_3_5_LITE, AppSettings().activeModel)
    }
}
