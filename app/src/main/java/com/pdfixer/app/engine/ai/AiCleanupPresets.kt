package com.pdfixer.app.engine.ai

/**
 * Prompt presets for "Fix with AI". There is one built-in correction prompt.
 * It is loaded into the prompt box, not sent, so the user can edit it or add
 * their own tasks before sending.
 */
object AiCleanupPresets {

    const val DEFAULT_TITLE = "Fix OCR text"

    const val DEFAULT_PROMPT =
        "Take this OCR text and correct spelling issues, improper punctuation, " +
            "broken hyphenated words, extra spaces, and any additional OCR artifacts or errors."
}
