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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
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
}

class OpenAiCompatibleAiService(
    private val client: OkHttpClient = defaultClient(),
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
        )
        return reply.trim().take(120).ifEmpty { "OK" }
    }

    private suspend fun chat(
        settings: AiSettings,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        imageJpeg: ByteArray?,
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

        val userMessage = JsonObject().apply {
            addProperty("role", "user")
            if (imageJpeg == null) {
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
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val responseBody = execute(request)
        return extractContent(responseBody)
    }

    private suspend fun execute(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    val message = if (call.isCanceled()) {
                        "The AI request was cancelled."
                    } else {
                        "Could not reach the AI service. Check your connection and endpoint."
                    }
                    continuation.resumeWithException(AiException(message))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { result ->
                    val body = try {
                        result.body?.string().orEmpty()
                    } catch (e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(AiException("The AI reply was interrupted. Try again."))
                        }
                        return
                    }
                    if (!continuation.isActive) return
                    if (result.isSuccessful) {
                        continuation.resume(body)
                    } else {
                        continuation.resumeWithException(AiException(httpErrorMessage(result.code, body)))
                    }
                }
            }
        })
    }

    private fun httpErrorMessage(code: Int, body: String): String {
        val base = when (code) {
            401, 403 -> "The AI service rejected the key ($code). Check the key in AI settings."
            404 -> "The AI endpoint or model was not found (404). Check AI settings."
            429 -> "The AI service is busy or your quota is used up (429). Try again later."
            in 500..599 -> "The AI service had a problem ($code). Try again later."
            else -> "The AI service refused the request ($code)."
        }
        val detail = runCatching {
            val root = JsonParser.parseString(body).asJsonObject
            root.getAsJsonObject("error")?.get("message")?.asString
        }.getOrNull()?.replace(Regex("\\s+"), " ")?.trim()?.take(160)
        return if (detail.isNullOrEmpty()) base else "$base $detail"
    }

    private fun extractContent(body: String): String {
        val root = try {
            JsonParser.parseString(body).asJsonObject
        } catch (e: Exception) {
            throw AiException("The AI service returned an unexpected response.")
        }
        val choices = root.getAsJsonArray("choices")
        val first = choices?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw AiException("The AI service returned no answer. Check the model name in AI settings.")
        val message = first.getAsJsonObject("message")
            ?: throw AiException("The AI service returned an unexpected response.")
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

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // Do not forward the Authorization header through redirects.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
