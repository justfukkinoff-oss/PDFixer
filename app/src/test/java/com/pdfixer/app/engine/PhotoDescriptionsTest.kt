package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PreviewKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDescriptionsTest {

    private fun page(index: Int, lines: List<OcrLine> = emptyList()) = PdfPage(
        index = index,
        imagePath = "/tmp/page_$index.jpg",
        widthPx = 1000,
        heightPx = 1400,
        widthPt = 612f,
        heightPt = 792f,
        lines = lines,
    )

    private fun line(id: String, text: String) = OcrLine(
        id = id,
        text = text,
        box = NormalizedBox(0.1f, 0.1f, 0.9f, 0.14f),
    )

    @Test
    fun pagesWithLittleOrNoTextLookLikePhotoPages() {
        assertTrue(PhotoDescriptions.looksLikePhotoPage(page(1)))
        assertTrue(PhotoDescriptions.looksLikePhotoPage(page(2, listOf(line("a", "Figure 1: Floor plan")))))

        val transcript = "THE COURT: We are on the record in the matter of Tiffaney Norton on behalf of the minor child. " +
            "MR. JACKSON: Correct. The witness is seated beside counsel at the table in the courtroom."
        assertFalse(PhotoDescriptions.looksLikePhotoPage(page(3, listOf(line("b", transcript)))))
    }

    @Test
    fun descriptionIsAppendedWithoutChangingThePageImage() {
        val original = page(1, listOf(line("l1", "EXHIBIT A")))
        val updated = PhotoDescriptions.apply(original, "A person standing in a room beside a table with papers.")

        assertEquals(original.imagePath, updated.imagePath)
        assertEquals(original.widthPx, updated.widthPx)
        assertEquals(original.heightPx, updated.heightPx)
        assertEquals(original.widthPt, updated.widthPt, 0f)
        assertEquals(original.heightPt, updated.heightPt, 0f)
        assertFalse(updated.layoutFallback)
        assertEquals(2, updated.lines.size)
        assertTrue("Each line needs its own usable box", updated.lines.all { it.box.isUsable() })
        assertEquals("The OCR line keeps its exact box", original.lines[0].box, updated.lines[0].box)
        assertTrue("The new text sits under the OCR line", updated.lines[1].box.top >= updated.lines[0].box.bottom)
        assertEquals("EXHIBIT A", updated.lines.first().text)
        assertEquals("A person standing in a room beside a table with papers.", updated.lines.last().text)
    }

    @Test
    fun blankDescriptionLeavesThePageUnchanged() {
        val original = page(1)
        assertSame(original, PhotoDescriptions.apply(original, "  \n\n "))
    }

    @Test
    fun descriptionBecomesInvisibleOverlayPieces() {
        val updated = PhotoDescriptions.apply(
            page(1),
            "A person standing in a room beside a table with papers.\n\nA window is behind the person.",
        )
        val plan = OverlayLayout.plan(updated)

        assertFalse(plan.usedFallback)
        assertTrue(plan.pieces.size >= 2)
        val overlayText = plan.pieces.joinToString(" ") { it.text }
        assertTrue("Overlay text was: $overlayText", overlayText.contains("A person standing in a room"))
        assertTrue("Overlay text was: $overlayText", overlayText.contains("A window is behind the person."))
        assertTrue("Description lines need separate boxes", plan.pieces[1].top < plan.pieces[0].top)
    }

    @Test
    fun previewShowsOnlyPagesWithADescription() {
        val pages = listOf(
            page(1),
            page(2, listOf(line("b", "Existing OCR text"))),
        )
        val preview = PreviewBuilder.forPhotoDescriptions(
            pages = pages,
            descriptions = mapOf(1 to "A person standing in a room.", 2 to "   "),
            title = "AI description for 1 page",
            explanation = "explanation",
            sourceLabel = "AI suggestion",
        )

        assertEquals(PreviewKind.PHOTO_DESCRIPTIONS, preview.kind)
        assertEquals(1, preview.pageChanges.size)
        assertEquals(1, preview.pageChanges[0].pageIndex)
        assertEquals("", preview.pageChanges[0].before)
        assertEquals("A person standing in a room.", preview.pageChanges[0].after)
        assertEquals(setOf(1), preview.photoDescriptions.keys)
        assertEquals("A person standing in a room.", preview.photoDescriptions[1])
    }
}
