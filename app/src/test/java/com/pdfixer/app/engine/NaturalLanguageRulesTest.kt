package com.pdfixer.app.engine

import com.pdfixer.app.domain.model.RuleSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalLanguageRulesTest {

    private fun recipesFor(instruction: String): List<com.pdfixer.app.domain.model.RuleRecipe> {
        val result = NaturalLanguageRuleMapper.map(instruction)
        assertTrue("Expected a rule for: $instruction, got $result", result is RuleMapResult.Success)
        return (result as RuleMapResult.Success).recipes
    }

    private fun apply(instruction: String, text: String): String =
        recipesFor(instruction).fold(text) { current, recipe -> CleanupEngine.applyRecipeToString(current, recipe) }

    @Test
    fun mapsRemovePageNumbersToDeterministicRecipeAndAppliesIt() {
        val recipe = recipesFor("Remove page numbers").single()
        assertEquals("Remove page numbers", recipe.title)
        assertEquals(RuleSource.OFFLINE, recipe.source)
        assertTrue(recipe.crossLine)
        assertTrue(recipe.ignoreCase)
        assertTrue(recipe.find.contains("\\d{1,4}"))

        val input = "Page 1\nHello\n- 2 -\nWorld\nPage 3 of 10"
        assertEquals("Hello\nWorld", apply("Remove page numbers", input))
    }

    @Test
    fun politePhrasesAndScopeWordsAreIgnoredForFixedRecipes() {
        val recipe = recipesFor("Please fix extra spaces in the document").single()
        assertEquals("Remove extra spaces", recipe.title)
        assertEquals("A B C", apply("Please fix extra spaces in the document", "A   B  C"))
    }

    @Test
    fun mapsLineBreakHyphensAndJoinsOnlyLowercaseContinuations() {
        val result = apply("Fix broken line-break hyphens", "inter-\nnational exam-\nple")
        assertEquals("international example", result)
        assertEquals("well-\nKnown", apply("fix line break hyphens", "well-\nKnown"))
    }

    @Test
    fun joinWrappedLinesKeepsParagraphBreaks() {
        val input = "Hello\nworld.\n\nNext\nparagraph."
        assertEquals("Hello world.\n\nNext paragraph.", apply("Join wrapped lines", input))
        assertEquals("A B", apply("Join all lines", "A\n\nB"))
    }

    @Test
    fun mapsBulletPointsAndEmptyLines() {
        assertEquals("One\nTwo\nThree", apply("Remove bullet points", "• One\n- Two\nThree"))
        assertEquals("A\nB\nC", apply("Remove empty lines", "A\n\nB\n   \nC"))
    }

    @Test
    fun removeLinesContainingUsesOneLinePatternAndIgnoresCase() {
        val input = "Keep this\nConfidential draft\nKeep too\nEND"
        assertEquals("Keep this\nKeep too\nEND", apply("Remove lines containing Confidential", input))

        val recipe = recipesFor("remove lines containing confidential").single()
        assertTrue(recipe.find.startsWith("^[^\\n]*"))
        assertTrue(recipe.ignoreCase)
        assertTrue(recipe.crossLine)
    }

    @Test
    fun dynamicQuotedReplacementPreservesCase() {
        val recipe = recipesFor("Replace 'Teh' with 'The'").single()
        assertEquals(Regex.escape("Teh"), recipe.find)
        assertEquals("The", recipe.replacement)
        assertFalse(recipe.ignoreCase)
        assertEquals("The cat and teh dog", apply("Replace 'Teh' with 'The'", "The cat and teh dog"))
    }

    @Test
    fun dynamicUnquotedReplacementAndEmptyReplacementWork() {
        val recipe = recipesFor("replace foo with bar in the document").single()
        assertEquals(Regex.escape("foo"), recipe.find)
        assertEquals("bar", recipe.replacement)
        assertEquals("bar and bar", apply("replace foo with bar in the document", "foo and foo"))

        val deleted = recipesFor("replace foo with nothing").single()
        assertEquals("", deleted.replacement)
        assertEquals(" and ", apply("replace foo with nothing", "foo and foo"))
    }

    @Test
    fun genericRemoveOnlyHandlesShortExactText() {
        val recipe = recipesFor("remove the word draft").single()
        assertEquals(Regex.escape("draft"), recipe.find)
        assertEquals("", recipe.replacement)
        assertTrue(recipe.ignoreCase)
        assertEquals("Final  copy", apply("remove the word draft", "Final draft copy"))

        val noMatch = NaturalLanguageRuleMapper.map("remove headers and footers")
        assertTrue(noMatch is RuleMapResult.NoMatch)
    }

    @Test
    fun mapsQuotesNumbersUnderscoresAndUrls() {
        assertEquals("\"Hi\"", apply("Fix curly quotes", "“Hi”"))
        assertEquals("'there'", apply("Fix curly apostrophes", "‘there’"))
        assertEquals("Order ", apply("Remove all numbers", "Order 66"))
        assertEquals("two words", apply("Replace underscores with spaces", "two_words"))
        assertEquals("Visit  now", apply("Remove URLs", "Visit https://example.com/a?b=1 now"))
    }

    @Test
    fun unknownOrEmptyInstructionsReturnExamplesInsteadOfInventingRules() {
        val unknown = NaturalLanguageRuleMapper.map("summarize this document in French")
        assertTrue(unknown is RuleMapResult.NoMatch)
        assertTrue((unknown as RuleMapResult.NoMatch).suggestions.isNotEmpty())

        val empty = NaturalLanguageRuleMapper.map("   ")
        assertTrue(empty is RuleMapResult.NoMatch)
    }

    @Test
    fun everyListedExampleMapsOffline() {
        for (phrase in NaturalLanguageRuleMapper.examplePhrases) {
            val result = NaturalLanguageRuleMapper.map(phrase)
            assertTrue("Example phrase should map offline: $phrase", result is RuleMapResult.Success)
        }
    }
}
