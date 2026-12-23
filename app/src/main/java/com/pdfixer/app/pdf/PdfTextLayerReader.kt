package com.pdfixer.app.pdf

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.NormalizedPoint
import com.pdfixer.app.domain.model.NormalizedQuad
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.OcrWord
import com.pdfixer.app.domain.model.PdfPoint
import com.pdfixer.app.domain.model.normalizedQuadFromPoints
import com.pdfixer.app.engine.PdfFontMetrics
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Text layer read from a PDFixer export, one entry per page. */
data class PdfTextLayer(val pages: List<PdfTextLayerPage>)

/** One page of a PDFixer export after text layer extraction. */
data class PdfTextLayerPage(
    val widthPt: Float,
    val heightPt: Float,
    val lines: List<OcrLine>,
)

/**
 * Reads the invisible text layer that PDFixer writes into exported PDFs.
 *
 * PDFixer exports already hold the cleaned text as real PDF text, so a PDFixer
 * file that is uploaded again does not need OCR. This reader parses only the
 * small set of PDF structures the writer emits: xref table, trailer, catalog,
 * page tree, font widths, and page content streams. It returns null for files
 * that PDFixer did not write or that use PDF features it does not support, so
 * import can safely fall back to OCR.
 *
 * Pure Kotlin and Java standard library only, so it is unit tested on the JVM.
 */
object PdfTextLayerReader {

    fun read(file: File): PdfTextLayer? {
        if (!file.isFile || file.length() == 0L) return null
        val bytes = try {
            file.readBytes()
        } catch (e: OutOfMemoryError) {
            return null
        } catch (e: Exception) {
            return null
        }
        return read(bytes)
    }

    fun read(bytes: ByteArray): PdfTextLayer? {
        return try {
            val document = PdfDocumentReader(bytes)
            if (!document.isPdfixerExport()) return null
            val pageDicts = document.pageDicts()
            if (pageDicts.isEmpty()) return null
            val pages = ArrayList<PdfTextLayerPage>(pageDicts.size)
            for ((position, dict) in pageDicts.withIndex()) {
                val page = document.readPageText(dict, position + 1) ?: return null
                pages += page
            }
            PdfTextLayer(pages)
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }

}

// -------------------------------------------------------------------------
// Small PDF reader for the PDFixer export structure
// -------------------------------------------------------------------------

private sealed interface PdfValue
private data class PdfNameValue(val name: String) : PdfValue
private data class PdfNumValue(val value: Double) : PdfValue
private data class PdfStrValue(val bytes: ByteArray) : PdfValue
private data class PdfArrayValue(val items: List<PdfValue>) : PdfValue
private data class PdfDictValue(val map: Map<String, PdfValue>) : PdfValue
private data class PdfRefValue(val number: Int, val generation: Int) : PdfValue
private data class PdfBoolValue(val value: Boolean) : PdfValue
private data object PdfNullValue : PdfValue
private data class PdfStreamValue(val dict: PdfDictValue, val bytes: ByteArray) : PdfValue

private fun isPdfWhitespace(byte: Int): Boolean =
    byte == 0 || byte == 9 || byte == 10 || byte == 12 || byte == 13 || byte == 32

private fun isPdfDelimiter(byte: Int): Boolean = when (byte) {
    '('.code, ')'.code, '<'.code, '>'.code, '['.code, ']'.code,
    '{'.code, '}'.code, '/'.code, '%'.code -> true
    else -> false
}

private fun isPdfTokenBreak(byte: Int): Boolean = isPdfWhitespace(byte) || isPdfDelimiter(byte)

private fun hexValue(byte: Int): Int = when (byte) {
    in '0'.code..'9'.code -> byte - '0'.code
    in 'a'.code..'f'.code -> byte - 'a'.code + 10
    in 'A'.code..'F'.code -> byte - 'A'.code + 10
    else -> -1
}

/** Parses PDF tokens (names, strings, numbers, arrays, dicts, references, keywords). */
private class PdfValueParser(private val data: ByteArray, var pos: Int) {

    fun peekByte(): Int = if (pos < data.size) data[pos].toInt() and 0xFF else -1

    fun skipWhitespace() {
        while (pos < data.size) {
            val byte = data[pos].toInt() and 0xFF
            if (isPdfWhitespace(byte)) {
                pos += 1
                continue
            }
            if (byte == '%'.code) {
                while (pos < data.size && data[pos] != '\n'.code.toByte() && data[pos] != '\r'.code.toByte()) {
                    pos += 1
                }
                continue
            }
            return
        }
    }

    fun startsWithKeyword(keyword: String): Boolean {
        skipWhitespace()
        if (pos + keyword.length > data.size) return false
        for (index in keyword.indices) {
            if ((data[pos + index].toInt() and 0xFF) != keyword[index].code) return false
        }
        val next = pos + keyword.length
        if (next < data.size && !isPdfTokenBreak(data[next].toInt() and 0xFF)) return false
        return true
    }

    fun expectKeyword(keyword: String) {
        if (!startsWithKeyword(keyword)) throw IllegalArgumentException("Expected $keyword")
        pos += keyword.length
    }

    fun readOperator(): String {
        skipWhitespace()
        val start = pos
        while (pos < data.size && !isPdfTokenBreak(data[pos].toInt() and 0xFF)) pos += 1
        if (start == pos) return ""
        return String(data, start, pos - start, Charsets.ISO_8859_1)
    }

    fun readIntDigits(): Int {
        val value = readLongDigits()
        if (value > Int.MAX_VALUE) throw IllegalArgumentException("Integer too large")
        return value.toInt()
    }

    fun readLongDigits(): Long {
        skipWhitespace()
        var value = 0L
        var digits = 0
        while (pos < data.size) {
            val byte = data[pos].toInt() and 0xFF
            if (byte !in '0'.code..'9'.code) break
            value = value * 10L + (byte - '0'.code)
            if (value > Long.MAX_VALUE / 16L) throw IllegalArgumentException("Integer too large")
            digits += 1
            pos += 1
        }
        if (digits == 0) throw IllegalArgumentException("Expected integer")
        return value
    }

    fun readSingleChar(): Int {
        skipWhitespace()
        if (pos >= data.size) throw IllegalArgumentException("Unexpected end of PDF")
        val byte = data[pos].toInt() and 0xFF
        pos += 1
        return byte
    }

    fun readNameAfterSlash(): String {
        skipWhitespace()
        if (pos >= data.size || data[pos] != '/'.code.toByte()) {
            throw IllegalArgumentException("Expected name")
        }
        pos += 1
        val out = ByteArrayOutputStream()
        while (pos < data.size) {
            val byte = data[pos].toInt() and 0xFF
            if (isPdfTokenBreak(byte)) break
            if (byte == '#'.code && pos + 2 < data.size) {
                val hi = hexValue(data[pos + 1].toInt() and 0xFF)
                val lo = hexValue(data[pos + 2].toInt() and 0xFF)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    pos += 3
                    continue
                }
            }
            out.write(byte)
            pos += 1
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    fun readLiteralString(): ByteArray {
        skipWhitespace()
        if (pos >= data.size || data[pos] != '('.code.toByte()) {
            throw IllegalArgumentException("Expected string")
        }
        pos += 1
        val out = ByteArrayOutputStream()
        var depth = 1
        while (pos < data.size && depth > 0) {
            val byte = data[pos++].toInt() and 0xFF
            when {
                byte == '\\'.code -> {
                    if (pos >= data.size) break
                    val escape = data[pos++].toInt() and 0xFF
                    when {
                        escape == 'n'.code -> out.write('\n'.code)
                        escape == 'r'.code -> out.write('\r'.code)
                        escape == 't'.code -> out.write('\t'.code)
                        escape == 'b'.code -> out.write('\b'.code)
                        escape == 'f'.code -> out.write(0x0C)
                        escape == '('.code || escape == ')'.code || escape == '\\'.code -> out.write(escape)
                        escape == '\r'.code -> {
                            if (pos < data.size && data[pos] == '\n'.code.toByte()) pos += 1
                        }
                        escape == '\n'.code -> Unit
                        escape in '0'.code..'7'.code -> {
                            var value = escape - '0'.code
                            var count = 1
                            while (count < 3 && pos < data.size) {
                                val next = data[pos].toInt() and 0xFF
                                if (next !in '0'.code..'7'.code) break
                                value = value * 8 + (next - '0'.code)
                                pos += 1
                                count += 1
                            }
                            out.write(value and 0xFF)
                        }
                        else -> out.write(escape)
                    }
                }
                byte == '('.code -> {
                    depth += 1
                    out.write(byte)
                }
                byte == ')'.code -> {
                    depth -= 1
                    if (depth > 0) out.write(byte)
                }
                else -> out.write(byte)
            }
        }
        return out.toByteArray()
    }

    fun readHexString(): ByteArray {
        skipWhitespace()
        if (pos >= data.size || data[pos] != '<'.code.toByte()) {
            throw IllegalArgumentException("Expected hex string")
        }
        pos += 1
        val out = ByteArrayOutputStream()
        var high = -1
        while (pos < data.size) {
            val byte = data[pos++].toInt() and 0xFF
            if (byte == '>'.code) break
            if (isPdfWhitespace(byte)) continue
            val value = hexValue(byte)
            if (value < 0) throw IllegalArgumentException("Bad hex string")
            if (high < 0) {
                high = value
            } else {
                out.write((high shl 4) or value)
                high = -1
            }
        }
        if (high >= 0) out.write(high shl 4)
        return out.toByteArray()
    }

    fun readArray(): PdfArrayValue {
        skipWhitespace()
        if (pos >= data.size || data[pos] != '['.code.toByte()) {
            throw IllegalArgumentException("Expected array")
        }
        pos += 1
        val items = ArrayList<PdfValue>()
        while (true) {
            skipWhitespace()
            if (pos >= data.size) throw IllegalArgumentException("Unterminated array")
            if (data[pos] == ']'.code.toByte()) {
                pos += 1
                break
            }
            items += parseValue()
        }
        return PdfArrayValue(items)
    }

    fun readDict(): PdfDictValue {
        skipWhitespace()
        if (pos + 1 >= data.size ||
            data[pos] != '<'.code.toByte() ||
            data[pos + 1] != '<'.code.toByte()
        ) {
            throw IllegalArgumentException("Expected dictionary")
        }
        pos += 2
        val map = LinkedHashMap<String, PdfValue>()
        while (true) {
            skipWhitespace()
            if (pos >= data.size) throw IllegalArgumentException("Unterminated dictionary")
            if (pos + 1 < data.size &&
                data[pos] == '>'.code.toByte() &&
                data[pos + 1] == '>'.code.toByte()
            ) {
                pos += 2
                break
            }
            if (data[pos] != '/'.code.toByte()) throw IllegalArgumentException("Expected dictionary key")
            val key = "/" + readNameAfterSlash()
            map[key] = parseValue()
        }
        return PdfDictValue(map)
    }

    fun parseValue(): PdfValue {
        skipWhitespace()
        if (pos >= data.size) throw IllegalArgumentException("Unexpected end of PDF")
        val byte = data[pos].toInt() and 0xFF
        return when (byte) {
            '/'.code -> PdfNameValue(readNameAfterSlash())
            '('.code -> PdfStrValue(readLiteralString())
            '<'.code -> {
                if (pos + 1 < data.size && data[pos + 1] == '<'.code.toByte()) {
                    readDict()
                } else {
                    PdfStrValue(readHexString())
                }
            }
            '['.code -> readArray()
            '+'.code, '-'.code, '.'.code -> parseNumberOrRef()
            else -> {
                if (byte in '0'.code..'9'.code) {
                    parseNumberOrRef()
                } else {
                    when (val word = readOperator()) {
                        "true" -> PdfBoolValue(true)
                        "false" -> PdfBoolValue(false)
                        "null" -> PdfNullValue
                        else -> throw IllegalArgumentException("Unexpected PDF token: $word")
                    }
                }
            }
        }
    }

    private fun parseNumberOrRef(): PdfValue {
        val start = pos
        if (data[pos] == '+'.code.toByte() || data[pos] == '-'.code.toByte()) pos += 1
        var digits = 0
        while (pos < data.size && (data[pos].toInt() and 0xFF) in '0'.code..'9'.code) {
            pos += 1
            digits += 1
        }
        var hasDot = false
        if (pos < data.size && data[pos] == '.'.code.toByte()) {
            hasDot = true
            pos += 1
            while (pos < data.size && (data[pos].toInt() and 0xFF) in '0'.code..'9'.code) {
                pos += 1
                digits += 1
            }
        }
        if (digits == 0) throw IllegalArgumentException("Expected number")
        val raw = String(data, start, pos - start, Charsets.ISO_8859_1)
        val number = raw.toDoubleOrNull() ?: throw IllegalArgumentException("Bad number: $raw")
        if (hasDot) return PdfNumValue(number)
        val first = raw.toIntOrNull() ?: return PdfNumValue(number)
        if (raw[0] == '-' || raw[0] == '+') return PdfNumValue(number)
        val afterFirst = pos
        skipWhitespace()
        if (pos < data.size && (data[pos].toInt() and 0xFF) in '0'.code..'9'.code) {
            val secondStart = pos
            while (pos < data.size && (data[pos].toInt() and 0xFF) in '0'.code..'9'.code) pos += 1
            val second = String(data, secondStart, pos - secondStart, Charsets.ISO_8859_1).toIntOrNull()
            skipWhitespace()
            val afterR = pos + 1
            if (second != null &&
                peekByte() == 'R'.code &&
                (afterR >= data.size || isPdfTokenBreak(data[afterR].toInt() and 0xFF))
            ) {
                pos = afterR
                return PdfRefValue(first, second)
            }
        }
        pos = afterFirst
        return PdfNumValue(number)
    }
}

/** Resolves PDF objects for one file and extracts each page's text objects. */
private class PdfDocumentReader(private val data: ByteArray) {

    private val startxrefToken = "startxref".toByteArray(Charsets.ISO_8859_1)
    private val xref = HashMap<Int, Int>()
    private val cache = HashMap<Int, PdfValue>()
    private var trailer: PdfDictValue? = null

    init {
        readXref()
    }

    fun isPdfixerExport(): Boolean {
        val trailerDict = trailer ?: return false
        val info = resolve(trailerDict.map["/Info"]) as? PdfDictValue ?: return false
        val producerBytes = (resolve(info.map["/Producer"]) as? PdfStrValue)?.bytes ?: return false
        val producer = String(producerBytes, Charset.forName("windows-1252"))
        return producer.startsWith("PDFixer")
    }

    fun pageDicts(): List<PdfDictValue> {
        val trailerDict = trailer ?: throw IllegalArgumentException("No trailer")
        val root = resolve(trailerDict.map["/Root"]) as? PdfDictValue
            ?: throw IllegalArgumentException("No catalog")
        val result = ArrayList<PdfDictValue>()
        collectPages(root.map["/Pages"], result, 0)
        return result
    }

    fun readPageText(pageDict: PdfDictValue, pageIndex: Int): PdfTextLayerPage? {
        val mediaBox = (resolve(pageDict.map["/MediaBox"]) as? PdfArrayValue)?.items
            ?.mapNotNull { (resolve(it) as? PdfNumValue)?.value }
            ?.map { it.toFloat() }
        val box = if (mediaBox != null && mediaBox.size == 4) {
            mediaBox
        } else {
            listOf(0f, 0f, 612f, 792f)
        }
        val originX = box[0]
        val originY = box[1]
        val width = box[2] - box[0]
        val height = box[3] - box[1]
        if (width <= 1f || height <= 1f) return null
        val content = readContentBytes(pageDict) ?: return null
        val fragments = try {
            ContentTextParser(content, originX, originY, width, height).parse()
        } catch (e: Exception) {
            return null
        }
        val lines = try {
            PdfTextLayerReaderBuildLines.build(fragments, pageIndex)
        } catch (e: Exception) {
            return null
        }
        return PdfTextLayerPage(width, height, lines)
    }

    private fun readContentBytes(pageDict: PdfDictValue): ByteArray? {
        val raw = pageDict.map["/Contents"] ?: return ByteArray(0)
        return try {
            val resolved = resolve(raw)
            val streams: List<PdfStreamValue> = when (resolved) {
                is PdfStreamValue -> listOf(resolved)
                is PdfArrayValue -> resolved.items.map { item ->
                    resolve(item) as? PdfStreamValue ?: return null
                }
                else -> return null
            }
            val out = ByteArrayOutputStream()
            for ((index, stream) in streams.withIndex()) {
                if (index > 0) out.write('\n'.code)
                out.write(decodeStream(stream))
            }
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    private fun decodeStream(stream: PdfStreamValue): ByteArray {
        val filterValue = resolve(stream.dict.map["/Filter"])
        val filters: List<String> = when (filterValue) {
            null -> emptyList()
            is PdfNameValue -> listOf(filterValue.name)
            is PdfArrayValue -> filterValue.items.map { item ->
                (resolve(item) as? PdfNameValue)?.name
                    ?: throw IllegalArgumentException("Bad stream filter")
            }
            else -> throw IllegalArgumentException("Bad stream filter")
        }
        var bytes = stream.bytes
        for (filter in filters) {
            bytes = when (filter) {
                "FlateDecode", "Fl" -> flateDecode(bytes)
                else -> throw IllegalArgumentException("Unsupported stream filter: $filter")
            }
        }
        return bytes
    }

    private fun flateDecode(input: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream(input.size * 2)
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val count = try {
                    inflater.inflate(buffer)
                } catch (e: Exception) {
                    throw IllegalArgumentException("Bad Flate stream", e)
                }
                if (count > 0) {
                    out.write(buffer, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    throw IllegalArgumentException("Bad Flate stream")
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun collectPages(value: PdfValue?, out: MutableList<PdfDictValue>, depth: Int) {
        if (depth > 32) throw IllegalArgumentException("Pages tree too deep")
        val node = resolve(value) as? PdfDictValue ?: throw IllegalArgumentException("Bad pages tree")
        val type = (resolve(node.map["/Type"]) as? PdfNameValue)?.name
        if (type == "Pages" || (type == null && node.map.containsKey("/Kids"))) {
            val kids = resolve(node.map["/Kids"]) as? PdfArrayValue
                ?: throw IllegalArgumentException("Bad pages tree")
            for (kid in kids.items) collectPages(kid, out, depth + 1)
        } else {
            out += node
        }
    }

    private fun resolve(value: PdfValue?): PdfValue? {
        var current = value
        var guard = 0
        while (current is PdfRefValue) {
            if (guard++ > 16) return null
            current = objectValue(current.number)
        }
        return current
    }

    private fun objectValue(number: Int): PdfValue {
        cache[number]?.let { return it }
        val offset = xref[number] ?: throw IllegalArgumentException("Missing object $number")
        val parser = PdfValueParser(data, offset)
        parser.readIntDigits()
        parser.readIntDigits()
        parser.expectKeyword("obj")
        val value = parser.parseValue()
        val result: PdfValue = if (value is PdfDictValue && parser.startsWithKeyword("stream")) {
            parser.expectKeyword("stream")
            if (parser.pos < data.size && data[parser.pos] == '\r'.code.toByte()) parser.pos += 1
            if (parser.pos < data.size && data[parser.pos] == '\n'.code.toByte()) parser.pos += 1
            val length = ((resolve(value.map["/Length"]) as? PdfNumValue)?.value)?.toInt()
                ?: throw IllegalArgumentException("Stream has no length")
            if (length < 0 || parser.pos.toLong() + length.toLong() > data.size.toLong()) {
                throw IllegalArgumentException("Bad stream length")
            }
            PdfStreamValue(value, data.copyOfRange(parser.pos, parser.pos + length))
        } else {
            value
        }
        cache[number] = result
        return result
    }

    private fun readXref() {
        val startxref = findLastStartxref()
        if (startxref < 0) throw IllegalArgumentException("No startxref")
        val offsetParser = PdfValueParser(data, startxref + startxrefToken.size)
        offsetParser.skipWhitespace()
        val xrefOffset = offsetParser.readLongDigits()
        if (xrefOffset < 0 || xrefOffset >= data.size.toLong()) {
            throw IllegalArgumentException("Bad xref offset")
        }
        val parser = PdfValueParser(data, xrefOffset.toInt())
        if (!parser.startsWithKeyword("xref")) throw IllegalArgumentException("Unsupported xref")
        parser.expectKeyword("xref")
        while (true) {
            parser.skipWhitespace()
            if (parser.startsWithKeyword("trailer")) {
                parser.expectKeyword("trailer")
                break
            }
            val first = parser.readIntDigits()
            val count = parser.readIntDigits()
            if (count < 0 || count > 2_000_000) throw IllegalArgumentException("Bad xref subsection")
            for (index in 0 until count) {
                val entryOffset = parser.readIntDigits()
                parser.readIntDigits()
                val type = parser.readSingleChar()
                if (type == 'n'.code) xref[first + index] = entryOffset
            }
        }
        trailer = parser.parseValue() as? PdfDictValue
            ?: throw IllegalArgumentException("Bad trailer")
    }

    private fun findLastStartxref(): Int {
        var index = data.size - startxrefToken.size
        val minimum = max(0, index - 65536)
        outer@ while (index >= minimum) {
            for (position in startxrefToken.indices) {
                if (data[index + position] != startxrefToken[position]) {
                    index -= 1
                    continue@outer
                }
            }
            return index
        }
        return -1
    }
}

/** Places extracted text fragments back into lines, the same way the editor stores OCR lines. */
private object PdfTextLayerReaderBuildLines {
    fun build(fragments: List<RawTextFragment>, pageIndex: Int): List<OcrLine> {
        if (fragments.isEmpty()) return emptyList()
        val groups = ArrayList<LineGroup>()
        for (fragment in fragments) {
            val center = fragment.center()
            val height = max(fragment.box.height, 0.001f)
            val last = groups.lastOrNull()
            if (last != null && belongsToGroup(last, fragment, height)) {
                val count = last.items.size
                last.items += fragment
                last.centerY = (last.centerY * count + center.y) / (count + 1)
                last.height = (last.height * count + height) / (count + 1)
                continue
            }
            groups += LineGroup(mutableListOf(fragment), center.y, height, fragment.quad())
        }
        val lines = ArrayList<OcrLine>(groups.size)
        var number = 0
        for (group in groups) {
            val ordered = group.items.sortedBy { it.box.left }
            var union = ordered.first().box
            for (item in ordered.drop(1)) union = union.union(item.box)
            union = union.clamped()
            if (!union.isUsable()) continue
            val allSingleWords = ordered.all { fragment ->
                fragment.isWord && fragment.text.none { it.isWhitespace() }
            }
            val text: String
            val words: List<OcrWord>
            val lineCorners = mergeRowQuads(ordered)
            if (allSingleWords) {
                words = ordered.map { OcrWord(it.text.trim(), it.box.clamped(), it.cornerPoints) }
                text = words.joinToString(" ") { it.text }
            } else {
                text = ordered.joinToString(" ") { it.text.trim() }
                    .replace(Regex("\\s+"), " ")
                    .trim()
                words = emptyList()
            }
            if (text.isEmpty()) continue
            lines += OcrLine(
                id = "p$pageIndex-t${number++}",
                text = text,
                box = union,
                words = words,
                cornerPoints = lineCorners,
            )
        }
        return lines
    }

    /**
     * Words of a skewed line have different vertical centers, so compare them
     * to the line's own tilt: a word joins the row when its center is close to
     * the row's baseline direction, not when its Y matches.
     */
    private fun belongsToGroup(group: LineGroup, fragment: RawTextFragment, height: Float): Boolean {
        val tolerance = 0.55f * max(group.height, height)
        val anchor = group.anchorQuad
        val quad = fragment.quad()
        if (anchor != null && quad != null) {
            val ux = anchor.topRight.x - anchor.topLeft.x
            val uy = anchor.topRight.y - anchor.topLeft.y
            val length = hypot(ux.toDouble(), uy.toDouble()).toFloat()
            if (length > 0.0001f) {
                val dirX = ux / length
                val dirY = uy / length
                val anchorBox = group.items.first().box
                val anchorCenterX = (anchorBox.left + anchorBox.right) / 2f
                val anchorCenterY = (anchorBox.top + anchorBox.bottom) / 2f
                val center = fragment.center()
                val dx = center.x - anchorCenterX
                val dy = center.y - anchorCenterY
                val perpendicular = abs(-dirY * dx + dirX * dy)
                return perpendicular <= tolerance
            }
        }
        return abs(fragment.center().y - group.centerY) <= tolerance
    }

    /** Line corners from the first and last word quads of a row. */
    private fun mergeRowQuads(items: List<RawTextFragment>): List<NormalizedPoint> {
        if (items.isEmpty()) return emptyList()
        val quads = items.map { it.quad() }
        if (quads.any { it == null }) {
            return if (items.size == 1) quads[0]?.points().orEmpty() else emptyList()
        }
        val first = quads.first()!!
        val last = quads.last()!!
        if (abs(first.rotationRadians - last.rotationRadians) > 0.09f) return emptyList()
        val merged = NormalizedQuad(
            topLeft = first.topLeft,
            topRight = last.topRight,
            bottomRight = last.bottomRight,
            bottomLeft = first.bottomLeft,
        )
        return if (merged.isUsable()) merged.points() else emptyList()
    }

    private class LineGroup(
        val items: MutableList<RawTextFragment>,
        var centerY: Float,
        var height: Float,
        val anchorQuad: NormalizedQuad?,
    )
}

private data class RawTextFragment(
    val text: String,
    val box: NormalizedBox,
    val isWord: Boolean,
    val cornerPoints: List<NormalizedPoint> = emptyList(),
) {
    fun quad(): NormalizedQuad? = normalizedQuadFromPoints(cornerPoints)

    fun center(): NormalizedPoint = NormalizedPoint(
        x = (box.left + box.right) / 2f,
        y = (box.top + box.bottom) / 2f,
    )
}

private data class TokenSpan(val text: String, val start: Double, val end: Double)

/**
 * Parses a page content stream and records each shown text run with its page box.
 *
 * PDFixer's writer draws one word per `Tj` at its own text matrix, with a
 * trailing space inside the string for text extraction. The parser follows the
 * full text state (Tm, Td, TD, T*, TJ, spacing, horizontal scale, CTM), so it
 * also reads files that another tool re-saved with small operator changes.
 */
private class ContentTextParser(
    private val content: ByteArray,
    private val originX: Float,
    private val originY: Float,
    private val pageWidth: Float,
    private val pageHeight: Float,
) {
    private val fragments = ArrayList<RawTextFragment>()
    private var tm = identity()
    private var tlm = identity()
    private var ctm = identity()
    private val ctmStack = ArrayDeque<DoubleArray>()
    private var fontSize = 0.0
    private var leading = 0.0
    private var charSpacing = 0.0
    private var wordSpacing = 0.0
    private var horizontalScale = 1.0

    fun parse(): List<RawTextFragment> {
        val parser = PdfValueParser(content, 0)
        val operands = ArrayList<PdfValue>()
        while (true) {
            parser.skipWhitespace()
            if (parser.pos >= content.size) break
            val byte = parser.peekByte()
            if (isOperandStart(byte)) {
                operands += parser.parseValue()
            } else {
                val operator = parser.readOperator()
                if (operator.isEmpty()) {
                    if (parser.pos < content.size) parser.pos += 1
                    continue
                }
                handleOperator(operator, operands)
                operands.clear()
            }
        }
        return fragments
    }

    private fun isOperandStart(byte: Int): Boolean =
        byte == '/'.code || byte == '('.code || byte == '<'.code || byte == '['.code ||
            byte == '+'.code || byte == '-'.code || byte == '.'.code ||
            byte in '0'.code..'9'.code

    private fun handleOperator(operator: String, operands: List<PdfValue>) {
        when (operator) {
            "q" -> ctmStack.addLast(ctm.copyOf())
            "Q" -> if (ctmStack.isNotEmpty()) ctm = ctmStack.removeLast()
            "cm" -> numbers(operands, 6)?.let { ctm = multiply(it, ctm) }
            "BT" -> {
                tm = identity()
                tlm = tm.copyOf()
            }
            "Tf" -> (operands.lastOrNull() as? PdfNumValue)?.let { fontSize = it.value }
            "Tm" -> numbers(operands, 6)?.let {
                tm = it.copyOf()
                tlm = it.copyOf()
            }
            "Td" -> numbers(operands, 2)?.let { moveLine(it[0], it[1]) }
            "TD" -> numbers(operands, 2)?.let {
                leading = -it[1]
                moveLine(it[0], it[1])
            }
            "T*" -> moveLine(0.0, -leading)
            "TL" -> numbers(operands, 1)?.let { leading = it[0] }
            "Tc" -> numbers(operands, 1)?.let { charSpacing = it[0] }
            "Tw" -> numbers(operands, 1)?.let { wordSpacing = it[0] }
            "Tz" -> numbers(operands, 1)?.let { horizontalScale = it[0] / 100.0 }
            "Tj" -> showString(operands.lastOrNull())
            "TJ" -> (operands.lastOrNull() as? PdfArrayValue)?.items?.forEach { item ->
                when (item) {
                    is PdfStrValue -> showText(String(item.bytes, WIN_ANSI_CHARSET))
                    is PdfNumValue -> {
                        val shift = -item.value / 1000.0 * fontSize * horizontalScale
                        tm[4] += tm[0] * shift
                        tm[5] += tm[1] * shift
                    }
                    else -> Unit
                }
            }
            "'" -> {
                moveLine(0.0, -leading)
                showString(operands.lastOrNull())
            }
            "\"" -> {
                val aw = (operands.getOrNull(operands.size - 3) as? PdfNumValue)?.value
                val ac = (operands.getOrNull(operands.size - 2) as? PdfNumValue)?.value
                if (aw != null) wordSpacing = aw
                if (ac != null) charSpacing = ac
                moveLine(0.0, -leading)
                showString(operands.lastOrNull())
            }
        }
    }

    private fun showString(value: PdfValue?) {
        val bytes = (value as? PdfStrValue)?.bytes ?: return
        showText(String(bytes, WIN_ANSI_CHARSET))
    }

    private fun showText(text: String) {
        if (text.isEmpty()) return
        val combined = multiply(tm, ctm)
        val tokens = ArrayList<TokenSpan>()
        var cursor = 0.0
        var tokenStart = -1.0
        val tokenText = StringBuilder()

        fun charAdvance(char: Char): Double {
            val units = PdfFontMetrics.charWidthUnits(char).toDouble()
            val extra = charSpacing + if (char == ' ') wordSpacing else 0.0
            return (units / 1000.0 * fontSize + extra) * horizontalScale
        }

        fun flush(end: Double) {
            if (tokenStart >= 0.0) {
                tokens += TokenSpan(tokenText.toString(), tokenStart, end)
                tokenStart = -1.0
                tokenText.clear()
            }
        }

        for (char in text) {
            val advance = charAdvance(char)
            if (char.isWhitespace()) {
                flush(cursor)
                cursor += advance
            } else {
                if (tokenStart < 0.0) tokenStart = cursor
                tokenText.append(char)
                cursor += advance
            }
        }
        flush(cursor)
        tm[4] += tm[0] * cursor
        tm[5] += tm[1] * cursor
        if (tokens.isEmpty()) return

        val a = combined[0]
        val b = combined[1]
        val c = combined[2]
        val d = combined[3]
        val e = combined[4]
        val f = combined[5]
        if (fontSize <= 0.0 || horizontalScale <= 0.0) return
        // Reject mirrored or collapsed text matrices.
        if (a * d - b * c <= 0.0) return
        // Glyph top and bottom offsets along the text "up" vector (c, d).
        val upScaleTop = fontSize * 0.90 / 0.82
        val upScaleBottom = -fontSize * 0.10 / 0.82

        fun corner(textPosition: Double, upScale: Double): PdfPoint = PdfPoint(
            x = (e + a * textPosition + c * upScale).toFloat(),
            y = (f + b * textPosition + d * upScale).toFloat(),
        )

        fun emitRange(tokenText: String, start: Double, end: Double, isWord: Boolean) {
            emit(
                text = tokenText,
                topLeft = corner(start, upScaleTop),
                topRight = corner(end, upScaleTop),
                bottomRight = corner(end, upScaleBottom),
                bottomLeft = corner(start, upScaleBottom),
                isWord = isWord,
            )
        }

        if (tokens.size == 1) {
            val token = tokens[0]
            emitRange(token.text, token.start, token.end, isWord = true)
        } else {
            val first = tokens.first()
            val last = tokens.last()
            val joined = tokens.joinToString(" ") { it.text }
            emitRange(joined, first.start, last.end, isWord = false)
        }
    }

    private fun emit(
        text: String,
        topLeft: PdfPoint,
        topRight: PdfPoint,
        bottomRight: PdfPoint,
        bottomLeft: PdfPoint,
        isWord: Boolean,
    ) {
        if (text.isEmpty()) return
        fun normX(x: Float): Float = ((x - originX) / pageWidth).toFloat()
        fun normY(y: Float): Float = (1.0 - (y - originY) / pageHeight).toFloat()
        val points = listOf(
            NormalizedPoint(normX(topLeft.x), normY(topLeft.y)),
            NormalizedPoint(normX(topRight.x), normY(topRight.y)),
            NormalizedPoint(normX(bottomRight.x), normY(bottomRight.y)),
            NormalizedPoint(normX(bottomLeft.x), normY(bottomLeft.y)),
        )
        val quad = normalizedQuadFromPoints(points)
        val box = if (quad != null) {
            quad.boundingBox.clamped()
        } else {
            val xs = points.map { it.x }
            val ys = points.map { it.y }
            NormalizedBox(xs.min(), ys.min(), xs.max(), ys.max()).clamped()
        }
        if (!box.isUsable()) return
        fragments += RawTextFragment(
            text = text,
            box = box,
            isWord = isWord,
            cornerPoints = if (quad != null) quad.points() else emptyList(),
        )
    }

    private fun moveLine(tx: Double, ty: Double) {
        val translation = doubleArrayOf(1.0, 0.0, 0.0, 1.0, tx, ty)
        tlm = multiply(translation, tlm)
        tm = tlm.copyOf()
    }

    private fun numbers(operands: List<PdfValue>, count: Int): DoubleArray? {
        if (operands.size < count) return null
        val start = operands.size - count
        val result = DoubleArray(count)
        for (index in 0 until count) {
            result[index] = (operands[start + index] as? PdfNumValue)?.value ?: return null
        }
        return result
    }

    private fun identity(): DoubleArray = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

    private fun multiply(first: DoubleArray, second: DoubleArray): DoubleArray = doubleArrayOf(
        first[0] * second[0] + first[1] * second[2],
        first[0] * second[1] + first[1] * second[3],
        first[2] * second[0] + first[3] * second[2],
        first[2] * second[1] + first[3] * second[3],
        first[4] * second[0] + first[5] * second[2] + second[4],
        first[4] * second[1] + first[5] * second[3] + second[5],
    )

    private companion object {
        val WIN_ANSI_CHARSET: Charset = Charset.forName("windows-1252")
    }
}
