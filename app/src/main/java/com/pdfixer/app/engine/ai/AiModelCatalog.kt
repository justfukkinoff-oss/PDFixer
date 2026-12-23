package com.pdfixer.app.engine.ai

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiReasoningLevel

/**
 * Pure helpers for OpenAI-compatible AI providers: URL shapes, model list
 * parsing, model capability estimates, and request sizing.
 *
 * Modern chat models have 128k to 1M+ token context windows. The old code sent
 * 5,000-character chunks in separate requests, which was many slow round trips
 * for a normal document. These helpers size one request to the selected model
 * and only split when the provider reports a limit.
 */
object AiModelCatalog {

    private const val PROMPT_RESERVE_TOKENS = 1_200
    private const val CHARS_PER_TOKEN = 3.5
    const val MIN_CHUNK_CHARS = 4_000
    const val MAX_CHUNK_CHARS = 600_000

    /** Turns a base URL or partial endpoint into the chat completions URL. */
    fun chatUrlFor(endpoint: String): String {
        val clean = endpoint.trim().trimEnd('/')
        if (clean.isEmpty()) return clean
        if (clean.endsWith("/chat/completions", ignoreCase = true)) return clean
        val lower = clean.lowercase()
        val pathStart = lower.indexOf("://").let { if (it >= 0) lower.indexOf('/', it + 3) else -1 }
        val path = if (pathStart >= 0) clean.substring(pathStart) else ""
        return when {
            path.isEmpty() || path == "/" -> "$clean/v1/chat/completions"
            lower.endsWith("/v1") || lower.endsWith("/v1beta/openai") ||
                lower.endsWith("/openai") || lower.endsWith("/api/v1") ||
                lower.endsWith("/api/paas/v4") -> "$clean/chat/completions"
            else -> "$clean/chat/completions"
        }
    }

    /** Derives the model list URL from the chat completions endpoint. */
    fun modelsUrlFor(endpoint: String): String {
        val chat = chatUrlFor(endpoint)
        if (chat.endsWith("/chat/completions", ignoreCase = true)) {
            return chat.dropLast("/chat/completions".length) + "/models"
        }
        return chat.trimEnd('/') + "/models"
    }

    /**
     * Parses a provider /models reply. Accepts the OpenAI shape
     * `{ "data": [ ... ] }`, a plain JSON array (Together AI), and the Gemini
     * shape `{ "models": [ ... ] }`. Unknown or malformed items are skipped.
     */
    fun parseModelList(body: String): List<AiModelInfo> {
        val root = runCatching { JsonParser.parseString(body) }.getOrNull() ?: return emptyList()
        val rawArray: JsonArray? = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                val obj = root.asJsonObject
                (obj.get("data") as? JsonArray)
                    ?: (obj.get("models") as? JsonArray)
                    ?: (obj.get("result") as? JsonArray)
            }
            else -> null
        }
        val array: JsonArray = rawArray ?: return emptyList()

        val result = LinkedHashMap<String, AiModelInfo>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val rawId = obj.stringOrNull("id")
                ?: obj.stringOrNull("model")
                ?: obj.stringOrNull("name")
                ?: continue
            val id = rawId.trim()
            if (id.isEmpty() || id.length > 200) continue
            if (id in result) continue
            val topProvider = obj.get("top_provider") as? JsonObject
            val architecture = obj.get("architecture") as? JsonObject
            val context = obj.longOrNull("context_length")
                ?: obj.longOrNull("context_window")
                ?: obj.longOrNull("context_window_tokens")
                ?: obj.longOrNull("max_context_length")
                ?: obj.longOrNull("max_input_tokens")
                ?: topProvider?.longOrNull("context_length")
            val maxOutput = obj.longOrNull("max_output_tokens")
                ?: obj.longOrNull("max_completion_tokens")
                ?: obj.longOrNull("output_token_limit")
                ?: topProvider?.longOrNull("max_completion_tokens")
            val supportsImage = parseImageSupport(obj, architecture)
            val reasoning = obj.get("reasoning") as? JsonObject
            val supportedEfforts = (reasoning?.get("supported_efforts") as? JsonArray)
                ?.mapNotNull { element ->
                    if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString.lowercase() else null
                }
                ?.filter { it.isNotBlank() }
            val mandatory = reasoning?.get("mandatory")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
            val supportsMaxTokens = reasoning?.get("supports_max_tokens")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
            result[id] = AiModelInfo(
                id = id,
                name = obj.stringOrNull("name") ?: obj.stringOrNull("display_name") ?: "",
                contextTokens = context?.takeIf { it > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                maxOutputTokens = maxOutput?.takeIf { it > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                supportsImage = supportsImage,
                supportedEfforts = supportedEfforts,
                reasoningMandatory = mandatory,
                supportsReasoningMaxTokens = supportsMaxTokens,
            )
        }
        return result.values.toList()
    }

    private fun parseImageSupport(obj: JsonObject, architecture: JsonObject?): Boolean? {
        val first: JsonArray? = architecture?.get("input_modalities") as? JsonArray
        val second: JsonArray? = obj.get("input_modalities") as? JsonArray
        val third: JsonArray? = architecture?.get("modalities") as? JsonArray
        var sawList = false
        for (list in arrayOf(first, second, third)) {
            if (list == null) continue
            for (element in list) {
                if (!element.isJsonPrimitive) continue
                sawList = true
                val text = element.asString
                if (text.equals("image", ignoreCase = true)) return true
            }
        }
        if (sawList) return false
        val modality = architecture?.stringOrNull("modality") ?: obj.stringOrNull("modality")
        if (!modality.isNullOrBlank()) {
            if (modality.contains("image", ignoreCase = true)) return true
            if (modality.contains("->")) return false
        }
        val modelType = obj.stringOrNull("model_type") ?: obj.stringOrNull("type")
        if (!modelType.isNullOrBlank() && modelType.lowercase().let { it == "vlm" || it == "vision" }) return true
        val capabilities = obj.get("capabilities") as? JsonObject
        val visionFlag = capabilities?.get("vision") as? JsonElement
        if (visionFlag != null && visionFlag.isJsonPrimitive && visionFlag.asJsonPrimitive.isBoolean) {
            return visionFlag.asBoolean
        }
        return null
    }

    /** Best-known answer: provider metadata first, then the model name. */
    fun supportsImages(model: String, info: AiModelInfo? = null): Boolean? {
        info?.supportsImage?.let { return it }
        val name = normalize(model)
        if (name.isEmpty()) return null
        val visionHints = listOf(
            "vision", "-vl", "/vl", "pixtral", "llava", "gemma-3", "gemma-4", "llama-4",
            "gpt-4o", "gpt-4.1", "gpt-4-turbo", "gpt-5", "chatgpt-4o", "o3", "o4-mini",
            "claude", "gemini", "grok-4", "grok-2-vision", "qwen4", "qwen3-vl", "qwen2.5-vl",
            "mistral-5", "mistral-large-3", "mistral-medium-3", "mistral-small-3",
        )
        if (visionHints.any { name.contains(it) }) return true
        val textOnlyHints = listOf(
            "deepseek-chat", "deepseek-reasoner", "deepseek-v3", "deepseek-r1",
            "llama-3.1", "llama-3.3", "llama3", "gemma-2", "mixtral",
        )
        if (textOnlyHints.any { name.contains(it) }) return false
        return null
    }

    fun estimateContextTokens(model: String): Int {
        val name = normalize(model)
        return when {
            name.startsWith("gpt-4o") || name.startsWith("chatgpt-4o") -> 128_000
            name.startsWith("gpt-4.1") || name.startsWith("chatgpt-4.1") -> 1_047_576
            name.startsWith("gpt-5") || name.startsWith("gpt-6") || name.startsWith("chatgpt-5") -> 400_000
            name.startsWith("o1") || name.startsWith("o3") || name.startsWith("o4") -> 200_000
            name.startsWith("gpt-4-turbo") || name.startsWith("gpt-4-0125") ||
                name.startsWith("gpt-4-1106") || name.startsWith("gpt-4-vision") -> 128_000
            name.startsWith("gpt-4") || name.startsWith("gpt-3.5") -> 16_384
            name.startsWith("claude") -> 200_000
            name.startsWith("gemini") -> 1_000_000
            name.startsWith("grok") -> 256_000
            name.startsWith("deepseek") -> 128_000
            name.startsWith("mistral") || name.startsWith("pixtral") ||
                name.startsWith("codestral") || name.startsWith("devstral") -> 128_000
            name.startsWith("qwen") || name.startsWith("kimi") || name.startsWith("moonshot") -> 128_000
            name.startsWith("llama") || name.startsWith("gpt-oss") || name.startsWith("gemma") -> 128_000
            else -> 128_000
        }
    }

    fun estimateMaxOutputTokens(model: String): Int {
        val name = normalize(model)
        return when {
            name.startsWith("gpt-4o") || name.startsWith("chatgpt-4o") -> 16_384
            name.startsWith("gpt-4.1") || name.startsWith("chatgpt-4.1") -> 32_768
            name.startsWith("gpt-5") || name.startsWith("gpt-6") || name.startsWith("chatgpt-5") -> 128_000
            name.startsWith("o1") || name.startsWith("o3") || name.startsWith("o4") -> 100_000
            name.startsWith("gpt-4") || name.startsWith("gpt-3.5") -> 4_096
            name.startsWith("claude-3") -> 8_192
            name.startsWith("claude") -> 64_000
            name.startsWith("gemini-1.5") || name.startsWith("gemini-2.0") -> 8_192
            name.startsWith("gemini") -> 65_536
            name.startsWith("grok") -> 32_768
            name.startsWith("gpt-oss") -> 32_768
            name.startsWith("deepseek") -> 8_192
            else -> 16_384
        }
    }

    /**
     * Largest safe input size for a whole-text fix request, in characters.
     *
     * A fix request asks the model to return the full text, so input plus output
     * must fit the context window, and the output must fit the reply limit.
     * A model with a 1M-token context sends a normal whole document in one call.
     */
    fun maxFixChunkChars(
        model: String,
        contextTokens: Int? = null,
        maxOutputTokens: Int? = null,
    ): Int {
        val context = (contextTokens ?: estimateContextTokens(model)).coerceAtLeast(4_000)
        val output = (maxOutputTokens ?: estimateMaxOutputTokens(model)).coerceAtLeast(1_000)
        val inputTokensByContext = ((context - PROMPT_RESERVE_TOKENS) / 2.05).toInt().coerceAtLeast(500)
        val inputTokensByOutput = ((output - 250) / 1.05).toInt().coerceAtLeast(600)
        val inputTokens = minOf(inputTokensByContext, inputTokensByOutput)
        val chars = (inputTokens * CHARS_PER_TOKEN).toInt()
        return chars.coerceIn(MIN_CHUNK_CHARS, MAX_CHUNK_CHARS)
    }

    private val EFFORT_RANK = mapOf(
        "none" to 0,
        "minimal" to 1,
        "low" to 2,
        "medium" to 3,
        "high" to 4,
        "xhigh" to 5,
        "max" to 5,
    )

    /**
     * Picks the closest effort word a model accepts for the chosen level.
     * Returns null when the level is the model default (send no field).
     *
     * Models that always think (for example GLM 5.3) get their lowest
     * supported level for Off, Low, and Medium.
     */
    fun resolveReasoningEffort(
        level: AiReasoningLevel,
        info: AiModelInfo? = null,
        model: String = "",
    ): String? {
        if (level == AiReasoningLevel.DEFAULT) return null
        val name = normalize(model)
        if (name.startsWith("glm-5.3") || name.startsWith("glm-5.4")) {
            return if (level == AiReasoningLevel.HIGH) "high" else "low"
        }
        val supported = info?.supportedEfforts
            ?.map { it.lowercase() }
            ?.filter { it in EFFORT_RANK }
            ?.distinct()
            .orEmpty()
        if (supported.isNotEmpty()) {
            if (level == AiReasoningLevel.OFF) {
                if ("none" in supported && info?.reasoningMandatory != true) return "none"
                return supported.filter { it != "none" }.minByOrNull { EFFORT_RANK.getValue(it) } ?: "none"
            }
            val target = EFFORT_RANK[level.effort] ?: 3
            val positive = supported.filter { it != "none" }
            if (positive.isEmpty()) return "none"
            return positive.minWith(
                compareBy({ kotlin.math.abs(EFFORT_RANK.getValue(it) - target) }, { EFFORT_RANK.getValue(it) }),
            )
        }
        return level.effort
    }

    /** Token budget for providers that cap thinking with reasoning.max_tokens. */
    fun reasoningBudgetFor(level: AiReasoningLevel): Int? = when (level) {
        AiReasoningLevel.DEFAULT -> null
        AiReasoningLevel.OFF -> 128
        AiReasoningLevel.LOW -> 512
        AiReasoningLevel.MEDIUM -> 2_048
        AiReasoningLevel.HIGH -> 8_192
    }

    /** True when a model accepts a reasoning budget but no effort words. */
    fun usesReasoningBudget(info: AiModelInfo?): Boolean {
        if (info == null) return false
        return info.supportsReasoningMaxTokens == true && info.supportedEfforts.isNullOrEmpty()
    }

    /** True when a model always thinks and accepts no reasoning level or budget. */
    fun reasoningFixed(info: AiModelInfo?): Boolean {
        if (info == null) return false
        return info.reasoningMandatory == true &&
            info.supportedEfforts.isNullOrEmpty() &&
            info.supportsReasoningMaxTokens != true
    }

    /** True when a 400 reply means the model does not accept reasoning_effort. */
    fun looksLikeReasoningFieldError(body: String): Boolean {
        val lower = body.lowercase()
        if (lower.contains("reasoning_effort")) return true
        return lower.contains("reasoning") && (
            lower.contains("unsupported") || lower.contains("unknown") ||
                lower.contains("invalid") || lower.contains("not supported") ||
                lower.contains("unrecognized")
            )
    }

    /** True when a 400/413 body says the input is longer than the context window. */
    fun looksLikeContextTooLong(body: String): Boolean {
        val lower = body.lowercase()
        val hints = listOf(
            "context_length_exceeded",
            "context length",
            "maximum context",
            "context window",
            "too many tokens",
            "tokens exceed",
            "token limit",
            "exceeds the maximum",
            "exceeds maximum",
            "input is too long",
            "prompt is too long",
            "request too large",
            "reduce the length",
            "maximum number of tokens",
        )
        return hints.any { lower.contains(it) }
    }

    /** True when a 400/422 reply says the chosen model cannot read images. */
    fun looksLikeImageRejected(body: String): Boolean {
        val lower = body.lowercase()
        val mentionsImage = lower.contains("image") || lower.contains("vision") ||
            lower.contains("multimodal") || lower.contains("image_url")
        if (!mentionsImage) return false
        val hints = listOf(
            "not support", "unsupported", "does not support", "not allowed",
            "cannot", "can't", "invalid", "unknown", "not permitted", "only accepts text",
        )
        return hints.any { lower.contains(it) }
    }

    /** Short human label for a token count, for example 128K or 1M. */
    fun formatTokens(count: Int?): String? {
        if (count == null || count <= 0) return null
        return when {
            count >= 1_000_000 -> {
                val millions = count / 1_000_000.0
                if (millions >= 10) "${millions.toInt()}M" else trimZero(millions) + "M"
            }
            count >= 1_000 -> {
                val thousands = count / 1_000.0
                if (thousands >= 10) "${thousands.toInt()}K" else trimZero(thousands) + "K"
            }
            else -> count.toString()
        }
    }

    private fun trimZero(value: Double): String {
        val rounded = kotlin.math.round(value * 10.0) / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }

    private fun normalize(model: String): String = model.trim().lowercase()
        .removePrefix("models/")
        .substringAfterLast('/')

    private fun JsonObject.stringOrNull(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return element.asString
    }

    private fun JsonObject.longOrNull(name: String): Long? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (!primitive.isNumber && !primitive.isString) return null
        return runCatching { primitive.asLong }.getOrNull()
    }
}
