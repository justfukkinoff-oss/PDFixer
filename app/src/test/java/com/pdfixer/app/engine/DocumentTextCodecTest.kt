package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.engine.ai.AiModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTextCodecTest {

    private fun page(index: Int, lines: List<String>): PdfPage = PdfPage(
        index = index,
        imagePath = "/tmp/page$index.jpg",
        widthPx = 1000,
        heightPx = 1400,
        widthPt = 612f,
        heightPt = 792f,
        lines = lines.mapIndexed { position, text ->
            OcrLine(
                id = "p$index-l$position",
                text = text,
                box = NormalizedBox(0.1f, 0.1f + position * 0.05f, 0.9f, 0.13f + position * 0.05f),
            )
        },
    )

    @Test
    fun encodeAndDecodeRoundTripKeepsPagesAndBoxes() {
        val pages = listOf(page(1, listOf("1 IN THE DISTRICT COURT", "2 STATE OF OKLAHOMA")), page(2, listOf("3 VOLUME IV", "4 REPORTED BY")))

        val text = DocumentTextCodec.encode(pages)

        assertTrue(text.contains("=== PAGE 2 ==="))
        val decoded = DocumentTextCodec.applyToPages(pages, text)
        assertEquals(pages, decoded)
    }

    @Test
    fun editingTextWithSameLineCountKeepsOcrBoxes() {
        val pages = listOf(page(1, listOf("1 CLEVELANdI222", "2 STATE OF OKLAHO A")))
        val edited = DocumentTextCodec.encode(pages).replace("CLEVELANdI222", "CLEVELAND")

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertFalse(decoded.single().layoutFallback)
        assertEquals(listOf("1 CLEVELAND", "2 STATE OF OKLAHO A"), decoded.single().lines.map { it.text })
        assertEquals(pages.single().lines[0].box, decoded.single().lines[0].box)
    }

    @Test
    fun addingALineKeepsOldBoxesAndStacksTheNewLineUnderThem() {
        val pages = listOf(page(1, listOf("1 FIRST", "2 SECOND")))
        val edited = "1 FIRST\n1A NEW LINE\n2 SECOND"

        val decoded = DocumentTextCodec.applyToPages(pages, edited)
        val lines = decoded.single().lines

        assertFalse(decoded.single().layoutFallback)
        assertEquals(listOf("1 FIRST", "1A NEW LINE", "2 SECOND"), lines.map { it.text })
        // Existing OCR lines stay on their exact scan boxes.
        assertEquals(pages.single().lines[0].box, lines[0].box)
        assertEquals(pages.single().lines[1].box, lines[2].box)
        // The added line has no scan word, so it sits under all anchored lines.
        assertTrue(lines[1].box.isUsable())
        assertTrue(lines[1].box.top >= lines[2].box.bottom - 0.0001f)
    }

    @Test
    fun removingAllMarkersDistributesLinesByOriginalPageCounts() {
        val pages = listOf(page(1, listOf("1 A", "2 B")), page(2, listOf("3 C", "4 D")))
        val edited = "1 A fixed\n2 B fixed\n3 C fixed\n4 D fixed"

        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertEquals(listOf("1 A fixed", "2 B fixed"), decoded[0].lines.map { it.text })
        assertEquals(listOf("3 C fixed", "4 D fixed"), decoded[1].lines.map { it.text })
    }

    @Test
    fun splitIntoAiChunksKeepsEveryChunkSmallAndKeepsLines() {
        val text = (1..40).joinToString("\n") { "Line $it with some words to fill the chunk" }
        val chunks = DocumentTextCodec.splitIntoAiChunks(text, maxChars = 120)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 120 })
        assertEquals(text, chunks.joinToString("\n"))
    }

    @Test
    fun largeTextFitsInOneChunkForBigContextModels() {
        val text = (1..2000).joinToString("\n") { "Line $it with enough words to make a realistic OCR line." }
        val chunks = DocumentTextCodec.splitIntoAiChunks(text, maxChars = 200_000)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks.single())
    }

    @Test
    fun splitForRetryPrefersPageBoundariesAndKeepsAllText() {
        val page1 = (1..30).joinToString("\n") { "Page one line $it with some words" }
        val page2 = (1..30).joinToString("\n") { "Page two line $it with some words" }
        val text = page1 + "\n" + DocumentTextCodec.marker(2) + "\n" + page2

        val halves = DocumentTextCodec.splitForRetry(text, minChars = 50)
        assertTrue(halves != null)
        assertEquals(text, halves!!.first + "\n" + halves.second)
        assertTrue(halves.second.startsWith(DocumentTextCodec.marker(2)))
        assertTrue(DocumentTextCodec.keepsPageMarkers(text, halves.first + "\n" + halves.second))
        assertEquals(null, DocumentTextCodec.splitForRetry("too short", minChars = 50))
    }

    @Test
    fun keepsPageMarkersRejectsDroppedOrAddedMarkers() {
        val before = "one\n=== PAGE 2 ===\ntwo\n=== PAGE 3 ===\nthree"
        assertTrue(DocumentTextCodec.keepsPageMarkers(before, "ONE\n=== page 2 ===\nTWO\n=== PAGE 3 ===\nTHREE"))
        assertFalse(DocumentTextCodec.keepsPageMarkers(before, "one\ntwo\n=== PAGE 3 ===\nthree"))
        assertFalse(DocumentTextCodec.keepsPageMarkers(before, "one\n=== PAGE 2 ===\ntwo\n=== PAGE 3 ===\nthree\n=== PAGE 4 ==="))
        assertTrue(DocumentTextCodec.keepsPageMarkers("single page", "single fixed page"))
    }

    @Test
    fun largeTranscriptChunkingKeepsEveryPageAndAllText() {
        val pages = (1..315).map { index ->
            page(
                index,
                (1..12).map { line ->
                    "Page $index line $line: state of oklahoma transcript proceedings 12345"
                },
            )
        }
        val text = DocumentTextCodec.encode(pages)
        for (model in listOf("gemini-2.5-flash", "gpt-4o-mini", "my-private-model")) {
            val chunks = DocumentTextCodec.splitIntoAiChunks(text, AiModelCatalog.maxFixChunkChars(model))
            assertEquals(text, chunks.joinToString("\n"))
            for (page in pages.drop(1)) {
                val marker = DocumentTextCodec.marker(page.index)
                val chunk = chunks.first { it.contains(marker) }
                assertTrue("Marker $marker was left without its page text", chunk.substringAfter(marker).isNotBlank())
            }
        }
    }

    @Test
    fun rejectsReplyThatKeepsMarkersButSkipsPageText() {
        val pages = (1..6).map { index ->
            page(index, (1..10).map { line -> "Page $index line $line with real transcript words and numbers." })
        }
        val before = DocumentTextCodec.encode(pages)
        val after = buildString {
            append(pages.first().text())
            for (index in 2..6) {
                append("\n").append(DocumentTextCodec.marker(index))
                if (index == 2) append("\n").append(pages[1].text())
            }
        }
        assertTrue(DocumentTextCodec.keepsPageMarkers(before, after))
        assertFalse(DocumentTextCodec.keepsPageText(before, after))
    }

    @Test
    fun acceptsCleanupThatRemovesHeadersFootersAndPageNumbers() {
        fun rawPage(index: Int) = listOf(
            "DISTRICT COURT OF OKLAHOMA - OFFICIAL TRANSCRIPT",
            "$index",
            "$index THE COURT: The jury will now hear the testimony of the next witness in this matter.",
            "$index MR. NEDWICK: Thank you, Your Honor. We have no further questions for this witness.",
            "DISTRICT COURT OF OKLAHOMA - OFFICIAL TRANSCRIPT",
        )
        val pages = (1..3).map { index -> page(index, rawPage(index)) }
        val before = DocumentTextCodec.encode(pages)
        val cleaned = (1..3).joinToString("\n") { index ->
            val prefix = if (index == 1) "" else DocumentTextCodec.marker(index) + "\n"
            prefix + "THE COURT: The jury will now hear the testimony of the next witness in this matter.\n" +
                "MR. NEDWICK: Thank you, Your Honor. We have no further questions for this witness."
        }
        assertTrue(DocumentTextCodec.keepsPageText(before, cleaned))
    }

    @Test
    fun keepsPageTextAcceptsEditsAndRejectsDroppedMarkers() {
        val pages = listOf(
            page(1, listOf("1 HELO WORLD", "2 SOME TEXT")),
            page(2, listOf("3 MORE TEXT", "4 END")),
        )
        val before = DocumentTextCodec.encode(pages)
        assertTrue(DocumentTextCodec.keepsPageText(before, before.replace("HELO", "HELLO")))
        assertFalse(DocumentTextCodec.keepsPageText(before, "1 HELLO WORLD\n2 SOME TEXT\n3 MORE TEXT\n4 END"))
    }

    @Test
    fun removingAHeaderAndFooterLeavesRemainingLinesOnTheirOwnBoxes() {
        val original = page(1, listOf("RUNNING HEADER", "Body line one", "Body line two", "Page 1"))
        val edited = "Body line one\nBody line two"

        val decoded = DocumentTextCodec.applyToPages(listOf(original), edited)
        val lines = decoded.single().lines

        assertEquals(listOf("Body line one", "Body line two"), lines.map { it.text })
        assertEquals(original.lines[1].box, lines[0].box)
        assertEquals(original.lines[2].box, lines[1].box)
        assertFalse(decoded.single().layoutFallback)

        val plan = OverlayLayout.plan(decoded.single())
        assertFalse(plan.usedFallback)
        assertEquals(2, plan.pieces.size)
        // PDF pieces use a bottom-left origin, so a higher box.top gives a lower PDF top.
        assertEquals((1f - original.lines[1].box.top) * 792f, plan.pieces[0].top, 0.5f)
    }

    @Test
    fun blankLinesAndEmptyBoxesDoNotBreakThePerPageOverlay() {
        val original = page(1, listOf("HEADER", "Body line one", "Body line two", "FOOTER"))
        // Keep the line count but leave the removed header and footer as empty boxes.
        val decoded = DocumentTextCodec.applyToPages(listOf(original), "\nBody line one\nBody line two\n")
        val page = decoded.single()
        assertEquals(4, page.lines.size)
        val plan = OverlayLayout.plan(page)
        assertFalse(plan.usedFallback)
        assertEquals(listOf("Body line one", "Body line two"), plan.pieces.map { it.text })
        assertEquals((1f - original.lines[1].box.top) * 792f, plan.pieces[0].top, 0.5f)

        val oddPage = page.copy(
            lines = listOf(
                OcrLine("blank", "   ", NormalizedBox(0f, 0f, 0f, 0f)),
                original.lines[1],
                OcrLine("blank2", "", NormalizedBox(0.1f, 0.9f, 0.9f, 0.95f)),
            ),
        )
        val oddPlan = OverlayLayout.plan(oddPage)
        assertFalse(oddPlan.usedFallback)
        assertEquals(1, oddPlan.pieces.size)
        assertEquals("Body line one", oddPlan.pieces[0].text)
    }

    @Test
    fun pageWithAllLinesRemovedProducesNoOverlayAndNoError() {
        val pages = listOf(page(1, listOf("ONLY A HEADER")), page(2, listOf("second page")))
        val edited = DocumentTextCodec.marker(2) + "\nsecond page"
        val decoded = DocumentTextCodec.applyToPages(pages, edited)

        assertTrue(decoded[0].lines.isEmpty())
        assertEquals("second page", decoded[1].text())
        val plan = OverlayLayout.plan(decoded[0])
        assertTrue(plan.pieces.isEmpty())
        assertTrue(OverlayLayout.plan(decoded[0].copy(lines = emptyList())).pieces.isEmpty())
    }

    @Test
    fun appendToSectionAddsDescriptionUnderThatPageOnly() {
        val text = "first page\n=== PAGE 2 ===\nsecond page"
        val updated = DocumentTextCodec.appendToSection(
            text,
            sectionIndex = 1,
            newLines = listOf("A photo of a room.", "Two people sit at a table.", "=== PAGE 9 ==="),
        )
        assertTrue(updated != null)
        val sections = DocumentTextCodec.parsePageSections(updated!!)
        assertEquals(2, sections.size)
        assertEquals("first page", sections[0].body())
        assertTrue(sections[1].body().startsWith("second page\n\nA photo of a room.\nTwo people sit at a table."))
        assertEquals(null, DocumentTextCodec.appendToSection(text, 5, listOf("lost")))
        assertEquals(null, DocumentTextCodec.appendToSection(text, 0, listOf("   ")))
    }

    @Test
    fun descriptionLandingInEditorTextKeepsExistingBoxesAndAddsBoxesBelow() {
        val original = page(1, listOf("Figure 1", "A room."))
        val text = DocumentTextCodec.encode(listOf(original))
        val updated = DocumentTextCodec.appendToSection(text, 0, listOf("A person stands beside a table full of papers in the room."))
        assertTrue(updated != null)
        val pages = DocumentTextCodec.applyToPages(listOf(original), updated!!)
        val lines = pages.single().lines

        assertEquals(listOf("Figure 1", "A room.", "", "A person stands beside a table full of papers in the room."), lines.map { it.text })
        assertEquals(original.lines[0].box, lines[0].box)
        assertEquals(original.lines[1].box, lines[1].box)
        val descriptionLine = lines.last()
        assertTrue(descriptionLine.box.isUsable())
        assertTrue(
            "Description box should sit below the page text",
            descriptionLine.box.top > original.lines[1].box.bottom - 0.0001f,
        )
    }
}
