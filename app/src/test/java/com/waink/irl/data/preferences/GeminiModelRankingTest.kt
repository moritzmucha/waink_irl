package com.waink.irl.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiModelRankingTest {

    private fun spec(id: String) = GeminiModelSpec(
        modelId = id,
        displayName = id,
        description = ""
    )

    @Test
    fun isSupportedVisionModel_excludesNonVisionAndImageGenerationModels() {
        assertTrue(GeminiModelRanking.isSupportedVisionModel("gemini-3.5-flash-lite"))
        assertTrue(GeminiModelRanking.isSupportedVisionModel("models/gemini-flash-latest"))
        assertTrue(GeminiModelRanking.isSupportedVisionModel("gemini-2.5-pro"))

        assertFalse(GeminiModelRanking.isSupportedVisionModel("gemini-nano-banana-3"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("nano-banana-pro-preview"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("gemini-2.5-flash-image"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("gemini-2.0-flash-preview-image-generation"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("gemini-2.5-flash-tts"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("gemini-2.5-flash-transcribe"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("text-embedding-004"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("imagen-3.0-generate-002"))
        assertFalse(GeminiModelRanking.isSupportedVisionModel("veo-2.0-generate-001"))
    }

    @Test
    fun rankModels_ordersByGenerationStabilityAndVisionSuitability() {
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
            spec("nano-banana-pro-preview"),
            spec("gemini-3.5-flash-lite") // duplicate should be removed
        )

        val rankedIds = GeminiModelRanking.rankModels(raw).map { it.modelId }

        assertFalse(rankedIds.contains("gemini-2.5-flash-image"))
        assertFalse(rankedIds.contains("nano-banana-pro-preview"))
        assertEquals(rankedIds.distinct(), rankedIds)

        // Top 4 should be newest stable Flash-Lite/Flash + latest aliases
        assertEquals(
            listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.8-flash",
                "gemini-flash-lite-latest",
                "gemini-flash-latest"
            ),
            rankedIds.take(4)
        )

        // Previews, older stable generations, Pro, and dated/exp builds follow in order
        assertTrue(rankedIds.indexOf("gemini-3-flash-preview") < rankedIds.indexOf("gemini-2.5-flash-lite"))
        assertTrue(rankedIds.indexOf("gemini-2.5-flash-lite") < rankedIds.indexOf("gemini-2.5-flash"))
        assertTrue(rankedIds.indexOf("gemini-2.5-flash") < rankedIds.indexOf("gemini-2.5-pro"))
        assertTrue(rankedIds.indexOf("gemini-2.5-pro") < rankedIds.indexOf("gemini-2.5-flash-preview-09-2025"))
        assertTrue(rankedIds.indexOf("gemini-2.5-pro") < rankedIds.indexOf("gemini-2.0-flash-001"))
        assertTrue(rankedIds.indexOf("gemini-2.5-pro") < rankedIds.indexOf("gemini-2.0-flash-exp"))
    }

    @Test
    fun defaultPresets_areTopFourWithFlash35LiteAsDefault() {
        assertEquals(4, GeminiModelSpec.DEFAULT_PRESETS.size)
        assertEquals(GeminiModelSpec.FLASH_3_5_LITE, GeminiModelSpec.fromId(null))
        assertEquals(GeminiModelSpec.FLASH_3_5_LITE, AppSettings().geminiModel)
        assertEquals(
            GeminiModelSpec.DEFAULT_PRESETS.map { it.modelId },
            GeminiModelRanking.rankModels(GeminiModelSpec.DEFAULT_PRESETS).map { it.modelId }
        )
    }
}
