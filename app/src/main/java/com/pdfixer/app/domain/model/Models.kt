package com.pdfixer.app.domain.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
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

/** A point in page-normalized coordinates (0..1), measured from the top-left. */
data class NormalizedPoint(val x: Float, val y: Float)

/**
 * Four corners of a text box in page-normalized coordinates, clockwise from the
 * top-left corner: top-left, top-right, bottom-right, bottom-left. On a skewed
 * scan the top edge tilts and [rotationRadians] reports the tilt.
 */
data class NormalizedQuad(
    val topLeft: NormalizedPoint,
    val topRight: NormalizedPoint,
    val bottomRight: NormalizedPoint,
    val bottomLeft: NormalizedPoint,
) {
    fun points(): List<NormalizedPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /** Tilt of the top edge in radians. Positive means the line goes down to the right. */
    val rotationRadians: Float
        get() = atan2(topRight.y - topLeft.y, topRight.x - topLeft.x)

    val rotationDegrees: Float
        get() = Math.toDegrees(rotationRadians.toDouble()).toFloat()

    val boundingBox: NormalizedBox
        get() {
            val xs = points().map { it.x }
            val ys = points().map { it.y }
            return NormalizedBox(xs.min(), ys.min(), xs.max(), ys.max())
        }

    fun isUsable(): Boolean {
        val pts = points()
        if (pts.any { !it.x.isFinite() || !it.y.isFinite() }) return false
        if (pts.any { it.x < -0.25f || it.x > 1.25f || it.y < -0.25f || it.y > 1.25f }) return false
        val area = abs(polygonArea(pts))
        if (area < 0.000001f) return false
        return isConvex(pts)
    }

    /** True when a normalized point is inside this convex quad. */
    fun contains(x: Float, y: Float): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        return isConvex(points()) && NormalizedQuadContainsCheck.contains(points(), x, y)
    }
}

/** One OCR word (ML Kit element) with its own page box and optional corners. */
data class OcrWord(
    val text: String,
    val box: NormalizedBox,
    /** Four corners from OCR, clockwise from top-left. Empty when only [box] is known. */
    val cornerPoints: List<NormalizedPoint> = emptyList(),
) {
    val quad: NormalizedQuad? get() = normalizedQuadFromPoints(cornerPoints)

    /** True when OCR gave four usable corners for this word. */
    val hasCorners: Boolean get() = quad != null

    val rotationRadians: Float get() = quad?.rotationRadians ?: 0f

    val rotationDegrees: Float get() = quad?.rotationDegrees ?: 0f
}

/** One OCR text line. [box] maps the line back to the page image. */
data class OcrLine(
    val id: String,
    val text: String,
    val box: NormalizedBox,
    /** Word boxes from OCR. Empty when the page has no word-level boxes. */
    val words: List<OcrWord> = emptyList(),
    /** Four corners from OCR, clockwise from top-left. Empty when only [box] is known. */
    val cornerPoints: List<NormalizedPoint> = emptyList(),
) {
    val quad: NormalizedQuad? get() = normalizedQuadFromPoints(cornerPoints)

    /** True when OCR gave four usable corners for this line. */
    val hasCorners: Boolean get() = quad != null

    val rotationRadians: Float get() = quad?.rotationRadians ?: 0f

    val rotationDegrees: Float get() = quad?.rotationDegrees ?: 0f

    /** Quad for layout: OCR corners when usable, else the axis-aligned [box]. */
    fun anchorQuad(): NormalizedQuad? = quad ?: normalizedQuadFromBox(box)
}

/** Returns a usable quad for exactly four corner points, or null. */
fun normalizedQuadFromPoints(points: List<NormalizedPoint>?): NormalizedQuad? {
    if (points == null || points.size != 4) return null
    val quad = NormalizedQuad(points[0], points[1], points[2], points[3])
    return quad.takeIf { it.isUsable() }
}

/** Builds an axis-aligned quad from [box], or null when the box is unusable. */
fun normalizedQuadFromBox(box: NormalizedBox): NormalizedQuad? {
    if (!box.isUsable()) return null
    return NormalizedQuad(
        topLeft = NormalizedPoint(box.left, box.top),
        topRight = NormalizedPoint(box.right, box.top),
        bottomRight = NormalizedPoint(box.right, box.bottom),
        bottomLeft = NormalizedPoint(box.left, box.bottom),
    )
}

private fun polygonArea(pts: List<NormalizedPoint>): Float {
    var sum = 0f
    for (index in pts.indices) {
        val a = pts[index]
        val b = pts[(index + 1) % pts.size]
        sum += a.x * b.y - b.x * a.y
    }
    return sum / 2f
}

private fun isConvex(pts: List<NormalizedPoint>): Boolean {
    if (pts.size != 4) return false
    var sign = 0
    for (index in pts.indices) {
        val a = pts[index]
        val b = pts[(index + 1) % pts.size]
        val c = pts[(index + 2) % pts.size]
        val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        if (abs(cross) < 1e-7f) continue
        val current = if (cross > 0f) 1 else -1
        if (sign == 0) sign = current else if (sign != current) return false
    }
    return sign != 0
}

/** Convex polygon containment with consistent edge-side signs. */
private object NormalizedQuadContainsCheck {
    fun contains(pts: List<NormalizedPoint>, x: Float, y: Float): Boolean {
        var sign = 0
        for (index in pts.indices) {
            val a = pts[index]
            val b = pts[(index + 1) % pts.size]
            val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            if (abs(cross) < 1e-7f) continue
            val current = if (cross > 0f) 1 else -1
            if (sign == 0) sign = current else if (sign != current) return false
        }
        return true
    }
}

/**
 * One page of the working document.
 *
 * [imagePath] points to the flattened page image in app-private storage.
 * [widthPt] and [heightPt] are the PDF page dimensions in points.
 * [layoutFallback] means the original line positions are no longer reliable
 * (lines were merged or split heavily). Lines normally get new auto-placed
 * boxes; if the boxes are unusable, the exporter lays text in a clean column.
 * [isRedactionMode] locks the page to its original OCR anchors: no column
 * reflow, no line merging, and every edit stays inside its original box.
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
    val isRedactionMode: Boolean = false,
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

    /** Converts one bitmap pixel (top-left origin) to a normalized point. */
    fun pixelPointToNormalized(
        xPx: Float,
        yPx: Float,
        bitmapWidth: Int,
        bitmapHeight: Int,
    ): NormalizedPoint {
        if (bitmapWidth <= 0 || bitmapHeight <= 0) return NormalizedPoint(0f, 0f)
        return NormalizedPoint(
            x = (xPx / bitmapWidth).coerceIn(0f, 1f),
            y = (yPx / bitmapHeight).coerceIn(0f, 1f),
        )
    }

    /** Converts a normalized point to PDF points (bottom-left origin, 72 DPI). */
    fun normalizedPointToPdf(
        point: NormalizedPoint,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): PdfPoint = PdfPoint(
        x = point.x * pageWidthPt,
        y = (1f - point.y) * pageHeightPt,
    )

    /** Converts a normalized quad to PDF points, keeping the corner order. */
    fun normalizedQuadToPdf(
        quad: NormalizedQuad,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): PdfQuad = PdfQuad(
        topLeft = normalizedPointToPdf(quad.topLeft, pageWidthPt, pageHeightPt),
        topRight = normalizedPointToPdf(quad.topRight, pageWidthPt, pageHeightPt),
        bottomRight = normalizedPointToPdf(quad.bottomRight, pageWidthPt, pageHeightPt),
        bottomLeft = normalizedPointToPdf(quad.bottomLeft, pageWidthPt, pageHeightPt),
    )

    /**
     * Builds the six-element PDF text matrix (Tm) for [text] inside [quad] (PDF
     * points, bottom-left origin). The baseline follows the top edge from
     * top-left to top-right, so skewed text keeps the scan's angle.
     *
     * [advanceAtSize1] is the font advance width of the text at size 1, so the
     * horizontal scale fits the whole string inside the physical box width.
     *
     * With theta the top-edge angle in PDF space:
     * a = sx*cos(theta), b = sx*sin(theta), c = -sy*sin(theta), d = sy*cos(theta),
     * e = baseline x, f = baseline y. The bitmap y-axis points down, so an image
     * tilt that goes down to the right becomes a counter-clockwise PDF angle:
     * its baseline vector is (cos(tilt), -sin(tilt)) in PDF space.
     */
    fun textMatrixForPdfQuad(quad: PdfQuad, advanceAtSize1: Float): PdfTextPlacement? {
        if (!(advanceAtSize1 > 0.0001f) || !advanceAtSize1.isFinite()) return null
        val topX = quad.topRight.x - quad.topLeft.x
        val topY = quad.topRight.y - quad.topLeft.y
        val width = hypot(topX, topY)
        val upX = quad.topLeft.x - quad.bottomLeft.x
        val upY = quad.topLeft.y - quad.bottomLeft.y
        val height = hypot(upX, upY)
        if (!(width > 0.05f) || !(height > 0.05f)) return null
        val ux = topX / width
        val uy = topY / width
        val vx = upX / height
        val vy = upY / height
        if (ux * vy - uy * vx <= 0f) return null
        val fontSize = max(MIN_PDF_FONT_SIZE, height * 0.82f)
        val naturalWidth = advanceAtSize1 * fontSize
        if (!(naturalWidth > 0.0001f)) return null
        val horizontal = (width / naturalWidth).coerceIn(MIN_HORIZONTAL_SCALE, MAX_HORIZONTAL_SCALE)
        val sx = fontSize * horizontal
        val sy = fontSize
        val originX = quad.bottomLeft.x + 0.10f * upX
        val originY = quad.bottomLeft.y + 0.10f * upY
        val matrix = PdfTextMatrix(
            a = sx * ux,
            b = sx * uy,
            c = sy * vx,
            d = sy * vy,
            e = originX,
            f = originY,
        )
        val xs = listOf(quad.topLeft.x, quad.topRight.x, quad.bottomRight.x, quad.bottomLeft.x)
        val ys = listOf(quad.topLeft.y, quad.topRight.y, quad.bottomRight.y, quad.bottomLeft.y)
        return PdfTextPlacement(
            matrix = matrix,
            quad = quad,
            left = xs.min(),
            bottom = ys.min(),
            right = xs.max(),
            top = ys.max(),
        )
    }

    /** Same as [textMatrixForPdfQuad] for a normalized quad. */
    fun textMatrixForNormalizedQuad(
        quad: NormalizedQuad,
        pageWidthPt: Float,
        pageHeightPt: Float,
        advanceAtSize1: Float,
    ): PdfTextPlacement? = textMatrixForPdfQuad(
        quad = normalizedQuadToPdf(quad, pageWidthPt, pageHeightPt),
        advanceAtSize1 = advanceAtSize1,
    )

    private const val MIN_PDF_FONT_SIZE = 1.5f
    private const val MIN_HORIZONTAL_SCALE = 0.001f
    private const val MAX_HORIZONTAL_SCALE = 1.6f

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

/** A point in PDF points, measured from the bottom-left corner. */
data class PdfPoint(val x: Float, val y: Float)

/** Four corners in PDF points, clockwise from top-left: TL, TR, BR, BL. */
data class PdfQuad(
    val topLeft: PdfPoint,
    val topRight: PdfPoint,
    val bottomRight: PdfPoint,
    val bottomLeft: PdfPoint,
) {
    fun points(): List<PdfPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun bounds(): PdfRect {
        val xs = points().map { it.x }
        val ys = points().map { it.y }
        return PdfRect(left = xs.min(), bottom = ys.min(), right = xs.max(), top = ys.max())
    }
}

/** The six numbers of a PDF text matrix (Tm) `[a b c d e f]`. */
data class PdfTextMatrix(
    val a: Float,
    val b: Float,
    val c: Float,
    val d: Float,
    val e: Float,
    val f: Float,
) {
    val isRotated: Boolean get() = abs(b) > 0.0001f || abs(c) > 0.0001f
}

/** Text matrix plus the PDF box and quad it was built from. */
data class PdfTextPlacement(
    val matrix: PdfTextMatrix,
    val quad: PdfQuad,
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float,
)
