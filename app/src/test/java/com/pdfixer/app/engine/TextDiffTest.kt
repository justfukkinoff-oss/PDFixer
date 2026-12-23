package com.pdfixer.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDiffTest {

    @Test
    fun marksChangedLinesOnBothSidesAndLeavesEqualLinesUnchanged() {
        val diff = TextDiff.compare("alpha\nbeta\ngamma", "alpha\nBETA\ngamma")

        assertEquals(listOf("alpha", "beta", "gamma"), diff.before.map { it.text })
        assertEquals(listOf("alpha", "BETA", "gamma"), diff.after.map { it.text })
        assertEquals(listOf(false, true, false), diff.before.map { it.changed })
        assertEquals(listOf(false, true, false), diff.after.map { it.changed })
    }

    @Test
    fun detectsInsertedAndRemovedLines() {
        val inserted = TextDiff.compare("one\ntwo", "one\nnew\ntwo")
        assertFalse(inserted.before.any { it.changed })
        assertEquals(listOf(false, true, false), inserted.after.map { it.changed })

        val removed = TextDiff.compare("one\ngone\ntwo", "one\ntwo")
        assertEquals(listOf(false, true, false), removed.before.map { it.changed })
        assertFalse(removed.after.any { it.changed })
    }

    @Test
    fun identicalTextHasNoChangedLines() {
        val diff = TextDiff.compare("same\ntext", "same\ntext")
        assertTrue(diff.before.none { it.changed })
        assertTrue(diff.after.none { it.changed })
    }

    @Test
    fun alignLinesAnchorsUntouchedLinesAcrossInsertionsAndDeletions() {
        val alignedInsert = TextDiff.alignLines(
            listOf("first", "second", "third"),
            listOf("first", "inserted", "second", "third"),
        )
        assertEquals(4, alignedInsert.size)
        assertEquals(0, alignedInsert[0].oldIndex)
        assertTrue(alignedInsert[0].exactMatch)
        assertNull(alignedInsert[1].oldIndex)
        assertEquals(1, alignedInsert[2].oldIndex)
        assertEquals(2, alignedInsert[3].oldIndex)

        val alignedEdit = TextDiff.alignLines(
            listOf("alpha", "beta", "gamma"),
            listOf("alpha", "BETA", "gamma"),
        )
        assertEquals(listOf(0, 1, 2), alignedEdit.map { it.oldIndex })
        assertEquals(listOf(true, false, true), alignedEdit.map { it.exactMatch })
    }
}
