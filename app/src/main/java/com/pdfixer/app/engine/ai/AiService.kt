package com.pdfixer.app.engine.ai

import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.RuleRecipe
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
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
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
 */
interface AiService {
    suspend fun interpretRule(
        instruction: String,
        sampleText: String,
        settings: AiSettings,
        apiKey: String,
    ): List<RuleRecipe>

    suspend fun cleanPage(
        pageText: String,
        pageImageJpeg: ByteArray?,
        settings: AiSettings,
        apiKey: String,
    ): List<String>

    /** Fixes a block of OCR text using the user's own plain-English instruction. */
    suspend fun fixText(
        text: String,
        instruction: String,
        settings: AiSettings,
        apiKey: String,
    ): String

    /** Sends one page image to a vision-capable model and returns a detailed description. */
    suspend fun describeImage(
        pageImageJpeg: ByteArray,
        instruction: String,
        settings: AiSettings,
        apiKey: String,
    ): String

    /** Sends a tiny request to check the endpoint, model and key. */
    suspend fun testConnection(settings: AiSettings, apiKey: String): String

    /** Fetches the model ids an OpenAI-compatible endpoint offers (GET /models). */
    suspend fun listModels(settings: AiSettings, apiKey: String): List<String>
}

class OpenAiCompatibleAiService(
    private val client: OkHttpClient = defaultClient(),
    private val fallbackClient: OkHttpClient = retryClient(),
) : AiService {

    override suspend fun interpretRule(
        instruction: String,
        sampleText: String,
        settings: AiSettings,
        apiKey: String,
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
            imageJpeg = null,
        )
        return AiRuleParser.parseRules(reply)
    }

    override suspend fun cleanPage(
        pageText: String,
        pageImageJpeg: ByteArray?,
        settings: AiSettings,
        apiKey: String,
    ): List<String> {
        val userText = "OCR text for this page:\n\n" + pageText.take(MAX_PAGE_CHARS)
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = CLEAN_SYSTEM_PROMPT,
            userText = userText,
            imageJpeg = pageImageJpeg,
            allowImageFallback = true,
        )
        return AiRuleParser.parseCleanedLines(reply)
    }

    override suspend fun fixText(
        text: String,
        instruction: String,
        settings: AiSettings,
        apiKey: String,
    ): String {
        val userText = buildString {
            append("What to fix: ").append(instruction.trim()).append("\n\n")
            append("Text to fix:\n\n")
            append(text)
        }
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = FIX_TEXT_SYSTEM_PROMPT,
            userText = userText,
            imageJpeg = null,
        )
        return AiRuleParser.parseCleanedText(reply)
    }

    override suspend fun describeImage(
        pageImageJpeg: ByteArray,
        instruction: String,
        settings: AiSettings,
        apiKey: String,
    ): String {
        val userText = buildString {
            append("Look at the attached page image.\n\n")
            append("What to describe: ")
            append(instruction.trim().ifEmpty { "Describe the page in detail." }.take(MAX_DESCRIBE_INSTRUCTION_CHARS))
        }
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = DESCRIBE_SYSTEM_PROMPT,
            userText = userText,
            imageJpeg = pageImageJpeg,
        )
        return AiRuleParser.parseDescription(reply)
    }

    override suspend fun testConnection(settings: AiSettings, apiKey: String): String {
        val reply = chat(
            settings = settings,
            apiKey = apiKey,
            systemPrompt = "You are a connection test. Reply with the single word OK.",
            userText = "Reply OK.",
            imageJpeg = null,
            quick = true,
        )
        return reply.trim().take(120).ifEmpty { "OK" }
    }

    override suspend fun listModels(settings: AiSettings, apiKey: String): List<String> {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("No AI key is saved. Add one in AI settings first.")
        val endpoint = settings.endpoint.trim()
        val modelsUrl = modelsListUrl(endpoint).toHttpUrlOrNull()
            ?: throw AiException("Could not build a model-list URL from this endpoint. Check AI settings.")
        val request = Request.Builder()
            .url(modelsUrl)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .header("User-Agent", "PDFixer/1.0 (Android)")
            .get()
            .build()
        val reply = executeOnce(quickClient(client), request)
        if (!reply.isSuccessful) {
            throw AiException(httpErrorMessage(reply))
        }
        return parseModelIds(reply.body)
    }

    private suspend fun chat(
        settings: AiSettings,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        imageJpeg: ByteArray?,
        quick: Boolean = false,
        allowImageFallback: Boolean = false,
    ): String {
        val key = apiKey.trim()
        if (key.isEmpty()) throw AiException("No AI key is saved. Add one in AI settings first.")
        val endpoint = settings.endpoint.trim()
        val url = endpoint.toHttpUrlOrNull()
            ?: throw AiException("The AI endpoint is not a valid URL. Check AI settings.")
        if (!url.isHttps) {
            throw AiException("Use an https:// endpoint so your key is sent encrypted.")
        }
        val model = settings.model.trim()
        if (model.isEmpty()) throw AiException("Enter a model name in AI settings.")

        fun buildRequest(withImage: Boolean): Request {
        val userMessage = JsonObject().apply {
            addProperty("role", "user")
            if (!withImage) {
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
                        add(
                            JsonObject().apply {
                                addProperty("type", "image_url")
                                add(
                                    "image_url",
                                    JsonObject().apply {
                                        addProperty(
                                            "url",
                                            "data:image/jpeg;base64," + Base64.encodeToString(imageJpeg, Base64.NO_WRAP),
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            }
        }
        val payload = JsonObject().apply {
            addProperty("model", model)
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
        applyFastReasoning(payload, url.host, model)
        return Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", "PDFixer/1.0 (Android)")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        }

        var reply = executeWithRetry(buildRequest(imageJpeg != null), quick)
        if (!reply.isSuccessful && reply.code == 400 && imageJpeg != null && allowImageFallback) {
            // Text-only models reject image parts with HTTP 400. Retry once with
            // the text alone so cleaning still works on non-vision models.
            reply = executeWithRetry(buildRequest(false), quick)
        }
        if (!reply.isSuccessful) {
            throw AiException(httpErrorMessage(reply))
        }
        return extractContent(reply)
    }

    /**
     * Sends the request once with the default client. On a fast transport
     * failure, it retries once with a fresh HTTP/1.1 + TLS 1.2 connection.
     * Timeouts and HTTP errors (like 401 or 429) are never retried: a long
     * wait is usually a slow model, and a second copy only waits longer and
     * may bill twice.
     */
    private suspend fun executeWithRetry(request: Request, quick: Boolean = false): HttpReply {
        val primary = if (quick) quickClient(client) else client
        val fallback = if (quick) quickClient(fallbackClient) else fallbackClient
        return try {
            executeOnce(primary, request)
        } catch (first: NetworkFailure) {
            if (!first.retryable) throw AiException(first.userMessage)
            try {
                executeOnce(fallback, request)
            } catch (second: NetworkFailure) {
                throw AiException(
                    "${first.userMessage} Basic retry also failed: ${second.userMessage}",
                )
            }
        }
    }

    /** Keeps the short connection check fast when the endpoint cannot answer. */
    private fun quickClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .readTimeout(QUICK_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(QUICK_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(QUICK_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * Turns off or lowers "thinking" for Google Gemini models that spend a long
     * time reasoning by default. Other endpoints get the request unchanged,
     * because an unknown field can be rejected with HTTP 400.
     */
    private fun applyFastReasoning(payload: JsonObject, host: String, model: String) {
        if (!host.equals("generativelanguage.googleapis.com", ignoreCase = true)) return
        val name = model.lowercase().removePrefix("models/")
        when {
            name.startsWith("gemini-2.5-flash") ->
                payload.addProperty("reasoning_effort", "none")
            name.startsWith("gemini-2.5-pro") ||
                name.startsWith("gemini-3") ||
                name.startsWith("gemini-4") ->
                payload.addProperty("reasoning_effort", "low")
        }
    }

    private suspend fun executeOnce(httpClient: OkHttpClient, request: Request): HttpReply =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isActive) return
                    if (call.isCanceled()) {
                        continuation.resumeWithException(
                            NetworkFailure("The AI request was cancelled.", retryable = false),
                        )
                    } else {
                        continuation.resumeWithException(
                            NetworkFailure(networkErrorMessage(e), retryable = shouldRetry(e)),
                        )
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
                                    ),
                                )
                            }
                            return
                        }
                        if (!continuation.isActive) return
                        continuation.resume(
                            HttpReply(
                                code = result.code,
                                body = body,
                                contentType = result.header("Content-Type"),
                            ),
                        )
                    }
                }
            })
        }

    /** A timeout or a bad host name will not fix itself on an immediate retry. */
    private fun shouldRetry(e: IOException): Boolean =
        e !is SocketTimeoutException && e !is UnknownHostException

    private fun networkErrorMessage(e: IOException): String {
        val base = when (e) {
            is SocketTimeoutException ->
                "The AI model did not answer in time. A slow thinking model, a big page, or a weak connection can cause this. Try again, pick fewer pages, or use a faster model."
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

    private fun httpErrorMessage(reply: HttpReply): String {
        val code = reply.code
        val base = when (code) {
            401, 403 -> "The AI service rejected the key ($code). Check the key in AI settings."
            404 -> "The AI endpoint or model was not found (404). Check AI settings."
            429 -> "The AI service is busy or your quota is used up (429). Try again later."
            in 500..599 -> "The AI service had a problem ($code). Try again later."
            else -> "The AI service refused the request ($code)."
        }
        val detail = parseErrorDetail(reply.body) ?: bodySnippet(reply.body).ifEmpty { null }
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
    }.getOrNull()?.replace(Regex("\\s+"), " ")?.trim()?.take(200)?.ifEmpty { null }

    private fun bodySnippet(body: String): String = body
        .replace(Regex("[\\u0000-\\u001F\\u007F]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(160)

    /** Derives the OpenAI-compatible /models URL from a chat-completions endpoint. */
    private fun modelsListUrl(endpoint: String): String {
        val withoutQuery = endpoint.substringBefore('?')
        val base = if (withoutQuery.endsWith("/chat/completions", ignoreCase = true)) {
            withoutQuery.removeSuffix("/chat/completions")
        } else {
            withoutQuery.trimEnd('/')
        }
        return "$base/models"
    }

    /** Reads model ids from an OpenAI-style {"data":[{"id":...}]} reply. */
    private fun parseModelIds(body: String): List<String> {
        val ids = runCatching {
            val root = JsonParser.parseString(body)
            val array = when {
                root.isJsonObject && root.asJsonObject.has("data") && root.asJsonObject.get("data").isJsonArray ->
                    root.asJsonObject.getAsJsonArray("data")
                root.isJsonArray -> root.asJsonArray
                else -> JsonArray()
            }
            array.mapNotNull { item ->
                when {
                    item.isJsonObject ->
                        item.asJsonObject.get("id")?.takeIf { it.isJsonPrimitive }?.asString
                            ?: item.asJsonObject.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                    item.isJsonPrimitive -> item.asString
                    else -> null
                }
            }
        }.getOrElse {
            throw AiException("The AI service answered, but its model list could not be read. Type the model name instead.")
        }
        return ids
            .map { it.trim().removePrefix("models/") }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
    }

    private fun unexpectedResponse(reply: HttpReply, lead: String): String {
        val meta = buildString {
            append("HTTP ").append(reply.code)
            reply.contentType?.takeIf { it.isNotBlank() }?.let {
                append(", ").append(it.substringBefore(';').trim().take(60))
            }
        }
        val snippet = bodySnippet(reply.body)
        return buildString {
            append(lead)
            append(" (").append(meta).append(")")
            if (snippet.isNotEmpty()) append(" Reply starts with: ").append(snippet)
        }
    }

    private fun extractContent(reply: HttpReply): String {
        val root = try {
            JsonParser.parseString(reply.body).asJsonObject
        } catch (e: Exception) {
            throw AiException(unexpectedResponse(reply, "The AI service returned an unexpected response."))
        }
        val choices = root.getAsJsonArray("choices")
        val first = choices?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw AiException(
                unexpectedResponse(reply, "The AI service returned no answer. Check the model name in AI settings."),
            )
        val message = first.getAsJsonObject("message")
            ?: throw AiException(unexpectedResponse(reply, "The AI service returned an unexpected response."))
        val content = message.get("content")
            ?: throw AiException("The AI service returned an empty answer. Try again.")
        return when {
            content.isJsonPrimitive -> content.asString
            content.isJsonArray -> buildString {
                for (part in content.asJsonArray) {
                    if (part.isJsonObject) {
                        append(part.asJsonObject.get("text")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
                    } else if (part.isJsonPrimitive) {
                        append(part.asString)
                    }
                }
            }
            else -> throw AiException("The AI service returned an unexpected answer format.")
        }
    }

    companion object {
        private const val MAX_SAMPLE_CHARS = 6000
        private const val MAX_PAGE_CHARS = 12000
        private const val MAX_DESCRIBE_INSTRUCTION_CHARS = 2000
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
            Keep the original language, meaning, and paragraph breaks. Do not summarize, translate, add facts, or answer questions in the text.
            If an attached page image is available, use it only to read unclear words from the same page.
        """.trimIndent()

        private val FIX_TEXT_SYSTEM_PROMPT = """
            You fix OCR text from PDF pages. Follow the user's instruction exactly.
            Keep the original language, meaning, and line order. Do not summarize, translate, add commentary, or answer questions.
            Keep lines that look like === PAGE 2 === unchanged, because they mark page breaks.
            Reply with ONLY the fixed text. Do not use markdown fences or add notes.
        """.trimIndent()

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

        // No overall call timeout: a reasoning model can take minutes before it
        // sends the first byte. The read timeout still stops a dead connection.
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

    private data class HttpReply(
        val code: Int,
        val body: String,
        val contentType: String?,
    ) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    private class NetworkFailure(
        val userMessage: String,
        val retryable: Boolean = true,
    ) : Exception(userMessage)
}
