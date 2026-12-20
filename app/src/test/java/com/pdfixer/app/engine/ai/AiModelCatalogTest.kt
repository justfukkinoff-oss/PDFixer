package com.pdfixer.app.engine.ai

import com.pdfixer.app.domain.model.AiModelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiModelCatalogTest {

    @Test
    fun chatUrlCompletesBaseEndpointsAndKeepsFullOnes() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            AiModelCatalog.chatUrlFor("https://api.openai.com/v1/chat/completions"),
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            AiModelCatalog.chatUrlFor("https://api.openai.com/v1/"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            AiModelCatalog.chatUrlFor("https://generativelanguage.googleapis.com/v1beta/openai/"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/chat/completions",
            AiModelCatalog.chatUrlFor("https://api.anthropic.com/v1"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiModelCatalog.chatUrlFor("https://api.deepseek.com"),
        )
    }

    @Test
    fun modelsUrlIsDerivedFromChatEndpoint() {
        assertEquals(
            "https://api.openai.com/v1/models",
            AiModelCatalog.modelsUrlFor("https://api.openai.com/v1/chat/completions"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/models",
            AiModelCatalog.modelsUrlFor("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/models",
            AiModelCatalog.modelsUrlFor("https://api.anthropic.com/v1"),
        )
        assertEquals(
            "https://api.groq.com/openai/v1/models",
            AiModelCatalog.modelsUrlFor("https://api.groq.com/openai/v1/chat/completions"),
        )
    }

    @Test
    fun parsesOpenRouterStyleModelListWithLimitsAndVision() {
        val body = """
            {"data":[
              {"id":"openai/gpt-4o-mini","name":"GPT-4o mini","context_length":128000,
               "architecture":{"input_modalities":["text","image"]},
               "top_provider":{"max_completion_tokens":16384}},
              {"id":"deepseek/deepseek-chat","name":"DeepSeek Chat","context_length":131072,
               "architecture":{"input_modalities":["text"]},
               "top_provider":{"max_completion_tokens":8192}}
            ]}
        """.trimIndent()
        val models = AiModelCatalog.parseModelList(body)
        assertEquals(2, models.size)
        val gpt = models[0]
        assertEquals("openai/gpt-4o-mini", gpt.id)
        assertEquals("GPT-4o mini", gpt.name)
        assertEquals(128000, gpt.contextTokens)
        assertEquals(16384, gpt.maxOutputTokens)
        assertEquals(true, gpt.supportsImage)
        val deepseek = models[1]
        assertEquals(false, deepseek.supportsImage)
    }

    @Test
    fun parsesPlainArrayAndGroqShapeAndSkipsJunk() {
        val together = """
            [{"id":"meta-llama/Llama-3.3-70B-Instruct-Turbo","display_name":"Llama 3.3","context_length":131072},
             {"object":"model"}, {"id":""}, "junk"]
        """.trimIndent()
        val models = AiModelCatalog.parseModelList(together)
        assertEquals(1, models.size)
        assertEquals("Llama 3.3", models.single().name)
        assertNull(models.single().supportsImage)

        val groq = """{"data":[{"id":"llama-3.3-70b-versatile","context_window":131072,"active":true}]}"""
        val groqModels = AiModelCatalog.parseModelList(groq)
        assertEquals(131072, groqModels.single().contextTokens)

        val gemini = """{"models":[{"name":"models/gemini-2.5-flash","display_name":"Gemini 2.5 Flash"}]}"""
        val geminiModels = AiModelCatalog.parseModelList(gemini)
        assertEquals("models/gemini-2.5-flash", geminiModels.single().id)

        assertTrue(AiModelCatalog.parseModelList("not json").isEmpty())
        assertTrue(AiModelCatalog.parseModelList("""{"data":[]}""").isEmpty())
    }

    @Test
    fun chunkSizeFollowsModelLimitsInsteadOfTinyFixedChunks() {
        // Old code used 5,000 characters for every model. A 50,000 character
        // document took 10 requests even on a 1M token model.
        val gemini = AiModelCatalog.maxFixChunkChars("gemini-2.5-flash")
        val gpt4o = AiModelCatalog.maxFixChunkChars("gpt-4o-mini")
        val unknown = AiModelCatalog.maxFixChunkChars("my-private-model")
        assertTrue("Gemini chunk was $gemini", gemini >= 150_000)
        assertTrue("GPT-4o chunk was $gpt4o", gpt4o >= 40_000)
        assertTrue("Unknown chunk was $unknown", unknown >= 20_000)

        // Provider metadata overrides the name estimate.
        val limited = AiModelCatalog.maxFixChunkChars("gemini-2.5-flash", contextTokens = 8_192, maxOutputTokens = 2_048)
        assertTrue("Limited chunk was $limited", limited < 10_000)
    }

    @Test
    fun visionSupportUsesMetadataThenModelName() {
        assertTrue(AiModelCatalog.supportsImages("gpt-4o-mini") == true)
        assertTrue(AiModelCatalog.supportsImages("claude-sonnet-4-5") == true)
        assertTrue(AiModelCatalog.supportsImages("gemini-2.5-flash") == true)
        assertFalse(AiModelCatalog.supportsImages("deepseek-chat") == true)
        assertNull(AiModelCatalog.supportsImages("my-private-model"))
        assertEquals(
            true,
            AiModelCatalog.supportsImages("unknown-name", AiModelInfo("unknown-name", supportsImage = true)),
        )
        assertEquals(
            false,
            AiModelCatalog.supportsImages("gemini-3-pro", AiModelInfo("gemini-3-pro", supportsImage = false)),
        )
    }

    @Test
    fun detectsContextAndReasoningErrors() {
        assertTrue(
            AiModelCatalog.looksLikeContextTooLong(
                """{"error":{"message":"This model's maximum context length is 8192 tokens."}}""",
            ),
        )
        assertTrue(
            AiModelCatalog.looksLikeContextTooLong(
                """{"error":{"message":"Input is too long for requested model."}}""",
            ),
        )
        assertFalse(AiModelCatalog.looksLikeContextTooLong("""{"error":{"message":"Invalid API key"}}"""))
        assertTrue(
            AiModelCatalog.looksLikeReasoningFieldError(
                """{"error":{"message":"Unknown name \"reasoning_effort\": Cannot find field."}}""",
            ),
        )
        assertFalse(AiModelCatalog.looksLikeReasoningFieldError("""{"error":{"message":"Invalid model"}}"""))
        assertTrue(
            AiModelCatalog.looksLikeImageRejected(
                """{"error":{"message":"This model does not support image input."}}""",
            ),
        )
        assertFalse(AiModelCatalog.looksLikeImageRejected("""{"error":{"message":"Invalid API key"}}"""))
    }

    @Test
    fun formatsTokenLabels() {
        assertEquals("1M", AiModelCatalog.formatTokens(1_048_576))
        assertEquals("128K", AiModelCatalog.formatTokens(128_000))
        assertEquals("16K", AiModelCatalog.formatTokens(16_384))
        assertEquals("8.2K", AiModelCatalog.formatTokens(8_192))
        assertNull(AiModelCatalog.formatTokens(null))
    }
}
