package com.pdfixer.app.localai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Callback the native code uses to stream UTF-8 bytes and to check for Stop. */
internal interface LocalTokenSink {
    fun onToken(bytes: ByteArray)
    fun isCancelled(): Boolean
}

class LocalLlamaException(val code: Int, message: String) : Exception(message)

/**
 * On-device GGUF text generation through the llama.cpp native library.
 * The native side keeps one model and context in memory between calls, so a
 * multi-part fix does not reload the file for every part.
 */
object LocalLlama {
    init {
        System.loadLibrary("pdfixer_llama")
    }

    data class Generation(
        val text: String,
        /** "stop" for an end token, "length" when the output limit was reached. */
        val finishReason: String,
    )

    @JvmStatic
    private external fun nativeGenerate(
        modelPath: String,
        systemPrompt: String,
        userPrompt: String,
        nCtx: Int,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        threads: Int,
        sink: LocalTokenSink,
    ): Int

    @JvmStatic
    private external fun nativeLastError(): String

    @JvmStatic
    private external fun nativeFree()

    suspend fun generate(
        modelPath: String,
        systemPrompt: String,
        userPrompt: String,
        nCtx: Int,
        maxTokens: Int,
        temperature: Float = 0.2f,
        topP: Float = 0.9f,
        topK: Int = 40,
        threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
        onText: (String) -> Unit = {},
    ): Generation = withContext(Dispatchers.Default) {
        val scope = this
        val builder = StringBuilder()
        val sink = object : LocalTokenSink {
            override fun onToken(bytes: ByteArray) {
                if (bytes.isEmpty()) return
                val piece = String(bytes, Charsets.UTF_8)
                builder.append(piece)
                onText(piece)
            }

            override fun isCancelled(): Boolean = !scope.isActive
        }
        val status = nativeGenerate(
            modelPath = modelPath,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            nCtx = nCtx,
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP,
            topK = topK,
            threads = threads,
            sink = sink,
        )
        when {
            status < 0 -> {
                val detail = runCatching { nativeLastError() }.getOrNull().orEmpty()
                throw LocalLlamaException(status, detail.ifBlank { "The local model failed to run." })
            }
            status == 2 -> throw CancellationException("The local model stopped.")
            else -> Generation(builder.toString(), if (status == 1) "length" else "stop")
        }
    }

    /** Frees the loaded model and context from memory. */
    fun free() {
        runCatching { nativeFree() }
    }
}
