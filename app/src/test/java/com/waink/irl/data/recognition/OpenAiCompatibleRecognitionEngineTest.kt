package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RarityTier
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.ValuationLocalePreference
import com.waink.irl.domain.model.VehicleType
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleRecognitionEngineTest {

    private lateinit var server: MockWebServer
    private lateinit var engine: OpenAiCompatibleRecognitionEngine

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        engine = OpenAiCompatibleRecognitionEngine()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun recognize_sendsMultiImageOpenAiSchemaRequestAndParsesResult() = runTest {
        val contentJson = """
            {"vehicleType":"CAR","make":"Porsche","model":"911 GT3","trim":"Touring","modelYearDisplay":"2022-2024","bodyStyle":"Coupe","estimatedValueLow":215000,"estimatedValueMid":235000,"estimatedValueHigh":255000,"confidence":0.95,"rarityTier":"EXOTIC","estimatedHorsepower":"502","zeroToSixty":"3.2 sec"}
        """.trimIndent().replace("\"", "\\\"")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"$contentJson"}}]}"""
            )
        )

        val localBox = NormalizedBoundingBox(200, 150, 750, 820)
        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3), 800, 600, localBoundingBox = localBox, wasLocallyCropped = true),
                additionalFrames = listOf(CapturedFrame(byteArrayOf(4, 5, 6), 800, 600, wasLocallyCropped = true)),
                locale = ValuationLocalePreference(MarketRegion.DE, MarketCurrency.EUR, true),
                provider = AiProvider.OPENAI,
                model = VisionModelSpec.OPENAI_GPT_4_1_MINI,
                apiKey = "sk-test-123",
                baseUrl = server.url("/v1").toString(),
                latencyProfile = LatencyProfile.ACCURATE
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(RecognitionProvider.OPENAI, result.provider)
        assertEquals("gpt-4.1-mini", result.modelUsed)
        assertEquals(VehicleType.CAR, result.vehicleType)
        assertEquals("Porsche", result.make)
        assertEquals("911 GT3 Touring", result.fullModelTitle)
        assertEquals(2022, result.modelYearMin)
        assertEquals(2024, result.modelYearMax)
        assertEquals("502 HP", result.estimatedHorsepower)
        assertEquals("3.2s", result.zeroToSixty)
        assertEquals(localBox, result.boundingBox)
        assertEquals(RarityTier.EXOTIC, result.rarityTier)

        val req = server.takeRequest()
        val body = req.body.readUtf8()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test-123", req.getHeader("Authorization"))
        assertTrue(body.contains("\"type\":\"json_schema\""))
        assertEquals(2, Regex("\"type\":\"image_url\"").findAll(body).count())
        assertTrue(body.contains("data:image/webp;base64,"))
    }

    @Test
    fun recognize_fallsBackFromJsonSchemaToJsonObjectOn400() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody("""{"error":{"message":"json_schema not supported"}}""")
        )
        val payload = """
            {"vehicleType":"MOTORCYCLE","make":"Ducati","model":"Panigale V4","trim":null,"modelYearDisplay":"2024","bodyStyle":"Superbike","estimatedValueLow":24000,"estimatedValueMid":26500,"estimatedValueHigh":29000,"confidence":0.92,"rarityTier":"RARE","estimatedHorsepower":"215 HP","zeroToSixty":"2.7s"}
        """.trimIndent().replace("\"", "\\\"")
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"$payload"}}]}"""
            )
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(7, 8, 9), 640, 480, localBoundingBox = NormalizedBoundingBox(100, 100, 800, 800)),
                locale = ValuationLocalePreference(MarketRegion.US, MarketCurrency.USD, true),
                provider = AiProvider.OPENROUTER,
                model = VisionModelSpec.OPENROUTER_CLAUDE_HAIKU,
                apiKey = "sk-or-test",
                baseUrl = server.url("/api/v1").toString()
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(RecognitionProvider.OPENROUTER, result.provider)
        assertEquals("Ducati", result.make)

        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertEquals("WAiNK_irl", req1.getHeader("X-Title"))
        assertTrue(req1.body.readUtf8().contains("\"type\":\"json_schema\""))
        assertTrue(req2.body.readUtf8().contains("\"type\":\"json_object\""))
    }

    @Test
    fun recognize_customLocalEndpointWorksWithoutApiKey() = runTest {
        val payload = """
            {"vehicleType":"TRUCK","make":"Volvo","model":"FH16","trim":null,"modelYearDisplay":"2023","bodyStyle":"Semi Truck","estimatedValueLow":140000,"estimatedValueMid":165000,"estimatedValueHigh":190000,"confidence":0.9,"rarityTier":"UNCOMMON","estimatedHorsepower":"750 HP","zeroToSixty":null}
        """.trimIndent().replace("\"", "\\\"")
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"```json\n$payload\n```"}}]}"""
            )
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3), 640, 480, localBoundingBox = NormalizedBoundingBox(100, 100, 800, 800)),
                locale = ValuationLocalePreference(MarketRegion.EU, MarketCurrency.EUR, true),
                provider = AiProvider.CUSTOM,
                model = VisionModelSpec.CUSTOM_QWEN_VL,
                apiKey = "",
                baseUrl = server.url("/v1").toString()
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(RecognitionProvider.CUSTOM, result.provider)
        assertEquals("Volvo", result.make)

        val req = server.takeRequest()
        assertNull(req.getHeader("Authorization"))
    }

    @Test
    fun fetchAvailableModels_filtersOpenRouterByImageInputModality() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {
                      "id": "deepseek/deepseek-chat",
                      "name": "DeepSeek Chat",
                      "architecture": { "input_modalities": ["text"] }
                    },
                    {
                      "id": "anthropic/claude-haiku-4.5",
                      "name": "Claude Haiku 4.5",
                      "description": "Fast multimodal model",
                      "architecture": { "input_modalities": ["text", "image"] }
                    },
                    {
                      "id": "openai/gpt-4.1-mini",
                      "name": "GPT-4.1 mini",
                      "description": "Fast vision model",
                      "architecture": { "input_modalities": ["text", "image"] }
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val result = engine.fetchAvailableModels(
            provider = AiProvider.OPENROUTER,
            baseUrl = server.url("/api/v1").toString(),
            apiKey = "sk-or-test"
        )

        assertTrue(result.isSuccess)
        val ids = result.getOrThrow().map { it.modelId }
        assertFalse(ids.contains("deepseek/deepseek-chat"))
        assertEquals(listOf("openai/gpt-4.1-mini", "anthropic/claude-haiku-4.5"), ids)
    }
}
