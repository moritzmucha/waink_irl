package com.waink.irl.data.preferences

/**
 * Provider-aware filter and ranking engine for vision models returned by `/models`
 * (or cached in DataStore), prioritizing low-latency, high-accuracy multimodal models
 * suitable for structured JSON vehicle recognition.
 */
object VisionModelRanking {

    const val DEFAULT_VISIBLE_COUNT: Int = 4

    private val GEMINI_VERSION_REGEX = Regex("""^gemini-(\d+)(?:\.(\d+))?(?:-|$)""")
    private val OPENAI_GPT_VERSION_REGEX = Regex("""gpt-(\d+)(?:\.(\d+))?(o)?""")
    private val DATED_SNAPSHOT_REGEX = Regex("""(-\d{3}$|-\d{2}-\d{2,4}\b|-\d{4}-\d{2}-\d{2}\b)""")

    private val GEMINI_EXCLUDED_TOKENS = listOf(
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

    private val GEMINI_EXPERIMENTAL_TOKENS = listOf(
        "-exp",
        "experimental",
        "customtools",
        "thinking",
        "live"
    )

    private val OPENAI_EXCLUDED_TOKENS = listOf(
        "embedding",
        "tts",
        "whisper",
        "dall-e",
        "sora",
        "audio",
        "realtime",
        "transcribe",
        "moderation",
        "codex",
        "search",
        "image",
        "instruct",
        "babbage",
        "davinci"
    )

    private val GENERIC_NON_VISION_TOKENS = listOf(
        "embedding",
        "embed",
        "whisper",
        "tts",
        "transcribe",
        "audio",
        "rerank",
        "moderation",
        "guard",
        "playai",
        "dall-e",
        "imagen",
        "veo",
        "flux",
        "stable-diffusion",
        "image-gen"
    )

    fun isSupportedVisionModel(
        provider: AiProvider,
        modelId: String,
        inputModalities: List<String>? = null
    ): Boolean {
        val id = normalizeId(modelId)
        if (id.isEmpty()) return false

        return when (provider) {
            AiProvider.GEMINI -> {
                id.startsWith("gemini-") && GEMINI_EXCLUDED_TOKENS.none { id.contains(it) }
            }

            AiProvider.OPENAI -> {
                val isChatFamily = id.startsWith("gpt-") ||
                    id.startsWith("o1") ||
                    id.startsWith("o3") ||
                    id.startsWith("o4") ||
                    id.startsWith("chatgpt-")
                isChatFamily && OPENAI_EXCLUDED_TOKENS.none { id.contains(it) }
            }

            AiProvider.OPENROUTER -> {
                val modalityOk = inputModalities == null ||
                    inputModalities.any { it.equals("image", ignoreCase = true) }
                modalityOk &&
                    GENERIC_NON_VISION_TOKENS.none { id.contains(it) } &&
                    !id.contains("nano-banana") &&
                    !id.endsWith("-image") &&
                    !id.contains("-image-")
            }

            AiProvider.GROQ -> {
                val excluded = GENERIC_NON_VISION_TOKENS.any { id.contains(it) }
                if (excluded) return false
                id.contains("llama-4") ||
                    id.contains("vision") ||
                    id.contains("llava") ||
                    id.contains("qwen") ||
                    id.contains("pixtral") ||
                    id.contains("gemma")
            }

            AiProvider.CUSTOM -> {
                GENERIC_NON_VISION_TOKENS.none { id.contains(it) }
            }
        }
    }

    fun rankModels(
        provider: AiProvider,
        models: List<VisionModelSpec>
    ): List<VisionModelSpec> {
        val eligible = models
            .filter { isSupportedVisionModel(provider, it.modelId) }
            .distinctBy { normalizeId(it.modelId) }

        if (eligible.isEmpty()) return emptyList()

        return when (provider) {
            AiProvider.GEMINI -> rankGeminiModels(eligible)
            AiProvider.OPENAI -> rankOpenAiModels(eligible)
            AiProvider.OPENROUTER -> rankOpenRouterModels(eligible)
            AiProvider.GROQ -> rankGroqModels(eligible)
            AiProvider.CUSTOM -> rankCustomModels(eligible)
        }
    }

    private fun rankGeminiModels(eligible: List<VisionModelSpec>): List<VisionModelSpec> {
        val maxMajor = eligible
            .mapNotNull { parseGeminiVersion(normalizeId(it.modelId))?.first }
            .maxOrNull()
            ?: 3

        return eligible.sortedWith(
            compareBy<VisionModelSpec>(
                { geminiRankKey(it.modelId, maxMajor).isDatedOrExperimental },
                { geminiRankKey(it.modelId, maxMajor).familyGroup },
                { -geminiRankKey(it.modelId, maxMajor).effectiveMajor },
                { geminiRankKey(it.modelId, maxMajor).stabilityRank },
                { geminiRankKey(it.modelId, maxMajor).familySubRank },
                { -geminiRankKey(it.modelId, maxMajor).minor },
                { normalizeId(it.modelId) }
            )
        )
    }

    private fun rankOpenAiModels(eligible: List<VisionModelSpec>): List<VisionModelSpec> {
        return eligible.sortedWith(
            compareBy<VisionModelSpec>(
                { DATED_SNAPSHOT_REGEX.containsMatchIn(normalizeId(it.modelId)) || normalizeId(it.modelId).contains("preview") },
                { openAiFamilyGroup(normalizeId(it.modelId)) },
                { -openAiVersionScore(normalizeId(it.modelId)) },
                { openAiTierRank(normalizeId(it.modelId)) },
                { normalizeId(it.modelId) }
            )
        )
    }

    private fun rankOpenRouterModels(eligible: List<VisionModelSpec>): List<VisionModelSpec> {
        return eligible.sortedWith(
            compareBy<VisionModelSpec>(
                { normalizeId(it.modelId).endsWith(":free") || DATED_SNAPSHOT_REGEX.containsMatchIn(normalizeId(it.modelId)) },
                { openRouterPriority(normalizeId(it.modelId)) },
                { normalizeId(it.modelId) }
            )
        )
    }

    private fun rankGroqModels(eligible: List<VisionModelSpec>): List<VisionModelSpec> {
        return eligible.sortedWith(
            compareBy<VisionModelSpec>(
                { groqPriority(normalizeId(it.modelId)) },
                { normalizeId(it.modelId) }
            )
        )
    }

    private fun rankCustomModels(eligible: List<VisionModelSpec>): List<VisionModelSpec> {
        return eligible.sortedWith(
            compareBy<VisionModelSpec>(
                {
                    val id = normalizeId(it.modelId)
                    val looksMultimodal = id.contains("vl") ||
                        id.contains("vision") ||
                        id.contains("gemma3") ||
                        id.contains("llama4") ||
                        id.contains("llama-4") ||
                        id.contains("pixtral") ||
                        id.contains("gemini") ||
                        id.contains("gpt-4") ||
                        id.contains("gpt-5") ||
                        id.contains("claude")
                    if (looksMultimodal) 0 else 1
                },
                { normalizeId(it.modelId) }
            )
        )
    }

    private fun openAiFamilyGroup(id: String): Int = when {
        id.startsWith("gpt-") -> 0
        id.startsWith("o4") || id.startsWith("o3") || id.startsWith("o1") -> 1
        else -> 2
    }

    private fun openAiVersionScore(id: String): Int {
        val match = OPENAI_GPT_VERSION_REGEX.find(id) ?: return 0
        val major = match.groupValues[1].toIntOrNull() ?: 0
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        val isOmni = match.groupValues[3].isNotEmpty()
        // Order: 5.x (500+) > 4.1 (410) > 4o (405) > 4.0 (400)
        return major * 100 + minor * 10 + if (isOmni) 5 else 0
    }

    private fun openAiTierRank(id: String): Int = when {
        id.contains("mini") -> 0
        id.contains("nano") -> 1
        !id.contains("pro") -> 2
        else -> 3
    }

    private fun openRouterPriority(id: String): Int = when {
        id.contains("gemini") && id.contains("flash-lite") -> 0
        id.contains("gemini") && id.contains("flash") -> 1
        id.contains("gpt-5-mini") || id.contains("gpt-4.1-mini") -> 2
        id.contains("claude") && id.contains("haiku") -> 3
        id.contains("gpt-4o-mini") -> 4
        id.contains("qwen") && id.contains("vl") -> 5
        id.contains("llama-4-scout") -> 6
        id.contains("claude") && id.contains("sonnet") -> 7
        id.contains("gpt-5") || id.contains("gpt-4.1") || id.contains("gpt-4o") -> 8
        id.contains("grok") -> 9
        id.contains("llama-4-maverick") -> 10
        id.contains("pixtral") -> 11
        else -> 20
    }

    private fun groqPriority(id: String): Int = when {
        id.contains("llama-4-scout") -> 0
        id.contains("llama-4-maverick") -> 1
        id.contains("vision") -> 2
        else -> 10
    }

    private data class GeminiRankKey(
        val isDatedOrExperimental: Boolean,
        val familyGroup: Int,
        val effectiveMajor: Int,
        val stabilityRank: Int,
        val familySubRank: Int,
        val minor: Int
    )

    private fun geminiRankKey(modelId: String, maxMajor: Int): GeminiRankKey {
        val id = normalizeId(modelId)
        val version = parseGeminiVersion(id)
        val isLatestAlias = id.endsWith("-latest")
        val isPreview = id.contains("preview")
        val isDatedOrExperimental =
            DATED_SNAPSHOT_REGEX.containsMatchIn(id) ||
                GEMINI_EXPERIMENTAL_TOKENS.any { id.contains(it) }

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

        return GeminiRankKey(
            isDatedOrExperimental = isDatedOrExperimental,
            familyGroup = familyGroup,
            effectiveMajor = effectiveMajor,
            stabilityRank = stabilityRank,
            familySubRank = familySubRank,
            minor = version?.second ?: 0
        )
    }

    private fun parseGeminiVersion(normalizedId: String): Pair<Int, Int>? {
        val match = GEMINI_VERSION_REGEX.find(normalizedId) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        return major to minor
    }

    private fun normalizeId(modelId: String): String =
        modelId.trim().removePrefix("models/").lowercase()
}
