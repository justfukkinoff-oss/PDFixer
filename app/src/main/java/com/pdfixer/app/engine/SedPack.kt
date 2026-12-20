package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.RuleRecipe
import com.pdfixer.app.domain.model.RuleSource
import java.util.regex.PatternSyntaxException

data class SedPackResult(
    val recipes: List<RuleRecipe>,
    val errors: List<String>,
) {
    val hasErrors: Boolean get() = errors.isNotEmpty()
}

/**
 * Imports and exports simple sed-style rule packs without exposing sed in the
 * main UI. Each line has the form: s/find/replace/flags
 *
 * Supported flags: g (all matches), i (ignore case), m (whole page, line anchors,
 * dot-all). Use \/ for a literal slash in find or replace. Lines starting with #
 * are comments. The find part is a Kotlin/Java regular expression.
 */
object SedPack {

    data class ParsedLine(
        val find: String,
        val replacement: String,
        val global: Boolean,
        val ignoreCase: Boolean,
        val crossLine: Boolean,
    )

    fun import(text: String, origin: RuleSource = RuleSource.PACK): SedPackResult {
        val recipes = ArrayList<RuleRecipe>()
        val errors = ArrayList<String>()
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        var index = 0
        for (rawLine in lines) {
            index += 1
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parsed = parseLine(line)
            if (parsed == null) {
                errors += "Line $index: not a valid s/find/replace/flags rule."
                continue
            }
            if (parsed.find.isEmpty()) {
                errors += "Line $index: search pattern is empty."
                continue
            }
            try {
                Regex(parsed.find)
            } catch (e: PatternSyntaxException) {
                errors += "Line $index: invalid pattern (${e.description ?: "syntax error"})."
                continue
            }
            val compactFind = parsed.find.replace(Regex("\\\\s+"), " ").trim()
            val titleSource = if (parsed.find.length > 36) parsed.find.take(33) + "..." else parsed.find
            recipes += RuleRecipe(
                title = "Pack rule: ${titleSource.ifEmpty { "(empty match)" }}",
                find = parsed.find,
                replacement = parsed.replacement,
                ignoreCase = parsed.ignoreCase,
                crossLine = parsed.crossLine,
                global = parsed.global,
                explanation = "Imported from a rule pack." + if (compactFind.isEmpty()) "" else "",
                source = origin,
            )
        }
        return SedPackResult(recipes, errors)
    }

    /** Parses one s/find/replace/flags line. Returns null when the syntax is malformed. */
    fun parseLine(line: String): ParsedLine? {
        if (line.length < 4 || line[0] != 's') return null
        val delimiter = line[1]
        if (delimiter.isLetterOrDigit() || delimiter == '\\' || delimiter == '\n') return null

        val sections = ArrayList<String>(3)
        val current = StringBuilder()
        var i = 2
        while (i < line.length) {
            val c = line[i]
            if (c == '\\' && i + 1 < line.length) {
                val next = line[i + 1]
                if (next == delimiter) {
                    current.append(delimiter)
                } else {
                    current.append('\\').append(next)
                }
                i += 2
                continue
            }
            if (c == delimiter) {
                sections += current.toString()
                current.clear()
                if (sections.size == 2) {
                    // Everything after the third delimiter is flags.
                    val flags = line.substring(i + 1)
                    if (!validateFlags(flags)) return null
                    return ParsedLine(
                        find = sections[0],
                        replacement = sections[1],
                        global = flags.contains('g'),
                        ignoreCase = flags.contains('i'),
                        crossLine = flags.contains('m'),
                    )
                }
                i += 1
                continue
            }
            current.append(c)
            i += 1
        }
        return null
    }

    private fun validateFlags(flags: String): Boolean = flags.all { it == 'g' || it == 'i' || it == 'm' }

    /** Exports recipes as a readable s/find/replace/flags pack. */
    fun export(recipes: List<RuleRecipe>): String = buildString {
        appendLine("# PDFixer rule pack")
        appendLine("# Format: s/find/replace/flags   flags: g = all, i = ignore case, m = whole page")
        appendLine("# Escape a slash as \\/. The find part is a regular expression.")
        for (recipe in recipes) {
            append("s/")
            append(escapeDelimiter(recipe.find))
            append("/")
            append(escapeDelimiter(recipe.replacement))
            append("/")
            if (recipe.global) append("g")
            if (recipe.ignoreCase) append("i")
            if (recipe.crossLine) append("m")
            appendLine()
        }
    }

    private fun escapeDelimiter(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                // Keep existing escapes intact, except an escaped delimiter which
                // must be normalized for the export delimiter.
                val next = value[i + 1]
                if (next == '/') append("\\/") else append('\\').append(next)
                i += 2
                continue
            }
            if (c == '/') append("\\/") else append(c)
            i += 1
        }
    }
}
