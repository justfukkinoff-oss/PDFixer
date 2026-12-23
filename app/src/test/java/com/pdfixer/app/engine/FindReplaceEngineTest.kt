package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FindReplaceEngineTest {

    private fun page(index: Int, text: String): PdfPage {
        val lines = text.split("\n").mapIndexed { i, lineText ->
            OcrLine(
                id = "p$index-l$i",
                text = lineText,
                box = NormalizedBox(0.1f, 0.1f + i * 0.06f, 0.9f, 0.14f + i * 0.06f),
            )
        }
        return PdfPage(
            index = index,
            imagePath = "/tmp/page_$index.jpg",
            widthPx = 1000,
            heightPx = 1400,
            widthPt = 612f,
            heightPt = 792f,
            lines = lines,
        )
    }

    @Test
    fun replaceFirstChangesOnlyTheFirstMatch() {
        val text = "cat catalog cat"
        val options = FindOptions(find = "cat", replaceWith = "dog")
        assertEquals("dog catalog cat", FindReplaceEngine.replaceFirst(text, options))
        assertEquals(text, FindReplaceEngine.replaceFirst(text, FindOptions(find = "zzz", replaceWith = "x")))
        val regex = FindOptions(find = "(\\w+) (\\w+)", replaceWith = "\$2, \$1", matchCase = true, regex = true)
        assertEquals("Smith, John", FindReplaceEngine.replaceFirst("John Smith", regex))
    }

    @Test
    fun plainReplaceSupportsMatchCaseAndWholeWord() {
        val text = "Cat catalog cat"
        val strict = FindOptions(find = "cat", matchCase = true, wholeWord = true)
        assertEquals(1, FindReplaceEngine.count(text, strict))
        assertEquals("Cat catalog dog", FindReplaceEngine.replaceAll(text, FindOptions(find = "cat", replaceWith = "dog", matchCase = true, wholeWord = true)))

        val loose = FindOptions(find = "cat", replaceWith = "dog")
        assertEquals(3, FindReplaceEngine.count(text, loose))
        assertEquals("dog dogalog dog", FindReplaceEngine.replaceAll(text, loose))
    }

    @Test
    fun regexReplaceSupportsGroupsAndWholeWordWrapper() {
        val groups = FindOptions(
            find = "(\\w+) (\\w+)",
            replaceWith = "\$2, \$1",
            matchCase = true,
            regex = true,
        )
        assertNull(FindReplaceEngine.findError(groups))
        assertEquals(1, FindReplaceEngine.count("John Smith", groups))
        assertEquals("Smith, John", FindReplaceEngine.replaceAll("John Smith", groups))

        val whole = FindOptions(find = "cat|dog", replaceWith = "pet", matchCase = true, wholeWord = true, regex = true)
        assertEquals("pet catalog pet", FindReplaceEngine.replaceAll("cat catalog dog", whole))
    }

    @Test
    fun plainReplacementTreatsDollarSignsAsLiteralText() {
        val options = FindOptions(find = "price", replaceWith = "\$5")
        assertEquals("\$5", FindReplaceEngine.replaceAll("price", options))
    }

    @Test
    fun invalidRegexReportsErrorAndDoesNotChangePages() {
        val options = FindOptions(find = "(", replaceWith = "x", regex = true)
        assertNotNull(FindReplaceEngine.findError(options))
        val pages = listOf(page(1, "Hello (world)"))
        assertEquals(0, FindReplaceEngine.count(pages[0].text(), options))
        val outcome = FindReplaceEngine.replaceInPages(pages, options)
        assertEquals(0, outcome.replacements)
        assertEquals(0, outcome.changedPages)
        assertEquals(pages, outcome.pages)
    }

    @Test
    fun emptyFindIsANoOp() {
        val pages = listOf(page(1, "Hello"))
        val options = FindOptions(find = "", replaceWith = "x")
        assertNull(FindReplaceEngine.findError(options))
        assertEquals(0, FindReplaceEngine.count("Hello", options))
        assertEquals(pages, FindReplaceEngine.replaceInPages(pages, options).pages)
    }

    @Test
    fun regexCanDeleteAcrossLinesAndStaysOnAnOldBox() {
        val pages = listOf(page(1, "foo\nbar"))
        val options = FindOptions(find = "foo\\nbar", replaceWith = "baz", matchCase = true, regex = true)
        val outcome = FindReplaceEngine.replaceInPages(pages, options)

        assertEquals(1, outcome.replacements)
        assertEquals(1, outcome.changedPages)
        assertEquals("baz", outcome.pages[0].text())
        assertFalse(outcome.pages[0].layoutFallback)
        assertEquals(1, outcome.pages[0].lines.size)
        assertEquals("The replacement anchors to the first old word box", pages[0].lines[0].box, outcome.pages[0].lines[0].box)
    }

    @Test
    fun replacementThatAddsNewlineKeepsTheOldLineBoxForBothLines() {
        val pages = listOf(page(1, "Hello World"))
        val options = FindOptions(find = " ", replaceWith = "\n")
        val outcome = FindReplaceEngine.replaceInPages(pages, options)

        assertEquals("Hello\nWorld", outcome.pages[0].text())
        assertFalse(outcome.pages[0].layoutFallback)
        assertEquals(2, outcome.pages[0].lines.size)
        assertEquals(pages[0].lines[0].box, outcome.pages[0].lines[0].box)
        assertEquals(pages[0].lines[0].box, outcome.pages[0].lines[1].box)
    }

    @Test
    fun sameLineCountReplacementKeepsBoxes() {
        val pages = listOf(page(1, "teh cat\nteh dog"))
        val options = FindOptions(find = "teh", replaceWith = "the")
        val outcome = FindReplaceEngine.replaceInPages(pages, options)

        assertEquals("the cat\nthe dog", outcome.pages[0].text())
        assertFalse(outcome.pages[0].layoutFallback)
        assertEquals(pages[0].lines.map { it.box }, outcome.pages[0].lines.map { it.box })
        assertEquals(2, outcome.replacements)
    }

    @Test
    fun countInPagesSupportsTargetIndices() {
        val pages = listOf(page(1, "foo foo"), page(2, "foo"), page(3, "bar"))
        val options = FindOptions(find = "foo")
        assertEquals(3, FindReplaceEngine.countInPages(pages, options, null))
        assertEquals(2, FindReplaceEngine.countInPages(pages, options, setOf(1)))
        assertEquals(1, FindReplaceEngine.countInPages(pages, options, setOf(2)))
        assertEquals(0, FindReplaceEngine.countInPages(pages, options, setOf(3)))
    }

    @Test
    fun literalSelectionReplacementCanTargetOnePageOrWholeDocument() {
        val pages = listOf(page(1, "teh cat teh"), page(2, "teh dog"))
        val onlyPageOne = FindReplaceEngine.replaceLiteralInPages(pages, "teh", "the", setOf(1))
        assertEquals(2, onlyPageOne.replacements)
        assertEquals("the cat the", onlyPageOne.pages[0].text())
        assertEquals("teh dog", onlyPageOne.pages[1].text())

        val wholeDocument = FindReplaceEngine.replaceLiteralInPages(pages, "teh", "the", null)
        assertEquals(3, wholeDocument.replacements)
        assertEquals("the cat the", wholeDocument.pages[0].text())
        assertEquals("the dog", wholeDocument.pages[1].text())
    }

    @Test
    fun literalSelectionReplacementTreatsRegexCharactersAsText() {
        val pages = listOf(page(1, "Price is \$5.00 (approx) [USD]."))
        val find = "\$5.00 (approx) [USD]"
        val outcome = FindReplaceEngine.replaceLiteralInPages(pages, find, "five dollars")
        assertEquals(1, outcome.replacements)
        assertEquals("Price is five dollars.", outcome.pages[0].text())
    }
}
