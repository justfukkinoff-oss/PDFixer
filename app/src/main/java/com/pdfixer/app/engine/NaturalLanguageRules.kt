package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.RuleRecipe
import com.pdfixer.app.domain.model.RuleSource

sealed interface RuleMapResult {
    data class Success(val recipes: List<RuleRecipe>) : RuleMapResult
    data class NoMatch(val suggestions: List<String>) : RuleMapResult
}

/**
 * Offline natural-language to deterministic regex mapper. It handles common
 * cleanup requests with fixed, reviewed recipes. Unknown requests never invent
 * a regex: they return examples instead, so the optional AI helper is opt-in.
 */
object NaturalLanguageRuleMapper {

    val examplePhrases: List<String> = listOf(
        "Fix broken line-break hyphens",
        "Remove page numbers",
        "Join wrapped lines",
        "Remove extra spaces",
        "Remove bullet points",
        "Remove empty lines",
        "Fix curly quotes",
        "Remove URLs",
        "Remove lines containing Confidential",
        "Replace 'teh' with 'the'",
    )

    private data class FixedRecipe(
        val phrases: List<String>,
        val recipe: RuleRecipe,
    )

    private fun fixed(
        title: String,
        explanation: String,
        find: String,
        replacement: String,
        crossLine: Boolean = false,
        ignoreCase: Boolean = false,
        phrases: List<String>,
    ) = FixedRecipe(
        phrases = phrases,
        recipe = RuleRecipe(
            title = title,
            find = find,
            replacement = replacement,
            ignoreCase = ignoreCase,
            crossLine = crossLine,
            global = true,
            explanation = explanation,
            source = RuleSource.OFFLINE,
        ),
    )

    private val fixedRecipes: List<FixedRecipe> = listOf(
        fixed(
            title = "Fix broken line-break hyphens",
            explanation = "Join a word split across lines when the next line starts with a lowercase letter.",
            find = "(\\p{L})-\\s*\\n\\s*(\\p{Ll})",
            replacement = "$1$2",
            crossLine = true,
            phrases = listOf(
                "fix broken line break hyphens", "fix line break hyphens", "fix hyphenated words",
                "join hyphenated words", "remove hyphen line breaks", "fix hyphens at line breaks",
                "remove line break hyphens",
            ),
        ),
        fixed(
            title = "Join wrapped lines",
            explanation = "Replace single line breaks with spaces. Paragraph breaks made by blank lines stay.",
            find = "(?<!\\n)\\r?\\n(?!\\n)",
            replacement = " ",
            crossLine = true,
            phrases = listOf(
                "join wrapped lines", "join lines", "remove line breaks", "unwrap lines",
                "remove newlines", "unparagraph text", "join line breaks", "fix wrapped lines",
            ),
        ),
        fixed(
            title = "Join all lines",
            explanation = "Remove every line break, including blank lines.",
            find = "\\r?\\n+",
            replacement = " ",
            crossLine = true,
            phrases = listOf("join all lines", "remove all line breaks", "remove all newlines"),
        ),
        fixed(
            title = "Remove extra spaces",
            explanation = "Collapse runs of spaces and tabs into one space.",
            find = "[ \\t]{2,}",
            replacement = " ",
            phrases = listOf(
                "remove extra spaces", "fix extra spaces", "fix spacing", "remove double spaces",
                "collapse spaces", "remove multiple spaces", "clean up spaces",
            ),
        ),
        fixed(
            title = "Remove all spaces",
            explanation = "Delete every normal space and tab.",
            find = "[ \\t]+",
            replacement = "",
            phrases = listOf("remove all spaces", "delete all spaces", "remove spaces"),
        ),
        fixed(
            title = "Trim line edges",
            explanation = "Remove spaces at the start and end of every line.",
            find = "^[ \\t]+|[ \\t]+$",
            replacement = "",
            crossLine = true,
            phrases = listOf(
                "trim lines", "trim spaces", "remove leading and trailing spaces",
                "remove spaces at the start and end of lines", "strip whitespace",
            ),
        ),
        fixed(
            title = "Remove page numbers",
            explanation = "Remove lines that are only a page number, such as 'Page 4' or '- 12 -'. The line break around the number is removed too.",
            // First alternative: a page-number line that has a line below it.
            // Second alternative: the last line, including its preceding line break.
            find = "(?:^[ \\t]*(?:page[ \\t]*)?[-–—]?[ \\t]*\\d{1,4}[ \\t]*[-–—]?[ \\t]*(?:of[ \\t]+\\d{1,4})?[ \\t]*\\r?\\n)|(?:(?:\\r?\\n)?^[ \\t]*(?:page[ \\t]*)?[-–—]?[ \\t]*\\d{1,4}[ \\t]*[-–—]?[ \\t]*(?:of[ \\t]+\\d{1,4})?[ \\t]*$)",
            replacement = "",
            crossLine = true,
            ignoreCase = true,
            phrases = listOf(
                "remove page numbers", "delete page numbers", "remove page number lines",
                "strip page numbers", "remove page numbering",
            ),
        ),
        fixed(
            title = "Remove bullet points",
            explanation = "Remove bullet characters at the start of lines.",
            find = "^[ \\t]*[•●▪◦‣*\\-–—]+[ \\t]+",
            replacement = "",
            crossLine = true,
            phrases = listOf(
                "remove bullet points", "remove bullets", "remove bullet symbols",
                "delete bullet points", "remove list bullets",
            ),
        ),
        fixed(
            title = "Remove empty lines",
            explanation = "Delete lines that contain only spaces or nothing.",
            find = "^[ \\t]*\\r?\\n",
            replacement = "",
            crossLine = true,
            phrases = listOf("remove empty lines", "remove blank lines", "delete blank lines", "remove extra blank lines"),
        ),
        fixed(
            title = "Fix curly quotes",
            explanation = "Change curly double and single quotes to straight quotes.",
            find = "[“”„‟]",
            replacement = "\"",
            phrases = listOf("fix curly quotes", "fix smart quotes", "straighten quotes", "replace curly quotes", "fix quotation marks"),
        ),
        fixed(
            title = "Fix curly apostrophes",
            explanation = "Change curly apostrophes to straight apostrophes.",
            find = "[‘’‚‛]",
            replacement = "'",
            phrases = listOf("fix curly apostrophes", "fix smart apostrophes", "straighten apostrophes"),
        ),
        fixed(
            title = "Double hyphen to em dash",
            explanation = "Replace '--' with a long em dash.",
            find = "--",
            replacement = "—",
            phrases = listOf("replace double hyphen with em dash", "turn double hyphens into em dashes", "fix em dashes", "fix dashes"),
        ),
        fixed(
            title = "Remove URLs",
            explanation = "Remove web links that start with http, https, or www.",
            find = "\\b(?:https?://|www\\.)\\S+",
            replacement = "",
            phrases = listOf("remove urls", "remove links", "delete web links", "remove website addresses", "remove urls and links"),
        ),
        fixed(
            title = "Remove email addresses",
            explanation = "Remove email addresses from the text.",
            find = "\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b",
            replacement = "",
            phrases = listOf("remove emails", "remove email addresses", "delete email addresses"),
        ),
        fixed(
            title = "Remove phone numbers",
            explanation = "Remove common phone number patterns.",
            find = "(?<!\\d)(?:\\+?\\d[\\d().\\- ]{7,}\\d)(?!\\d)",
            replacement = "",
            phrases = listOf("remove phone numbers", "delete phone numbers", "remove telephone numbers"),
        ),
        fixed(
            title = "Remove all digits",
            explanation = "Delete every digit from the text.",
            find = "\\d",
            replacement = "",
            phrases = listOf("remove numbers", "remove all numbers", "remove digits", "delete all digits", "remove all digits"),
        ),
        fixed(
            title = "Normalize ellipsis",
            explanation = "Replace three dots with a single ellipsis character.",
            find = "\\.{3}",
            replacement = "…",
            phrases = listOf("fix ellipsis", "fix ellipses", "replace three dots with ellipsis", "normalize ellipsis"),
        ),
        fixed(
            title = "Remove trailing spaces",
            explanation = "Delete spaces at the end of each line.",
            find = "[ \\t]+$",
            replacement = "",
            crossLine = true,
            phrases = listOf("remove trailing spaces", "remove spaces at the end of lines"),
        ),
        fixed(
            title = "Remove repeated punctuation",
            explanation = "Reduce repeated exclamation marks or question marks to one.",
            find = "([!?])\\1+",
            replacement = "$1",
            phrases = listOf("fix repeated punctuation", "remove extra exclamation marks", "remove repeated question marks"),
        ),
        fixed(
            title = "Separate sentences",
            explanation = "Put a space after a period that is followed directly by a capital letter.",
            find = "\\.(?=[A-Z])",
            replacement = ". ",
            phrases = listOf("add space after periods", "separate sentences", "fix missing spaces after periods"),
        ),
        fixed(
            title = "Remove underscores",
            explanation = "Replace underscores with spaces.",
            find = "_+",
            replacement = " ",
            phrases = listOf("remove underscores", "replace underscores with spaces", "fix underscores"),
        ),
        fixed(
            title = "Remove soft hyphens",
            explanation = "Remove invisible soft hyphens used for hyphenation.",
            find = "\\u00AD",
            replacement = "",
            phrases = listOf("remove soft hyphens", "remove hidden hyphens", "fix soft hyphens"),
        ),
    )

    private val normalizedPhraseIndex: Map<String, FixedRecipe> = buildMap {
        for (entry in fixedRecipes) {
            for (phrase in entry.phrases) put(normalize(phrase), entry)
        }
    }

    private val quotedReplacePattern = Regex(
        """^(?:replace|change|swap|turn)\s+(?:all\s+|every\s+)?(?:the\s+)?(?:word\s+|text\s+|phrase\s+|occurrences?\s+of\s+)?["'](.+?)["']\s+(?:with|to|into)\s+["'](.*?)["']$""",
        RegexOption.IGNORE_CASE,
    )
    private val plainReplacePattern = Regex(
        """^(?:replace|change|swap|turn)\s+(?:all\s+|every\s+)?(?:the\s+)?(?:word\s+|text\s+|phrase\s+|occurrences?\s+of\s+)?(.+?)\s+(?:with|to|into)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val removePattern = Regex(
        """^(?:remove|delete|erase|drop|strip)\s+(?:all\s+|every\s+|any\s+)?(?:the\s+)?(?:word\s+|text\s+|phrase\s+|occurrences?\s+of\s+)?(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val removeLinePattern = Regex(
        """^(?:remove|delete|drop|strip)\s+(?:all\s+|every\s+)?(?:the\s+)?lines?\s+(?:that\s+)?(?:contain|containing|with|having)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val politePrefix = Regex("(?i)^(?:please|kindly|can you|could you|i want to|i need to|help me)\\s+")
    private val scopeSuffix = Regex("(?i)\\s+(?:in|from|on|across)\\s+(?:the\\s+|this\\s+|my\\s+)?(?:document|pdf|file|text|pages?)$")
    private val targetScopeSuffix = Regex("(?i)\\s+(?:in|from)\\s+(?:the\\s+)?(?:document|pdf|page|pages|text)$")
    private val emptyWords = setOf("nothing", "empty", "blank", "empty string", "an empty string")

    fun normalize(phrase: String): String = phrase
        .lowercase()
        .replace(Regex("[^a-z0-9' ]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Converts an English instruction into one or more deterministic recipes.
     * Returns [RuleMapResult.NoMatch] with examples when nothing matches.
     */
    fun map(instruction: String, allowDynamicReplacements: Boolean = true): RuleMapResult {
        val trimmed = instruction.trim()
        if (trimmed.isEmpty()) return RuleMapResult.NoMatch(examplePhrases)

        val normalized = normalize(trimmed)
        normalizedPhraseIndex[normalized]?.let { return RuleMapResult.Success(listOf(it.recipe)) }

        // Allow a polite prefix ("please remove page numbers") or suffix ("in the document").
        val withoutPoliteness = politePrefix.replace(trimmed, "").let { scopeSuffix.replace(it, "") }.trim()
        normalizedPhraseIndex[normalize(withoutPoliteness)]?.let { return RuleMapResult.Success(listOf(it.recipe)) }

        if (allowDynamicReplacements) {
            // Quoted replacements keep exact case. Try the quoted form first so
            // "replace 'The' with 'A'" does not lose its capital letters.
            for (pattern in listOf(quotedReplacePattern, plainReplacePattern)) {
                val match = pattern.matchEntire(withoutPoliteness) ?: continue
                val isQuoted = pattern === quotedReplacePattern
                val find = unquote(match.groupValues[1]).trim()
                var replacement = match.groupValues[2].trim()
                if (isQuoted) {
                    replacement = unquote(replacement)
                } else if (replacement.lowercase() in emptyWords) {
                    replacement = ""
                } else {
                    replacement = unquote(replacement)
                }
                if (find.isNotEmpty()) {
                    return RuleMapResult.Success(
                        listOf(
                            RuleRecipe(
                                title = "Replace \"${preview(find)}\" with \"${preview(replacement)}\"",
                                find = Regex.escape(find),
                                replacement = replacement,
                                global = true,
                                explanation = if (replacement.isEmpty()) {
                                    "Delete every exact occurrence of the text you named."
                                } else {
                                    "Exact text replacement using the words you gave."
                                },
                                source = RuleSource.OFFLINE,
                            ),
                        ),
                    )
                }
            }

            removeLinePattern.matchEntire(withoutPoliteness)?.let { match ->
                val needle = unquote(match.groupValues[1]).trim()
                if (needle.isNotEmpty()) {
                    return RuleMapResult.Success(
                        listOf(
                            RuleRecipe(
                                title = "Remove lines containing \"${preview(needle)}\"",
                                // [^\n]* keeps the match inside one line even though
                                // crossLine enables dot-all for the rest of the page.
                                find = "^[^\\n]*${Regex.escape(needle)}[^\\n]*(?:\\r?\\n|$)",
                                replacement = "",
                                crossLine = true,
                                ignoreCase = true,
                                global = true,
                                explanation = "Delete each line that contains the given words.",
                                source = RuleSource.OFFLINE,
                            ),
                        ),
                    )
                }
            }

            // Only use the generic "remove X" path when X is not a broad category
            // that was already handled above (lines, spaces, numbers, etc.).
            removePattern.matchEntire(withoutPoliteness)?.let { match ->
                val rawTarget = unquote(match.groupValues[1]).trim()
                val target = targetScopeSuffix.replace(rawTarget, "").trim()
                val genericExclusions = setOf(
                    "spaces", "extra spaces", "double spaces", "all spaces", "whitespace", "tabs", "blank lines",
                    "empty lines", "line breaks", "newlines", "new lines", "bullets", "bullet points", "page numbers",
                    "numbers", "digits", "urls", "links", "emails", "email addresses", "phone numbers", "hyphens",
                    "soft hyphens", "underscores", "curly quotes", "smart quotes", "headers", "footers", "header", "footer",
                    "headers and footers", "header and footer", "page headers", "page footers", "formatting",
                    "all formatting", "line break hyphens", "extra blank lines",
                )
                if (target.isNotEmpty() && target.length <= 80 && normalize(target) !in genericExclusions &&
                    target.split(Regex("\\s+")).size <= 6
                ) {
                    return RuleMapResult.Success(
                        listOf(
                            RuleRecipe(
                                title = "Remove \"${preview(target)}\"",
                                find = Regex.escape(target),
                                replacement = "",
                                ignoreCase = true,
                                global = true,
                                explanation = "Delete every exact occurrence of the text you named.",
                                source = RuleSource.OFFLINE,
                            ),
                        ),
                    )
                }
            }
        }

        return RuleMapResult.NoMatch(examplePhrases)
    }

    private fun unquote(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length >= 2) {
            val first = trimmed.first()
            val last = trimmed.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return trimmed.substring(1, trimmed.length - 1)
            }
        }
        return trimmed
    }

    private fun preview(value: String): String = if (value.length <= 32) value else value.take(29) + "..."
}
