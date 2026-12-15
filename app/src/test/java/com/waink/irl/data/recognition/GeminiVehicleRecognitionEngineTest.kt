package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiVehicleRecognitionEngineTest {

    private lateinit var server: MockWebServer
    private lateinit var engine: GeminiVehicleRecognitionEngine

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        engine = GeminiVehicleRecognitionEngine(baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun recognize_fastProfile_usesUnifiedDescriptiveSchemaWithMediumResolutionAndMinimalThinking() = runTest {
        val payload = """
            {"vehicleType":"MOTORCYCLE","make":"Ducati","model":"Panigale V4 S","trim":"Corse","modelYearDisplay":"2020-2023","bodyStyle":"Superbike","estimatedValueLow":26500,"estimatedValueMid":29000,"estimatedValueHigh":32000,"confidence":0.95,"rarityTier":"RARE","estimatedHorsepower":"215 HP","zeroToSixty":"2.6s"}
        """.trimIndent().replace("\"", "\\\"")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$payload"}]}}]}"""
            )
        )

        val locale = ValuationLocalePreference(
            marketRegion = MarketRegion.JP,
            currency = MarketCurrency.EUR,
            isCoupled = false
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3, 4), 1024, 768),
                locale = locale,
                model = VisionModelSpec.GEMINI_FLASH_3_5_LITE,
                apiKey = "test-api-key",
                latencyProfile = LatencyProfile.FAST
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(VehicleType.MOTORCYCLE, result.vehicleType)
        assertEquals("Ducati", result.make)
        assertEquals("Panigale V4 S", result.model)
        assertEquals("Panigale V4 S Corse", result.fullModelTitle)
        assertEquals("2020-2023", result.modelYearDisplay)
        assertEquals(2020, result.modelYearMin)
        assertEquals(2023, result.modelYearMax)
        assertEquals(29_000L, result.estimatedValueMid)
        assertEquals(MarketRegion.JP, result.marketRegion)
        assertEquals(MarketCurrency.EUR, result.currency)
        assertEquals(RarityTier.RARE, result.rarityTier)
        assertEquals(RecognitionProvider.GEMINI, result.provider)

        val recorded = server.takeRequest()
        val requestBody = recorded.body.readUtf8()
        assertEquals("test-api-key", recorded.getHeader("x-goog-api-key"))
        assertTrue(recorded.path!!.contains("gemini-3.5-flash-lite:generateContent"))
        assertTrue(requestBody.contains("\"mimeType\":\"image/webp\""))
        assertTrue(requestBody.contains("MEDIA_RESOLUTION_MEDIUM"))
        assertTrue(requestBody.contains("\"thinkingLevel\":\"minimal\""))
        assertTrue(requestBody.contains("estimatedHorsepower"))
        assertTrue(requestBody.contains("zeroToSixty"))
        assertFalse(requestBody.contains("modelYearMin"))
        assertFalse(requestBody.contains("modelYearMax"))
        assertFalse(requestBody.contains("marketNotes"))
        assertFalse(requestBody.contains("thinkingBudget"))
    }

    @Test
    fun recognize_accurateProfile_usesFullDescriptivePromptAndSchemaWithoutLatencyDowngrades() = runTest {
        val fullPayload = """
            {
              "vehicleType": "CAR",
              "make": "Porsche",
              "model": "911 GT3 (992)",
              "trim": "Touring",
              "modelYearDisplay": "2023",
              "modelYearMin": 2023,
              "modelYearMax": 2023,
              "bodyStyle": "Sports Coupe",
              "estimatedValueLow": 210000,
              "estimatedValueMid": 232000,
              "estimatedValueHigh": 255000,
              "confidence": 0.97,
              "rarityTier": "EXOTIC",
              "estimatedHorsepower": "502",
              "zeroToSixty": "3.2 sec",
              "boundingBox": [200, 120, 760, 880]
            }
        """.trimIndent().replace("\"", "\\\"").replace("\n", "\\n")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$fullPayload"}]}}]}"""
            )
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3, 4), 1024, 768),
                locale = ValuationLocalePreference(MarketRegion.US, MarketCurrency.USD, true),
                model = VisionModelSpec.GEMINI_FLASH_3_5_LITE,
                apiKey = "test-api-key",
                latencyProfile = LatencyProfile.ACCURATE
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(VehicleType.CAR, result.vehicleType)
        assertEquals("Porsche", result.make)
        assertEquals("911 GT3 (992) Touring", result.fullModelTitle)
        assertEquals(232_000L, result.estimatedValueMid)
        assertEquals("502 HP", result.estimatedHorsepower)
        assertEquals("3.2s", result.zeroToSixty)
        assertNotNull(result.boundingBox)

        val requestBody = server.takeRequest().body.readUtf8()
        assertTrue(requestBody.contains("vehicleType"))
        assertTrue(requestBody.contains("estimatedValueMid"))
        assertTrue(requestBody.contains("estimatedHorsepower"))
        assertTrue(requestBody.contains("zeroToSixty"))
        assertTrue(requestBody.contains("boundingBox"))
        assertFalse(requestBody.contains("mediaResolution"))
        assertFalse(requestBody.contains("thinkingLevel"))
        assertFalse(requestBody.contains("maxOutputTokens"))
        assertFalse(requestBody.contains("marketNotes"))
    }

    @Test
    fun recognize_whenLocallyCropped_omitsBoundingBoxFromGeminiAndPreservesLocalBox() = runTest {
        val fullPayload = """
            {
              "vehicleType": "CAR",
              "make": "Ferrari",
              "model": "296 GTB",
              "modelYearDisplay": "2024",
              "bodyStyle": "Coupe",
              "estimatedValueLow": 310000,
              "estimatedValueMid": 340000,
              "estimatedValueHigh": 370000,
              "confidence": 0.96,
              "rarityTier": "EXOTIC"
            }
        """.trimIndent().replace("\"", "\\\"").replace("\n", "\\n")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$fullPayload"}]}}]}"""
            )
        )

        val localBox = com.waink.irl.domain.model.NormalizedBoundingBox(200, 150, 750, 820)
        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(
                    imageBytes = byteArrayOf(1, 2, 3, 4),
                    width = 1100,
                    height = 700,
                    localBoundingBox = localBox,
                    wasLocallyCropped = true
                ),
                locale = ValuationLocalePreference(MarketRegion.US, MarketCurrency.USD, true),
                model = VisionModelSpec.GEMINI_FLASH_3_5_LITE,
                apiKey = "test-api-key",
                latencyProfile = LatencyProfile.ACCURATE
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(localBox, result.boundingBox)

        val requestBody = server.takeRequest().body.readUtf8()
        assertFalse(requestBody.contains("boundingBox"))
    }

    @Test
    fun recognize_retriesWithoutAdvancedLatencyKnobsIfModelReturns400() = runTest {
        // 1. Model rejects thinkingLevel/mediaResolution with 400
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"code":400,"message":"Unknown field thinkingLevel"}}""")
        )
        // 2. Fallback retry without optional knobs succeeds
        val payload = """
            {"vehicleType":"CAR","make":"BMW","model":"M3","modelYearDisplay":"2024","bodyStyle":"Sedan","estimatedValueLow":75000,"estimatedValueMid":82000,"estimatedValueHigh":90000,"confidence":0.93,"rarityTier":"RARE","estimatedHorsepower":"473 HP","zeroToSixty":"4.1s","boundingBox":[200,150,800,850]}
        """.trimIndent().replace("\"", "\\\"")
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$payload"}]}}]}"""
            )
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3), 512, 384),
                locale = ValuationLocalePreference(),
                model = VisionModelSpec.GEMINI_FLASH_LATEST,
                apiKey = "test-key",
                latencyProfile = LatencyProfile.FAST
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals("BMW", result.make)
        assertNotNull(result.boundingBox)

        val firstReq = server.takeRequest().body.readUtf8()
        val secondReq = server.takeRequest().body.readUtf8()
        assertTrue(firstReq.contains("mediaResolution"))
        assertFalse(secondReq.contains("mediaResolution"))
        assertFalse(secondReq.contains("thinkingConfig"))
    }

    @Test
    fun recognize_handlesMissingApiKeyGracefully() = runTest {
        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3), 320, 240),
                locale = ValuationLocalePreference(),
                apiKey = "   "
            )
        )

        assertTrue(outcome is RecognitionOutcome.Failure)
        assertTrue((outcome as RecognitionOutcome.Failure).message.contains("Missing Gemini API key"))
    }

    @Test
    fun recognize_handlesUnauthorizedError() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":{"code":403,"message":"API key not valid."}}""")
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3), 320, 240),
                locale = ValuationLocalePreference(),
                apiKey = "bad-key"
            )
        )

        assertTrue(outcome is RecognitionOutcome.Failure)
        assertTrue((outcome as RecognitionOutcome.Failure).message.contains("Invalid or unauthorized"))
    }

    @Test
    fun recognize_autoFallsBackToLiveModelWhenRequestedModelReturns404() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":404,"message":"models/old-model is not found"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "models": [
                        {
                          "name": "models/text-embedding-004",
                          "displayName": "Embedding",
                          "supportedGenerationMethods": ["embedContent"]
                        },
                        {
                          "name": "models/gemini-3.5-flash-lite",
                          "displayName": "Gemini 3.5 Flash-Lite",
                          "supportedGenerationMethods": ["generateContent"]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        val carPayload = """
            {"vehicleType":"CAR","make":"Porsche","model":"911 GT3","modelYearDisplay":"2023","bodyStyle":"Coupe","estimatedValueLow":200000,"estimatedValueMid":220000,"estimatedValueHigh":240000,"confidence":0.96,"rarityTier":"EXOTIC"}
        """.trimIndent().replace("\"", "\\\"")
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$carPayload"}]}}]}"""
            )
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(1, 2, 3), 320, 240),
                locale = ValuationLocalePreference(),
                model = VisionModelSpec("old-model", "Old Model", ""),
                apiKey = "valid-key",
                latencyProfile = LatencyProfile.ACCURATE
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals("gemini-3.5-flash-lite", result.modelUsed)
        assertEquals("Porsche", result.make)
    }

    @Test
    fun recognize_supportsAllMotorizedCategoriesAndRejectsNonVehicles() = runTest {
        assertEquals(VehicleType.TRUCK, VehicleType.fromWire("TRUCK"))
        assertEquals(VehicleType.WATERCRAFT, VehicleType.fromWire("WATERCRAFT"))
        assertEquals(VehicleType.AIRCRAFT, VehicleType.fromWire("AIRCRAFT"))
        assertEquals(VehicleType.OTHER, VehicleType.fromWire("OTHER"))
        assertEquals(VehicleType.UNKNOWN, VehicleType.fromWire("BICYCLE"))
        assertEquals(VehicleType.UNKNOWN, VehicleType.fromWire("BIRD"))

        val aircraftPayload = """
            {"vehicleType":"AIRCRAFT","make":"Cessna","model":"172S Skyhawk","modelYearDisplay":"2021","bodyStyle":"Single-Engine Prop","estimatedValueLow":440000,"estimatedValueMid":485000,"estimatedValueHigh":530000,"confidence":0.94,"rarityTier":"EXOTIC","estimatedHorsepower":"180 HP","zeroToSixty":"124 kt"}
        """.trimIndent().replace("\"", "\\\"")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$aircraftPayload"}]}}]}"""
            )
        )

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = CapturedFrame(byteArrayOf(9, 8, 7), 1024, 768),
                locale = ValuationLocalePreference(),
                apiKey = "test-api-key",
                latencyProfile = LatencyProfile.ACCURATE
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val result = (outcome as RecognitionOutcome.Success).result
        assertEquals(VehicleType.AIRCRAFT, result.vehicleType)
        assertTrue(result.isVehicleDetected)
        assertEquals("Cessna", result.make)
        assertEquals("124 kt", result.zeroToSixty)
    }

    @Test
    fun recognize_multiFrameRefinement_sendsAllFramesAsInlineDataParts() = runTest {
        val payload = """
            {"vehicleType":"CAR","make":"BMW","model":"M3 Touring","modelYearDisplay":"2024","bodyStyle":"Wagon","estimatedValueLow":95000,"estimatedValueMid":105000,"estimatedValueHigh":115000,"confidence":0.94,"rarityTier":"RARE","estimatedHorsepower":"503 HP","zeroToSixty":"3.6s"}
        """.trimIndent().replace("\"", "\\\"")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"$payload"}]}}]}"""
            )
        )

        val frame1 = CapturedFrame(byteArrayOf(1, 2, 3), 800, 600, localBoundingBox = com.waink.irl.domain.model.NormalizedBoundingBox(200, 200, 700, 800), wasLocallyCropped = true)
        val frame2 = CapturedFrame(byteArrayOf(4, 5, 6), 800, 600, wasLocallyCropped = true)
        val frame3 = CapturedFrame(byteArrayOf(7, 8, 9), 800, 600, wasLocallyCropped = true)

        val outcome = engine.recognize(
            RecognitionRequest(
                frame = frame1,
                additionalFrames = listOf(frame2, frame3),
                locale = ValuationLocalePreference(MarketRegion.US, MarketCurrency.USD, true),
                apiKey = "test-api-key",
                latencyProfile = LatencyProfile.ACCURATE
            )
        )

        assertTrue(outcome is RecognitionOutcome.Success)
        val requestBody = server.takeRequest().body.readUtf8()
        val inlineDataMatches = Regex("\"inlineData\"").findAll(requestBody).count()
        assertEquals(3, inlineDataMatches)
        assertTrue(requestBody.contains("3 frames showing the SAME primary motorized vehicle"))
    }
}
