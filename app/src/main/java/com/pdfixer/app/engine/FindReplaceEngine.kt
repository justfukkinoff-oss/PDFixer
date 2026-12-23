package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import java.util.regex.PatternSyntaxException

data class FindOptions(
    val find: String = "",
    val replaceWith: String = "",
    val matchCase: Boolean = false,
    val wholeWord: Boolean = false,
    val regex: Boolean = false,
)

/** Familiar find and replace behavior, shared by the UI and unit tests. */
object FindReplaceEngine {

    /** Returns null when the pattern is valid, otherwise a short user-facing message. */
    fun findError(options: FindOptions): String? {
        if (options.find.isEmpty() || !options.regex) return null
        return try {
            compile(options)
            null
        } catch (e: PatternSyntaxException) {
            e.description ?: "Invalid pattern"
        }
    }

    fun compile(options: FindOptions): Regex {
        var pattern = if (options.regex) options.find else Regex.escape(options.find)
        if (options.wholeWord) pattern = "\\b(?:$pattern)\\b"
        val flags = if (options.matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
        return Regex(pattern, flags)
    }

    fun count(text: String, options: FindOptions): Int {
        if (options.find.isEmpty() || text.isEmpty() || findError(options) != null) return 0
        return compile(options).findAll(text).count()
    }

    fun countInPages(pages: List<PdfPage>, options: FindOptions, targetIndices: Set<Int>? = null): Int =
        pages.sumOf { page ->
            if (targetIndices != null && page.index !in targetIndices) 0
            else count(page.text(), options)
        }

    /** Replaces all matches in plain text. Throws PatternSyntaxException for a bad regex. */
    fun replaceAll(text: String, options: FindOptions): String {
        if (options.find.isEmpty() || text.isEmpty()) return text
        val regex = compile(options)
        val replacement = if (options.regex) options.replaceWith else Regex.escapeReplacement(options.replaceWith)
        return regex.replace(text, replacement)
    }

    /** Replaces only the first match in plain text. */
    fun replaceFirst(text: String, options: FindOptions): String {
        if (options.find.isEmpty() || text.isEmpty() || findError(options) != null) return text
        val regex = compile(options)
        if (regex.find(text) == null) return text
        val replacement = if (options.regex) options.replaceWith else Regex.escapeReplacement(options.replaceWith)
        return regex.replaceFirst(text, replacement)
    }

    /**
     * Replaces all matches on the selected pages. Every new word keeps the scan
     * anchor of the word it replaces, also when the line count changes.
     */
    fun replaceInPages(
        pages: List<PdfPage>,
        options: FindOptions,
        targetIndices: Set<Int>? = null,
    ): FindReplaceOutcome {
        if (options.find.isEmpty() || findError(options) != null) {
            return FindReplaceOutcome(pages, 0, 0)
        }
        var replacements = 0
        var changedPages = 0
        val out = pages.map { page ->
            if (targetIndices != null && page.index !in targetIndices) return@map page
            val before = page.text()
            val matches = count(before, options)
            if (matches == 0) return@map page
            val after = replaceAll(before, options)
            if (after == before) return@map page
            replacements += matches
            changedPages += 1
            val (lines, fallback) = CleanupEngine.remapLines(
                page.index,
                page.lines,
                after,
                page.layoutFallback,
                page.isRedactionMode,
            )
            page.copy(lines = lines, layoutFallback = fallback)
        }
        return FindReplaceOutcome(out, changedPages, replacements)
    }

    /** Exact, case-sensitive replacement used by the selection menu. */
    fun replaceLiteralInPages(
        pages: List<PdfPage>,
        find: String,
        replacement: String,
        targetIndices: Set<Int>? = null,
    ): FindReplaceOutcome {
        if (find.isEmpty()) return FindReplaceOutcome(pages, 0, 0)
        val pattern = Regex(Regex.escape(find))
        val escapedReplacement = Regex.escapeReplacement(replacement)
        var replacements = 0
        var changedPages = 0
        val out = pages.map { page ->
            if (targetIndices != null && page.index !in targetIndices) return@map page
            val before = page.text()
            val matches = pattern.findAll(before).count()
            if (matches == 0) return@map page
            val after = pattern.replace(before, escapedReplacement)
            if (after == before) return@map page
            replacements += matches
            changedPages += 1
            val (lines, fallback) = CleanupEngine.remapLines(
                page.index,
                page.lines,
                after,
                page.layoutFallback,
                page.isRedactionMode,
            )
            page.copy(lines = lines, layoutFallback = fallback)
        }
        return FindReplaceOutcome(out, changedPages, replacements)
    }
}

data class FindReplaceOutcome(
    val pages: List<PdfPage>,
    val changedPages: Int,
    val replacements: Int,
)
