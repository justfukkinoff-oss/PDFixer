package com.pdfixer.app.domain.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A rectangle in page-normalized coordinates (0..1), measured from the top-left. */
data class NormalizedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun isUsable(): Boolean {
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return false
        return right > left + 0.001f &&
            bottom > top + 0.001f &&
            left >= -0.02f &&
            top >= -0.02f &&
            right <= 1.02f &&
            bottom <= 1.02f
    }

    fun clamped(): NormalizedBox = NormalizedBox(
        left = left.coerceIn(0f, 1f),
        top = top.coerceIn(0f, 1f),
        right = right.coerceIn(0f, 1f),
        bottom = bottom.coerceIn(0f, 1f),
    )

    fun union(other: NormalizedBox): NormalizedBox = NormalizedBox(
        left = min(left, other.left),
        top = min(top, other.top),
        right = max(right, other.right),
        bottom = max(bottom, other.bottom),
    )
}

/** One OCR word with its own page box, so PDF search hits land on the right word. */
data class OcrWord(
    val text: String,
    val box: NormalizedBox,
)

/** One OCR text line. [box] maps the line back to the page image. */
data class OcrLine(
    val id: String,
    val text: String,
    val box: NormalizedBox,
    /** Word boxes from OCR. Empty when the page has no word-level boxes. */
    val words: List<OcrWord> = emptyList(),
)

/**
 * One page of the working document.
 *
 * [imagePath] points to the flattened page image in app-private storage.
 * [widthPt] and [heightPt] are the PDF page dimensions in points.
 * [layoutFallback] means the original line positions are no longer reliable
 * (lines were merged or split heavily). Lines normally get new auto-placed
 * boxes; if the boxes are unusable, the exporter lays text in a clean column.
 */
data class PdfPage(
    val index: Int,
    val imagePath: String,
    val widthPx: Int,
    val heightPx: Int,
    val widthPt: Float,
    val heightPt: Float,
    val lines: List<OcrLine>,
    val layoutFallback: Boolean = false,
) {
    fun text(): String = lines.joinToString("\n") { it.text }
}

enum class CleanupAction(val title: String, val description: String) {
    FIX_EXTRA_SPACES(
        title = "Fix Extra Spaces",
        description = "Collapse repeated spaces and tidy blank lines.",
    ),
    FIX_LINE_BREAK_HYPHENS(
        title = "Fix Line-Break Hyphens",
        description = "Join words that were split at the end of a line.",
    ),
    FIX_ENCODING_LIGATURES(
        title = "Fix Encoding/Ligatures",
        description = "Repair ligatures, broken accents, and odd spacing characters.",
    ),
}

enum class RuleSource { OFFLINE, AI, PERSONAL, PACK }

/**
 * A deterministic text recipe. The same recipe can come from the offline phrase
 * mapper, a saved personal fix, a rule pack, or the optional AI helper.
 *
 * When [crossLine] is false, the pattern runs on each line. When it is true, the
 * pattern runs on the whole page text with line anchors and dot-all enabled.
 */
data class RuleRecipe(
    val title: String,
    val find: String,
    val replacement: String = "",
    val ignoreCase: Boolean = false,
    val crossLine: Boolean = false,
    val global: Boolean = true,
    val explanation: String = "",
    val source: RuleSource = RuleSource.OFFLINE,
)

/** A rule in the user's personal library. Toggling [enabled] includes it in "Apply enabled". */
data class SavedRule(
    val id: String,
    val recipe: RuleRecipe,
    val enabled: Boolean = true,
)

enum class PreviewKind { RULES, PAGE_CLEAN, DOCUMENT_CLEAN, PHOTO_DESCRIPTIONS }

data class PagePreview(
    val pageIndex: Int,
    val before: String,
    val after: String,
)

/**
 * A before/after preview that the user must confirm. Nothing is applied until
 * the user taps "Apply changes".
 */
data class PendingPreview(
    val title: String,
    val explanation: String,
    val kind: PreviewKind,
    val sourceLabel: String,
    val pageChanges: List<PagePreview>,
    val totalReplacements: Int,
    val recipes: List<RuleRecipe> = emptyList(),
    val targetPageIndices: List<Int> = emptyList(),
    val cleanedLines: List<String> = emptyList(),
    val pageIndex: Int? = null,
    val saveCandidate: RuleRecipe? = null,
    val cleanedDocumentText: String = "",
    val photoDescriptions: Map<Int, String> = emptyMap(),
    /** Multi-page AI page cleanup: page index to cleaned lines. */
    val pageCleanups: Map<Int, List<String>> = emptyMap(),
)

enum class ExportFormat(val label: String, val mimeType: String, val extension: String) {
    PDF("Searchable PDF", "application/pdf", "pdf"),
    TXT("Plain text", "text/plain", "txt"),
    MD("Markdown", "text/markdown", "md"),
}

enum class PipelineStage(val step: Int, val title: String) {
    FLATTEN(1, "Flatten"),
    OCR(2, "Read text"),
    CLEAN(3, "Clean"),
    EXPORT(4, "Export"),
}

data class ProgressInfo(
    val stage: PipelineStage,
    val title: String,
    val detail: String,
    val current: Int = 0,
    val total: Int = 0,
) {
    val fraction: Float?
        get() = if (total > 0) (current.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
}

data class SelectionInfo(
    val pageIndex: Int,
    val lineId: String,
    val start: Int,
    val end: Int,
    val text: String,
)

/** How much thinking a provider model may do before it writes its answer. */
enum class AiReasoningLevel(val label: String) {
    DEFAULT("Model default"),
    OFF("Off"),
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High");

    /** OpenAI-style effort word for providers that accept top-level reasoning_effort. */
    val effort: String?
        get() = when (this) {
            DEFAULT -> null
            OFF -> "none"
            LOW -> "low"
            MEDIUM -> "medium"
            HIGH -> "high"
        }

    companion object {
        fun fromName(name: String?): AiReasoningLevel =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** Where text fixes run: a provider API or a downloaded local GGUF model. */
enum class AiTextBackend { PROVIDER, LOCAL }

data class AiSettings(
    val textBackend: AiTextBackend = AiTextBackend.PROVIDER,
    val endpoint: String = DEFAULT_ENDPOINT,
    val model: String = DEFAULT_MODEL,
    val reasoningLevel: AiReasoningLevel = AiReasoningLevel.DEFAULT,
    /** File name of the downloaded GGUF model used for text fixes. */
    val localModel: String = "",
    /** Provider endpoint for photo descriptions. Blank uses [endpoint]. */
    val visionEndpoint: String = "",
    /** Model used only for photo and diagram descriptions. It must read images. */
    val visionModel: String = "",
    val hasKey: Boolean = false,
    /** True when a separate API key is saved for the photo provider. */
    val hasVisionKey: Boolean = false,
) {
    val usesLocalText: Boolean get() = textBackend == AiTextBackend.LOCAL

    val effectiveVisionEndpoint: String
        get() = visionEndpoint.trim().ifEmpty { endpoint.trim() }

    /** Vision model to use. Falls back to the text model only when text uses a provider. */
    val effectiveVisionModel: String
        get() = visionModel.trim().ifEmpty { if (usesLocalText) "" else model.trim() }

    val visionUsesTextProvider: Boolean
        get() = effectiveVisionEndpoint.equals(endpoint.trim(), ignoreCase = true)

    /** True when text fixes have a key (provider) or a downloaded model (local). */
    val hasTextAccess: Boolean
        get() = if (usesLocalText) localModel.isNotBlank() else hasKey

    /** True when photo descriptions have a vision model and a provider key to call. */
    val hasVisionAccess: Boolean
        get() = effectiveVisionModel.isNotBlank() &&
            if (visionUsesTextProvider) (hasKey || hasVisionKey) else hasVisionKey

    val providerName: String get() = providerNameFor(endpoint)

    val visionProviderName: String get() = providerNameFor(effectiveVisionEndpoint)

    val textModelLabel: String
        get() = if (usesLocalText) localModel.ifBlank { "No local model" } else model

    /** Settings for a photo description call: its own endpoint and model. */
    fun forVision(): AiSettings = copy(
        endpoint = effectiveVisionEndpoint,
        model = effectiveVisionModel,
    )

    companion object {
        fun providerNameFor(endpoint: String): String =
            PROVIDERS.firstOrNull { it.endpoint.equals(endpoint.trim(), ignoreCase = true) }?.name ?: "Custom provider"

        const val DEFAULT_ENDPOINT = "https://api.openai.com/v1/chat/completions"
        const val DEFAULT_MODEL = "gpt-4o-mini"
        const val OPENROUTER_ENDPOINT = "https://openrouter.ai/api/v1/chat/completions"
        const val OPENROUTER_MODEL = "openai/gpt-4o-mini"

        /** Built-in OpenAI-compatible providers. The user can still type any other endpoint. */
        val PROVIDERS = listOf(
            AiProviderPreset("OpenAI", DEFAULT_ENDPOINT, DEFAULT_MODEL),
            AiProviderPreset("OpenRouter", OPENROUTER_ENDPOINT, OPENROUTER_MODEL),
            AiProviderPreset("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.5-flash"),
            AiProviderPreset("Anthropic Claude", "https://api.anthropic.com/v1/chat/completions", "claude-sonnet-4-5"),
            AiProviderPreset("Groq", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
            AiProviderPreset("xAI Grok", "https://api.x.ai/v1/chat/completions", "grok-4-fast"),
            AiProviderPreset("DeepSeek", "https://api.deepseek.com/chat/completions", "deepseek-chat"),
            AiProviderPreset("Mistral AI", "https://api.mistral.ai/v1/chat/completions", "mistral-small-latest"),
            AiProviderPreset("NVIDIA NIM", "https://integrate.api.nvidia.com/v1/chat/completions", "meta/llama-3.3-70b-instruct"),
            AiProviderPreset("Together AI", "https://api.together.xyz/v1/chat/completions", "meta-llama/Llama-3.3-70B-Instruct-Turbo"),
            AiProviderPreset("Cerebras", "https://api.cerebras.ai/v1/chat/completions", "gpt-oss-120b"),
        )
    }
}

data class AiProviderPreset(
    val name: String,
    val endpoint: String,
    val model: String,
)

/**
 * One model returned by a provider's /models endpoint. Optional details come
 * from the provider when it reports them (OpenRouter, Groq, DeepSeek, and
 * others include them). They let PDFixer size AI requests to the model.
 */
data class AiModelInfo(
    val id: String,
    val name: String = "",
    val contextTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    val supportsImage: Boolean? = null,
    /** Effort words from the provider, highest first (for example max, high, low). */
    val supportedEfforts: List<String>? = null,
    /** True when the model always thinks and cannot turn reasoning off. */
    val reasoningMandatory: Boolean? = null,
    /** True when the provider accepts reasoning.max_tokens for this model. */
    val supportsReasoningMaxTokens: Boolean? = null,
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The app's built-in text tools. They run offline and can be undone. */
enum class TextTool(val title: String) {
    EXTRA_SPACES("Remove extra spaces"),
    JOIN_HYPHENS("Join line-break hyphens"),
    FIX_LIGATURES("Fix ligatures & encoding"),
    REMOVE_BLANK_LINES("Remove empty lines"),
}

/** One request-sized part of an AI fix. Parts always follow whole page sections. */
data class AiChunk(
    val id: Int,
    val startSection: Int,
    val endSection: Int,
    val depth: Int = 0,
    val originalText: String,
    val text: String = "",
    val status: ChunkStatus = ChunkStatus.PENDING,
    val error: String? = null,
)

enum class ChunkStatus { PENDING, DONE }

enum class SessionStatus { RUNNING, PAUSED, FAILED, COMPLETED }

/**
 * State of one "Fix with AI" session. Completed parts stay in the editor and
 * are never sent again. A retry sends only the parts that are still pending.
 */
data class AiSession(
    val id: String,
    val instruction: String,
    val chunks: List<AiChunk>,
    val status: SessionStatus = SessionStatus.PAUSED,
    val model: String = "",
    val messageId: Long = 0L,
    val error: String? = null,
) {
    val completedCount: Int get() = chunks.count { it.status == ChunkStatus.DONE }
    val pendingCount: Int get() = chunks.count { it.status == ChunkStatus.PENDING }
}

/** One page waiting for an AI photo description. */
data class PhotoChunk(
    val id: Int,
    val pageIndex: Int,
    val sectionIndex: Int,
    val description: String = "",
    val status: ChunkStatus = ChunkStatus.PENDING,
    val error: String? = null,
)

/**
 * State of one photo description run. Each page is sent once. Completed pages
 * stay in the editor text and are never sent again on retry.
 */
data class PhotoSession(
    val id: String,
    val instruction: String,
    val items: List<PhotoChunk>,
    val status: SessionStatus = SessionStatus.PAUSED,
    val model: String = "",
    val messageId: Long = 0L,
    val error: String? = null,
) {
    val completedCount: Int get() = items.count { it.status == ChunkStatus.DONE }
    val pendingCount: Int get() = items.count { it.status == ChunkStatus.PENDING }
}

/** Saved to disk for draft recovery. */
data class ProjectDraft(
    val version: Int = DRAFT_VERSION,
    val documentName: String,
    val dpi: Int,
    val pages: List<PdfPage>,
    val currentPageIndex: Int = 0,
    val editorText: String = "",
    val aiSession: AiSession? = null,
    val photoSession: PhotoSession? = null,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val DRAFT_VERSION = 2
    }
}

data class RulesFile(
    val version: Int = 1,
    val rules: List<SavedRule> = emptyList(),
)

data class ExportOptions(
    val format: ExportFormat,
    val suggestedName: String,
    val pageCount: Int,
    val dpi: Int,
)

/** Maps OCR pixel boxes to PDF points and back. Pure math, safe to unit test. */
object CoordinateMapper {
    fun pixelBoxToNormalized(
        leftPx: Int,
        topPx: Int,
        rightPx: Int,
        bottomPx: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
    ): NormalizedBox {
        if (bitmapWidth <= 0 || bitmapHeight <= 0) {
            return NormalizedBox(0f, 0f, 1f, 1f)
        }
        return NormalizedBox(
            left = leftPx.toFloat() / bitmapWidth,
            top = topPx.toFloat() / bitmapHeight,
            right = rightPx.toFloat() / bitmapWidth,
            bottom = bottomPx.toFloat() / bitmapHeight,
        ).clamped()
    }

    /** Converts a normalized box to a PDF rectangle with a bottom-left origin. */
    fun normalizedBoxToPdfRect(
        box: NormalizedBox,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): PdfRect = PdfRect(
        left = box.left * pageWidthPt,
        bottom = (1f - box.bottom) * pageHeightPt,
        right = box.right * pageWidthPt,
        top = (1f - box.top) * pageHeightPt,
    )

    /** Scale factor from bitmap pixels to PDF points, per axis. */
    fun bitmapToPdfScale(
        bitmapWidth: Int,
        bitmapHeight: Int,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): Pair<Float, Float> {
        val sx = if (bitmapWidth > 0) pageWidthPt / bitmapWidth.toFloat() else 1f
        val sy = if (bitmapHeight > 0) pageHeightPt / bitmapHeight.toFloat() else 1f
        return sx to sy
    }

    fun pdfRectToNormalized(
        rect: PdfRect,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): NormalizedBox {
        if (pageWidthPt <= 0f || pageHeightPt <= 0f) return NormalizedBox(0f, 0f, 1f, 1f)
        return NormalizedBox(
            left = rect.left / pageWidthPt,
            top = (pageHeightPt - rect.top) / pageHeightPt,
            right = rect.right / pageWidthPt,
            bottom = (pageHeightPt - rect.bottom) / pageHeightPt,
        ).clamped()
    }

    /** Bitmap size for a PDF page at a given DPI, rounded to whole pixels. */
    fun bitmapSizeForDpi(pageWidthPt: Float, pageHeightPt: Float, dpi: Int): Pair<Int, Int> {
        val scale = dpi.coerceIn(200, 300) / 72f
        return max(1, (pageWidthPt * scale).roundToInt()) to max(1, (pageHeightPt * scale).roundToInt())
    }

    /**
     * Bitmap size for OCR. Pages with tiny PDF dimensions can rasterize below
     * ML Kit's 32 px minimum, so they are enlarged at the same aspect ratio.
     * Normal pages keep the exact size for the chosen DPI.
     */
    fun bitmapSizeForOcr(pageWidthPt: Float, pageHeightPt: Float, dpi: Int): Pair<Int, Int> {
        val (width, height) = bitmapSizeForDpi(pageWidthPt, pageHeightPt, dpi)
        val longSide = max(width, height)
        val shortSide = min(width, height)
        var factor = 1.0
        if (longSide < MIN_OCR_LONG_SIDE_PX) {
            factor = max(factor, MIN_OCR_LONG_SIDE_PX.toDouble() / longSide)
        }
        if (shortSide < MIN_OCR_SHORT_SIDE_PX) {
            factor = max(factor, MIN_OCR_SHORT_SIDE_PX.toDouble() / shortSide)
        }
        if (factor <= 1.0) return width to height

        // Keep extreme page shapes from allocating an unusable bitmap.
        val maxBySide = MAX_OCR_UPSCALE_SIDE_PX.toDouble() / longSide
        val maxByArea = sqrt(MAX_OCR_UPSCALE_PIXELS / (width.toDouble() * height.toDouble()))
        val capped = min(factor, min(maxBySide, maxByArea))
        if (capped <= 1.0) return width to height
        val scaledWidth = (width * capped).roundToInt().coerceAtLeast(1)
        val scaledHeight = (height * capped).roundToInt().coerceAtLeast(1)
        return scaledWidth to scaledHeight
    }

    private const val MIN_OCR_LONG_SIDE_PX = 1280
    private const val MIN_OCR_SHORT_SIDE_PX = 64
    private const val MAX_OCR_UPSCALE_SIDE_PX = 8192
    private const val MAX_OCR_UPSCALE_PIXELS = 24_000_000.0
}

data class PdfRect(
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = top - bottom
}
