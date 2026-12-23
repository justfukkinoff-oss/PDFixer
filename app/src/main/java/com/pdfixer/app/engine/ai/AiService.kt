package com.pdfixer.app.engine.ai

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiReasoningLevel
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.RuleRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.TlsVersion
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Optional bring-your-own-key AI helper.
 *
 * The request goes straight from the phone to the OpenAI-compatible endpoint
 * chosen by the user. There is no PDFixer server. The API key is read from
 * Android Keystore-backed storage just before the call and is never logged.
 *
 * Chat requests use server-sent event streaming, so the reply starts arriving
 * as soon as the model writes it. A slow model no longer looks frozen, and a
 * long reply does not hit a read timeout. If a provider ignores streaming and
 * replies with plain JSON, that reply is accepted too.
 */
/** Accumulated streaming answer and thinking text from one AI reply. */
data class AiStreamUpdate(
    val content: String = "",
    val thinking: String = "",
)

interface AiService {
    /** Loads the model list from the provider's /models endpoint. */
    suspend fun listModels(endpoint: String, apiKey: String): List<AiModelInfo>

    suspend fun interpretRule(
        instruction: String,
        sampleText: String,
        settings: AiSettings,
        apiKey: String,
        onProgress: (Int) -> Unit = {},
        modelInfo: AiModelInfo? = null,
    ): List<RuleRecipe>

    /**
     * Cleans one page. When [pageImageJpeg] is given, the page image and the
     * OCR text are both sent so a vision model can correct misread words.
     * [instruction] is an optional focus instruction (for example a preset).
     */
    suspend fun cleanPage(
        pageText: String,
        pageImageJpeg: ByteArray?,
        settings: AiSettings,
        apiKey: String,
        instruction: String? = null,
        onProgress: (Int) -> Unit = {},
        modelInfo: AiModelInfo? = null,
    ): List<String>

    /**
     * Fixes a block of text using the user's instruction. Throws
     * [AiTruncatedException] when the reply stops at the output limit and
     * [AiContextTooLongException] when the input is longer than the model's
     * context window, so the caller can split the block and retry.
     */
    suspend fun fixText(
        text: String,
        instruction: String,
        settings: AiSettings,
        apiKey: String,
        onProgress: (Int) -> Unit = {},
        onStream: (AiStreamUpdate) -> Unit = {},
        modelInfo: AiModelInfo? = null,
    ): String

    /** Sends one page image, with its prompt and OCR text first, to a vision-capable model. */
    suspend fun describeImage(
        pageImageJpeg: ByteArray,
        instruction: String,
        pageText: String,
        settings: AiSettings,
        apiKey: String,
        onProgress: (Int) -> Unit = {},
        onStream: (AiStreamUpdate) -> Unit = {},
        modelInfo: AiModelInfo? = null,
    ): String

    /** Sends a tiny request to check the endpoint, model and key. */
    suspend fun testConnection(settings: AiSettings, apiKey: String, modelInfo: AiModelInfo? = null): String
}

class OpenAiCompatibleAiService(
    private val client: OkHttpClient = defaultClient(),
    private val fallbackClient: OkHttpClient = retryClient(),
) : AiService {

    override suspend fun listModels(endpoint: String, apiKey: String): List<AiModelInfo> {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("Enter your API key first so PDFixer can load the model list.")
        val modelsUrl = AiModelCatalog.modelsUrlFor(endpoint).toHttpUrlOrNull()
            ?: throw AiException("The AI endpoint is not a valid URL. Check AI settings.")
        if (!modelsUrl.isHttps) {
            throw AiException("Use an https:// endpoint so your key is sent encrypted.")
        }
        val builder = Request.Builder()
            .url(modelsUrl)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
        if (modelsUrl.host.equals("api.anthropic.com", ignoreCase = true)) {
            builder.header("x-api-key", key)
                .header("anthropic-version", "2023-06-01")
        }
        val request = builder.build()
        var fallbackUsed = false
        var attempts = 0
        while (true) {
            attempts += 1
            val httpClient = quickClient(if (fallbackUsed) fallbackClient else client)
            try {
                val reply = executeSimple(httpClient, request)
                if (reply.code !in 200..299) {
                    val failure = HttpFailure(reply.code, reply.body, parseRetryAfter(reply.retryAfter))
                    if (isRetryableHttp(reply.code) && attempts <= MAX_HTTP_RETRIES) {
                        val wait = retryDelayMs(failure, attempts - 1)
                        if (wait != null) {
                            delay(wait)
                            continue
                        }
                    }
                    throw AiException(httpErrorMessage(failure))
                }
                val models = AiModelCatalog.parseModelList(reply.body)
                if (models.isEmpty()) {
                    throw AiException("The provider returned an empty model list. Type the model name in AI settings instead.")
                }
                return models
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: NetworkFailure) {
                if (!e.retryable) throw AiException(e.userMessage)
                if (!fallbackUsed) {
                    fallbackUsed = true
                    continue
                }
                if (attempts <= 2) {
                    delay(400L * attempts)
                    continue
                }
                throw AiException(e.userMessage)
            }
        }
    }

    override suspend fun interpretRule(
        instruction: String,
        sampleText: String,
        settings: AiSettings,
        apiKey: String,
        onProgress: (Int) -> Unit,
        modelInfo: AiModelInfo?,
    ): List<RuleRecipe> {
        val userText = buildString {
            append("Instruction: ").append(instruction.trim()).append("\n\n")
            append("Sample page text (may be truncated):\n")
            append(sampleText.take(MAX_SAMPLE_CHARS))
        }
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = RULE_SYSTEM_PROMPT,
            userText = userText,
            images = emptyList(),
            onProgress = onProgress,
            modelInfo = modelInfo,
        )
        return AiRuleParser.parseRules(reply)
    }

    override suspend fun cleanPage(
        pageText: String,
        pageImageJpeg: ByteArray?,
        settings: AiSettings,
        apiKey: String,
        instruction: String?,
        onProgress: (Int) -> Unit,
        modelInfo: AiModelInfo?,
    ): List<String> {
        val userText = buildString {
            val focus = instruction?.trim().orEmpty()
            if (focus.isNotEmpty()) {
                append("What to focus on: ").append(focus).append("\n\n")
            }
            append("OCR text for this page:\n\n")
            append(pageText.take(MAX_PAGE_CHARS))
        }
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = CLEAN_SYSTEM_PROMPT,
            userText = userText,
            images = listOfNotNull(pageImageJpeg),
            onProgress = onProgress,
            modelInfo = modelInfo,
        )
        return AiRuleParser.parseCleanedLines(reply)
    }

    override suspend fun fixText(
        text: String,
        instruction: String,
        settings: AiSettings,
        apiKey: String,
        onProgress: (Int) -> Unit,
        onStream: (AiStreamUpdate) -> Unit,
        modelInfo: AiModelInfo?,
    ): String {
        val userText = buildString {
            append("What to fix: ").append(instruction.trim()).append("\n\n")
            append("Text to fix:\n\n")
            append(text)
        }
        return chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = FIX_TEXT_SYSTEM_PROMPT,
            userText = userText,
            images = emptyList(),
            onProgress = onProgress,
            onStream = onStream,
            modelInfo = modelInfo,
        )
    }

    override suspend fun describeImage(
        pageImageJpeg: ByteArray,
        instruction: String,
        pageText: String,
        settings: AiSettings,
        apiKey: String,
        onProgress: (Int) -> Unit,
        onStream: (AiStreamUpdate) -> Unit,
        modelInfo: AiModelInfo?,
    ): String {
        val userText = buildString {
            append("Look at the attached page image.\n\n")
            append("What to describe: ")
            append(instruction.trim().ifEmpty { "Describe the page in detail." }.take(MAX_DESCRIBE_INSTRUCTION_CHARS))
            val ocrText = pageText.trim().take(MAX_DESCRIBE_PAGE_TEXT_CHARS)
            if (ocrText.isNotEmpty()) {
                append("\n\nText already read from this page (may contain OCR errors):\n")
                append(ocrText)
            }
        }
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = DESCRIBE_SYSTEM_PROMPT,
            userText = userText,
            images = listOf(pageImageJpeg),
            onProgress = onProgress,
            onStream = onStream,
            modelInfo = modelInfo,
        )
        return AiRuleParser.parseDescription(reply)
    }

    override suspend fun testConnection(settings: AiSettings, apiKey: String, modelInfo: AiModelInfo?): String {
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = "You are a connection test. Reply with exactly: OK",
            userText = "Reply with exactly: OK",
            images = emptyList(),
            quick = true,
            modelInfo = modelInfo,
        )
        return reply.trim().take(120).ifEmpty { "OK" }
    }

    private suspend fun chat(
        settings: AiSettings,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        images: List<ByteArray>,
        quick: Boolean = false,
        modelInfo: AiModelInfo? = null,
        onProgress: (Int) -> Unit = {},
        onStream: (AiStreamUpdate) -> Unit = {},
    ): String {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("No AI key is saved. Add one in AI settings first.")
        val endpoint = settings.endpoint.trim()
        val url = AiModelCatalog.chatUrlFor(endpoint).toHttpUrlOrNull()
            ?: throw AiException("The AI endpoint is not a valid URL. Check AI settings.")
        if (!url.isHttps) {
            throw AiException("Use an https:// endpoint so your key is sent encrypted.")
        }
        val rawModel = settings.model.trim()
        if (rawModel.isEmpty()) throw AiException("Enter or pick a model name in AI settings.")
        // Gemini's model list uses a "models/" prefix. Its OpenAI-compatible chat
        // endpoint expects the bare model name.
        val model = if (url.host.equals("generativelanguage.googleapis.com", ignoreCase = true)) {
            rawModel.removePrefix("models/")
        } else {
            rawModel
        }

        val payload = buildChatPayload(model, systemPrompt, userText, images)
        applyProviderOptions(payload, url.host, model, settings.reasoningLevel, modelInfo)
        var fallbackUsed = false
        var fieldRetries = 0
        var httpRetries = 0
        var networkTries = 0

        while (true) {
            // Text fixes and page images use the same standard JSON request
            // body. Page images are small (1536 px JPEG), so the inline base64
            // string stays small too.
            val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream, application/json")
                .header("User-Agent", USER_AGENT)
                .post(body)
                .build()
            val baseClient = if (fallbackUsed) fallbackClient else client
            val httpClient = if (quick) quickClient(baseClient) else baseClient
            try {
                val result = streamOrRead(httpClient, request, onProgress, onStream)
                return finalizeReply(result)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: OutOfMemoryError) {
                throw AiException("The phone ran low on memory while sending this request. Close other apps and try again.")
            } catch (e: HttpFailure) {
                if (e.code == 400 && fieldRetries < 3) {
                    // Some providers reject optional fields. Drop the field and
                    // retry so a provider quirk never blocks every call.
                    if (payload.has("reasoning") &&
                        AiModelCatalog.looksLikeReasoningFieldError(e.body)
                    ) {
                        val reasoning = payload.get("reasoning") as? JsonObject
                        val effort = reasoning?.get("effort")
                            ?.takeIf { it.isJsonPrimitive }?.asString
                        if (effort == "none" && reasoning != null) {
                            // Models that must think reject Off. Use their lowest
                            // normal level before giving up on the field.
                            reasoning.addProperty("effort", "low")
                            fieldRetries += 1
                            continue
                        }
                        payload.remove("reasoning")
                        fieldRetries += 1
                        continue
                    }
                    if (payload.has("reasoning_effort") &&
                        AiModelCatalog.looksLikeReasoningFieldError(e.body)
                    ) {
                        val current = payload.get("reasoning_effort")
                        val value = if (current != null && current.isJsonPrimitive) current.asString else ""
                        if (value == "none") {
                            payload.addProperty("reasoning_effort", "low")
                            fieldRetries += 1
                            continue
                        }
                        payload.remove("reasoning_effort")
                        fieldRetries += 1
                        continue
                    }
                    if (payload.has("max_tokens") && looksLikeUnsupportedField(e.body, "max_tokens")) {
                        payload.remove("max_tokens")
                        fieldRetries += 1
                        continue
                    }
                    if (payload.has("stream") && looksLikeUnsupportedField(e.body, "stream")) {
                        payload.remove("stream")
                        fieldRetries += 1
                        continue
                    }
                }
                if ((e.code == 400 || e.code == 422) && images.isNotEmpty() &&
                    AiModelCatalog.looksLikeImageRejected(e.body)
                ) {
                    throw AiException(
                        "This model did not accept the page image. Pick a vision model under Photo description model in AI settings, or use the text fixes.",
                    )
                }
                if (e.code == 400 && AiModelCatalog.looksLikeContextTooLong(e.body)) {
                    throw AiContextTooLongException(httpErrorMessage(e))
                }
                if (e.code == 503 && looksLikeRoutingUnavailable(e.body)) {
                    // Retrying cannot help when no provider meets the routing rules.
                    throw AiException(httpErrorMessage(e))
                }
                if (isRetryableHttp(e.code) && httpRetries < MAX_HTTP_RETRIES) {
                    val wait = retryDelayMs(e, httpRetries)
                    if (wait != null) {
                        httpRetries += 1
                        delay(wait)
                        continue
                    }
                }
                throw AiException(httpErrorMessage(e))
            } catch (e: NetworkFailure) {
                if (!e.retryable) throw AiException(e.userMessage)
                networkTries += 1
                if (!fallbackUsed) {
                    fallbackUsed = true
                    continue
                }
                if (networkTries <= 2) {
                    delay(600L * networkTries)
                    continue
                }
                throw AiException(e.userMessage)
            }
        }
    }

    private fun finalizeReply(result: ChatResult): String {
        val text = result.text
        val reason = result.finishReason?.trim()?.lowercase()
        if (reason in TRUNCATED_FINISH_REASONS) {
            if (text.isNotBlank()) {
                throw AiTruncatedException("The AI reply stopped at the model's output limit before it finished.")
            }
            if (result.thinking.isNotBlank()) {
                throw AiException("The AI used its whole reply limit on reasoning before writing an answer. Lower the reasoning level in AI settings, or pick another model.")
            }
            throw AiException("The AI used its whole reply limit before writing an answer. Lower the reasoning level in AI settings, or pick a model with a larger output limit.")
        }
        if (reason in BLOCKED_FINISH_REASONS) {
            throw AiException("The AI provider blocked this reply ($reason).")
        }
        if (text.isBlank()) throw AiException("The AI returned an empty answer. Try again.")
        return text.trim()
    }

    internal fun buildChatPayload(
        model: String,
        systemPrompt: String,
        userText: String,
        images: List<ByteArray>,
    ): JsonObject {
        val userMessage = JsonObject().apply {
            addProperty("role", "user")
            if (images.isEmpty()) {
                addProperty("content", userText)
            } else {
                add(
                    "content",
                    JsonArray().apply {
                        add(
                            JsonObject().apply {
                                addProperty("type", "text")
                                addProperty("text", userText)
                            },
                        )
                        for (jpeg in images) {
                            add(
                                JsonObject().apply {
                                    addProperty("type", "image_url")
                                    add(
                                        "image_url",
                                        JsonObject().apply {
                                            // java.util.Base64 never wraps lines, like
                                            // Android's Base64.NO_WRAP, so JSON strings stay valid.
                                            addProperty(
                                                "url",
                                                "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg),
                                            )
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            }
        }
        return JsonObject().apply {
            addProperty("model", model)
            addProperty("stream", true)
            add(
                "messages",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("role", "system")
                            addProperty("content", systemPrompt)
                        },
                    )
                    add(userMessage)
                },
            )
        }
    }

    /**
     * Adds optional fields that make known providers faster and keep reasoning
     * models from spending their whole reply limit on thinking. Every field
     * added here is removed again and retried if a provider answers HTTP 400.
     */
    internal fun applyProviderOptions(
        payload: JsonObject,
        host: String,
        model: String,
        reasoningLevel: AiReasoningLevel = AiReasoningLevel.DEFAULT,
        modelInfo: AiModelInfo? = null,
    ) {
        val name = model.lowercase().removePrefix("models/")
        val lowerHost = host.lowercase()
        when {
            lowerHost == "openrouter.ai" -> {
                applyOpenRouterReasoning(payload, model, reasoningLevel, modelInfo)
            }
            lowerHost == "generativelanguage.googleapis.com" -> {
                // Gemini maps reasoning_effort to thinking budget. Flash 2.5 can
                // turn thinking off; Pro and 3+ use the lowest thinking level.
                val effort = if (reasoningLevel == AiReasoningLevel.DEFAULT) {
                    when {
                        name.startsWith("gemini-2.5-flash") -> "none"
                        name.startsWith("gemini-2.5-pro") || name.startsWith("gemini-3") || name.startsWith("gemini-4") -> "low"
                        else -> null
                    }
                } else {
                    val chosen = AiModelCatalog.resolveReasoningEffort(reasoningLevel, modelInfo, model)
                    if (chosen == "none" && !name.startsWith("gemini-2.5-flash")) "low" else chosen
                }
                if (effort != null) payload.addProperty("reasoning_effort", effort)
            }
            lowerHost == "api.openai.com" -> {
                val effort = when {
                    reasoningLevel == AiReasoningLevel.DEFAULT -> {
                        if (name.startsWith("gpt-5") || name.startsWith("o1") || name.startsWith("o3") || name.startsWith("o4")) "low" else null
                    }
                    reasoningLevel == AiReasoningLevel.OFF -> {
                        if (name.startsWith("o1") || name.startsWith("o3") || name.startsWith("o4")) "low" else "minimal"
                    }
                    else -> AiModelCatalog.resolveReasoningEffort(reasoningLevel, modelInfo, model)
                }
                if (effort != null) payload.addProperty("reasoning_effort", effort)
            }
            lowerHost == "api.anthropic.com" -> {
                // The Anthropic compatibility layer requires max_tokens. Claude 4
                // and 5 models accept up to 64K output tokens.
                payload.addProperty("max_tokens", minOf(AiModelCatalog.estimateMaxOutputTokens(model), 64_000))
            }
            reasoningLevel != AiReasoningLevel.DEFAULT -> {
                val effort = AiModelCatalog.resolveReasoningEffort(reasoningLevel, modelInfo, model)
                if (effort != null) payload.addProperty("reasoning_effort", effort)
            }
        }
    }

    /**
     * OpenRouter uses one `reasoning` object for every provider behind it.
     * Models with effort levels get `reasoning.effort`. Models that only take
     * a thinking budget (for example Nemotron Omni) get `reasoning.max_tokens`.
     * Models that always think with no control (for example Flint 1.1) are left
     * on their default, so the request cannot fail on an unused field.
     */
    private fun applyOpenRouterReasoning(
        payload: JsonObject,
        model: String,
        level: AiReasoningLevel,
        info: AiModelInfo?,
    ) {
        if (level == AiReasoningLevel.DEFAULT) return
        val reasoning = JsonObject()
        if (AiModelCatalog.usesReasoningBudget(info)) {
            if (level == AiReasoningLevel.OFF) {
                if (info?.reasoningMandatory == true) {
                    reasoning.addProperty("max_tokens", AiModelCatalog.reasoningBudgetFor(AiReasoningLevel.OFF))
                } else {
                    reasoning.addProperty("enabled", false)
                }
            } else {
                val budget = AiModelCatalog.reasoningBudgetFor(level) ?: return
                reasoning.addProperty("max_tokens", budget)
            }
            payload.add("reasoning", reasoning)
            return
        }
        if (AiModelCatalog.reasoningFixed(info)) return
        val effort = AiModelCatalog.resolveReasoningEffort(level, info, model) ?: return
        reasoning.addProperty("effort", effort)
        payload.add("reasoning", reasoning)
    }

    /** Quick connection check timeout is shorter than a normal AI request. */
    private fun quickClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .readTimeout(QUICK_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(QUICK_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(QUICK_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private suspend fun executeSimple(httpClient: OkHttpClient, request: Request): SimpleReply =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isActive) return
                    if (call.isCanceled()) {
                        continuation.resumeWithException(CancellationException("The AI request was cancelled."))
                    } else {
                        continuation.resumeWithException(NetworkFailure(networkErrorMessage(e), shouldRetry(e)))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { result ->
                        val body = try {
                            result.body?.string().orEmpty()
                        } catch (e: IOException) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    NetworkFailure(
                                        "The AI reply was interrupted before it finished. Details: ${ioDetail(e)}",
                                        retryable = shouldRetry(e) && !call.isCanceled(),
                                    ),
                                )
                            }
                            return
                        }
                        if (!continuation.isActive) return
                        continuation.resume(
                            SimpleReply(
                                code = result.code,
                                body = body,
                                retryAfter = result.header("Retry-After"),
                            ),
                        )
                    }
                }
            })
        }

    /**
     * Sends the streaming chat request. Reads server-sent events on the OkHttp
     * callback thread and resumes once the stream is complete. Cancelling the
     * coroutine cancels the HTTP call.
     */
    private suspend fun streamOrRead(
        httpClient: OkHttpClient,
        request: Request,
        onProgress: (Int) -> Unit,
        onStream: (AiStreamUpdate) -> Unit,
    ): ChatResult = suspendCancellableCoroutine { continuation ->
        val call = httpClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isActive) return
                if (call.isCanceled()) {
                    continuation.resumeWithException(CancellationException("The AI request was cancelled."))
                } else {
                    continuation.resumeWithException(NetworkFailure(networkErrorMessage(e), shouldRetry(e)))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { result ->
                        if (!result.isSuccessful) {
                            val body = runCatching { result.body?.string().orEmpty() }.getOrDefault("")
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    HttpFailure(result.code, body, parseRetryAfter(result.header("Retry-After"))),
                                )
                            }
                            return
                        }
                        val contentType = result.header("Content-Type").orEmpty().lowercase()
                        val parsed = if (contentType.contains("event-stream") || contentType.contains("stream")) {
                            readEventStream(result, onProgress, onStream) { continuation.isActive }
                        } else {
                            val body = result.body?.string().orEmpty()
                            if (!continuation.isActive) return
                            if (body.trimStart().startsWith("data:")) {
                                parseEventPlayback(body, onProgress, onStream)
                            } else {
                                parseJsonReply(body, onProgress, onStream)
                            }
                        }
                        if (continuation.isActive) continuation.resume(parsed)
                    }
                } catch (e: NetworkFailure) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                } catch (e: AiException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                } catch (e: IOException) {
                    if (continuation.isActive) {
                        val cancelled = call.isCanceled()
                        val message = if (cancelled) {
                            "The AI request was cancelled."
                        } else {
                            "The connection closed before the reply finished. Details: ${ioDetail(e)}"
                        }
                        continuation.resumeWithException(
                            NetworkFailure(message, retryable = !cancelled && shouldRetry(e)),
                        )
                    }
                } catch (e: OutOfMemoryError) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            AiException("The phone ran low on memory while receiving the AI reply. Close other apps and try again."),
                        )
                    }
                } catch (e: Exception) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            AiException("The AI reply could not be read. Details: ${ioDetail(e)}"),
                        )
                    }
                }
            }
        })
    }

    private fun readEventStream(
        response: Response,
        onProgress: (Int) -> Unit,
        onStream: (AiStreamUpdate) -> Unit,
        isActive: () -> Boolean,
    ): ChatResult {
        val source = response.body?.source() ?: throw AiException("The AI service returned no reply body.")
        val text = StringBuilder()
        val thinking = StringBuilder()
        var finishReason: String? = null
        var sawDone = false
        var errorMessage: String? = null
        val data = StringBuilder()
        var lastReportedChars = 0
        var lastReportAt = 0L

        fun report(force: Boolean = false) {
            val chars = text.length + thinking.length
            val now = System.currentTimeMillis()
            if (chars == 0) return
            if (!force && chars - lastReportedChars < 120 && now - lastReportAt < 150) return
            if (!force && chars == lastReportedChars) return
            lastReportedChars = chars
            lastReportAt = now
            onProgress(text.length)
            onStream(AiStreamUpdate(text.toString(), thinking.toString()))
        }

        fun handlePayload(payload: String) {
            val clean = payload.trim()
            if (clean.isEmpty()) return
            if (clean == "[DONE]") {
                sawDone = true
                return
            }
            val parsed = runCatching { JsonParser.parseString(clean) }.getOrNull() ?: return
            val obj = parsed as? JsonObject ?: return
            extractErrorText(obj)?.let { message ->
                errorMessage = message
                return
            }
            val choices = obj.get("choices") as? JsonArray
            if (choices != null && choices.size() > 0) {
                val choice = choices[0] as? JsonObject ?: return
                val delta = (choice.get("delta") as? JsonObject) ?: (choice.get("message") as? JsonObject)
                if (delta != null) {
                    val piece = extractTextContent(delta.get("content"))
                    if (piece.isNotEmpty()) text.append(piece)
                    val thought = extractThinkingContent(delta)
                    if (thought.isNotEmpty()) thinking.append(thought)
                }
                val finish = choice.get("finish_reason")
                if (finish != null && finish.isJsonPrimitive && !finish.isJsonNull) {
                    val value = finish.asString
                    if (value.isNotBlank()) finishReason = value
                }
            }
            report()
        }

        while (isActive()) {
            val line = source.readUtf8Line() ?: break
            when {
                line.startsWith("data:") -> {
                    val piece = line.removePrefix("data:").trimStart()
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(piece)
                    val candidate = data.toString().trim()
                    if (candidate == "[DONE]" ||
                        (candidate.startsWith("{") && candidate.endsWith("}") && candidate.length > 2)
                    ) {
                        handlePayload(candidate)
                        data.setLength(0)
                    }
                }
                line.isEmpty() -> {
                    if (data.isNotEmpty()) {
                        handlePayload(data.toString())
                        data.setLength(0)
                    }
                }
                line.startsWith(":") -> Unit // keep-alive comment
                else -> Unit
            }
            if (sawDone || errorMessage != null) break
        }
        if (data.isNotEmpty() && !sawDone && errorMessage == null) {
            handlePayload(data.toString())
        }
        errorMessage?.let { throw AiException(it) }
        if (isActive()) {
            report(force = true)
            if (text.isEmpty() && finishReason == null && !sawDone) {
                throw NetworkFailure("The AI reply ended before any text arrived.", retryable = true)
            }
            if (!sawDone && finishReason == null) {
                throw NetworkFailure("The connection closed before the AI reply finished.", retryable = true)
            }
        }
        return ChatResult(text.toString(), thinking.toString(), finishReason)
    }

    /** Some proxies buffer an event stream and send it as one text body. */
    private fun parseEventPlayback(
        body: String,
        onProgress: (Int) -> Unit,
        onStream: (AiStreamUpdate) -> Unit,
    ): ChatResult {
        val text = StringBuilder()
        val thinking = StringBuilder()
        var finishReason: String? = null
        var errorMessage: String? = null
        for (rawLine in body.split("\n")) {
            val line = rawLine.trim()
            if (!line.startsWith("data:")) continue
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") continue
            val obj = runCatching { JsonParser.parseString(payload) }.getOrNull() as? JsonObject ?: continue
            val streamError = extractErrorText(obj)
            if (streamError != null) {
                errorMessage = streamError
                continue
            }
            val choices = obj.get("choices") as? JsonArray ?: continue
            if (choices.size() == 0) continue
            val choice = choices[0] as? JsonObject ?: continue
            val delta = (choice.get("delta") as? JsonObject) ?: (choice.get("message") as? JsonObject)
            if (delta != null) {
                text.append(extractTextContent(delta.get("content")))
                thinking.append(extractThinkingContent(delta))
            }
            val finish = choice.get("finish_reason")
            if (finish != null && finish.isJsonPrimitive && !finish.isJsonNull) {
                val value = finish.asString
                if (value.isNotBlank()) finishReason = value
            }
        }
        errorMessage?.let { throw AiException(it) }
        if (text.isNotEmpty()) onProgress(text.length)
        if (text.isNotEmpty() || thinking.isNotEmpty()) {
            onStream(AiStreamUpdate(text.toString(), thinking.toString()))
        }
        return ChatResult(text.toString(), thinking.toString(), finishReason)
    }

    private fun parseJsonReply(
        body: String,
        onProgress: (Int) -> Unit,
        onStream: (AiStreamUpdate) -> Unit,
    ): ChatResult {
        val root = runCatching { JsonParser.parseString(body) }.getOrNull()
            ?: throw AiException("The AI service returned an unexpected response. The reply was not valid JSON.")
        val obj = root as? JsonObject
            ?: throw AiException("The AI service returned an unexpected response.")
        extractErrorText(obj)?.let { error ->
            if ((obj.get("choices") as? JsonArray) == null) throw AiException(error)
        }
        val choices = obj.get("choices") as? JsonArray
        val first = choices?.firstOrNull() as? JsonObject
            ?: throw AiException("The AI service returned no answer. Check the model name in AI settings.")
        val message = first.get("message") as? JsonObject
        val content = extractTextContent(message?.get("content"))
        val thinking = if (message != null) extractThinkingContent(message) else ""
        val finish = first.get("finish_reason")
        val finishReason = if (finish != null && finish.isJsonPrimitive && !finish.isJsonNull) finish.asString else null
        if (content.isNotEmpty()) onProgress(content.length)
        if (content.isNotEmpty() || thinking.isNotEmpty()) {
            onStream(AiStreamUpdate(content, thinking))
        }
        return ChatResult(content, thinking, finishReason)
    }

    private fun extractTextContent(content: JsonElement?): String {
        if (content == null || content.isJsonNull) return ""
        return when {
            content.isJsonPrimitive -> if (content.asJsonPrimitive.isString) content.asString else ""
            content.isJsonArray -> buildString {
                for (part in content.asJsonArray) {
                    if (part.isJsonObject) {
                        val obj = part.asJsonObject
                        val type = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().lowercase()
                        if (type.contains("thinking") || type.contains("reasoning")) continue
                        val text = obj.get("text") ?: obj.get("content")
                        if (text != null && text.isJsonPrimitive && text.asJsonPrimitive.isString) {
                            append(text.asString)
                        }
                    } else if (part.isJsonPrimitive && part.asJsonPrimitive.isString) {
                        append(part.asString)
                    }
                }
            }
            else -> ""
        }
    }

    /**
     * Reads reasoning text that some providers send next to the answer, for
     * example DeepSeek `reasoning_content` or OpenRouter `reasoning`. Thinking
     * text is shown in the chat and is never written into the document.
     */
    private fun extractThinkingContent(delta: JsonObject): String = buildString {
        for (name in listOf("reasoning_content", "reasoning", "thinking")) {
            val element = delta.get(name) ?: continue
            append(thinkingText(element))
        }
        val content = delta.get("content")
        if (content != null && content.isJsonArray) {
            for (part in content.asJsonArray) {
                val obj = part as? JsonObject ?: continue
                val type = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().lowercase()
                if (type.contains("thinking") || type.contains("reasoning")) {
                    val text = obj.get("text") ?: obj.get("thinking") ?: obj.get("content")
                    append(thinkingText(text))
                }
            }
        }
    }

    private fun thinkingText(element: JsonElement?): String = when {
        element == null || element.isJsonNull -> ""
        element.isJsonPrimitive -> if (element.asJsonPrimitive.isString) element.asString else ""
        element.isJsonObject -> {
            val obj = element.asJsonObject
            thinkingText(obj.get("text") ?: obj.get("content"))
        }
        else -> ""
    }

    private fun extractErrorText(obj: JsonObject): String? {
        val error = obj.get("error") ?: return null
        if (error.isJsonNull) return null
        val raw = when {
            error.isJsonObject -> {
                val message = error.asJsonObject.get("message")
                if (message != null && message.isJsonPrimitive) message.asString else null
            }
            error.isJsonPrimitive -> error.asString
            else -> null
        } ?: return "The AI service returned an error."
        val clean = raw.replace(Regex("\\s+"), " ").trim().take(240)
        return clean.ifEmpty { "The AI service returned an error." }
    }

    private fun looksLikeUnsupportedField(body: String, field: String): Boolean {
        val lower = body.lowercase()
        if (!lower.contains(field.lowercase())) return false
        return lower.contains("unsupported") || lower.contains("unknown") ||
            lower.contains("unrecognized") || lower.contains("not supported") ||
            lower.contains("extra") || lower.contains("not permitted") ||
            lower.contains("invalid") || lower.contains("required")
    }

    /** A timeout or a bad host name will not fix itself on an immediate retry. */
    private fun shouldRetry(e: IOException): Boolean {
        if (e is SocketTimeoutException || e is UnknownHostException) return false
        if (e is InterruptedIOException && e !is SocketTimeoutException) return false
        return true
    }

    private fun isRetryableHttp(code: Int): Boolean =
        code == 408 || code == 409 || code == 425 || code == 429 || code in 500..599

    private fun parseRetryAfter(header: String?): Long? {
        val seconds = header?.trim()?.toLongOrNull() ?: return null
        return seconds.takeIf { it in 0..120 }
    }

    /** Returns null when the server asks for a wait that is too long to sit through. */
    private fun retryDelayMs(failure: HttpFailure, attempt: Int): Long? {
        val serverWait = failure.retryAfterSeconds?.let { it * 1000L }
        if (serverWait != null && serverWait > MAX_RETRY_WAIT_MS) return null
        return serverWait ?: when (attempt) {
            0 -> 1_200L
            else -> 3_500L
        }
    }

    private fun networkErrorMessage(e: IOException): String {
        val base = when (e) {
            is SocketTimeoutException ->
                "The AI model did not answer in time. A slow thinking model, a big page, or a weak connection can cause this. Try again or pick a faster model."
            is UnknownHostException ->
                "Could not find the AI server. Check your internet connection and DNS or VPN settings."
            is SSLException ->
                "Could not make a secure connection to the AI server. Check the endpoint, VPN, or device date."
            is ConnectException ->
                "Could not connect to the AI server. Check your connection, VPN, or endpoint."
            is SocketException ->
                "The connection to the AI server was closed. Check your connection, VPN, or try again."
            else -> "Could not reach the AI service. Check your connection and endpoint."
        }
        return "$base Details: ${ioDetail(e)}"
    }

    private fun ioDetail(e: Throwable): String {
        val parts = ArrayList<String>()
        var current: Throwable? = e
        var depth = 0
        while (current != null && depth < 3 && parts.size < 3) {
            val name = current.javaClass.simpleName.ifEmpty { current.javaClass.name }
            val raw = current.message?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            val text = if (raw.isEmpty()) name else "$name: ${raw.take(120)}"
            if (parts.none { it == text }) parts += text
            current = current.cause
            depth++
        }
        return parts.joinToString(" -> ").take(280)
    }

    private fun httpErrorMessage(failure: HttpFailure): String {
        val code = failure.code
        val hint = providerErrorHint(code, failure.body)
        val base = hint ?: when (code) {
            400 -> "The AI service rejected the request (400). Check the model name in AI settings."
            401 -> "The AI service rejected the key (401). Check the API key in AI settings."
            403 -> "The AI service refused this key or model (403). Check AI settings and model access."
            404 -> "The AI endpoint or model was not found (404). Check the endpoint and load the model list."
            in 300..399 -> "The AI endpoint redirected ($code). Use the final endpoint URL from your provider."
            413 -> "The request is too large for this provider (413). Try fewer pages or a smaller image."
            429 -> "The AI service is busy or your quota is used up (429). Try again in a moment."
            in 500..599 -> "The AI service had a problem ($code). Try again in a moment."
            else -> "The AI service refused the request ($code)."
        }
        if (hint != null) return hint
        val detail = parseErrorDetail(failure.body) ?: bodySnippet(failure.body).ifEmpty { null }
        return if (detail.isNullOrEmpty()) base else "$base $detail"
    }

    private fun parseErrorDetail(body: String): String? = runCatching {
        val root = JsonParser.parseString(body)
        val obj = when {
            root.isJsonObject -> root.asJsonObject
            root.isJsonArray -> root.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            else -> null
        } ?: return@runCatching null
        val error = obj.get("error") ?: return@runCatching null
        when {
            error.isJsonObject -> error.asJsonObject.get("message")
                ?.takeIf { it.isJsonPrimitive }?.asString
            error.isJsonPrimitive -> error.asString
            else -> null
        }
    }.getOrNull()?.replace(Regex("\\s+"), " ")?.trim()?.take(220)?.ifEmpty { null }

    private fun bodySnippet(body: String): String = body
        .replace(Regex("[\\u0000-\\u001F\\u007F]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(160)

    companion object {
        private const val MAX_SAMPLE_CHARS = 8_000
        private const val MAX_PAGE_CHARS = 30_000
        private const val MAX_DESCRIBE_INSTRUCTION_CHARS = 2000
        private const val MAX_DESCRIBE_PAGE_TEXT_CHARS = 12_000
        private const val MAX_HTTP_RETRIES = 2
        private const val MAX_RETRY_WAIT_MS = 8_000L
        private const val USER_AGENT = "PDFixer/1.1 (Android)"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val RULE_SYSTEM_PROMPT = """
            You convert plain-English PDF text cleanup instructions into regex rules for a Kotlin Android app.
            Reply with ONLY a JSON array. Do not use markdown.
            Each item must be an object with exactly these fields:
            {"title": string, "find": string, "replacement": string, "ignoreCase": boolean, "crossLine": boolean, "global": boolean, "explanation": string}
            The find and replacement fields use Kotlin/Java regular expression syntax, including ${'$'}1 backreferences in replacement.
            When crossLine is false, the rule runs on each line separately.
            Set crossLine to true only when the pattern must match line breaks or use line anchors over the whole page.
            Use at most 3 simple rules. Avoid lookbehind, nested quantifiers, and anything that could backtrack heavily.
            Never change the meaning of the text. If the instruction cannot be done with text replacement, return [].
        """.trimIndent()

        private val CLEAN_SYSTEM_PROMPT = """
            You clean OCR text from one PDF page. Reply with ONLY the cleaned page text, without markdown fences, notes, or explanations.
            Fix broken words, line-break hyphens, extra spaces, ligatures, punctuation, and obvious OCR mistakes.
            When a page image is attached, read it to correct words, names, numbers, and addresses that the OCR misread. Use it only for this same page.
            Keep the original language, meaning, and paragraph breaks. Do not summarize, translate, add facts, or answer questions in the text.
            Return every line of the page, including lines that needed no change.
        """.trimIndent()

        internal val FIX_TEXT_SYSTEM_PROMPT = """
            You fix OCR text from PDF pages. Follow the user's instruction exactly.
            Return the COMPLETE text, every line in order, including lines that needed no change. Never summarize, shorten, translate, add commentary, or answer questions.
            Do not skip any page and do not leave a page marker without its full page text.
            Keep the original language and meaning.
            Keep lines that look like === PAGE 2 === exactly unchanged, because they mark page breaks.
            Reply with ONLY the fixed text. Do not use markdown fences or add notes.
        """.trimIndent()

        private val TRUNCATED_FINISH_REASONS = setOf(
            "length", "max_tokens", "max_token", "max_output_tokens", "continuation", "incomplete",
        )

        private val BLOCKED_FINISH_REASONS = setOf(
            "content_filter", "safety", "recitation", "blocklist", "prohibited_content", "spii",
        )

        private val DESCRIBE_SYSTEM_PROMPT = """
            You describe one PDF page image in detail. Follow the user's instruction about what to include.
            Describe the main subjects, people, setting, objects, actions, layout, diagrams, charts, and visible text.
            Be factual and specific. Do not guess identities, private details, or facts that are not visible.
            Do not answer questions or add commentary. Reply with ONLY the description as plain text, without markdown fences, headings, or notes.
        """.trimIndent()

        private val TLS_1_2_ONLY = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_2)
            .build()

        private const val REQUEST_READ_TIMEOUT_SECONDS = 300L
        private const val REQUEST_WRITE_TIMEOUT_SECONDS = 120L
        private const val QUICK_READ_TIMEOUT_SECONDS = 45L
        private const val QUICK_WRITE_TIMEOUT_SECONDS = 45L
        private const val QUICK_CALL_TIMEOUT_SECONDS = 60L

        // No overall call timeout for normal requests: with streaming, the read
        // timeout only fires when no bytes arrive for 300 seconds.
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(REQUEST_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(REQUEST_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // Do not forward the Authorization header through redirects.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun retryClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(45, TimeUnit.SECONDS)
            .readTimeout(REQUEST_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(REQUEST_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // Do not forward the Authorization header through redirects.
            .followRedirects(false)
            .followSslRedirects(false)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionSpecs(listOf(TLS_1_2_ONLY))
            .build()
    }

    private data class SimpleReply(
        val code: Int,
        val body: String,
        val retryAfter: String?,
    )

    private data class ChatResult(
        val text: String,
        val thinking: String,
        val finishReason: String?,
    )

    private class HttpFailure(
        val code: Int,
        val body: String,
        val retryAfterSeconds: Long? = null,
    ) : Exception()

    private class NetworkFailure(
        val userMessage: String,
        val retryable: Boolean = true,
    ) : Exception(userMessage)
}

/** True when a 503 says the account's model, privacy, or routing rules leave no provider. */
internal fun looksLikeRoutingUnavailable(body: String): Boolean {
    val lower = body.lowercase()
    return lower.contains("no available model provider") ||
        lower.contains("routing requirements") ||
        lower.contains("no endpoints available matching") ||
        lower.contains("no allowed providers are available")
}

/**
 * Extra guidance for provider 503 replies that the user can act on. Returns
 * null for a normal overloaded-service reply, which only needs a retry.
 */
internal fun providerErrorHint(code: Int, body: String): String? {
    if (code != 503) return null
    val lower = body.lowercase()
    return when {
        looksLikeRoutingUnavailable(body) ->
            "The AI service found no provider for this image with your current model and privacy or routing settings (503). Pick another vision model in AI settings. On OpenRouter, a free model also needs the free-endpoint privacy options turned on."
        lower.contains("content safety screening") || lower.contains("safety screening is temporarily unavailable") ->
            "The provider's image safety check is unavailable right now (503). This is a provider problem, not a problem with your page. Retry later, or pick another provider or vision model."
        else -> null
    }
}
