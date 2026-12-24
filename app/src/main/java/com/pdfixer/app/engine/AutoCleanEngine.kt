package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrSegment
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import kotlin.math.abs

/** Location of a suspect token in the working document for batch review/replace. */
data class TokenLocation(
    val pageIndex: Int,
    val lineId: String,
    val wordId: String?,
)

/** Deduplicated anomaly entry grouped across the entire document. */
data class ReviewQueueItem(
    val normalizedToken: String,
    val sampleText: String,
    val count: Int,
    val avgConfidence: Float?,
    val locations: List<TokenLocation>,
)

/** Summary counts produced by one run of [AutoCleanEngine.run]. */
data class AutoCleanSummary(
    val flaggedHeaderFooterLines: Int = 0,
    val normalizedTokens: Int = 0,
    val borderPipesRemoved: Int = 0,
    val numericSwapsFixed: Int = 0,
    val consensusFixes: Int = 0,
    val hyphenJoins: Int = 0,
    val changedPages: Int = 0,
) {
    val totalFixes: Int
        get() = flaggedHeaderFooterLines + normalizedTokens + borderPipesRemoved +
            numericSwapsFixed + consensusFixes + hyphenJoins
}

data class AutoCleanResult(
    val pages: List<PdfPage>,
    val summary: AutoCleanSummary,
    val reviewQueue: List<ReviewQueueItem>,
)

data class AutoCleanConfig(
    val headerBandMaxY: Float = 0.14f,
    val footerBandMinY: Float = 0.86f,
    val yBandStep: Float = 0.02f,
    val minPagesForHeaderFooter: Int = 3,
    val headerFooterRatio: Float = 0.50f,
    val minCanonicalCount: Int = 5,
    val maxRareCount: Int = 3,
    val minConsensusRatio: Int = 3,
    val maxWeightedEditDistance: Float = 1.25f,
    val lowConfidenceThreshold: Float = 0.75f,
)

/**
 * Pure Kotlin, zero-dependency, non-LLM automated cleanup pipeline designed for
 * long scanned PDFs (100+ pages). Every pass operates non-destructively or
 * in-place on [OcrWord] tokens so bounding boxes and segment geometry remain intact.
 */
object AutoCleanEngine {

    private val DIGIT_RUN = Regex("\\d+")
    private val WHITESPACE_RUN = Regex("\\s+")
    private val LEADING_PIPES = Regex("^\\|+")
    private val TRAILING_PIPES = Regex("\\|+$")
    private val CURRENCY_PREFIX = setOf('$', '€', '£', '¥')
    private val NUMERIC_PUNCT = setOf('.', ',', '/', '-', ':', '%', '(', ')', '+', '$', '€', '£', '¥')
    private val LOOKALIKE_TO_DIGIT = mapOf(
        'O' to '0',
        'o' to '0',
        'I' to '1',
        'l' to '1',
        'S' to '5',
        'B' to '8',
    )
    private val WORD_CORE_REGEX = Regex("^([^A-Za-z0-9]*)([A-Za-z0-9]+(?:['’][A-Za-z]+)?)([^A-Za-z0-9]*)$")

    private val SINGLE_CHAR_CONFUSION_GROUPS: List<Set<Char>> = listOf(
        setOf('1', 'l', 'i'),
        setOf('0', 'o'),
        setOf('5', 's'),
        setOf('8', 'b'),
        setOf('6', 'g'),
        setOf('2', 'z'),
    )

    private val MULTI_CHAR_CONFUSIONS: List<Pair<String, String>> = listOf(
        "rn" to "m",
        "m" to "rn",
        "cl" to "d",
        "d" to "cl",
        "vv" to "w",
        "w" to "vv",
        "ii" to "u",
        "u" to "ii",
    )

    private const val SINGLE_CONFUSION_COST = 0.25f
    private const val MULTI_CONFUSION_COST = 0.35f
    private const val DEFAULT_EDIT_COST = 1.0f

    /** Runs the full deterministic cleanup pipeline and builds the deduplicated review queue. */
    fun run(
        pages: List<PdfPage>,
        config: AutoCleanConfig = AutoCleanConfig(),
        spellchecker: Spellchecker = Spellchecker.default(),
    ): AutoCleanResult {
        if (pages.isEmpty()) {
            return AutoCleanResult(emptyList(), AutoCleanSummary(), emptyList())
        }

        val hfResult = detectHeadersAndFooters(pages, config)
        val detResult = applyDeterministicTokenFixes(hfResult.first)
        val hyphenResult = dehyphenatePages(detResult.pages)
        val consensusResult = applyConsensusCorrection(hyphenResult.pages, config)
        val reviewQueue = buildReviewQueue(consensusResult.pages, config, spellchecker)

        var changedPages = 0
        for (i in pages.indices) {
            if (pages[i] != consensusResult.pages[i]) {
                changedPages += 1
            }
        }

        val summary = AutoCleanSummary(
            flaggedHeaderFooterLines = hfResult.second,
            normalizedTokens = detResult.normalizedTokens,
            borderPipesRemoved = detResult.borderPipesRemoved,
            numericSwapsFixed = detResult.numericSwapsFixed,
            consensusFixes = consensusResult.fixedCount,
            hyphenJoins = hyphenResult.changedLines,
            changedPages = changedPages,
        )
        return AutoCleanResult(consensusResult.pages, summary, reviewQueue)
    }

    // ---------------------------------------------------------------------
    // 1. Cross-page header / footer detection
    // ---------------------------------------------------------------------

    /**
     * Groups lines in the top/bottom normalized `y` bands across pages (masking
     * digits so "Page 12" and "Page 13" match) and flags lines repeating on
     * strictly more than [AutoCleanConfig.headerFooterRatio] of pages.
     * Non-destructive: text, words, segments, and bounding boxes stay intact.
     */
    fun detectHeadersAndFooters(
        pages: List<PdfPage>,
        config: AutoCleanConfig = AutoCleanConfig(),
    ): Pair<List<PdfPage>, Int> {
        if (pages.size < config.minPagesForHeaderFooter) {
            return pages to 0
        }

        val patternPages = HashMap<BandKey, MutableSet<Int>>()
        for (page in pages) {
            for (line in page.lines) {
                if (line.text.isBlank()) continue
                val key = headerFooterKey(line, config) ?: continue
                patternPages.getOrPut(key) { HashSet() }.add(page.index)
            }
        }

        val flaggedKeys = HashSet<BandKey>()
        val totalPages = pages.size
        for ((key, pageSet) in patternPages) {
            if (pageSet.size > totalPages * config.headerFooterRatio) {
                flaggedKeys += key
            }
        }

        if (flaggedKeys.isEmpty()) return pages to 0

        var flaggedCount = 0
        val out = pages.map { page ->
            var touched = false
            val lines = page.lines.map { line ->
                val key = headerFooterKey(line, config)
                val isHf = key != null && key in flaggedKeys
                if (isHf != line.isHeaderFooter) {
                    touched = true
                    if (isHf) flaggedCount += 1
                    line.copy(isHeaderFooter = isHf)
                } else {
                    line
                }
            }
            if (touched) page.copy(lines = lines) else page
        }
        return out to flaggedCount
    }

    private fun headerFooterKey(line: OcrLine, config: AutoCleanConfig): BandKey? {
        if (!line.box.isUsable()) return null
        val centerY = (line.box.top + line.box.bottom) / 2f
        val inBand = centerY <= config.headerBandMaxY || centerY >= config.footerBandMinY
        if (!inBand) return null
        val band = (centerY / config.yBandStep).toInt()
        val pattern = normalizeHeaderFooterPattern(line.text)
        if (pattern.isEmpty()) return null
        return BandKey(band, pattern)
    }

    private data class BandKey(val band: Int, val pattern: String)

    /** Masks digits and normalizes whitespace/casing so "Page 12" and "Page 13" match. */
    fun normalizeHeaderFooterPattern(text: String): String =
        text.trim()
            .lowercase()
            .replace(DIGIT_RUN, "#")
            .replace(WHITESPACE_RUN, " ")

    // ---------------------------------------------------------------------
    // 2. Context-aware deterministic token passes
    // ---------------------------------------------------------------------

    internal data class DeterministicOutcome(
        val pages: List<PdfPage>,
        val normalizedTokens: Int,
        val borderPipesRemoved: Int,
        val numericSwapsFixed: Int,
    )

    internal fun applyDeterministicTokenFixes(pages: List<PdfPage>): DeterministicOutcome {
        var normalizedTokens = 0
        var borderPipesRemoved = 0
        var numericSwapsFixed = 0

        val out = pages.map { page ->
            val lines = page.lines.map { line ->
                val words = line.safeWords()
                if (words.isNotEmpty()) {
                    val newWords = ArrayList<OcrWord>(words.size)
                    for (word in words) {
                        val fixed = fixSingleToken(word.text)
                        normalizedTokens += fixed.normalized
                        borderPipesRemoved += fixed.pipeRemoved
                        numericSwapsFixed += fixed.numericFixed
                        if (fixed.text.isNotEmpty()) {
                            newWords += if (fixed.text == word.text) word else word.copy(text = fixed.text)
                        }
                    }
                    if (newWords != words) {
                        val rebuiltSegments = rebuildSegmentsFromWords(line.safeSegments(), newWords)
                        val rebuiltText = newWords.joinToString(" ") { it.text }
                        line.copy(text = rebuiltText, words = newWords, segments = rebuiltSegments)
                    } else {
                        line
                    }
                } else {
                    val rawTokens = line.text.split(WHITESPACE_RUN).filter { it.isNotEmpty() }
                    if (rawTokens.isEmpty()) {
                        line
                    } else {
                        val fixedTokens = ArrayList<String>(rawTokens.size)
                        for (token in rawTokens) {
                            val fixed = fixSingleToken(token)
                            normalizedTokens += fixed.normalized
                            borderPipesRemoved += fixed.pipeRemoved
                            numericSwapsFixed += fixed.numericFixed
                            if (fixed.text.isNotEmpty()) fixedTokens += fixed.text
                        }
                        val nextText = fixedTokens.joinToString(" ")
                        if (nextText != line.text) line.copy(text = nextText) else line
                    }
                }
            }
            if (lines != page.lines) page.copy(lines = lines) else page
        }
        return DeterministicOutcome(out, normalizedTokens, borderPipesRemoved, numericSwapsFixed)
    }

    internal data class TokenFix(
        val text: String,
        val normalized: Int,
        val pipeRemoved: Int,
        val numericFixed: Int,
    )

    internal fun fixSingleToken(raw: String): TokenFix {
        var current = CleanupEngine.fixEncodingAndLigatures(raw)
        val normalized = if (current != raw) 1 else 0

        val afterPipes = stripBorderPipes(current)
        val pipeRemoved = if (afterPipes != current) 1 else 0
        current = afterPipes

        if (current.isEmpty()) {
            return TokenFix("", normalized, pipeRemoved, 0)
        }

        val afterNumeric = fixNumericLookalikes(current)
        val numericFixed = if (afterNumeric != current) 1 else 0
        current = afterNumeric

        return TokenFix(current, normalized, pipeRemoved, numericFixed)
    }

    private fun stripBorderPipes(token: String): String {
        if (!token.startsWith('|') && !token.endsWith('|')) return token
        return token.replace(LEADING_PIPES, "").replace(TRAILING_PIPES, "")
    }

    /**
     * Repairs OCR letter-for-digit substitutions inside currency, year, date, and
     * numeric tokens (e.g., `$1O0.00` -> `$100.00`, `2O24` -> `2024`, `01/l5/2O24` -> `01/15/2024`).
     * Requires at least one real digit or currency prefix and only swappable characters
     * so normal English words like `SO`, `IO`, or `Bill` are never altered.
     */
    fun fixNumericLookalikes(token: String): String {
        if (token.length < 2) return token
        val hasCurrencyPrefix = token[0] in CURRENCY_PREFIX
        var realDigitCount = 0
        var lookalikeCount = 0
        for (c in token) {
            when {
                c in '0'..'9' -> realDigitCount += 1
                c in LOOKALIKE_TO_DIGIT -> lookalikeCount += 1
                c in NUMERIC_PUNCT -> Unit
                else -> return token
            }
        }
        if (lookalikeCount == 0) return token
        if (!hasCurrencyPrefix && realDigitCount == 0) return token
        if (hasCurrencyPrefix && realDigitCount == 0 && lookalikeCount < 2) return token

        return buildString(token.length) {
            for (c in token) {
                append(LOOKALIKE_TO_DIGIT[c] ?: c)
            }
        }
    }

    private fun dehyphenatePages(pages: List<PdfPage>): CleanupOutcome {
        var changedPages = 0
        var changedLines = 0
        val out = pages.map { page ->
            val result = CleanupEngine.joinHyphenatedLines(page)
            if (result.changedLines > 0) {
                changedPages += 1
                changedLines += result.changedLines
                page.copy(lines = result.lines)
            } else {
                page
            }
        }
        return CleanupOutcome(out, changedPages, changedLines)
    }

    // ---------------------------------------------------------------------
    // 3. Document-wide consensus self-correction with OCR confusion matrix
    // ---------------------------------------------------------------------

    internal data class ConsensusOutcome(
        val pages: List<PdfPage>,
        val fixedCount: Int,
        val replacements: Map<String, String>,
    )

    internal fun applyConsensusCorrection(
        pages: List<PdfPage>,
        config: AutoCleanConfig = AutoCleanConfig(),
    ): ConsensusOutcome {
        val frequencies = buildWordFrequencyMap(pages)
        val canonical = frequencies.entries
            .filter { (word, count) ->
                word.length >= 4 && count >= config.minCanonicalCount && word.any { it.isLetter() }
            }
            .sortedByDescending { it.value }

        if (canonical.isEmpty()) return ConsensusOutcome(pages, 0, emptyMap())

        val corrections = HashMap<String, String>()
        for ((token, rareCount) in frequencies) {
            if (token.length < 4 || rareCount > config.maxRareCount) continue
            if (token.all { it.isDigit() }) continue
            var bestCandidate: String? = null
            var bestDistance = config.maxWeightedEditDistance + 0.0001f
            var bestCount = 0
            for ((cand, candCount) in canonical) {
                if (cand == token) continue
                if (candCount < rareCount * config.minConsensusRatio) continue
                if (abs(cand.length - token.length) > 2) continue
                val dist = ocrWeightedDistance(token, cand)
                if (dist <= config.maxWeightedEditDistance &&
                    (dist < bestDistance - 0.001f || (abs(dist - bestDistance) <= 0.001f && candCount > bestCount))
                ) {
                    bestDistance = dist
                    bestCandidate = cand
                    bestCount = candCount
                }
            }
            if (bestCandidate != null) {
                corrections[token] = bestCandidate
            }
        }

        if (corrections.isEmpty()) return ConsensusOutcome(pages, 0, emptyMap())

        var fixedCount = 0
        val out = pages.map { page ->
            val lines = page.lines.map { line ->
                val words = line.safeWords()
                if (words.isNotEmpty()) {
                    var lineChanged = false
                    val newWords = words.map { word ->
                        val updated = applyCorrectionToToken(word.text, corrections)
                        if (updated != word.text) {
                            fixedCount += 1
                            lineChanged = true
                            word.copy(text = updated)
                        } else {
                            word
                        }
                    }
                    if (lineChanged) {
                        val rebuiltSegments = rebuildSegmentsFromWords(line.safeSegments(), newWords)
                        line.copy(
                            text = newWords.joinToString(" ") { it.text },
                            words = newWords,
                            segments = rebuiltSegments,
                        )
                    } else {
                        line
                    }
                } else {
                    var lineChanged = false
                    val tokens = line.text.split(WHITESPACE_RUN)
                    val newTokens = tokens.map { tok ->
                        val updated = applyCorrectionToToken(tok, corrections)
                        if (updated != tok) {
                            fixedCount += 1
                            lineChanged = true
                        }
                        updated
                    }
                    if (lineChanged) line.copy(text = newTokens.joinToString(" ")) else line
                }
            }
            if (lines != page.lines) page.copy(lines = lines) else page
        }
        return ConsensusOutcome(out, fixedCount, corrections)
    }

    /** Counts case-insensitive word frequencies across all pages in the document. */
    fun buildWordFrequencyMap(pages: List<PdfPage>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (page in pages) {
            for (line in page.lines) {
                val words = line.safeWords()
                if (words.isNotEmpty()) {
                    for (word in words) {
                        val core = extractCoreWord(word.text) ?: continue
                        val key = core.lowercase()
                        counts[key] = (counts[key] ?: 0) + 1
                    }
                } else {
                    for (tok in line.text.split(WHITESPACE_RUN)) {
                        val core = extractCoreWord(tok) ?: continue
                        val key = core.lowercase()
                        counts[key] = (counts[key] ?: 0) + 1
                    }
                }
            }
        }
        return counts
    }

    /**
     * Weighted Levenshtein distance with low costs for classic OCR confusions:
     * `rn`<->`m`, `cl`<->`d`, `vv`<->`w`, `ii`<->`u`, and `1`/`l`/`I`, `0`/`O`, `5`/`S`, `8`/`B`.
     */
    fun ocrWeightedDistance(source: String, target: String): Float {
        val a = source.lowercase()
        val b = target.lowercase()
        if (a == b) return 0f
        val n = a.length
        val m = b.length
        val dp = Array(n + 1) { FloatArray(m + 1) }
        for (i in 1..n) dp[i][0] = i * DEFAULT_EDIT_COST
        for (j in 1..m) dp[0][j] = j * DEFAULT_EDIT_COST

        for (i in 1..n) {
            for (j in 1..m) {
                val subCost = when {
                    a[i - 1] == b[j - 1] -> 0f
                    isConfusableChar(a[i - 1], b[j - 1]) -> SINGLE_CONFUSION_COST
                    else -> DEFAULT_EDIT_COST
                }
                var best = minOf(
                    dp[i - 1][j] + DEFAULT_EDIT_COST,
                    dp[i][j - 1] + DEFAULT_EDIT_COST,
                    dp[i - 1][j - 1] + subCost,
                )
                if (i >= 2 && j >= 2 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, dp[i - 2][j - 2] + 0.5f)
                }
                for ((from, to) in MULTI_CHAR_CONFUSIONS) {
                    if (i >= from.length && j >= to.length &&
                        a.regionMatches(i - from.length, from, 0, from.length) &&
                        b.regionMatches(j - to.length, to, 0, to.length)
                    ) {
                        best = minOf(best, dp[i - from.length][j - to.length] + MULTI_CONFUSION_COST)
                    }
                }
                dp[i][j] = best
            }
        }
        return dp[n][m]
    }

    private fun isConfusableChar(c1: Char, c2: Char): Boolean =
        SINGLE_CHAR_CONFUSION_GROUPS.any { c1 in it && c2 in it }

    private fun extractCoreWord(token: String): String? {
        val match = WORD_CORE_REGEX.matchEntire(token.trim()) ?: return null
        return match.groupValues[2].takeIf { it.isNotEmpty() }
    }

    private fun applyCorrectionToToken(token: String, corrections: Map<String, String>): String {
        val match = WORD_CORE_REGEX.matchEntire(token) ?: return token
        val prefix = match.groupValues[1]
        val core = match.groupValues[2]
        val suffix = match.groupValues[3]
        val targetLower = corrections[core.lowercase()] ?: return token
        val cased = applyCasePattern(core, targetLower)
        return prefix + cased + suffix
    }

    private fun applyCasePattern(original: String, targetLower: String): String {
        val letters = original.filter { it.isLetter() }
        return when {
            letters.isNotEmpty() && letters.all { it.isUpperCase() } -> targetLower.uppercase()
            original.firstOrNull()?.isUpperCase() == true ->
                targetLower.replaceFirstChar { it.uppercaseChar() }
            else -> targetLower
        }
    }

    // ---------------------------------------------------------------------
    // 4. Deduplicated anomaly / review queue & batch replacement
    // ---------------------------------------------------------------------

    /**
     * Collects unresolved low-confidence or rare suspect tokens across all pages,
     * deduplicated by normalized token with occurrence counts and page/word IDs.
     */
    fun buildReviewQueue(
        pages: List<PdfPage>,
        config: AutoCleanConfig = AutoCleanConfig(),
        spellchecker: Spellchecker = Spellchecker.default(),
    ): List<ReviewQueueItem> {
        val frequencies = buildWordFrequencyMap(pages)

        data class Bucket(
            val sampleText: String,
            val locations: MutableList<TokenLocation>,
            var confidenceSum: Float,
            var confidenceCount: Int,
        )

        val buckets = LinkedHashMap<String, Bucket>()

        fun record(token: String, pageIndex: Int, lineId: String, wordId: String?, confidence: Float?) {
            val core = extractCoreWord(token) ?: return
            if (core.length < 3) return
            val normalized = core.lowercase()
            val freq = frequencies[normalized] ?: 0
            val isLowConfidence = confidence != null && confidence < config.lowConfidenceThreshold
            val isAllCaps = core.all { !it.isLetter() || it.isUpperCase() } && core.any { it.isLetter() }
            val isRareUnknown = core.all { it.isLetter() } &&
                !isAllCaps &&
                freq <= config.maxRareCount &&
                !spellchecker.isKnown(normalized)

            if (!isLowConfidence && !isRareUnknown) return

            val bucket = buckets.getOrPut(normalized) {
                Bucket(core, ArrayList(), 0f, 0)
            }
            bucket.locations += TokenLocation(pageIndex, lineId, wordId)
            if (confidence != null) {
                bucket.confidenceSum += confidence
                bucket.confidenceCount += 1
            }
        }

        for (page in pages) {
            for (line in page.lines) {
                val words = line.safeWords()
                if (words.isNotEmpty()) {
                    for (word in words) {
                        record(word.text, page.index, line.id, word.id, word.confidence)
                    }
                } else {
                    for (tok in line.text.split(WHITESPACE_RUN)) {
                        record(tok, page.index, line.id, null, null)
                    }
                }
            }
        }

        return buckets.entries.map { (normalized, bucket) ->
            val avgConf = if (bucket.confidenceCount > 0) bucket.confidenceSum / bucket.confidenceCount else null
            ReviewQueueItem(
                normalizedToken = normalized,
                sampleText = bucket.sampleText,
                count = bucket.locations.size,
                avgConfidence = avgConf,
                locations = bucket.locations,
            )
        }.sortedWith(
            compareByDescending<ReviewQueueItem> { it.count }
                .thenBy { it.avgConfidence ?: Float.MAX_VALUE }
                .thenBy { it.normalizedToken },
        )
    }

    /**
     * Batch-replaces every occurrence of [normalizedToken] across all pages in-place
     * on [OcrWord] tokens (and line text when word tokens are absent), preserving boxes.
     */
    fun batchReplaceToken(
        pages: List<PdfPage>,
        normalizedToken: String,
        replacement: String,
    ): Pair<List<PdfPage>, Int> {
        val target = normalizedToken.trim().lowercase()
        if (target.isEmpty()) return pages to 0
        val replacements = mapOf(target to replacement)
        var replaced = 0

        val out = pages.map { page ->
            val lines = page.lines.map { line ->
                val words = line.safeWords()
                if (words.isNotEmpty()) {
                    var lineChanged = false
                    val newWords = words.map { word ->
                        val updated = applyCorrectionToToken(word.text, replacements)
                        if (updated != word.text) {
                            replaced += 1
                            lineChanged = true
                            word.copy(text = updated)
                        } else {
                            word
                        }
                    }
                    if (lineChanged) {
                        val rebuiltSegments = rebuildSegmentsFromWords(line.safeSegments(), newWords)
                        line.copy(
                            text = newWords.joinToString(" ") { it.text },
                            words = newWords,
                            segments = rebuiltSegments,
                        )
                    } else {
                        line
                    }
                } else {
                    var lineChanged = false
                    val tokens = line.text.split(WHITESPACE_RUN)
                    val newTokens = tokens.map { tok ->
                        val updated = applyCorrectionToToken(tok, replacements)
                        if (updated != tok) {
                            replaced += 1
                            lineChanged = true
                        }
                        updated
                    }
                    if (lineChanged) line.copy(text = newTokens.joinToString(" ")) else line
                }
            }
            if (lines != page.lines) page.copy(lines = lines) else page
        }
        return out to replaced
    }

    private fun rebuildSegmentsFromWords(
        oldSegments: List<OcrSegment>,
        newWords: List<OcrWord>,
    ): List<OcrSegment> {
        if (oldSegments.isEmpty()) return emptyList()
        val wordsById = newWords.associateBy { it.id }
        return oldSegments.map { seg ->
            val oldSegWords = seg.safeWords()
            if (oldSegWords.isEmpty()) {
                seg
            } else {
                val updatedSegWords = oldSegWords.mapNotNull { wordsById[it.id] }
                if (updatedSegWords.isEmpty()) {
                    seg.copy(text = "", words = emptyList())
                } else {
                    seg.copy(
                        text = updatedSegWords.joinToString(" ") { it.text },
                        words = updatedSegWords,
                    )
                }
            }
        }.filter { it.text.isNotEmpty() || it.safeWords().isNotEmpty() }
    }
}
