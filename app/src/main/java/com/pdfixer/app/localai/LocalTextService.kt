package com.pdfixer.app.localai

import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.engine.ai.AiContextTooLongException
import com.pdfixer.app.engine.ai.AiException
import com.pdfixer.app.engine.ai.AiStreamUpdate
import com.pdfixer.app.engine.ai.AiTruncatedException
import com.pdfixer.app.engine.ai.OpenAiCompatibleAiService

/**
 * Runs text fixes on a downloaded local GGUF model. It uses the same system
 * prompt and user message shape as the provider text fix, so the same reply
 * checks in the editor apply.
 */
class LocalTextService {

    suspend fun fixText(
        text: String,
        instruction: String,
        settings: AiSettings,
        onStream: (AiStreamUpdate) -> Unit = {},
    ): String {
        val modelFile = LocalModelHub.modelPath(settings.localModel)
            ?: throw AiException("The selected local model is not on this phone. Download or pick it again in AI settings.")
        val userText = buildString {
            append("What to fix: ").append(instruction.trim()).append("\n\n")
            append("Text to fix:\n\n")
            append(text)
        }
        val builder = StringBuilder()
        val generation = try {
            LocalLlama.generate(
                modelPath = modelFile.absolutePath,
                systemPrompt = OpenAiCompatibleAiService.FIX_TEXT_SYSTEM_PROMPT,
                userPrompt = userText,
                nCtx = CONTEXT_TOKENS,
                maxTokens = MAX_OUTPUT_TOKENS,
                temperature = 0.2f,
                topP = 0.9f,
                topK = 40,
                onText = { piece ->
                    builder.append(piece)
                    onStream(AiStreamUpdate(content = builder.toString(), thinking = ""))
                },
            )
        } catch (e: LocalLlamaException) {
            when (e.code) {
                -2 -> throw AiContextTooLongException(e.message ?: "The text is longer than the local model's context window.")
                else -> throw AiException(e.message ?: "The local model failed to run.")
            }
        }
        val reply = generation.text
        if (generation.finishReason == "length") {
            if (reply.isNotBlank()) {
                throw AiTruncatedException("The local model stopped at its output limit before it finished.")
            }
            throw AiException("The local model used its whole reply limit before writing an answer. Pick a smaller model, or use a cloud model with a higher output limit.")
        }
        if (reply.isBlank()) throw AiException("The local model returned an empty answer. Try again.")
        return reply.trim()
    }

    companion object {
        /** Context size passed to llama.cpp. KV cache memory grows with this number. */
        const val CONTEXT_TOKENS = 4096

        /** Longest answer a local fix may write, in tokens. */
        const val MAX_OUTPUT_TOKENS = 2048
    }
}
