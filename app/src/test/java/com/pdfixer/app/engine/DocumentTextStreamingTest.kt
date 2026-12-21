package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTextStreamingTest {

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

    private fun transcript(pages: Int = 6): String = DocumentTextCodec.encode(
        (1..pages).map { index ->
            page(index, (1..4).map { line -> "Page $index line $line with enough words for a real transcript page." })
        },
    )

    @Test
    fun pageSectionsRoundTripEveryMarkerAndLine() {
        val text = transcript(4)
        val sections = DocumentTextCodec.parsePageSections(text)
        assertEquals(4, sections.size)
        assertNull(sections.first().marker)
        assertEquals(DocumentTextCodec.marker(2), sections[1].marker)
        assertEquals(text, DocumentTextCodec.joinPageSections(sections))
    }

    @Test
    fun sectionChunksGroupWholePagesAndJoinBackToTheDocument() {
        val text = transcript(8)
        val sections = DocumentTextCodec.parsePageSections(text)
        val maxChars = sections.drop(1).maxOf { it.render().length + 1 } * 2
        val chunks = DocumentTextCodec.sectionChunks(text, maxChars)

        assertTrue("Expected more than one chunk", chunks.size > 1)
        assertTrue(chunks.all { it.text.length <= maxChars })
        assertEquals(text, chunks.joinToString("\n") { it.text })
        assertEquals(0, chunks.first().startSection)
        assertEquals(sections.size, chunks.last().endSection)
        for (index in 1 until chunks.size) {
            assertEquals(chunks[index - 1].endSection, chunks[index].startSection)
        }
        // Every chunk starts on a page boundary, so a page marker stays with its page.
        for (chunk in chunks.drop(1)) {
            assertTrue(DocumentTextCodec.isPageMarker(chunk.text.lineSequence().first()))
        }
    }

    @Test
    fun replaceSectionsUpdatesOnlyTheTargetPages() {
        val doc = transcript(4)
        val sections = DocumentTextCodec.parsePageSections(doc)
        val replacement = sections[1].render().replace("Page 2 line 1", "PAGE TWO FIXED") + "\n" +
            sections[2].render().replace("Page 3 line 1", "PAGE THREE FIXED")
        val updated = DocumentTextCodec.replaceSections(doc, 1, 3, replacement)

        assertNotNull(updated)
        val after = DocumentTextCodec.parsePageSections(updated!!)
        assertEquals(4, after.size)
        assertTrue(after[1].body().contains("PAGE TWO FIXED"))
        assertTrue(after[2].body().contains("PAGE THREE FIXED"))
        assertTrue(after[0].body().contains("Page 1 line 1"))
        assertTrue(after[3].body().contains("Page 4 line 1"))
        assertTrue(DocumentTextCodec.keepsPageText(doc, updated))
    }

    @Test
    fun replaceSectionsRejectsAMissingOrChangedPageMarker() {
        val doc = transcript(3)
        val chunk = DocumentTextCodec.parsePageSections(doc).subList(1, 3).joinToString("\n") { it.render() }

        val droppedMarker = chunk.lines().filterNot { DocumentTextCodec.isPageMarker(it) }.joinToString("\n")
        assertNull(DocumentTextCodec.replaceSections(doc, 1, 3, droppedMarker))

        val wrongNumber = chunk.replace("=== PAGE 3 ===", "=== PAGE 9 ===")
        assertNull(DocumentTextCodec.replaceSections(doc, 1, 3, wrongNumber))

        val addedPage = chunk + "\n=== PAGE 4 ===\nextra page"
        assertNull(DocumentTextCodec.replaceSections(doc, 1, 3, addedPage))
    }

    @Test
    fun streamingPartialReplyUpdatesCompletedPagesAndKeepsTheRest() {
        val doc = transcript(4)
        val chunk = DocumentTextCodec.sectionChunks(doc, maxChars = 100_000).single()
        val firstMarker = DocumentTextCodec.marker(2)
        val secondMarker = DocumentTextCodec.marker(3)

        // Only the top of page 1 has streamed in so far.
        val partialOne = "Page 1 line 1 is being fixed"
        val stepOne = DocumentTextCodec.streamPartialSections(doc, chunk.startSection, chunk.endSection, partialOne)
        assertNotNull(stepOne)
        var sections = DocumentTextCodec.parsePageSections(stepOne!!)
        assertEquals(listOf("Page 1 line 1 is being fixed"), sections[0].lines)
        assertTrue(sections[1].body().contains("Page 2 line 1"))
        assertTrue(sections[3].body().contains("Page 4 line 1"))

        // Page 1 is complete and page 2 has started.
        val partialTwo = "PAGE ONE FIXED\n$firstMarker\nPAGE TWO FIXED"
        val stepTwo = DocumentTextCodec.streamPartialSections(stepOne, chunk.startSection, chunk.endSection, partialTwo)
        assertNotNull(stepTwo)
        sections = DocumentTextCodec.parsePageSections(stepTwo!!)
        assertEquals(listOf("PAGE ONE FIXED"), sections[0].lines)
        assertEquals(listOf("PAGE TWO FIXED"), sections[1].lines)
        assertTrue(sections[2].body().contains("Page 3 line 1"))
        assertTrue(stepTwo.contains(secondMarker))
        assertTrue(stepTwo.contains(DocumentTextCodec.marker(4)))

        // After page 2 the reply stops mid-marker: page 2 stays clean and page 3 keeps its old text.
        val partialThree = partialTwo + "\n=== PA"
        val stepThree = DocumentTextCodec.streamPartialSections(stepTwo, chunk.startSection, chunk.endSection, partialThree)
        assertNotNull(stepThree)
        sections = DocumentTextCodec.parsePageSections(stepThree!!)
        assertEquals(listOf("PAGE ONE FIXED"), sections[0].lines)
        assertEquals("A half-typed marker must not land in page 2", listOf("PAGE TWO FIXED"), sections[1].lines)
        assertTrue("Page 3 must stay unchanged until its marker is complete", sections[2].body().contains("Page 3 line 1"))
        assertTrue(sections[3].body().contains("Page 4 line 1"))
    }

    @Test
    fun streamingRejectsAReplyThatDoesNotStartWithTheChunkMarker() {
        val doc = transcript(3)
        val sections = DocumentTextCodec.parsePageSections(doc)
        val chunkText = sections.subList(1, 3).joinToString("\n") { it.render() }
        val chunk = DocumentTextCodec.SectionChunk(1, 3, chunkText)

        val withPreamble = DocumentTextCodec.streamPartialSections(doc, chunk.startSection, chunk.endSection, "Sure, here is the fixed text:\n$chunkText")
        assertNull(withPreamble)
    }

    @Test
    fun splitChunkInHalfKeepsAllTextAndSectionRanges() {
        val doc = transcript(4)
        val chunk = DocumentTextCodec.sectionChunks(doc, maxChars = 100_000).single()
        val halves = DocumentTextCodec.splitChunkInHalf(chunk)

        assertNotNull(halves)
        val (first, second) = halves!!
        assertEquals(0, first.startSection)
        assertEquals(2, first.endSection)
        assertEquals(2, second.startSection)
        assertEquals(4, second.endSection)
        assertEquals(chunk.text, first.text + "\n" + second.text)
        assertTrue(DocumentTextCodec.isPageMarker(second.text.lineSequence().first()))

        val single = DocumentTextCodec.SectionChunk(0, 1, "only page")
        assertNull(DocumentTextCodec.splitChunkInHalf(single))
    }

    @Test
    fun chunkingAFullTranscriptKeepsEveryPageMarkerWithItsText() {
        val pages = (1..40).map { index ->
            page(index, (1..6).map { line -> "Page $index line $line: state of oklahoma transcript proceedings 12345" })
        }
        val text = DocumentTextCodec.encode(pages)
        val chunks = DocumentTextCodec.sectionChunks(text, maxChars = 1200)
        assertTrue(chunks.size > 1)
        for (chunk in chunks.drop(1)) {
            val firstLine = chunk.text.lineSequence().first()
            assertTrue("Chunk should start on a marker: $firstLine", DocumentTextCodec.isPageMarker(firstLine))
            assertTrue("Marker needs its page text", chunk.text.substringAfter(firstLine).isNotBlank())
        }
        assertEquals(text, DocumentTextCodec.sectionChunks(text, 100_000).single().text)
    }
}
