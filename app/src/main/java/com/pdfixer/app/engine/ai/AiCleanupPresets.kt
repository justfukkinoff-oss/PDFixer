package com.pdfixer.app.engine.ai

/**
 * One-tap AI fixes. Each preset carries its own complete instruction, so the
 * user never has to write a prompt. [sendsPageImages] tells the UI exactly what
 * goes to the provider: the page image plus OCR text, or text only.
 */
data class AiFixPreset(
    val id: String,
    val title: String,
    val description: String,
    val instruction: String,
    val sendsPageImages: Boolean,
)

object AiCleanupPresets {

    /** Presets that send each page image together with its OCR text. */
    val imagePresets: List<AiFixPreset> = listOf(
        AiFixPreset(
            id = "clean-ocr",
            title = "Clean OCR text",
            description = "Fix broken words, line-break hyphens, spacing, punctuation, ligatures, and obvious reading mistakes.",
            instruction = "Clean this OCR text. Fix broken words, line-break hyphens, extra spaces, ligatures, " +
                "punctuation, and obvious OCR mistakes. Use the page image to read unclear words correctly. " +
                "Keep the original language, meaning, and line order.",
            sendsPageImages = true,
        ),
        AiFixPreset(
            id = "fix-ocr-misreads",
            title = "Fix OCR reading mistakes",
            description = "Correct words the text reader misread (for example CLEVElANdI222 to CLEVELAND), using the page image as the reference.",
            instruction = "Correct words that the OCR misread. Use the page image as the reference for names, numbers, " +
                "and unusual words. Do not rewrite text that is already correct. Keep the original language and line order.",
            sendsPageImages = true,
        ),
        AiFixPreset(
            id = "fix-numbers-names",
            title = "Fix names, numbers & addresses",
            description = "Check names, dates, case numbers, amounts, and addresses against the page image.",
            instruction = "Check names, dates, case numbers, amounts, and addresses against the page image and correct " +
                "any characters the OCR got wrong. Change nothing else. Keep the original layout line by line.",
            sendsPageImages = true,
        ),
    )

    /** Presets that send only the document text, for the whole document at once. */
    val textPresets: List<AiFixPreset> = listOf(
        AiFixPreset(
            id = "headers-footers",
            title = "Remove headers, footers & page numbers",
            description = "Remove repeated running headers, footers, and standalone page numbers.",
            instruction = "Remove repeated running headers and footers at the top and bottom of each page, and remove " +
                "standalone page numbers. Keep real headings that are part of the content. " +
                "Keep every page marker line such as === PAGE 2 === unchanged.",
            sendsPageImages = false,
        ),
        AiFixPreset(
            id = "join-line-numbers",
            title = "Join line numbers with text",
            description = "Join line numbers that sit alone on a line with the text that follows.",
            instruction = "Join line numbers that sit alone on a line with the text on the next line. " +
                "Example: '12.' on one line and 'The court ruled' on the next line becomes '12. The court ruled'. " +
                "Keep every page marker line such as === PAGE 2 === unchanged.",
            sendsPageImages = false,
        ),
        AiFixPreset(
            id = "spelling-punctuation",
            title = "Fix spelling, punctuation & capitals",
            description = "Correct spelling and punctuation and tidy capitalization without rewriting the text.",
            instruction = "Fix spelling mistakes, punctuation, and capitalization. Keep the original wording, language, " +
                "and line breaks. Do not paraphrase or summarize. Keep every page marker line such as === PAGE 2 === unchanged.",
            sendsPageImages = false,
        ),
        AiFixPreset(
            id = "join-hyphens",
            title = "Join hyphenated words",
            description = "Join words split across line breaks with a hyphen, such as 'docu-' and 'ment'.",
            instruction = "Join words split across a line break with a hyphen. Remove the hyphen and join the word. " +
                "Example: 'docu-' on one line and 'ment' on the next line becomes 'document'. " +
                "Do not join real compound words that keep their hyphen. Keep every page marker line unchanged.",
            sendsPageImages = false,
        ),
        AiFixPreset(
            id = "tidy-lines",
            title = "Tidy spacing & broken lines",
            description = "Collapse repeated spaces and join lines broken in the middle of a sentence.",
            instruction = "Collapse repeated spaces and join lines that break in the middle of a sentence into one line. " +
                "Keep paragraph breaks and real list items on their own lines. " +
                "Keep every page marker line such as === PAGE 2 === unchanged.",
            sendsPageImages = false,
        ),
    )

    val all: List<AiFixPreset> get() = imagePresets + textPresets
}
