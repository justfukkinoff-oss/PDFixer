package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.RuleRecipe
import com.pdfixer.app.domain.model.RuleSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SedPackTest {

    @Test
    fun parsesSimpleSubstitutionWithFlags() {
        val parsed = SedPack.parseLine("s/foo/bar/g")
        assertNotNull(parsed)
        assertEquals("foo", parsed!!.find)
        assertEquals("bar", parsed.replacement)
        assertTrue(parsed.global)
        assertFalse(parsed.ignoreCase)
        assertFalse(parsed.crossLine)

        val allFlags = SedPack.parseLine("s|a|b|gim")
        assertEquals("a", allFlags!!.find)
        assertEquals("b", allFlags.replacement)
        assertTrue(allFlags.global)
        assertTrue(allFlags.ignoreCase)
        assertTrue(allFlags.crossLine)
    }

    @Test
    fun missingGFlagReplacesOnlyFirstMatch() {
        val parsed = SedPack.parseLine("s/foo/bar/")!!
        assertFalse(parsed.global)
        val loaded = SedPack.import("s/foo/bar/")
        assertTrue(loaded.errors.isEmpty())
        val recipe = loaded.recipes.single()
        assertEquals("bar foo", CleanupEngine.applyRecipeToString("foo foo", recipe))
    }

    @Test
    fun escapedDelimiterAndRegexEscapesSurviveParsing() {
        val parsed = SedPack.parseLine("s/a\\/b/\\d+ c\\/d/g")!!
        assertEquals("a/b", parsed.find)
        assertEquals("\\d+ c/d", parsed.replacement)
        assertTrue(parsed.global)

        val loaded = SedPack.import("s/\\d+/N/g")
        assertTrue(loaded.errors.isEmpty())
        assertEquals("N cats and N dogs", CleanupEngine.applyRecipeToString("12 cats and 34 dogs", loaded.recipes.single()))
    }

    @Test
    fun alternateDelimiterAllowsUnescapedSlashes() {
        val parsed = SedPack.parseLine("s|a/b|c/d|g")!!
        assertEquals("a/b", parsed.find)
        assertEquals("c/d", parsed.replacement)
        assertTrue(parsed.global)
    }

    @Test
    fun backreferencesAndIgnoreCaseFlagsWork() {
        val loaded = SedPack.import("s/([a-z]+)@([a-z]+)/\$2 at \$1/gi")
        assertTrue(loaded.errors.isEmpty())
        val recipe = loaded.recipes.single()
        assertTrue(recipe.ignoreCase)
        assertTrue(recipe.global)
        // Matching ignores case; backreferences keep the original text's case.
        assertEquals("Example at USER", CleanupEngine.applyRecipeToString("USER@Example", recipe))
    }

    @Test
    fun mFlagAppliesAcrossLinesAndSignalsLayoutFallback() {
        val loaded = SedPack.import("s/Hello\\nWorld/Together/gm")
        assertTrue(loaded.errors.isEmpty())
        val recipe = loaded.recipes.single()
        assertTrue(recipe.crossLine)

        val pages = listOf(
            com.pdfixer.app.domain.model.PdfPage(
                index = 1,
                imagePath = "/tmp/p.jpg",
                widthPx = 1000,
                heightPx = 1400,
                widthPt = 612f,
                heightPt = 792f,
                lines = listOf(
                    com.pdfixer.app.domain.model.OcrLine("l1", "Hello", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.1f, 0.5f, 0.14f)),
                    com.pdfixer.app.domain.model.OcrLine("l2", "World", com.pdfixer.app.domain.model.NormalizedBox(0.1f, 0.15f, 0.5f, 0.19f)),
                ),
            ),
        )
        val outcome = CleanupEngine.applyRecipes(pages, loaded.recipes)
        assertEquals("Together", outcome.pages[0].text())
        assertFalse(outcome.pages[0].layoutFallback)
        assertEquals(pages[0].lines[0].box, outcome.pages[0].lines[0].box)
    }

    @Test
    fun importSkipsCommentsBlankLinesAndReportsBadLinesWithNumbers() {
        val pack = """
            # My rules
            s/ok/yes/g

            not a rule
            s/bad
            s/(/x/g
            s//empty-find/g
            s/good/better/x
            s/ﬁ/fi/g
        """.trimIndent()
        val result = SedPack.import(pack)

        assertEquals(2, result.recipes.size)
        assertEquals(listOf("ok", "ﬁ"), result.recipes.map { it.find })
        assertTrue(result.recipes.all { it.source == RuleSource.PACK })
        assertEquals(5, result.errors.size)
        assertTrue(result.errors[0].startsWith("Line 4:"))
        assertTrue(result.errors.any { it.startsWith("Line 6:") && it.contains("invalid pattern") })
        assertTrue(result.errors.any { it.startsWith("Line 7:") && it.contains("empty") })
    }

    @Test
    fun malformedLineShapesAreRejected() {
        assertNull(SedPack.parseLine("s/foo/bar/x"))
        assertNull(SedPack.parseLine("s/foo/bar"))
        assertNull(SedPack.parseLine("x/foo/bar/g"))
        assertNull(SedPack.parseLine("s"))
        assertNull(SedPack.parseLine("s\\foo\\bar\\g"))
    }

    @Test
    fun exportThenImportRoundTripsRegexReplacementAndFlags() {
        val original = listOf(
            RuleRecipe(
                title = "Dates and slashes",
                find = "\\d{2}/\\d{2}",
                replacement = "date $1/$2",
                ignoreCase = true,
                crossLine = false,
                global = true,
            ),
            RuleRecipe(
                title = "Join two lines",
                find = "foo\\nbar",
                replacement = "foo / bar",
                ignoreCase = false,
                crossLine = true,
                global = false,
            ),
        )
        val exported = SedPack.export(original)
        assertTrue(exported.contains("# PDFixer rule pack"))
        assertTrue(exported.contains("\\d{2}\\/\\d{2}"))

        val reimported = SedPack.import(exported)
        assertTrue(reimported.errors.toString(), reimported.errors.isEmpty())
        assertEquals(2, reimported.recipes.size)

        for (i in original.indices) {
            assertEquals(original[i].find, reimported.recipes[i].find)
            assertEquals(original[i].replacement, reimported.recipes[i].replacement)
            assertEquals(original[i].ignoreCase, reimported.recipes[i].ignoreCase)
            assertEquals(original[i].crossLine, reimported.recipes[i].crossLine)
            assertEquals(original[i].global, reimported.recipes[i].global)
        }
    }

    @Test
    fun emptyPackHasNoRulesAndNoErrors() {
        val result = SedPack.import("# only comments\n\n")
        assertTrue(result.recipes.isEmpty())
        assertTrue(result.errors.isEmpty())
        assertFalse(result.hasErrors)
    }
}
