package com.waink.irl.data.preferences

/**
 * General filter and ranking engine for Gemini vision models returned by `/v1beta/models`
 * (or cached in DataStore), prioritizing low-latency, high-accuracy multimodal models
 * suitable for structured JSON vehicle recognition.
 */
object GeminiModelRanking {

    const val DEFAULT_VISIBLE_COUNT: Int = 4

    private val VERSION_REGEX = Regex("""^gemini-(\d+)(?:\.(\d+))?(?:-|$)""")
    private val DATED_SNAPSHOT_REGEX = Regex("""(-\d{3}$|-\d{2}-\d{2,4}\b)""")

    private val EXCLUDED_TOKENS = listOf(
        "embedding",
        "tts",
        "imagen",
        "veo",
        "aqa",
        "audio",
        "transcribe",
        "robotics",
        "computer-use",
        "deep-research",
        "lyria",
        "nano-banana",
        "image"
    )

    private val EXPERIMENTAL_TOKENS = listOf(
        "-exp",
        "experimental",
        "customtools",
        "thinking",
        "live"
    )

    fun isSupportedVisionModel(modelId: String): Boolean {
        val id = normalizeId(modelId)
        if (!id.startsWith("gemini-")) return false
        return EXCLUDED_TOKENS.none { id.contains(it) }
    }

    fun rankModels(models: List<GeminiModelSpec>): List<GeminiModelSpec> {
        val eligible = models
            .filter { isSupportedVisionModel(it.modelId) }
            .distinctBy { normalizeId(it.modelId) }

        if (eligible.isEmpty()) return emptyList()

        val maxMajor = eligible
            .mapNotNull { parseVersion(normalizeId(it.modelId))?.first }
            .maxOrNull()
            ?: 3

        return eligible.sortedWith(
            compareBy<GeminiModelSpec>(
                { rankKey(it.modelId, maxMajor).isDatedOrExperimental },
                { rankKey(it.modelId, maxMajor).familyGroup },
                { -rankKey(it.modelId, maxMajor).effectiveMajor },
                { rankKey(it.modelId, maxMajor).stabilityRank },
                { rankKey(it.modelId, maxMajor).familySubRank },
                { -rankKey(it.modelId, maxMajor).minor },
                { normalizeId(it.modelId) }
            )
        )
    }

    private data class RankKey(
        val isDatedOrExperimental: Boolean,
        val familyGroup: Int,
        val effectiveMajor: Int,
        val stabilityRank: Int,
        val familySubRank: Int,
        val minor: Int
    )

    private fun rankKey(modelId: String, maxMajor: Int): RankKey {
        val id = normalizeId(modelId)
        val version = parseVersion(id)
        val isLatestAlias = id.endsWith("-latest")
        val isPreview = id.contains("preview")
        val isDatedOrExperimental =
            DATED_SNAPSHOT_REGEX.containsMatchIn(id) ||
                EXPERIMENTAL_TOKENS.any { id.contains(it) }

        val isFlashLite = id.contains("flash-lite")
        val isFlash = !isFlashLite && id.contains("flash")
        val isPro = id.contains("pro")

        val familyGroup = when {
            isFlashLite || isFlash -> 0
            isPro -> 1
            else -> 2
        }

        val familySubRank = when {
            isFlashLite -> 0
            isFlash -> 1
            else -> 2
        }

        val effectiveMajor = when {
            version != null -> version.first
            isLatestAlias -> maxMajor
            else -> 0
        }

        val stabilityRank = when {
            isDatedOrExperimental -> 3
            isPreview -> 2
            isLatestAlias -> 1
            else -> 0
        }

        return RankKey(
            isDatedOrExperimental = isDatedOrExperimental,
            familyGroup = familyGroup,
            effectiveMajor = effectiveMajor,
            stabilityRank = stabilityRank,
            familySubRank = familySubRank,
            minor = version?.second ?: 0
        )
    }

    private fun parseVersion(normalizedId: String): Pair<Int, Int>? {
        val match = VERSION_REGEX.find(normalizedId) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        return major to minor
    }

    private fun normalizeId(modelId: String): String =
        modelId.trim().removePrefix("models/").lowercase()
}
