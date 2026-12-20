package com.pdfixer.app.engine

/** A suspect word and its character range inside one line of text. */
data class SuspectSpan(val start: Int, val end: Int, val word: String)

/**
 * Offline suspect-word highlighter. It is deliberately tolerant: unknown words
 * are highlighted as suspects, not auto-corrected. A compact built-in word list
 * keeps the app small and works without a network connection.
 */
class Spellchecker(lexicon: Set<String> = defaultLexicon()) {

    private val words: Set<String> = lexicon.map { it.lowercase() }.toHashSet()

    private val tokenRegex = Regex("[A-Za-z]+(?:['’][A-Za-z]+)?")

    fun suspects(text: String): List<SuspectSpan> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<SuspectSpan>()
        for (match in tokenRegex.findAll(text)) {
            val word = match.value
            if (word.length < 3) continue
            if (word.all { it.isUpperCase() }) continue // acronyms are usually intentional
            val normalized = word.lowercase().replace('’', '\'')
            if (!isKnown(normalized)) {
                out += SuspectSpan(match.range.first, match.range.last + 1, word)
            }
        }
        return out
    }

    fun suspectWords(text: String): List<String> = suspects(text).map { it.word }.distinct()

    fun isKnown(raw: String): Boolean {
        val word = raw.lowercase().replace('’', '\'')
        if (word in words) return true
        if (word.contains('\'')) {
            val base = word.substringBefore('\'')
            val suffix = word.substringAfter('\'')
            val suffixOk = suffix in setOf("s", "t", "re", "ve", "ll", "d", "m")
            if (suffixOk && isKnown(base)) return true
            val parts = word.split('\'')
            if (parts.all { it.isNotEmpty() && isKnown(it) }) return true
        }
        if (word.endsWith("s") && word.length > 3) {
            val base = word.dropLast(1)
            if (base in words) return true
            if (base.endsWith("ie") && base.dropLast(2) + "y" in words) return true
        }
        if (word.endsWith("es") && word.length > 4) {
            val base = word.dropLast(2)
            if (base in words || base + "e" in words) return true
        }
        if (word.endsWith("ed") && word.length > 4) {
            val stem = word.dropLast(2)
            if (stem in words || stem + "e" in words || stem + "d" in words) return true
            if (stem.length > 2 && stem.last() == stem[stem.length - 2] && stem.dropLast(1) in words) return true
            if (stem.endsWith("i") && stem.dropLast(1) + "y" in words) return true
        }
        if (word.endsWith("ing") && word.length > 5) {
            val stem = word.dropLast(3)
            if (stem in words || stem + "e" in words) return true
            if (stem.length > 2 && stem.last() == stem[stem.length - 2] && stem.dropLast(1) in words) return true
        }
        if (word.endsWith("ly") && word.length > 4 && word.dropLast(2) in words) return true
        if (word.endsWith("er") && word.length > 4) {
            val stem = word.dropLast(2)
            if (stem in words || stem + "e" in words) return true
            if (stem.length > 2 && stem.last() == stem[stem.length - 2] && stem.dropLast(1) in words) return true
        }
        if (word.endsWith("est") && word.length > 5) {
            val stem = word.dropLast(3)
            if (stem in words || stem + "e" in words) return true
        }
        if (word.endsWith("ness") && word.length > 6 && word.dropLast(4) in words) return true
        if (word.endsWith("ment") && word.length > 6 && word.dropLast(4) in words) return true
        if (word.endsWith("able") && word.length > 6 && word.dropLast(4) in words) return true
        return false
    }

    companion object {
        private val cachedDefault: Spellchecker by lazy { Spellchecker(loadDefaultLexicon()) }

        fun default(): Spellchecker = cachedDefault

        fun defaultLexicon(): Set<String> = loadDefaultLexicon()

        private fun loadDefaultLexicon(): Set<String> {
            val stream = Spellchecker::class.java.classLoader?.getResourceAsStream("lexicon.txt")
                ?: return emptySet()
            return stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.flatMap { it.split(Regex("\\s+")) }
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .toHashSet()
            }
        }
    }
}
