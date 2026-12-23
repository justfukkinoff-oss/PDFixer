package com.pdfixer.app.engine.ai

import com.pdfixer.app.domain.model.RuleSource
import com.pdfixer.app.engine.CleanupEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRuleParserTest {

    @Test
    fun parsesRulesFromFencedJsonReplyAndCompilesThem() {
        val reply = """
            Here is the rule:
            ```json
            [{"title":"Join line break","find":"\\n","replacement":" ","ignoreCase":false,"crossLine":true,"global":true,"explanation":"Replace a line break with a space."}]
            ```
        """.trimIndent()

        val recipes = AiRuleParser.parseRules(reply)
        assertEquals(1, recipes.size)
        val recipe = recipes.single()
        assertEquals("Join line break", recipe.title)
        assertEquals("\\n", recipe.find)
        assertEquals(" ", recipe.replacement)
        assertFalse(recipe.ignoreCase)
        assertTrue(recipe.crossLine)
        assertTrue(recipe.global)
        assertEquals(RuleSource.AI, recipe.source)
        assertEquals("Replace a line break with a space.", recipe.explanation)
        assertEquals("Hello world", CleanupEngine.applyRecipeToString("Hello\nworld", recipe))
    }

    @Test
    fun missingOptionalFieldsUseSafeDefaults() {
        val recipes = AiRuleParser.parseRules("""[{"find":"foo","replacement":"bar"}]""")
        val recipe = recipes.single()
        assertEquals("AI rule 1", recipe.title)
        assertFalse(recipe.ignoreCase)
        assertFalse(recipe.crossLine)
        assertTrue(recipe.global)
        assertEquals(RuleSource.AI, recipe.source)
        assertTrue(recipe.explanation.isNotBlank())
    }

    @Test
    fun invalidRegexIsRejectedWithFriendlyMessage() {
        val error = assertThrows(AiException::class.java) {
            AiRuleParser.parseRules("""[{"find":"(","replacement":"x"}]""")
        }
        assertTrue(error.message!!.contains("invalid search pattern"))
    }

    @Test
    fun missingOrEmptyPatternIsRejected() {
        assertThrows(AiException::class.java) { AiRuleParser.parseRules("""[{"replacement":"x"}]""") }
        assertThrows(AiException::class.java) { AiRuleParser.parseRules("""[{"find":"","replacement":"x"}]""") }
    }

    @Test
    fun emptyRuleArrayIsRejected() {
        val error = assertThrows(AiException::class.java) { AiRuleParser.parseRules("[]") }
        assertTrue(error.message!!.contains("could not turn"))
    }

    @Test
    fun replyWithoutJsonArrayIsRejected() {
        val error = assertThrows(AiException::class.java) { AiRuleParser.parseRules("I cannot help with that.") }
        assertTrue(error.message!!.contains("did not contain a rule list"))
    }

    @Test
    fun tooManyRulesAreRejected() {
        val six = (1..6).joinToString(prefix = "[", postfix = "]") { """{"find":"a$it","replacement":"b"}""" }
        val error = assertThrows(AiException::class.java) { AiRuleParser.parseRules(six) }
        assertTrue(error.message!!.contains("too many"))
    }

    @Test
    fun overlongPatternOrReplacementIsRejected() {
        val longPattern = "a".repeat(AiRuleParser.MAX_PATTERN_LENGTH + 1)
        val patternError = assertThrows(AiException::class.java) {
            AiRuleParser.parseRules("""[{"find":"$longPattern","replacement":"x"}]""")
        }
        assertTrue(patternError.message!!.contains("too long"))

        val longReplacement = "x".repeat(AiRuleParser.MAX_REPLACEMENT_LENGTH + 1)
        val replacementError = assertThrows(AiException::class.java) {
            AiRuleParser.parseRules("""[{"find":"a","replacement":"$longReplacement"}]""")
        }
        assertTrue(replacementError.message!!.contains("too long"))
    }

    @Test
    fun malformedJsonIsRejected() {
        assertThrows(AiException::class.java) { AiRuleParser.parseRules("[{\"find\": ]") }
        assertThrows(AiException::class.java) { AiRuleParser.parseRules("""["not an object"]""") }
    }

    @Test
    fun extractionFindsArrayInsideProseAndIgnoresTrailingText() {
        val content = "Sure! [\"a\", \"b\"] Hope that helps."
        assertEquals("[\"a\", \"b\"]", AiRuleParser.extractJsonArray(content))
        assertEquals(null, AiRuleParser.extractJsonArray("no array here"))
    }

    @Test
    fun cleanedLinesStripCodeFencesAndPreserveEdgeBlankLines() {
        val reply = "```text\n\nHello world\nSecond line  \n\n```"
        assertEquals(listOf("", "Hello world", "Second line", ""), AiRuleParser.parseCleanedLines(reply))
        assertEquals(listOf("One", "Two"), AiRuleParser.parseCleanedLines("One\r\nTwo"))
    }

    @Test
    fun emptyCleanedPageIsRejected() {
        assertThrows(AiException::class.java) { AiRuleParser.parseCleanedLines("   \n\n ") }
        assertThrows(AiException::class.java) { AiRuleParser.parseCleanedLines("```\n```") }
    }

    @Test
    fun descriptionStripsCodeFencesAndRejectsEmptyReplies() {
        val reply = "```text\n\nA person standing in a room.\n\nA window is behind them.  \n```"
        assertEquals(
            "A person standing in a room.\n\nA window is behind them.",
            AiRuleParser.parseDescription(reply),
        )
        assertThrows(AiException::class.java) { AiRuleParser.parseDescription("  \n\n ") }
        assertThrows(AiException::class.java) { AiRuleParser.parseDescription("```\n```") }
    }

    @Test
    fun extractionKeepsNestedArraysInRuleJson() {
        val reply = """prefix [{"find":"[a-z]+","replacement":"x"}] suffix"""
        val extracted = AiRuleParser.extractJsonArray(reply)
        assertNotNull(extracted)
        val recipe = AiRuleParser.parseRules(reply).single()
        assertEquals("[a-z]+", recipe.find)
    }
}
