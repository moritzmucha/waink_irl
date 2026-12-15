package com.waink.irl.data.recognition

import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.VisionModelSpec
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.ValuationLocalePreference
import com.waink.irl.domain.model.VehicleRecognitionResult

/**
 * Encoded frame ready for vehicle recognition, along with optional on-device bounding box metadata
 * mapped to the original uncropped photo.
 */
data class CapturedFrame(
    val imageBytes: ByteArray,
    val width: Int,
    val height: Int,
    val mimeType: String = "image/webp",
    val localBoundingBox: NormalizedBoundingBox? = null,
    val wasLocallyCropped: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CapturedFrame) return false
        return width == other.width &&
            height == other.height &&
            mimeType == other.mimeType &&
            localBoundingBox == other.localBoundingBox &&
            wasLocallyCropped == other.wasLocallyCropped &&
            imageBytes.contentEquals(other.imageBytes)
    }

    override fun hashCode(): Int {
        var result = imageBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + (localBoundingBox?.hashCode() ?: 0)
        result = 31 * result + wasLocallyCropped.hashCode()
        return result
    }
}

data class RecognitionRequest(
    val frame: CapturedFrame,
    val additionalFrames: List<CapturedFrame> = emptyList(),
    val locale: ValuationLocalePreference,
    val provider: AiProvider = AiProvider.GEMINI,
    val model: VisionModelSpec = VisionModelSpec.GEMINI_FLASH_3_5_LITE,
    val apiKey: String = "",
    val baseUrl: String = provider.defaultBaseUrl,
    val latencyProfile: LatencyProfile = LatencyProfile.ACCURATE
) {
    val allFrames: List<CapturedFrame>
        get() = if (additionalFrames.isEmpty()) listOf(frame) else listOf(frame) + additionalFrames
}

sealed interface RecognitionOutcome {
    data class Success(val result: VehicleRecognitionResult) : RecognitionOutcome
    data class Failure(
        val message: String,
        val isRecoverable: Boolean = true
    ) : RecognitionOutcome
}

interface VehicleRecognitionEngine {
    suspend fun recognize(request: RecognitionRequest): RecognitionOutcome
}
