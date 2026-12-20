package com.pdfixer.app.engine.ai

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.pdfixer.app.domain.model.RuleRecipe
import com.pdfixer.app.domain.model.RuleSource
import com.pdfixer.app.engine.CleanupEngine
import java.util.regex.PatternSyntaxException

open class AiException(message: String) : Exception(message)

/** The reply stopped at the model's output token limit before it finished. */
class AiTruncatedException(message: String) : AiException(message)

/** The provider rejected the request because the input is longer than the model's context window. */
class AiContextTooLongException(message: String) : AiException(message)

/**
 * Validates and converts AI replies into deterministic recipes or cleaned lines.
 * Pure JVM code, so it is covered by unit tests. AI output is never trusted
 * directly: patterns are compiled and size-limited, and the UI always shows a
 * before/after preview before anything is applied.
 */
object AiRuleParser {

    const val MAX_RULES = 5
    const val MAX_PATTERN_LENGTH = 400
    const val MAX_REPLACEMENT_LENGTH = 1000

    /** Parses a JSON array of rules from a text reply. Throws [AiException] on any problem. */
    fun parseRules(content: String): List<RuleRecipe> {
        val json = extractJsonArray(content)
            ?: throw AiException("The AI reply did not contain a rule list. Try again or rephrase the instruction.")
        val array = try {
            JsonParser.parseString(json).asJsonArray
        } catch (e: Exception) {
            throw AiException("The AI reply was not valid rule data. Try again.")
        }
        if (array.size() == 0) {
            throw AiException("The AI could not turn that into a text rule. Try rephrasing the instruction.")
        }
        if (array.size() > MAX_RULES) {
            throw AiException("The AI returned too many rules at once. Try a smaller instruction.")
        }
        val recipes = ArrayList<RuleRecipe>(array.size())
        for ((position, element) in array.withIndex()) {
            if (!element.isJsonObject) {
                throw AiException("The AI reply had an unexpected rule format. Try again.")
            }
            val obj = element.asJsonObject
            val find = obj.stringOrNull("find")?.takeIf { it.isNotEmpty() }
                ?: throw AiException("The AI returned a rule without a search pattern. Try again.")
            if (find.length > MAX_PATTERN_LENGTH) {
                throw AiException("The AI search pattern is too long to apply safely. Try a narrower instruction.")
            }
            val replacement = obj.stringOrNull("replacement") ?: ""
            if (replacement.length > MAX_REPLACEMENT_LENGTH) {
                throw AiException("The AI replacement text is too long to apply safely.")
            }
            val rawTitle = obj.stringOrNull("title")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            val rawExplanation = obj.stringOrNull("explanation")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            val recipe = RuleRecipe(
                title = (rawTitle.ifEmpty { "AI rule ${position + 1}" }).take(80),
                find = find,
                replacement = replacement,
                ignoreCase = obj.booleanOrNull("ignoreCase") ?: false,
                crossLine = obj.booleanOrNull("crossLine") ?: false,
                global = obj.booleanOrNull("global") ?: true,
                explanation = (rawExplanation.ifEmpty { "Suggested by AI. Review the preview before applying." }).take(300),
                source = RuleSource.AI,
            )
            try {
                CleanupEngine.compile(recipe)
            } catch (e: PatternSyntaxException) {
                throw AiException("The AI returned an invalid search pattern. Try again.")
            }
            recipes += recipe
        }
        return recipes
    }

    /** Extracts and tidies cleaned page text from a plain-text AI reply. */
    fun parseCleanedLines(content: String): List<String> {
        val text = parseCleanedText(content)
        return text.split("\n")
    }

    /** Extracts and tidies a cleaned text block from a plain-text AI reply. */
    fun parseCleanedText(content: String): String {
        val text = stripFencesAndTrim(content)
        if (text.isEmpty()) {
            throw AiException("The AI returned an empty page. Nothing was changed.")
        }
        return text
    }

    /** Extracts and tidies a detailed page description from an AI reply. */
    fun parseDescription(content: String): String {
        val text = stripFencesAndTrim(content)
        if (text.isEmpty()) {
            throw AiException("The AI returned an empty description. Nothing was changed.")
        }
        return text
    }

    private fun stripFencesAndTrim(content: String): String {
        var text = content.trim()
        if (text.startsWith("```")) {
            text = text.substringAfter('\n', "").trimEnd()
        }
        if (text.endsWith("```")) {
            text = text.dropLast(3).trimEnd()
        }
        val lines = text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split("\n")
            .map { it.trimEnd() }
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
        if (lines.isEmpty()) return ""
        return lines.joinToString("\n")
    }

    /** Finds the first JSON array in a reply, ignoring code fences and extra prose. */
    fun extractJsonArray(content: String): String? {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return content.substring(start, end + 1)
    }

    private fun JsonObject.stringOrNull(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        return if (primitive.isString) primitive.asString else null
    }

    private fun JsonObject.booleanOrNull(name: String): Boolean? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        return if (primitive.isBoolean) primitive.asBoolean else null
    }
}
