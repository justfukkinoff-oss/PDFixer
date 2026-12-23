package com.pdfixer.app.engine.ai

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiReasoningLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningLevelTest {

    private val service = OpenAiCompatibleAiService()

    private fun payload(model: String): JsonObject =
        service.buildChatPayload(model, "system", "hello", emptyList())

    @Test
    fun openRouterUsesEffortLevelsFromModelMetadata() {
        val glm = AiModelInfo(
            id = "z-ai/glm-5.3",
            supportedEfforts = listOf("max", "high", "low"),
            reasoningMandatory = true,
        )
        val high = payload("z-ai/glm-5.3").also {
            service.applyProviderOptions(it, "openrouter.ai", "z-ai/glm-5.3", AiReasoningLevel.HIGH, glm)
        }
        assertEquals("high", high.getAsJsonObject("reasoning").get("effort").asString)
        assertFalse(high.has("reasoning_effort"))

        val off = payload("z-ai/glm-5.3").also {
            service.applyProviderOptions(it, "openrouter.ai", "z-ai/glm-5.3", AiReasoningLevel.OFF, glm)
        }
        assertEquals("low", off.getAsJsonObject("reasoning").get("effort").asString)

        val medium = payload("z-ai/glm-5.3").also {
            service.applyProviderOptions(it, "openrouter.ai", "z-ai/glm-5.3", AiReasoningLevel.MEDIUM, glm)
        }
        assertEquals("low", medium.getAsJsonObject("reasoning").get("effort").asString)

        val default = payload("z-ai/glm-5.3").also {
            service.applyProviderOptions(it, "openrouter.ai", "z-ai/glm-5.3", AiReasoningLevel.DEFAULT, glm)
        }
        assertFalse(default.has("reasoning"))
    }

    @Test
    fun openRouterUsesTokenBudgetForBudgetOnlyModels() {
        val nemotron = AiModelInfo(
            id = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
            reasoningMandatory = false,
            supportsReasoningMaxTokens = true,
        )
        val low = payload("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free").also {
            service.applyProviderOptions(
                it,
                "openrouter.ai",
                "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                AiReasoningLevel.LOW,
                nemotron,
            )
        }
        val reasoning = low.getAsJsonObject("reasoning")
        assertEquals(512, reasoning.get("max_tokens").asInt)
        assertFalse(reasoning.has("effort"))

        val high = payload("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free").also {
            service.applyProviderOptions(
                it,
                "openrouter.ai",
                "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                AiReasoningLevel.HIGH,
                nemotron,
            )
        }
        assertEquals(8192, high.getAsJsonObject("reasoning").get("max_tokens").asInt)

        val off = payload("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free").also {
            service.applyProviderOptions(
                it,
                "openrouter.ai",
                "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                AiReasoningLevel.OFF,
                nemotron,
            )
        }
        assertFalse(off.getAsJsonObject("reasoning").get("enabled").asBoolean)
    }

    @Test
    fun fixedReasoningModelLeavesPayloadAlone() {
        val flint = AiModelInfo(
            id = "recursive/flint-v1.1:free",
            reasoningMandatory = true,
        )
        assertTrue(AiModelCatalog.reasoningFixed(flint))
        val payload = payload("recursive/flint-v1.1:free").also {
            service.applyProviderOptions(it, "openrouter.ai", "recursive/flint-v1.1:free", AiReasoningLevel.LOW, flint)
        }
        assertFalse(payload.has("reasoning"))
        assertFalse(payload.has("reasoning_effort"))
    }

    @Test
    fun openRouterWithoutMetadataSendsEffortWord() {
        val payload = payload("some/model").also {
            service.applyProviderOptions(it, "openrouter.ai", "some/model", AiReasoningLevel.MEDIUM, null)
        }
        assertEquals("medium", payload.getAsJsonObject("reasoning").get("effort").asString)
    }

    @Test
    fun otherProvidersUseTopLevelReasoningEffort() {
        val together = payload("zai-org/GLM-5.3").also {
            service.applyProviderOptions(it, "api.together.xyz", "zai-org/GLM-5.3", AiReasoningLevel.LOW, null)
        }
        assertEquals("low", together.get("reasoning_effort").asString)
        assertFalse(together.has("reasoning"))

        val high = payload("zai-org/GLM-5.3").also {
            service.applyProviderOptions(it, "api.together.xyz", "zai-org/GLM-5.3", AiReasoningLevel.HIGH, null)
        }
        assertEquals("high", high.get("reasoning_effort").asString)

        val default = payload("meta-llama/Llama-3.3-70B-Instruct-Turbo").also {
            service.applyProviderOptions(it, "api.together.xyz", "meta-llama/Llama-3.3-70B-Instruct-Turbo")
        }
        assertFalse(default.has("reasoning_effort"))
    }

    @Test
    fun openAiAndGeminiKeepTheirOwnEffortRules() {
        val gpt5Default = payload("gpt-5").also {
            service.applyProviderOptions(it, "api.openai.com", "gpt-5")
        }
        assertEquals("low", gpt5Default.get("reasoning_effort").asString)

        val gpt5Off = payload("gpt-5").also {
            service.applyProviderOptions(it, "api.openai.com", "gpt-5", AiReasoningLevel.OFF, null)
        }
        assertEquals("minimal", gpt5Off.get("reasoning_effort").asString)

        val o3Off = payload("o3").also {
            service.applyProviderOptions(it, "api.openai.com", "o3", AiReasoningLevel.OFF, null)
        }
        assertEquals("low", o3Off.get("reasoning_effort").asString)

        val flashOff = payload("gemini-2.5-flash").also {
            service.applyProviderOptions(
                it,
                "generativelanguage.googleapis.com",
                "gemini-2.5-flash",
                AiReasoningLevel.OFF,
                null,
            )
        }
        assertEquals("none", flashOff.get("reasoning_effort").asString)

        val gemini3Off = payload("gemini-3-pro").also {
            service.applyProviderOptions(
                it,
                "generativelanguage.googleapis.com",
                "gemini-3-pro",
                AiReasoningLevel.OFF,
                null,
            )
        }
        assertEquals("low", gemini3Off.get("reasoning_effort").asString)
    }

    @Test
    fun anthropicGetsMaxTokensOnly() {
        val payload = payload("claude-sonnet-4-5").also {
            service.applyProviderOptions(it, "api.anthropic.com", "claude-sonnet-4-5", AiReasoningLevel.LOW, null)
        }
        assertEquals(64_000, payload.get("max_tokens").asInt)
        assertFalse(payload.has("reasoning_effort"))
        assertFalse(payload.has("reasoning"))
    }

    @Test
    fun modelListParsesReasoningMetadata() {
        val body = """
            {"data":[
              {"id":"z-ai/glm-5.3","name":"GLM 5.3","context_length":1048576,
               "top_provider":{"max_completion_tokens":131072},
               "reasoning":{"mandatory":true,"default_enabled":true,"supported_efforts":["max","high","low"],"default_effort":"max"}},
              {"id":"nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
               "reasoning":{"mandatory":false,"default_enabled":true,"supports_max_tokens":true}},
              {"id":"recursive/flint-v1.1:free","reasoning":{"mandatory":true}},
              {"id":"plain/model","reasoning":null}
            ]}
        """.trimIndent()
        val models = AiModelCatalog.parseModelList(body)
        assertEquals(4, models.size)
        val glm = models[0]
        assertEquals(listOf("max", "high", "low"), glm.supportedEfforts)
        assertEquals(true, glm.reasoningMandatory)
        assertNull(glm.supportsReasoningMaxTokens)

        val nemotron = models[1]
        assertTrue(AiModelCatalog.usesReasoningBudget(nemotron))
        assertEquals(false, nemotron.reasoningMandatory)
        assertNull(nemotron.supportedEfforts)

        val flint = models[2]
        assertEquals(true, flint.reasoningMandatory)
        assertTrue(AiModelCatalog.reasoningFixed(flint))

        val plain = models[3]
        assertNull(plain.reasoningMandatory)
        assertFalse(AiModelCatalog.usesReasoningBudget(plain))
        assertFalse(AiModelCatalog.reasoningFixed(plain))
    }

    @Test
    fun effortResolverPicksClosestSupportedLevel() {
        val nemotronEfforts = AiModelInfo(
            id = "n",
            supportedEfforts = listOf("high", "medium", "none"),
            reasoningMandatory = false,
        )
        assertEquals("medium", AiModelCatalog.resolveReasoningEffort(AiReasoningLevel.LOW, nemotronEfforts))
        assertEquals("none", AiModelCatalog.resolveReasoningEffort(AiReasoningLevel.OFF, nemotronEfforts))
        assertEquals("high", AiModelCatalog.resolveReasoningEffort(AiReasoningLevel.HIGH, nemotronEfforts))
        assertNull(AiModelCatalog.resolveReasoningEffort(AiReasoningLevel.DEFAULT, nemotronEfforts))
    }
}
