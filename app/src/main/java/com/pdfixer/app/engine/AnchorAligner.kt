package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.normalizedQuadFromBox
import com.pdfixer.app.domain.model.normalizedQuadFromPoints
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Keeps OCR anchors on the scan while text is edited.
 *
 * A page is a sequence of OCR words with their scan boxes. Edited text is
 * aligned to that sequence word by word:
 *  - an edited word keeps the anchor of the OCR word it replaces,
 *  - joined words get the union of their anchors,
 *  - a split word is divided along its anchor between the new words,
 *  - removed words lose their text and their image anchor is unused,
 *  - a word typed between two words takes the free gap between their anchors.
 *
 * No box moves to another part of the page and no text is re-laid out in a new
 * column. A line that is added with no OCR word at all (new text that is not
 * in the scan) is stacked under the last anchored line.
 *
 * The same rules apply to every page. The old single-column fallback and line
 * matching layout are not used.
 */
object AnchorAligner {

    private val TOKEN = Regex("\\S+")
    private const val MAX_RUN = 8
    private const val SAME_ROW_TOLERANCE = 0.6f
    private const val HYPHEN_CHARS = "-\u00AD\u2010\u2011"

    private const val OP_DIAG = 1
    private const val OP_DELETE = 2
    private const val OP_INSERT = 3
    private const val OP_MERGE = 4
    private const val OP_SPLIT = 5

    private data class Anchor(val quad: NormalizedQuad, val box: NormalizedBox)

    private data class OldToken(val text: String, val anchor: Anchor?, val wordLevel: Boolean)

    private data class NewToken(val text: String, val lineIndex: Int)

    private class Placement(val anchors: Array<Anchor?>, val wordLevel: BooleanArray)

    private data class Column(
        val left: Float,
        val right: Float,
        val top: Float,
        val height: Float,
    )

    /** Applies edited line texts to [page], keeping every scan anchor in place. */
    fun applyToPage(page: PdfPage, newLines: List<String>, idPrefix: String = "a"): List<OcrLine> =
        applyToLines(page.lines, newLines, page.index, idPrefix)

    /**
     * Edits one line. Returns one line with the same id, or several lines when
     * the edit adds line breaks. Every word keeps its scan anchor.
     */
    fun editLine(pageIndex: Int, line: OcrLine, newText: String, idPrefix: String = "edit"): List<OcrLine> {
        if (newText == line.text) return listOf(line)
        val parts = newText.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        val result = applyToLines(listOf(line), parts, pageIndex, idPrefix)
        return if (result.size == 1) listOf(result[0].copy(id = line.id)) else result
    }

    /**
     * Replaces the text of [oldLines] with [newLines]. Anchors come from the OCR
     * words of [oldLines]; text matching is used only to pair words in order.
     */
    fun applyToLines(
        oldLines: List<OcrLine>,
        newLines: List<String>,
        pageIndex: Int,
        idPrefix: String = "a",
    ): List<OcrLine> {
        if (newLines.isEmpty()) return emptyList()
        if (oldLines.size == newLines.size && oldLines.indices.all { oldLines[it].text == newLines[it] }) {
            return oldLines
        }
        val oldTokens = buildOldTokens(oldLines)
        // A page with no OCR geometry at all (a blank scan, for example) has
        // nothing to anchor to. This is the only case that lays out lines.
        if (oldTokens.none { it.anchor != null }) {
            return LineLayout.spread(oldLines, newLines, pageIndex, idPrefix)
        }
        val newTokens = ArrayList<NewToken>()
        val tokensByLine = ArrayList<MutableList<Int>>(newLines.size)
        newLines.forEachIndexed { lineIndex, text ->
            val indices = ArrayList<Int>()
            for (match in TOKEN.findAll(text)) {
                indices += newTokens.size
                newTokens += NewToken(match.value, lineIndex)
            }
            tokensByLine += indices
        }
        val placement = alignTokens(oldTokens, newTokens, tokensByLine)

        val built = ArrayList<OcrLine>(newLines.size)
        newLines.forEachIndexed { lineIndex, text ->
            val indices = tokensByLine[lineIndex]
            val words = ArrayList<OcrWord>(indices.size)
            val lineAnchors = ArrayList<Anchor>(indices.size)
            for (index in indices) {
                val anchor = placement.anchors.getOrNull(index) ?: continue
                lineAnchors += anchor
                if (placement.wordLevel.getOrNull(index) == true) {
                    words += OcrWord(
                        text = newTokens[index].text,
                        box = anchor.box,
                        cornerPoints = anchor.quad.points(),
                    )
                }
            }
            val lineAnchor = unionAnchors(lineAnchors)
            val id = "p$pageIndex-$idPrefix-$lineIndex"
            built += if (lineAnchor != null) {
                OcrLine(
                    id = id,
                    text = text,
                    box = lineAnchor.box,
                    words = words,
                    cornerPoints = lineAnchor.quad.points(),
                )
            } else {
                OcrLine(id = id, text = text, box = NormalizedBox(0f, 0f, 0f, 0f))
            }
        }
        return placeLinesWithoutAnchor(built, oldLines)
    }

    /**
     * Places text lines that have no OCR anchor (new text not in the scan) under
     * all anchored lines. Anchored lines are never moved to make room.
     */
    private fun placeLinesWithoutAnchor(lines: List<OcrLine>, oldLines: List<OcrLine>): List<OcrLine> {
        val column = textColumn(oldLines)
        val result = lines.toMutableList()
        var cursorBottom = result.filter { it.box.isUsable() }.maxOfOrNull { it.box.bottom } ?: -1f
        for (index in result.indices) {
            val line = result[index]
            if (line.box.isUsable() || line.text.isBlank()) continue
            val rawTop = if (cursorBottom >= 0f) cursorBottom + 0.004f else column.top
            val top = rawTop.coerceIn(0.005f, max(0.005f, 0.99f - column.height))
            val box = NormalizedBox(
                left = column.left,
                top = top,
                right = column.right,
                bottom = (top + column.height).coerceAtMost(0.995f),
            ).clamped()
            result[index] = line.copy(box = box)
            cursorBottom = box.bottom
        }
        return fillBlankLines(result, oldLines)
    }

    /** Blank lines carry no overlay text. Give each one a nearby anchor so text round trips keep them. */
    private fun fillBlankLines(lines: List<OcrLine>, oldLines: List<OcrLine>): List<OcrLine> {
        if (lines.none { !it.box.isUsable() }) return lines
        val result = lines.toMutableList()
        var previous: OcrLine? = null
        for (index in result.indices) {
            val line = result[index]
            if (line.box.isUsable()) {
                previous = line
                continue
            }
            if (line.text.isNotBlank()) continue
            val oldSame = oldLines.getOrNull(index)?.takeIf { it.box.isUsable() }
            val source = oldSame ?: previous ?: oldLines.firstOrNull { it.box.isUsable() }
            if (source != null) {
                result[index] = line.copy(box = source.box, cornerPoints = source.cornerPoints)
            }
        }
        for (index in result.indices.reversed()) {
            val line = result[index]
            if (line.box.isUsable() || line.text.isNotBlank()) continue
            val next = result.drop(index + 1).firstOrNull { it.box.isUsable() }
            if (next != null) result[index] = line.copy(box = next.box, cornerPoints = next.cornerPoints)
        }
        return result
    }

    private fun textColumn(oldLines: List<OcrLine>): Column {
        val usable = oldLines.filter { it.text.isNotBlank() && it.box.isUsable() }.map { it.box }
        if (usable.isEmpty()) return Column(left = 0.08f, right = 0.92f, top = 0.06f, height = 0.018f)
        val left = usable.minOf { it.left }.coerceIn(0.02f, 0.3f)
        val right = usable.maxOf { it.right }.coerceIn(max(left + 0.2f, 0.5f), 0.98f)
        val top = usable.minOf { it.top }.coerceIn(0.02f, 0.25f)
        val height = usable.map { it.height }.sorted().let { it[it.size / 2] }.coerceIn(0.008f, 0.03f)
        return Column(left = left, right = right, top = top, height = height)
    }

    // ------------------------------------------------------------------
    // Old OCR tokens and anchors
    // ------------------------------------------------------------------

    private fun buildOldTokens(oldLines: List<OcrLine>): List<OldToken> {
        val result = ArrayList<OldToken>()
        for (line in oldLines) {
            val tokens = TOKEN.findAll(line.text).map { it.value }.toList()
            if (tokens.isEmpty()) continue
            val lineAnchor = lineAnchor(line)
            val wordAnchors = ArrayList<Anchor?>()
            if (line.words.isNotEmpty()) {
                for (word in line.words) {
                    val anchor = wordAnchor(word)
                    val count = TOKEN.findAll(word.text).count()
                    repeat(count) { wordAnchors += anchor }
                }
            }
            if (line.words.isNotEmpty() && wordAnchors.size == tokens.size) {
                // Exact word boxes from OCR: each token keeps its own word anchor.
                tokens.forEachIndexed { index, text ->
                    val anchor = wordAnchors[index]
                    result += OldToken(text, anchor ?: lineAnchor, anchor != null)
                }
            } else {
                // No word boxes: the whole line is the anchor. Never invent word boxes.
                for (text in tokens) {
                    result += OldToken(text, lineAnchor, wordLevel = false)
                }
            }
        }
        return result
    }

    private fun lineAnchor(line: OcrLine): Anchor? {
        val quad = line.quad?.takeIf { it.isUsable() } ?: normalizedQuadFromBox(line.box)
        return quad?.let { quadAnchor(it) }
    }

    private fun wordAnchor(word: OcrWord): Anchor? {
        val quad = word.quad?.takeIf { it.isUsable() } ?: normalizedQuadFromBox(word.box)
        return quad?.let { quadAnchor(it) }
    }

    private fun quadAnchor(quad: NormalizedQuad): Anchor? {
        if (!quad.isUsable()) return null
        val box = quad.boundingBox.clamped()
        if (!box.isUsable()) return null
        return Anchor(quad, box)
    }

    private fun axisAnchor(box: NormalizedBox): Anchor? {
        val clamped = box.clamped()
        if (!clamped.isUsable()) return null
        val quad = normalizedQuadFromBox(clamped) ?: return null
        return quadAnchor(quad)
    }

    // ------------------------------------------------------------------
    // Word-by-word alignment
    // ------------------------------------------------------------------

    private fun alignTokens(
        oldTokens: List<OldToken>,
        newTokens: List<NewToken>,
        tokensByLine: List<List<Int>>,
    ): Placement {
        val n = oldTokens.size
        val m = newTokens.size
        val anchors = arrayOfNulls<Anchor>(m)
        val wordLevel = BooleanArray(m)
        if (m == 0) return Placement(anchors, wordLevel)
        if (n == 0) {
            fillInsertedWords(anchors, wordLevel, newTokens, tokensByLine)
            return Placement(anchors, wordLevel)
        }

        val cols = m + 1
        val dp = IntArray((n + 1) * cols)
        val op = ByteArray((n + 1) * cols)
        val arg = ByteArray((n + 1) * cols)
        for (i in 1..n) {
            dp[i * cols] = i
            op[i * cols] = OP_DELETE.toByte()
        }
        for (j in 1..m) {
            dp[j] = j
            op[j] = OP_INSERT.toByte()
        }
        for (i in 1..n) {
            val oldText = oldTokens[i - 1].text
            for (j in 1..m) {
                val newText = newTokens[j - 1].text
                var best = dp[(i - 1) * cols + (j - 1)] + if (oldText == newText) 0 else 1
                var bestOp = OP_DIAG
                var bestArg = 1

                // One new word made from several old words (spaces or a line-break hyphen removed).
                if (newText.length >= 2) {
                    var k = 2
                    while (k <= MAX_RUN && k <= i) {
                        if (joinText(oldTokens, i - k, i) == newText) {
                            val cost = dp[(i - k) * cols + (j - 1)] + 1
                            if (cost < best) {
                                best = cost
                                bestOp = OP_MERGE
                                bestArg = k
                            }
                        }
                        k += 1
                    }
                }
                // One old word split into several new words (a space or hyphen added).
                if (oldText.length >= 2) {
                    var k = 2
                    while (k <= MAX_RUN && k <= j) {
                        if (joinNewText(newTokens, j - k, j) == oldText) {
                            val cost = dp[(i - 1) * cols + (j - k)] + 1
                            if (cost < best) {
                                best = cost
                                bestOp = OP_SPLIT
                                bestArg = k
                            }
                        }
                        k += 1
                    }
                }
                // Remove old word i - 1. On a tie with a substitution, remove
                // first so repeated words stay on their earlier match.
                var cost = dp[(i - 1) * cols + j] + 1
                if (cost < best || (cost == best && bestOp == OP_DIAG)) {
                    best = cost
                    bestOp = OP_DELETE
                    bestArg = 1
                }
                // Insert new word j - 1 with no old word yet.
                cost = dp[i * cols + (j - 1)] + 1
                if (cost < best || (cost == best && bestOp == OP_DIAG)) {
                    best = cost
                    bestOp = OP_INSERT
                    bestArg = 1
                }
                val index = i * cols + j
                dp[index] = best
                op[index] = bestOp.toByte()
                arg[index] = bestArg.toByte()
            }
        }

        val steps = ArrayList<IntArray>()
        var i = n
        var j = m
        while (i > 0 || j > 0) {
            val index = i * cols + j
            val operation = op[index].toInt()
            val count = arg[index].toInt().coerceAtLeast(1)
            when (operation) {
                OP_DIAG -> {
                    if (i <= 0 || j <= 0) break
                    steps += intArrayOf(OP_DIAG, i - 1, j - 1, 1)
                    i -= 1
                    j -= 1
                }
                OP_MERGE -> {
                    if (i < count || j <= 0) break
                    steps += intArrayOf(OP_MERGE, i - count, j - 1, count)
                    i -= count
                    j -= 1
                }
                OP_SPLIT -> {
                    if (j < count || i <= 0) break
                    steps += intArrayOf(OP_SPLIT, i - 1, j - count, count)
                    i -= 1
                    j -= count
                }
                OP_INSERT -> {
                    if (j <= 0) break
                    steps += intArrayOf(OP_INSERT, -1, j - 1, 1)
                    j -= 1
                }
                OP_DELETE -> {
                    if (i <= 0) break
                    steps += intArrayOf(OP_DELETE, i - 1, -1, 1)
                    i -= 1
                }
                else -> {
                    i = 0
                    j = 0
                }
            }
        }
        steps.reverse()

        for (step in steps) {
            when (step[0]) {
                OP_DIAG -> {
                    val oldIndex = step[1]
                    val newIndex = step[2]
                    anchors[newIndex] = oldTokens[oldIndex].anchor
                    wordLevel[newIndex] = oldTokens[oldIndex].wordLevel
                }
                OP_MERGE -> {
                    val oldStart = step[1]
                    val newIndex = step[2]
                    val count = step[3]
                    val range = oldStart until oldStart + count
                    anchors[newIndex] = unionAnchors(range.mapNotNull { oldTokens[it].anchor })
                    wordLevel[newIndex] = range.all { oldTokens[it].wordLevel }
                }
                OP_SPLIT -> {
                    val oldIndex = step[1]
                    val newStart = step[2]
                    val count = step[3]
                    val old = oldTokens[oldIndex]
                    val anchor = old.anchor
                    if (anchor != null) {
                        if (old.wordLevel) {
                            val total = (newStart until newStart + count)
                                .sumOf { newTokens[it].text.length }
                                .coerceAtLeast(1)
                            var consumed = 0
                            for (k in newStart until newStart + count) {
                                val length = newTokens[k].text.length
                                val startFraction = consumed.toFloat() / total
                                consumed += length
                                val endFraction = consumed.toFloat() / total
                                anchors[k] = sliceAnchor(anchor, startFraction, endFraction)
                                wordLevel[k] = true
                            }
                        } else {
                            // A line-level anchor cannot be split into real word boxes.
                            for (k in newStart until newStart + count) {
                                anchors[k] = anchor
                                wordLevel[k] = false
                            }
                        }
                    }
                }
                else -> Unit // Inserted words get their anchor below.
            }
        }
        fillInsertedWords(anchors, wordLevel, newTokens, tokensByLine)
        return Placement(anchors, wordLevel)
    }

    /** Gives inserted words an anchor from their neighbours on the same line. */
    private fun fillInsertedWords(
        anchors: Array<Anchor?>,
        wordLevel: BooleanArray,
        newTokens: List<NewToken>,
        tokensByLine: List<List<Int>>,
    ) {
        val m = anchors.size
        val anchoredLines = HashSet<Int>()
        for (j in 0 until m) {
            if (anchors[j] != null) anchoredLines += newTokens[j].lineIndex
        }
        for (j in 0 until m) {
            if (anchors[j] != null) continue
            val token = newTokens.getOrNull(j) ?: continue
            // A line with no old anchor at all is new text. It is placed under
            // the last anchored line after all words are known.
            if (token.lineIndex !in anchoredLines) continue
            var prevSame = -1
            var k = j - 1
            while (k >= 0 && newTokens[k].lineIndex == token.lineIndex) {
                if (anchors[k] != null) {
                    prevSame = k
                    break
                }
                k -= 1
            }
            var nextSame = -1
            k = j + 1
            while (k < m && newTokens[k].lineIndex == token.lineIndex) {
                if (anchors[k] != null) {
                    nextSame = k
                    break
                }
                k += 1
            }
            var prevAny = -1
            k = j - 1
            while (k >= 0) {
                if (anchors[k] != null) {
                    prevAny = k
                    break
                }
                k -= 1
            }
            var nextAny = -1
            k = j + 1
            while (k < m) {
                if (anchors[k] != null) {
                    nextAny = k
                    break
                }
                k += 1
            }
            val prevSameAnchor = anchors.getOrNull(prevSame)
            val nextSameAnchor = anchors.getOrNull(nextSame)
            val prevAnyAnchor = anchors.getOrNull(prevAny)
            val nextAnyAnchor = anchors.getOrNull(nextAny)
            val sameGap = gapAnchor(prevSameAnchor, nextSameAnchor)
            if (sameGap != null) {
                anchors[j] = sameGap
                wordLevel[j] = wordLevel.getOrNull(prevSame) == true || wordLevel.getOrNull(nextSame) == true
                continue
            }
            val anyGap = gapAnchor(prevAnyAnchor, nextAnyAnchor)
            if (anyGap != null && prevSame == -1 && nextSame == -1) {
                anchors[j] = anyGap
                wordLevel[j] = wordLevel.getOrNull(prevAny) == true || wordLevel.getOrNull(nextAny) == true
                continue
            }
            val chosen = when {
                prevSame >= 0 -> prevSame
                nextSame >= 0 -> nextSame
                prevAny >= 0 -> prevAny
                nextAny >= 0 -> nextAny
                else -> -1
            }
            if (chosen >= 0) {
                anchors[j] = anchors[chosen]
                wordLevel[j] = wordLevel[chosen]
            }
        }
    }

    private fun joinText(tokens: List<OldToken>, from: Int, to: Int): String = buildString {
        for (index in from until to) {
            var text = tokens[index].text
            if (index < to - 1) text = text.trimEnd(*HYPHEN_CHARS.toCharArray())
            append(text)
        }
    }

    private fun joinNewText(tokens: List<NewToken>, from: Int, to: Int): String = buildString {
        for (index in from until to) {
            var text = tokens[index].text
            if (index < to - 1) text = text.trimEnd(*HYPHEN_CHARS.toCharArray())
            append(text)
        }
    }

    // ------------------------------------------------------------------
    // Anchor geometry
    // ------------------------------------------------------------------

    private fun sliceAnchor(anchor: Anchor, startFraction: Float, endFraction: Float): Anchor {
        val quad = anchor.quad
        val start = startFraction.coerceIn(0f, 1f)
        val end = endFraction.coerceIn(start, 1f)
        if (end - start < 0.0001f) return anchor
        val ux = quad.topRight.x - quad.topLeft.x
        val uy = quad.topRight.y - quad.topLeft.y
        val vx = quad.bottomLeft.x - quad.topLeft.x
        val vy = quad.bottomLeft.y - quad.topLeft.y
        fun point(along: Float, down: Float) = NormalizedPoint(
            quad.topLeft.x + ux * along + vx * down,
            quad.topLeft.y + uy * along + vy * down,
        )
        val topLeft = if (start <= 0f) quad.topLeft else point(start, 0f)
        val bottomLeft = if (start <= 0f) quad.bottomLeft else point(start, 1f)
        val topRight = if (end >= 1f) quad.topRight else point(end, 0f)
        val bottomRight = if (end >= 1f) quad.bottomRight else point(end, 1f)
        val sliced = normalizedQuadFromPoints(listOf(topLeft, topRight, bottomRight, bottomLeft))
            ?: return anchor
        return quadAnchor(sliced) ?: anchor
    }

    /** Union of several anchors. Collinear same-row quads merge into one tilted quad. */
    private fun unionAnchors(anchors: List<Anchor>): Anchor? {
        val valid = anchors.filter { it.box.isUsable() }
        if (valid.isEmpty()) return null
        if (valid.size == 1) return valid[0]
        val unionBox = NormalizedBox(
            left = valid.minOf { it.box.left },
            top = valid.minOf { it.box.top },
            right = valid.maxOf { it.box.right },
            bottom = valid.maxOf { it.box.bottom },
        ).clamped()
        val first = valid.first().quad
        val ux = first.topRight.x - first.topLeft.x
        val uy = first.topRight.y - first.topLeft.y
        val width = hypot(ux.toDouble(), uy.toDouble()).toFloat()
        if (width > 0.0001f) {
            val dirX = ux / width
            val dirY = uy / width
            val normalX = -dirY
            val normalY = dirX
            val firstCenter = center(first)
            val firstHeight = quadHeight(first)
            val sameRow = valid.all { anchor ->
                val q = anchor.quad
                if (abs(angleDifference(q.rotationRadians, first.rotationRadians)) > 0.09f) {
                    return@all false
                }
                val c = center(q)
                val perpendicular = abs((c.x - firstCenter.x) * normalX + (c.y - firstCenter.y) * normalY)
                perpendicular <= SAME_ROW_TOLERANCE * max(firstHeight, quadHeight(q))
            }
            if (sameRow) {
                val sorted = valid.sortedBy { anchor ->
                    val c = center(anchor.quad)
                    (c.x - firstCenter.x) * dirX + (c.y - firstCenter.y) * dirY
                }
                val left = sorted.first().quad
                val right = sorted.last().quad
                val merged = NormalizedQuad(
                    topLeft = left.topLeft,
                    topRight = right.topRight,
                    bottomRight = right.bottomRight,
                    bottomLeft = left.bottomLeft,
                )
                if (merged.isUsable()) {
                    return quadAnchor(merged) ?: axisAnchor(unionBox)
                }
            }
        }
        return axisAnchor(unionBox)
    }

    /** Free space between the right edge of [left] and the left edge of [right] on one row. */
    private fun gapAnchor(left: Anchor?, right: Anchor?): Anchor? {
        if (left == null || right == null) return null
        val a = left.quad
        val b = right.quad
        val ux = a.topRight.x - a.topLeft.x
        val uy = a.topRight.y - a.topLeft.y
        val widthA = hypot(ux.toDouble(), uy.toDouble()).toFloat()
        if (!(widthA > 0.0001f)) return null
        val dirX = ux / widthA
        val dirY = uy / widthA
        if (abs(angleDifference(a.rotationRadians, b.rotationRadians)) > 0.09f) return null
        val normalX = -dirY
        val normalY = dirX
        val gapX = b.topLeft.x - a.topRight.x
        val gapY = b.topLeft.y - a.topRight.y
        val along = gapX * dirX + gapY * dirY
        val perpendicular = gapX * normalX + gapY * normalY
        if (abs(perpendicular) > SAME_ROW_TOLERANCE * max(quadHeight(a), quadHeight(b))) return null
        if (along < 0.001f) return null
        val gap = normalizedQuadFromPoints(
            listOf(a.topRight, b.topLeft, b.bottomLeft, a.bottomRight),
        ) ?: return null
        return quadAnchor(gap)
    }

    private fun center(quad: NormalizedQuad): NormalizedPoint = NormalizedPoint(
        (quad.topLeft.x + quad.topRight.x + quad.bottomRight.x + quad.bottomLeft.x) / 4f,
        (quad.topLeft.y + quad.topRight.y + quad.bottomRight.y + quad.bottomLeft.y) / 4f,
    )

    private fun quadHeight(quad: NormalizedQuad): Float {
        val vx = quad.bottomLeft.x - quad.topLeft.x
        val vy = quad.bottomLeft.y - quad.topLeft.y
        return hypot(vx.toDouble(), vy.toDouble()).toFloat()
    }

    private fun angleDifference(a: Float, b: Float): Float {
        var d = a - b
        val full = (2 * Math.PI).toFloat()
        while (d > Math.PI.toFloat()) d -= full
        while (d < -Math.PI.toFloat()) d += full
        return d
    }
}
