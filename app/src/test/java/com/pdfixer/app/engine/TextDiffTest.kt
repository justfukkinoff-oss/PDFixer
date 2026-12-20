package com.pdfixer.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
