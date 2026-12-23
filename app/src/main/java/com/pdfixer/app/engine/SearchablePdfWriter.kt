package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.CoordinateMapper
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PendingPreview
import com.pdfixer.app.domain.model.PagePreview
import com.pdfixer.app.domain.model.PreviewKind
import com.pdfixer.app.domain.model.RuleRecipe
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.max

/** One page to embed: a flattened JPEG image plus invisible searchable text pieces. */
data class PdfImagePage(
    val jpegBytes: ByteArray,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    val widthPt: Float,
    val heightPt: Float,
    val pieces: List<OverlayPiece>,
)

/**
 * Small, dependency-free PDF 1.4 writer. It streams one page at a time.
 *
 * Each page draws the flattened JPEG image and then draws the cleaned text with
 * PDF text rendering mode 3 (invisible). Mode 3 keeps the text selectable and
 * searchable while the page image stays the only visible content.
 */
object SearchablePdfWriter {

    private val WIN_ANSI: Charset = Charset.forName("windows-1252")
    private val NUMBER = Locale.US

    fun write(
        output: OutputStream,
        pages: List<PdfImagePage>,
        title: String = "PDFixer export",
    ) = write(output, pages.size, { pages[it] }, title)

    /**
     * Writes a PDF with [pageCount] pages. [pageAt] is called once per page in
     * order, which lets callers build one page at a time.
     */
    fun write(
        output: OutputStream,
        pageCount: Int,
        pageAt: (Int) -> PdfImagePage,
        title: String = "PDFixer export",
    ) {
        require(pageCount > 0) { "A PDF needs at least one page" }
        val sink = CountingOutputStream(output)
        val totalObjects = 4 + pageCount * 3
        val offsets = LongArray(totalObjects + 1)

        fun ascii(text: String) = sink.write(text.toByteArray(Charsets.ISO_8859_1))
        fun beginObject(number: Int) {
            offsets[number] = sink.count
            ascii("$number 0 obj\n")
        }
        fun endObject() = ascii("endobj\n")

        ascii("%PDF-1.4\n")
        sink.write(byteArrayOf(0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))

        // 1: Catalog
        beginObject(1)
        ascii("<< /Type /Catalog /Pages 2 0 R >>\n")
        endObject()

        // 2: Pages (page object numbers are known before the pages are written)
        val kids = (0 until pageCount).joinToString(" ") { "${5 + it * 3} 0 R" }
        beginObject(2)
        ascii("<< /Type /Pages /Kids [$kids] /Count $pageCount >>\n")
        endObject()

        // 3: Font (standard Helvetica with WinAnsi encoding)
        beginObject(3)
        ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\n")
        endObject()

        // 4: Info
        beginObject(4)
        ascii("<< /Title (${escapeLiteral(title)}) /Producer (PDFixer 1.0) /Creator (PDFixer) >>\n")
        endObject()

        for (index in 0 until pageCount) {
            val page = pageAt(index)
            val pageObject = 5 + index * 3
            val imageObject = pageObject + 1
            val contentObject = pageObject + 2
            val width = page.widthPt.takeIf { it > 1f } ?: 612f
            val height = page.heightPt.takeIf { it > 1f } ?: 792f
            val widthText = format(width)
            val heightText = format(height)

            // Page dictionary
            beginObject(pageObject)
            ascii(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $widthText $heightText] " +
                    "/Resources << /XObject << /Im0 $imageObject 0 R >> /Font << /F1 3 0 R >> >> " +
                    "/Contents $contentObject 0 R >>\n",
            )
            endObject()

            // Image XObject: the already-compressed JPEG is embedded directly
            beginObject(imageObject)
            ascii(
                "<< /Type /XObject /Subtype /Image /Width ${page.imageWidthPx} /Height ${page.imageHeightPx} " +
                    "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode " +
                    "/Length ${page.jpegBytes.size} >>\nstream\n",
            )
            sink.write(page.jpegBytes)
            ascii("\nendstream\n")
            endObject()

            // Content stream: image, then invisible text
            val content = buildContentStream(page, width, height)
            beginObject(contentObject)
            ascii("<< /Length ${content.size} >>\nstream\n")
            sink.write(content)
            ascii("\nendstream\n")
            endObject()
        }

        val xrefOffset = sink.count
        ascii("xref\n0 ${totalObjects + 1}\n")
        ascii("0000000000 65535 f \n")
        for (number in 1..totalObjects) {
            ascii(String.format(NUMBER, "%010d 00000 n \n", offsets[number]))
        }
        ascii("trailer\n<< /Size ${totalObjects + 1} /Root 1 0 R /Info 4 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        sink.flush()
    }

    private fun buildContentStream(page: PdfImagePage, width: Float, height: Float): ByteArray {
        val out = ByteArrayOutputStream(2048)
        fun ascii(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))

        ascii("q\n${format(width)} 0 0 ${format(height)} 0 0 cm\n/Im0 Do\nQ\n")
        val pieces = page.pieces.filter { it.text.isNotBlank() }
        if (pieces.isEmpty()) return out.toByteArray()

        ascii("BT\n/F1 1 Tf\n3 Tr\n")
        for (piece in pieces) {
            val shown = if (piece.trailingSpace) "${piece.text} " else piece.text
            val quad = piece.quad
            if (quad != null) {
                // Rotated scan anchor: full six-element Tm. The baseline follows
                // the top edge, and the horizontal scale squeezes or stretches
                // the text to fit the original physical width.
                val advance = PdfFontMetrics.measure(piece.text, 1f)
                val placement = CoordinateMapper.textMatrixForPdfQuad(quad, advance) ?: continue
                val m = placement.matrix
                ascii(
                    "${format(m.a)} ${format(m.b)} ${format(m.c)} ${format(m.d)} " +
                        "${format(m.e)} ${format(m.f)} Tm\n",
                )
            } else {
                val boxWidth = max(1f, piece.right - piece.left)
                val boxHeight = max(1f, piece.top - piece.bottom)
                val fontSize = max(1.5f, boxHeight * 0.82f)
                // Measure the word only, so a space added for text extraction never
                // shrinks the word inside its search box.
                val naturalWidth = PdfFontMetrics.measure(piece.text, fontSize)
                if (naturalWidth <= 0.01f) continue
                val horizontal = (boxWidth / naturalWidth).coerceIn(0.05f, 1.6f)
                val a = fontSize * horizontal
                val d = fontSize
                val x = piece.left
                // Put the baseline just above the box bottom so descenders stay inside.
                val y = piece.bottom + boxHeight * 0.10f
                ascii("${format(a)} 0 0 ${format(d)} ${format(x)} ${format(y)} Tm\n")
            }
            ascii("(")
            out.write(encodeForPdf(shown))
            ascii(") Tj\n")
        }
        ascii("ET\n")
        return out.toByteArray()
    }

    /** Encodes text for a WinAnsi literal string and escapes PDF string delimiters. */
    fun encodeForPdf(text: String): ByteArray {
        val prepared = buildString(text.length) {
            for (c in text) {
                when (c) {
                    'ﬁ' -> append("fi")
                    'ﬂ' -> append("fl")
                    'ﬀ' -> append("ff")
                    'ﬃ' -> append("ffi")
                    'ﬄ' -> append("ffl")
                    '\n', '\r', '\t' -> append(' ')
                    else -> append(c)
                }
            }
        }
        val raw = prepared.toByteArray(WIN_ANSI)
        val out = ByteArrayOutputStream(raw.size + 8)
        for (b in raw) {
            val value = b.toInt() and 0xFF
            when (value) {
                '('.code -> out.write("\\(".toByteArray(Charsets.ISO_8859_1))
                ')'.code -> out.write("\\)".toByteArray(Charsets.ISO_8859_1))
                '\\'.code -> out.write("\\\\".toByteArray(Charsets.ISO_8859_1))
                '\r'.code, '\n'.code -> out.write(' '.code)
                else -> out.write(value)
            }
        }
        return out.toByteArray()
    }

    private fun escapeLiteral(text: String): String {
        val safe = text.filter { it.code in 32..126 }
        return safe.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
    }

    private fun format(value: Float): String {
        val text = String.format(NUMBER, "%.3f", value)
        return if (text.contains('.')) text.trimEnd('0').trimEnd('.') else text
    }

    private class CountingOutputStream(private val target: OutputStream) : OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            target.write(b)
            count += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            target.write(b, off, len)
            count += len.toLong()
        }

        override fun flush() = target.flush()

        override fun close() {
            // The caller owns the output stream.
        }
    }
}

/** Builds plain-text and Markdown exports from cleaned pages. */
object TextExporter {
    fun plainText(pages: List<PdfPage>): String = buildString {
        pages.forEachIndexed { index, page ->
            if (index > 0) append("\n\n\u000C\n\n")
            append(page.text())
        }
        if (isNotEmpty()) append('\n')
    }

    fun markdown(pages: List<PdfPage>, title: String = "Cleaned document"): String = buildString {
        append("# ").append(title.replace("\n", " ").trim().ifEmpty { "Cleaned document" }).append("\n\n")
        pages.forEach { page ->
            append("## Page ").append(page.index).append("\n\n")
            append(page.text()).append("\n\n")
        }
    }
}

/** Builds all before/after previews. Applying is always a separate user action. */
object PreviewBuilder {

    fun forRules(
        pages: List<PdfPage>,
        recipes: List<RuleRecipe>,
        targetIndices: Set<Int>?,
        title: String,
        explanation: String,
        sourceLabel: String,
    ): PendingPreview {
        val changes = ArrayList<PagePreview>()
        var replacements = 0
        val targets = pages.filter { targetIndices == null || it.index in targetIndices }
        for (page in targets) {
            val before = page.text()
            val result = CleanupEngine.applyRecipesToPage(page, recipes)
            val after = result.page.text()
            if (after != before) {
                changes += PagePreview(page.index, before, after)
                replacements += result.replacements
            }
        }
        return PendingPreview(
            title = title,
            explanation = explanation,
            kind = PreviewKind.RULES,
            sourceLabel = sourceLabel,
            pageChanges = changes,
            totalReplacements = replacements,
            recipes = recipes,
            targetPageIndices = targets.map { it.index },
        )
    }

    /** Builds a preview for an AI fix applied to the whole document text. */
    fun forDocumentClean(
        pages: List<PdfPage>,
        fixedText: String,
        title: String,
        explanation: String,
        sourceLabel: String,
    ): PendingPreview {
        val newPages = DocumentTextCodec.applyToPages(pages, fixedText)
        val changes = ArrayList<PagePreview>()
        for (position in pages.indices) {
            val before = pages[position].text()
            val after = newPages[position].text()
            if (before != after) {
                changes += PagePreview(pages[position].index, before, after)
            }
        }
        return PendingPreview(
            title = title,
            explanation = explanation,
            kind = PreviewKind.DOCUMENT_CLEAN,
            sourceLabel = sourceLabel,
            pageChanges = changes,
            totalReplacements = changes.size,
            cleanedDocumentText = fixedText,
        )
    }

    /** Builds a preview for AI descriptions added to photo or diagram pages. */
    fun forPhotoDescriptions(
        pages: List<PdfPage>,
        descriptions: Map<Int, String>,
        title: String,
        explanation: String,
        sourceLabel: String,
    ): PendingPreview {
        val changes = ArrayList<PagePreview>()
        val applied = LinkedHashMap<Int, String>()
        for (page in pages) {
            val description = descriptions[page.index]?.trim().orEmpty()
            if (description.isEmpty()) continue
            val newPage = PhotoDescriptions.apply(page, description)
            val before = page.text()
            val after = newPage.text()
            if (after != before) {
                changes += PagePreview(page.index, before, after)
                applied[page.index] = description
            }
        }
        return PendingPreview(
            title = title,
            explanation = explanation,
            kind = PreviewKind.PHOTO_DESCRIPTIONS,
            sourceLabel = sourceLabel,
            pageChanges = changes,
            totalReplacements = changes.size,
            photoDescriptions = applied,
        )
    }

    fun forPageClean(
        page: PdfPage,
        cleanedLines: List<String>,
        title: String,
        explanation: String,
        sourceLabel: String,
    ): PendingPreview = forPagesClean(
        pages = listOf(page),
        cleanedLinesByPage = mapOf(page.index to cleanedLines),
        title = title,
        explanation = explanation,
        sourceLabel = sourceLabel,
    )

    /** Builds a preview for AI page cleanup across one or more pages. */
    fun forPagesClean(
        pages: List<PdfPage>,
        cleanedLinesByPage: Map<Int, List<String>>,
        title: String,
        explanation: String,
        sourceLabel: String,
    ): PendingPreview {
        val changes = ArrayList<PagePreview>()
        val applied = LinkedHashMap<Int, List<String>>()
        for (page in pages) {
            val cleaned = cleanedLinesByPage[page.index] ?: continue
            val before = page.text()
            val after = CleanupEngine.replacePageWithLines(page, cleaned).text()
            if (before != after) {
                changes += PagePreview(page.index, before, after)
                applied[page.index] = cleaned
            }
        }
        val firstIndex = applied.keys.firstOrNull()
        return PendingPreview(
            title = title,
            explanation = explanation,
            kind = PreviewKind.PAGE_CLEAN,
            sourceLabel = sourceLabel,
            pageChanges = changes,
            totalReplacements = changes.size,
            cleanedLines = firstIndex?.let { applied[it] } ?: emptyList(),
            pageIndex = firstIndex,
            pageCleanups = applied,
        )
    }
}
