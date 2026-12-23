package com.pdfixer.app.ui

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pdfixer.app.data.DraftStore
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.CleanupAction
import com.pdfixer.app.domain.model.ExportFormat
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PendingPreview
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PipelineStage
import com.pdfixer.app.domain.model.PreviewKind
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.domain.model.ProjectDraft
import com.pdfixer.app.domain.model.RuleRecipe
import com.pdfixer.app.domain.model.RuleSource
import com.pdfixer.app.domain.model.SavedRule
import com.pdfixer.app.engine.AiImageEncoder
import com.pdfixer.app.domain.model.SelectionInfo
import com.pdfixer.app.engine.AiImageEncoder
import com.pdfixer.app.engine.CleanupEngine
import com.pdfixer.app.engine.DocumentTextCodec
import com.pdfixer.app.engine.FindOptions
import com.pdfixer.app.engine.FindReplaceEngine
import com.pdfixer.app.engine.NaturalLanguageRuleMapper
import com.pdfixer.app.engine.PhotoDescriptions
import com.pdfixer.app.engine.PreviewBuilder
import com.pdfixer.app.engine.RuleMapResult
import com.pdfixer.app.engine.SedPack
import com.pdfixer.app.engine.TextExporter
import com.pdfixer.app.engine.ai.AiContextTooLongException
import com.pdfixer.app.engine.ai.AiException
import com.pdfixer.app.engine.ai.AiFixPreset
import com.pdfixer.app.engine.ai.AiModelCatalog
import com.pdfixer.app.engine.ai.AiRuleParser
import com.pdfixer.app.engine.ai.AiService
import com.pdfixer.app.engine.ai.AiTruncatedException
import com.pdfixer.app.engine.ai.OpenAiCompatibleAiService
import com.pdfixer.app.ocr.MlKitOcrEngine
import com.pdfixer.app.ocr.OcrEngine
import com.pdfixer.app.pdf.PdfExporter
import com.pdfixer.app.pdf.PdfFlattener
import com.pdfixer.app.security.SecureKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val ioDispatcher = Dispatchers.IO
    private val draftStore = DraftStore(application)
    private val flattener = PdfFlattener(application.contentResolver)
    private val exporter = PdfExporter()
    private val ocrEngine: OcrEngine = MlKitOcrEngine()
    private val secureKeyStore = SecureKeyStore(application)
    private val aiService: AiService = OpenAiCompatibleAiService()
    private val appPrefs = application.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val undoStack = ArrayDeque<List<PdfPage>>()
    private val redoStack = ArrayDeque<List<PdfPage>>()
    private var lastTypingKey: String? = null
    private var lastTypingAt = 0L
    private var messageCounter = 0L

    private var processingJob: Job? = null
    private var exportJob: Job? = null
    private var aiJob: Job? = null
    private var modelsJob: Job? = null
    private var saveJob: Job? = null

    init {
        initialize()
    }

    // ---------------------------------------------------------------------
    // Startup, draft recovery
    // ---------------------------------------------------------------------

    private fun initialize() {
        viewModelScope.launch {
            val loaded = withContext(ioDispatcher) {
                val rules = runCatching { draftStore.loadRules() }.getOrDefault(emptyList())
                val endpoint = appPrefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } ?: AiSettings.DEFAULT_ENDPOINT
                val model = appPrefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: AiSettings.DEFAULT_MODEL
                val hasKey = runCatching { secureKeyStore.hasApiKey() }.getOrDefault(false)
                val settings = AiSettings(endpoint = endpoint, model = model, hasKey = hasKey)
                val draft = runCatching { draftStore.loadDraft() }.getOrNull()
                Triple(rules, settings, draft)
            }
            val (rules, settings, draft) = loaded
            if (draft != null) {
                _uiState.update {
                    it.copy(
                        initializing = false,
                        rules = rules,
                        aiSettings = settings,
                        screen = AppScreen.EDITOR,
                        dpi = draft.dpi.coerceIn(200, 300),
                        documentName = draft.documentName.ifBlank { "Document" },
                        pages = draft.pages,
                        editorText = DocumentTextCodec.encode(draft.pages),
                        currentPageIndex = draft.currentPageIndex.coerceIn(0, draft.pages.lastIndex),
                        draftRecovered = true,
                        message = "Draft restored. Your edits are safe.",
                        messageId = nextMessageId(),
                    )
                }
            } else {
                _uiState.update { it.copy(initializing = false, rules = rules, aiSettings = settings) }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Home and pipeline
    // ---------------------------------------------------------------------

    fun onDpiChange(dpi: Int) {
        if (_uiState.value.screen == AppScreen.HOME) {
            _uiState.update { it.copy(dpi = dpi.coerceIn(200, 300)) }
        }
    }

    fun cancelProcessing() {
        processingJob?.cancel()
    }

    fun importPdf(uri: Uri) {
        if (_uiState.value.screen == AppScreen.PROCESSING) return
        val dpi = _uiState.value.dpi.coerceIn(200, 300)
        undoStack.clear()
        redoStack.clear()
        lastTypingKey = null
        saveJob?.cancel()
        _uiState.update {
            it.copy(
                screen = AppScreen.PROCESSING,
                pages = emptyList(),
                documentName = "",
                editorText = "",
                currentPageIndex = 0,
                draftRecovered = false,
                aiFixInstruction = "",
                aiFixError = null,
                photoDescribeError = null,
                selection = null,
                pendingPreview = null,
                nlInstruction = "",
                nlError = null,
                nlSuggestions = emptyList(),
                canUndo = false,
                canRedo = false,
                exportProgress = null,
                processing = ProgressInfo(PipelineStage.FLATTEN, "Flattening pages", "Preparing your PDF…", 0, 0),
            )
        }

        processingJob = viewModelScope.launch {
            var documentName = "Document"
            try {
                val pages = withContext(ioDispatcher) {
                    draftStore.resetWorkspace()
                    val rawName = flattener.copySource(uri, draftStore.sourcePdfFile, "Document")
                    documentName = cleanDocumentName(rawName)
                    val count = flattener.pageCount(draftStore.sourcePdfFile)
                    _uiState.update {
                        it.copy(
                            processing = ProgressInfo(
                                stage = PipelineStage.FLATTEN,
                                title = "Flattening pages",
                                detail = "0 of $count pages converted to images",
                                current = 0,
                                total = count,
                            ),
                        )
                    }
                    val rasterPages = flattener.rasterize(
                        sourceFile = draftStore.sourcePdfFile,
                        outputDir = draftStore.draftDirectory,
                        dpi = dpi,
                        totalPages = count,
                    ) { raster ->
                        _uiState.update {
                            it.copy(
                                processing = ProgressInfo(
                                    stage = PipelineStage.FLATTEN,
                                    title = "Flattening pages",
                                    detail = "Page ${raster.index} of $count converted to an image at $dpi DPI",
                                    current = raster.index,
                                    total = count,
                                ),
                            )
                        }
                    }

                    val ocrPages = ArrayList<PdfPage>(rasterPages.size)
                    _uiState.update {
                        it.copy(
                            processing = ProgressInfo(
                                stage = PipelineStage.OCR,
                                title = "Reading text on this device",
                                detail = "Starting OCR…",
                                current = 0,
                                total = rasterPages.size,
                            ),
                        )
                    }
                    for ((position, raster) in rasterPages.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        val bitmap = BitmapFactory.decodeFile(raster.imagePath)
                            ?: throw IOException("Could not reopen page ${raster.index} for text recognition.")
                        val lines = try {
                            ocrEngine.recognize(bitmap, raster.index)
                        } finally {
                            bitmap.recycle()
                        }
                        currentCoroutineContext().ensureActive()
                        ocrPages += PdfPage(
                            index = raster.index,
                            imagePath = raster.imagePath,
                            widthPx = raster.widthPx,
                            heightPx = raster.heightPx,
                            widthPt = raster.widthPt,
                            heightPt = raster.heightPt,
                            lines = lines,
                        )
                        _uiState.update {
                            it.copy(
                                processing = ProgressInfo(
                                    stage = PipelineStage.OCR,
                                    title = "Reading text on this device",
                                    detail = "Page ${position + 1} of ${rasterPages.size} read",
                                    current = position + 1,
                                    total = rasterPages.size,
                                ),
                            )
                        }
                    }
                    val draft = ProjectDraft(
                        documentName = documentName,
                        dpi = dpi,
                        pages = ocrPages,
                        currentPageIndex = 0,
                    )
                    draftStore.saveDraft(draft)
                    ocrPages
                }
                processingJob = null
                val pageWord = if (pages.size == 1) "page" else "pages"
                _uiState.update {
                    it.copy(
                        screen = AppScreen.EDITOR,
                        documentName = documentName,
                        pages = pages,
                        editorText = DocumentTextCodec.encode(pages),
                        currentPageIndex = 0,
                        processing = null,
                        draftRecovered = false,
                        canUndo = false,
                        canRedo = false,
                        message = "Ready. ${pages.size} $pageWord read on this device. A draft is saved automatically.",
                        messageId = nextMessageId(),
                    )
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable + ioDispatcher) { runCatching { draftStore.deleteDraft() } }
                processingJob = null
                _uiState.update {
                    it.copy(
                        screen = AppScreen.HOME,
                        pages = emptyList(),
                        documentName = "",
                        currentPageIndex = 0,
                        processing = null,
                        canUndo = false,
                        canRedo = false,
                        message = "Stopped. Your original PDF was not changed. Nothing was saved.",
                        messageId = nextMessageId(),
                    )
                }
            } catch (e: Exception) {
                withContext(NonCancellable + ioDispatcher) { runCatching { draftStore.deleteDraft() } }
                processingJob = null
                _uiState.update {
                    it.copy(
                        screen = AppScreen.HOME,
                        pages = emptyList(),
                        documentName = "",
                        currentPageIndex = 0,
                        processing = null,
                        canUndo = false,
                        canRedo = false,
                        message = e.message?.takeIf { it.isNotBlank() } ?: "Something went wrong while reading this PDF.",
                        messageId = nextMessageId(),
                    )
                }
            }
        }
    }

    /** Discards the current draft and returns to the home screen. The original file is untouched. */
    fun startOver() {
        processingJob?.cancel()
        exportJob?.cancel()
        aiJob?.cancel()
        modelsJob?.cancel()
        saveJob?.cancel()
        processingJob = null
        exportJob = null
        aiJob = null
        modelsJob = null
        undoStack.clear()
        redoStack.clear()
        lastTypingKey = null
        _uiState.update {
            it.copy(
                screen = AppScreen.HOME,
                pages = emptyList(),
                documentName = "",
                currentPageIndex = 0,
                processing = null,
                exportProgress = null,
                selection = null,
                pendingPreview = null,
                nlInstruction = "",
                nlError = null,
                nlSuggestions = emptyList(),
                editorText = "",
                aiFixInstruction = "",
                aiFixError = null,
                photoDescribeError = null,
                aiTesting = false,
                aiTestStatus = null,
                aiModelsLoading = false,
                aiModelsError = null,
                aiBusyLabel = null,
                canUndo = false,
                canRedo = false,
                draftRecovered = false,
                spellcheckEnabled = false,
                findOptions = FindOptions(),
                message = null,
            )
        }
        viewModelScope.launch(ioDispatcher) { runCatching { draftStore.deleteDraft() } }
    }

    /** Called after the UI has confirmed that the draft can be discarded. */
    fun confirmStartOver() = startOver()

    // ---------------------------------------------------------------------
    // Draft autosave and history
    // ---------------------------------------------------------------------

    private fun scheduleDraftSave(immediate: Boolean = false) {
        val now = _uiState.value
        if (now.pages.isEmpty() || now.screen != AppScreen.EDITOR) return
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            if (!immediate) delay(280)
            val snapshot = _uiState.value
            if (snapshot.pages.isEmpty() || snapshot.screen != AppScreen.EDITOR) return@launch
            val draft = ProjectDraft(
                documentName = snapshot.documentName,
                dpi = snapshot.dpi,
                pages = snapshot.pages,
                currentPageIndex = snapshot.currentPageIndex,
                updatedAt = System.currentTimeMillis(),
            )
            withContext(NonCancellable + ioDispatcher) {
                runCatching { draftStore.saveDraft(draft) }
                    .onFailure { Log.w(TAG, "Draft autosave failed", it) }
            }
        }
    }

    private fun commitPages(
        newPages: List<PdfPage>,
        message: String? = null,
        coalesceKey: String? = null,
        clearSelection: Boolean = true,
        immediateSave: Boolean = true,
        fromEditorText: Boolean = false,
    ) {
        val current = _uiState.value
        if (newPages == current.pages) {
            if (message != null) postMessage(message)
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        val coalesce = coalesceKey != null &&
            coalesceKey == lastTypingKey &&
            nowElapsed - lastTypingAt <= TYPING_COALESCE_MS
        if (!coalesce) {
            undoStack.addLast(current.pages)
            while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
            redoStack.clear()
        }
        lastTypingKey = coalesceKey
        lastTypingAt = if (coalesceKey != null) nowElapsed else 0L
        _uiState.update { state ->
            state.copy(
                pages = newPages,
                editorText = if (fromEditorText) state.editorText else DocumentTextCodec.encode(newPages),
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
                selection = if (clearSelection) null else state.selection,
                selectionClearTick = if (clearSelection) state.selectionClearTick + 1 else state.selectionClearTick,
            )
        }
        if (message != null) postMessage(message)
        scheduleDraftSave(immediate = immediateSave)
    }

    fun undo() {
        val current = _uiState.value
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(current.pages)
        lastTypingKey = null
        lastTypingAt = 0L
        _uiState.update {
            it.copy(
                pages = previous,
                editorText = DocumentTextCodec.encode(previous),
                currentPageIndex = it.currentPageIndex.coerceIn(0, max(0, previous.lastIndex)),
                canUndo = undoStack.isNotEmpty(),
                canRedo = true,
                selection = null,
                selectionClearTick = it.selectionClearTick + 1,
                pendingPreview = null,
            )
        }
        postMessage("Undone.")
        scheduleDraftSave(immediate = true)
    }

    fun redo() {
        val current = _uiState.value
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(current.pages)
        while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        lastTypingKey = null
        lastTypingAt = 0L
        _uiState.update {
            it.copy(
                pages = next,
                editorText = DocumentTextCodec.encode(next),
                currentPageIndex = it.currentPageIndex.coerceIn(0, max(0, next.lastIndex)),
                canUndo = true,
                canRedo = redoStack.isNotEmpty(),
                selection = null,
                selectionClearTick = it.selectionClearTick + 1,
                pendingPreview = null,
            )
        }
        postMessage("Redone.")
        scheduleDraftSave(immediate = true)
    }

    // ---------------------------------------------------------------------
    // Page navigation and line editing
    // ---------------------------------------------------------------------

    fun goToPage(index: Int) {
        val state = _uiState.value
        val target = index.coerceIn(0, max(0, state.pages.lastIndex))
        if (target == state.currentPageIndex) return
        _uiState.update {
            it.copy(
                currentPageIndex = target,
                selection = null,
                selectionClearTick = it.selectionClearTick + 1,
            )
        }
        scheduleDraftSave(immediate = false)
    }

    fun nextPage() = goToPage(_uiState.value.currentPageIndex + 1)

    fun previousPage() = goToPage(_uiState.value.currentPageIndex - 1)

    fun updateLineText(pageIndex: Int, lineId: String, newText: String) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR) return
        val updated = CleanupEngine.updateLineText(state.pages, pageIndex, lineId, newText)
        if (updated == state.pages) return
        commitPages(
            newPages = updated,
            coalesceKey = "typing:$pageIndex:$lineId",
            clearSelection = false,
            immediateSave = false,
        )
    }

    /** Edits the whole document from the single full-screen text box. */
    fun onEditorTextChange(text: String) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR) return
        if (text == state.editorText) return
        _uiState.update { it.copy(editorText = text) }
        val updated = DocumentTextCodec.applyToPages(state.pages, text)
        if (updated != state.pages) {
            commitPages(
                newPages = updated,
                coalesceKey = "editor-text",
                clearSelection = true,
                immediateSave = false,
                fromEditorText = true,
            )
        }
    }

    /** Adds an empty line to the current page; the page then uses automatic fallback layout. */
    fun addLineToCurrentPage() {
        val state = _uiState.value
        val page = state.currentPage ?: return
        val newLine = OcrLine(
            id = "p${page.index}-manual-${UUID.randomUUID().toString().take(8)}",
            text = "",
            box = NormalizedBox(0.05f, 0.05f, 0.95f, 0.08f),
        )
        val newPages = state.pages.map { item ->
            if (item.index == page.index) {
                item.copy(lines = item.lines + newLine, layoutFallback = true)
            } else {
                item
            }
        }
        commitPages(
            newPages = newPages,
            message = "Added a text line. This page now uses automatic text layout.",
            clearSelection = true,
            immediateSave = true,
        )
    }

    fun onLineSelection(pageIndex: Int, lineId: String, text: String, start: Int, end: Int) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR) return
        val valid = start >= 0 && end <= text.length && start < end
        val next = if (valid) {
            SelectionInfo(pageIndex = pageIndex, lineId = lineId, start = start, end = end, text = text.substring(start, end))
        } else {
            null
        }
        if (state.selection == next) return
        _uiState.update { it.copy(selection = next) }
    }

    fun clearSelection() {
        val state = _uiState.value
        if (state.selection == null) return
        _uiState.update { it.copy(selection = null, selectionClearTick = it.selectionClearTick + 1) }
    }

    // ---------------------------------------------------------------------
    // One-tap built-in cleanups
    // ---------------------------------------------------------------------
        if (action == CleanupAction.AUTO_CLEAN) {
            runAutoClean()
            return
        }
    fun applyCleanup(action: CleanupAction) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR) return
        val outcome = CleanupEngine.applyAction(state.pages, action, null)
        if (outcome.changedPages == 0) {
            postMessage("${action.title}: nothing to fix.")
            return
        }
        val lineWord = if (outcome.changedLines == 1) "line" else "lines"
        val pageWord = if (outcome.changedPages == 1) "page" else "pages"
        commitPages(
            newPages = outcome.pages,
            message = "${action.title}: fixed ${outcome.changedLines} $lineWord on ${outcome.changedPages} $pageWord.",
            clearSelection = true,
            immediateSave = true,
        )
    }
    /** Runs the offline non-LLM automated cleanup pipeline across all pages. */
    fun runAutoClean() {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR || state.pages.isEmpty()) return
        val result = AutoCleanEngine.run(state.pages)
        _uiState.update {
            it.copy(
                reviewQueue = result.reviewQueue,
                lastAutoCleanSummary = result.summary,
            )
        }
        if (result.summary.changedPages == 0) {
            val reviewCount = result.reviewQueue.size
            val suffix = if (reviewCount > 0) " $reviewCount suspect token(s) queued for review." else ""
            postMessage("Auto-Clean: nothing to fix.$suffix")
            return
        }
        val summary = result.summary
        val reviewNote = if (result.reviewQueue.isNotEmpty()) {
            " ${result.reviewQueue.size} suspect token(s) ready for review."
        } else {
            ""
        }
        commitPages(
            newPages = result.pages,
            message = "Auto-Clean: ${summary.totalFixes} fix(es) across ${summary.changedPages} page(s).$reviewNote",
            clearSelection = true,
            immediateSave = true,
        )
    }

    /** Batch-replaces every occurrence of a review-queue token in-place across all pages. */
    fun applyReviewQueueReplacement(normalizedToken: String, replacement: String) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR) return
        val (newPages, count) = AutoCleanEngine.batchReplaceToken(state.pages, normalizedToken, replacement)
        if (count == 0) {
            postMessage("No matches found for \"$normalizedToken\".")
            return
        }
        val remaining = state.reviewQueue.filterNot { it.normalizedToken.equals(normalizedToken, ignoreCase = true) }
        _uiState.update { it.copy(reviewQueue = remaining) }
        commitPages(
            newPages = newPages,
            message = "Replaced $count occurrence(s) of \"$normalizedToken\" with \"$replacement\".",
            clearSelection = true,
            immediateSave = true,
        )
    }

    fun toggleSpellcheck() {
        _uiState.update { state ->
            val next = !state.spellcheckEnabled
            state.copy(spellcheckEnabled = next)
        }
    }

    // ---------------------------------------------------------------------
    // Selection context menu actions
    // ---------------------------------------------------------------------

    fun replaceSelectedText(replacement: String, pageOnly: Boolean) {
        val state = _uiState.value
        val selection = state.selection ?: return
        val targets = if (pageOnly) setOf(selection.pageIndex) else null
        val outcome = FindReplaceEngine.replaceLiteralInPages(state.pages, selection.text, replacement, targets)
        if (outcome.replacements == 0) {
            postMessage("No matches found.")
            return
        }
        val matchWord = if (outcome.replacements == 1) "match" else "matches"
        val pageWord = if (outcome.changedPages == 1) "page" else "pages"
        commitPages(
            newPages = outcome.pages,
            message = "Replaced ${outcome.replacements} $matchWord on ${outcome.changedPages} $pageWord.",
            clearSelection = true,
            immediateSave = true,
        )
    }

    fun saveSelectionAsRule(title: String, replacement: String) {
        val selection = _uiState.value.selection ?: return
        if (selection.text.isEmpty()) return
        val snippet = if (selection.text.length <= 30) selection.text else selection.text.take(27) + "..."
        val recipe = RuleRecipe(
            title = title.trim().ifEmpty { "Replace \"$snippet\"" }.take(80),
            find = Regex.escape(selection.text),
            replacement = replacement,
            ignoreCase = false,
            crossLine = false,
            global = true,
            explanation = "Personal fix saved from selected text: \"$snippet\".",
            source = RuleSource.PERSONAL,
        )
        addRule(recipe, clearSelection = true)
        postMessage("Saved to your personal rules.")
    }

    // ---------------------------------------------------------------------
    // Find & Replace
    // ---------------------------------------------------------------------

    fun updateFindOptions(transform: (FindOptions) -> FindOptions) {
        _uiState.update { it.copy(findOptions = transform(it.findOptions)) }
    }

    fun replaceWithFindOptions(pageOnly: Boolean) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR) return
        val options = state.findOptions
        if (options.find.isEmpty()) {
            postMessage("Enter the text to find first.")
            return
        }
        val error = FindReplaceEngine.findError(options)
        if (error != null) {
            postMessage("Pattern error: $error")
            return
        }
        // targetIndices use PdfPage.index (1-based), not the zero-based list position.
        val targets = if (pageOnly) setOfNotNull(state.currentPage?.index) else null
        val outcome = FindReplaceEngine.replaceInPages(state.pages, options, targets)
        if (outcome.replacements == 0) {
            postMessage("No matches found.")
            return
        }
        val matchWord = if (outcome.replacements == 1) "match" else "matches"
        val pageWord = if (outcome.changedPages == 1) "page" else "pages"
        commitPages(
            newPages = outcome.pages,
            message = "Replaced ${outcome.replacements} $matchWord on ${outcome.changedPages} $pageWord.",
            clearSelection = true,
            immediateSave = true,
        )
    }

    // ---------------------------------------------------------------------
    // Natural language box and AI previews
    // ---------------------------------------------------------------------

    fun updateNlInstruction(text: String) {
        _uiState.update { it.copy(nlInstruction = text, nlError = null, nlSuggestions = emptyList()) }
    }

    fun submitNaturalLanguage() {
        val instruction = _uiState.value.nlInstruction.trim()
        if (instruction.isEmpty()) {
            _uiState.update {
                it.copy(
                    nlError = "Type what you want to fix first, for example: remove page numbers",
                    nlSuggestions = emptyList(),
                )
            }
            return
        }
        when (val mapped = NaturalLanguageRuleMapper.map(instruction)) {
            is RuleMapResult.Success -> {
                _uiState.update { it.copy(nlError = null, nlSuggestions = emptyList()) }
                val recipe = mapped.recipes.first()
                previewRules(
                    recipes = mapped.recipes,
                    targetIndices = null,
                    title = recipe.title,
                    explanation = recipe.explanation.ifBlank { "Built offline as a fixed, repeatable cleanup." },
                    sourceLabel = "Offline recipe",
                )
            }
            is RuleMapResult.NoMatch -> {
                _uiState.update {
                    it.copy(
                        nlError = "I don't know that one offline yet. Try a simpler, more specific phrase, pick an example below, or let AI build a rule for you.",
                        nlSuggestions = mapped.suggestions.take(6),
                    )
                }
            }
        }
    }

    fun askAiForRule() {
        val state = _uiState.value
        val instruction = state.nlInstruction.trim()
        if (instruction.isEmpty()) {
            postMessage("Type an instruction for the AI first.")
            return
        }
        if (!state.aiSettings.hasKey) {
            postMessage("Add an AI key in AI settings first.")
            return
        }
        if (state.aiBusyLabel != null) return
        aiJob = viewModelScope.launch {
            _uiState.update {
                it.copy(aiBusyLabel = "Asking AI for a rule…", nlError = null, nlSuggestions = emptyList())
            }
            try {
                val key = withContext(ioDispatcher) { secureKeyStore.loadApiKey() }
                    ?: throw AiException("No saved AI key could be read. Add it again in AI settings.")
                val settings = _uiState.value.aiSettings
                val sample = _uiState.value.pages.take(3)
                    .joinToString("\n\n") { it.text().take(2000) }
                    .take(6000)
                val recipes = aiService.interpretRule(instruction, sample, settings, key)
                val pages = _uiState.value.pages
                val preview = withContext(Dispatchers.Default) {
                    PreviewBuilder.forRules(
                        pages = pages,
                        recipes = recipes,
                        targetIndices = null,
                        title = recipes.first().title,
                        explanation = recipes.first().explanation.ifBlank { "Review the AI suggestion before applying." },
                        sourceLabel = "AI suggestion",
                    )
                }
                _uiState.update { it.copy(pendingPreview = preview, aiBusyLabel = null) }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiBusyLabel = null) }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        aiBusyLabel = null,
                        nlError = e.message?.takeIf { msg -> msg.isNotBlank() } ?: "The AI request failed. Try again.",
                        nlSuggestions = NaturalLanguageRuleMapper.examplePhrases.take(4),
                    )
                }
            }
        }
    }

    fun askAiToCleanPage() {
        val state = _uiState.value
        val page = state.currentPage ?: return
        if (!state.aiSettings.hasKey) {
            postMessage("Add an AI key in AI settings first.")
            return
        }
        if (state.aiBusyLabel != null) return
        aiJob = viewModelScope.launch {
            _uiState.update { it.copy(aiBusyLabel = "Asking AI to clean page ${page.index}…") }
            try {
                val key = withContext(ioDispatcher) { secureKeyStore.loadApiKey() }
                    ?: throw AiException("No saved AI key could be read. Add it again in AI settings.")
                val image = withContext(ioDispatcher) { AiImageEncoder.encodeForAi(page.imagePath) }
                val cleanedLines = aiService.cleanPage(page.text(), image, _uiState.value.aiSettings, key)
                val latestPage = _uiState.value.pages.firstOrNull { it.index == page.index }
                if (latestPage == null || latestPage != page) {
                    throw AiException("The page changed while AI was working. Ask again to clean the latest text.")
                }
                val preview = withContext(Dispatchers.Default) {
                    PreviewBuilder.forPageClean(
                        page = latestPage,
                        cleanedLines = cleanedLines,
                        title = "AI cleaned page ${latestPage.index}",
                        explanation = "Check the before/after changes. If line breaks changed a lot, the exported PDF uses a clean single-column text layer while the page image stays the same.",
                        sourceLabel = "AI suggestion",
                    )
                }
                _uiState.update { it.copy(pendingPreview = preview, aiBusyLabel = null) }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiBusyLabel = null) }
                throw ce
            } catch (e: Exception) {
                _uiState.update { it.copy(aiBusyLabel = null) }
                postMessage(e.message?.takeIf { it.isNotBlank() } ?: "The AI request failed. Try again.")
            }
        }
    }

    fun updateAiFixInstruction(text: String) {
        _uiState.update { it.copy(aiFixInstruction = text, aiFixError = null) }
    }

    fun clearAiFixError() {
        _uiState.update { it.copy(aiFixError = null) }
    }

    fun cancelAiFix() {
        aiJob?.cancel()
    }

    fun clearPhotoDescribeError() {
        _uiState.update { it.copy(photoDescribeError = null) }
    }

    /**
     * Sends selected page images to the user's provider and asks for a detailed
     * description. The description is only a preview until the user applies it.
     */
    fun startPhotoDescribe(pageIndices: List<Int>, instruction: String) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR || state.pages.isEmpty()) return
        if (!state.aiSettings.hasKey) {
            _uiState.update { it.copy(photoDescribeError = "Add an AI key in AI settings first.") }
            return
        }
        if (state.aiBusyLabel != null) return
        val pagesSnapshot = state.pages
        val targets = pagesSnapshot.filter { it.index in pageIndices }
        if (targets.isEmpty()) {
            _uiState.update { it.copy(photoDescribeError = "Pick at least one page to describe.") }
            return
        }
        val prompt = instruction.trim().ifEmpty { PhotoDescriptions.DEFAULT_PROMPT }
        aiJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    aiBusyLabel = "Describing photo pages: 1 of ${targets.size}…",
                    photoDescribeError = null,
                    aiFixError = null,
                    nlError = null,
                )
            }
            try {
                val key = withContext(ioDispatcher) { secureKeyStore.loadApiKey() }
                    ?: throw AiException("No saved AI key could be read. Add it again in AI settings.")
                val settings = _uiState.value.aiSettings
                val descriptions = LinkedHashMap<Int, String>()
                for ((position, page) in targets.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    _uiState.update {
                        it.copy(aiBusyLabel = "Describing page ${page.index}: ${position + 1} of ${targets.size}…")
                    }
                    val image = withContext(ioDispatcher) { AiImageEncoder.encodeForAi(page.imagePath) }
                        ?: throw AiException("Could not read the image for page ${page.index}.")
                    descriptions[page.index] = aiService.describeImage(image, prompt, settings, key) { chars ->
                        _uiState.update { current ->
                            if (current.aiBusyLabel == null) current else current.copy(
                                aiBusyLabel = "Describing page ${page.index}: ${position + 1} of ${targets.size} · $chars characters received",
                            )
                        }
                    }
                }
                val latest = _uiState.value
                if (latest.screen != AppScreen.EDITOR || latest.pages != pagesSnapshot) {
                    throw AiException("The document changed while AI was working. Try again to describe the latest pages.")
                }
                val pageWord = if (descriptions.size == 1) "page" else "pages"
                val preview = withContext(Dispatchers.Default) {
                    PreviewBuilder.forPhotoDescriptions(
                        pages = pagesSnapshot,
                        descriptions = descriptions,
                        title = "AI description for ${descriptions.size} $pageWord",
                        explanation = "The page images were sent to ${settings.providerName} (${settings.model}). The description is added as invisible searchable text over the page image. The image itself does not change. Check the before/after preview, then tap Apply changes.",
                        sourceLabel = "AI suggestion",
                    )
                }
                _uiState.update {
                    it.copy(
                        pendingPreview = preview,
                        aiBusyLabel = null,
                        photoDescribeError = null,
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiBusyLabel = null) }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        aiBusyLabel = null,
                        photoDescribeError = e.message?.takeIf { msg -> msg.isNotBlank() } ?: "The AI request failed. Try again.",
                    )
                }
            }
        }
    }

    /** Fixes the whole document with AI using the custom instruction text box. */
    fun startAiFix() {
        startAiFix(_uiState.value.aiFixInstruction)
    }

    /**
     * Cleans OCR text with AI using each page image plus its OCR text. The page
     * images go only to the chosen provider and the result waits in the preview.
     */
    fun startAiCleanupWithImages(preset: AiFixPreset) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR || state.pages.isEmpty()) return
        if (!state.aiSettings.hasKey) {
            _uiState.update { it.copy(aiFixError = "Add an AI key in AI settings first.") }
            return
        }
        if (state.aiBusyLabel != null) return
        val pagesSnapshot = state.pages
        val targets = pagesSnapshot.filter { page -> page.lines.any { it.text.isNotBlank() } }
        if (targets.isEmpty()) {
            _uiState.update {
                it.copy(aiFixError = "There is no OCR text to clean. Use \"Describe photo pages\" for pages with no text.")
            }
            return
        }
        val settings = state.aiSettings
        aiJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    aiBusyLabel = "Cleaning with AI (page image + text): preparing ${targets.size} ${if (targets.size == 1) "page" else "pages"}…",
                    aiFixError = null,
                    nlError = null,
                )
            }
            try {
                val key = withContext(ioDispatcher) { secureKeyStore.loadApiKey() }
                    ?: throw AiException("No saved AI key could be read. Add it again in AI settings.")
                val doneCount = AtomicInteger(0)
                val results: List<Pair<Int, List<String>>> = coroutineScope {
                    val gate = Semaphore(AI_PARALLEL_REQUESTS)
                    targets.map { page ->
                        async(ioDispatcher) {
                            gate.withPermit {
                                currentCoroutineContext().ensureActive()
                                val image = AiImageEncoder.encodeForAi(page.imagePath)
                                    ?: throw AiException("Could not read the page image for page ${page.index}.")
                                val cleaned = aiService.cleanPage(
                                    pageText = page.text(),
                                    pageImageJpeg = image,
                                    settings = settings,
                                    apiKey = key,
                                    instruction = preset.instruction,
                                    onProgress = { chars ->
                                        val done = doneCount.get()
                                        _uiState.update { current ->
                                            if (current.aiBusyLabel == null) current else current.copy(
                                                aiBusyLabel = "Cleaning with AI (page image + text): page ${page.index} · $chars characters received · $done of ${targets.size} pages done",
                                            )
                                        }
                                    },
                                )
                                val done = doneCount.incrementAndGet()
                                _uiState.update { current ->
                                    if (current.aiBusyLabel == null) current else current.copy(
                                        aiBusyLabel = "Cleaning with AI (page image + text): $done of ${targets.size} pages done",
                                    )
                                }
                                page.index to cleaned
                            }
                        }
                    }.awaitAll()
                }
                val latest = _uiState.value
                if (latest.screen != AppScreen.EDITOR || latest.pages != pagesSnapshot) {
                    throw AiException("The document changed while AI was working. Try again to clean the latest text.")
                }
                val cleanedMap = results.toMap()
                val preview = withContext(Dispatchers.Default) {
                    PreviewBuilder.forPagesClean(
                        pages = pagesSnapshot,
                        cleanedLinesByPage = cleanedMap,
                        title = "AI cleanup: ${preset.title}",
                        explanation = "Each page image and its OCR text were sent to ${settings.providerName} (${settings.model}). Check the before/after changes. If a page line count changed a lot, its exported PDF uses a clean single-column text layer while the page image stays the same.",
                        sourceLabel = "AI suggestion",
                    )
                }
                _uiState.update { it.copy(pendingPreview = preview, aiBusyLabel = null, aiFixError = null) }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiBusyLabel = null) }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        aiBusyLabel = null,
                        aiFixError = e.message?.takeIf { msg -> msg.isNotBlank() } ?: "The AI request failed. Try again.",
                    )
                }
            }
        }
    }

    /**
     * Fixes the whole document as text with AI. The request size comes from the
     * selected model's real context and output limits, so a normal document goes
     * in one request. If a provider says the input is too long or the reply was
     * cut off, only that part is split and retried.
     */
    fun startAiFix(instructionText: String) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR || state.pages.isEmpty()) return
        val instruction = instructionText.trim()
        if (instruction.isEmpty()) {
            _uiState.update { it.copy(aiFixError = "Pick a preset or type what the AI should fix first.") }
            return
        }
        if (!state.aiSettings.hasKey) {
            _uiState.update { it.copy(aiFixError = "Add an AI key in AI settings first.") }
            return
        }
        if (state.aiBusyLabel != null) return
        val pagesSnapshot = state.pages
        val sourceText = state.editorText.ifEmpty { DocumentTextCodec.encode(pagesSnapshot) }.trim()
        if (sourceText.isEmpty()) {
            _uiState.update { it.copy(aiFixError = "There is no text to fix yet.") }
            return
        }
        val settings = state.aiSettings
        val modelInfo = state.aiModels.firstOrNull { it.id.equals(settings.model, ignoreCase = true) }
        val maxChars = AiModelCatalog.maxFixChunkChars(
            model = settings.model,
            contextTokens = modelInfo?.contextTokens,
            maxOutputTokens = modelInfo?.maxOutputTokens,
        )
        val chunks = DocumentTextCodec.splitIntoAiChunks(sourceText, maxChars)
        val requestWord = if (chunks.size == 1) "one request" else "${chunks.size} requests"
        aiJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    aiBusyLabel = "Fixing with AI (text only): sending ${formatCount(sourceText.length)} characters in $requestWord…",
                    aiFixError = null,
                    nlError = null,
                )
            }
            try {
                val key = withContext(ioDispatcher) { secureKeyStore.loadApiKey() }
                    ?: throw AiException("No saved AI key could be read. Add it again in AI settings.")
                val fixedParts: List<String> = coroutineScope {
                    val gate = Semaphore(AI_PARALLEL_REQUESTS)
                    chunks.mapIndexed { index, chunk ->
                        async(ioDispatcher) {
                            fixChunkAdaptive(
                                chunk = chunk,
                                instruction = instruction,
                                settings = settings,
                                key = key,
                                gate = gate,
                                depth = 0,
                                partLabel = if (chunks.size == 1) "whole document" else "part ${index + 1} of ${chunks.size}",
                            )
                        }
                    }.awaitAll()
                }
                val fixedText = fixedParts.joinToString("\n").trim()
                val latest = _uiState.value
                if (latest.screen != AppScreen.EDITOR || latest.pages != pagesSnapshot) {
                    throw AiException("The document changed while AI was working. Ask again to fix the latest text.")
                }
                if (fixedText == sourceText) {
                    _uiState.update { it.copy(aiBusyLabel = null) }
                    postMessage("AI found nothing to change.")
                    return@launch
                }
                val preview = withContext(Dispatchers.Default) {
                    PreviewBuilder.forDocumentClean(
                        pages = pagesSnapshot,
                        fixedText = fixedText,
                        title = "AI fix: ${instruction.take(60)}",
                        explanation = "Text only: the document text was sent to ${settings.providerName} (${settings.model}) in $requestWord. Check the before/after changes. If a page line count changed a lot, its exported PDF uses a clean single-column text layer while the page image stays the same.",
                        sourceLabel = "AI suggestion",
                    )
                }
                _uiState.update { it.copy(pendingPreview = preview, aiBusyLabel = null, aiFixError = null) }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiBusyLabel = null) }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        aiBusyLabel = null,
                        aiFixError = e.message?.takeIf { msg -> msg.isNotBlank() } ?: "The AI request failed. Try again.",
                    )
                }
            }
        }
    }

    private suspend fun fixChunkAdaptive(
        chunk: String,
        instruction: String,
        settings: AiSettings,
        key: String,
        gate: Semaphore,
        depth: Int,
        partLabel: String,
    ): String {
        try {
            val reply = gate.withPermit {
                aiService.fixText(
                    text = chunk,
                    instruction = instruction,
                    settings = settings,
                    apiKey = key,
                    onProgress = { chars ->
                        _uiState.update { current ->
                            if (current.aiBusyLabel == null) current else current.copy(
                                aiBusyLabel = "Fixing with AI (text only): $partLabel · ${formatCount(chars)} characters received",
                            )
                        }
                    },
                )
            }
            val fixed = AiRuleParser.parseCleanedText(reply)
            if (!DocumentTextCodec.keepsPageMarkers(chunk, fixed)) {
                val halves = if (depth < MAX_AI_SPLIT_DEPTH) DocumentTextCodec.splitForRetry(chunk) else null
                if (halves != null) {
                    return fixSplitHalves(halves, instruction, settings, key, gate, depth, partLabel)
                }
                throw AiException("The AI reply changed or removed the page breaks, so nothing was changed. Try again.")
            }
            return fixed
        } catch (e: AiTruncatedException) {
            val halves = if (depth < MAX_AI_SPLIT_DEPTH) DocumentTextCodec.splitForRetry(chunk) else null
            if (halves != null) return fixSplitHalves(halves, instruction, settings, key, gate, depth, partLabel)
            throw AiException("The AI reply was cut off at this model's output limit. Pick a model with a larger output limit, or use a page-image cleanup.")
        } catch (e: AiContextTooLongException) {
            val halves = if (depth < MAX_AI_SPLIT_DEPTH) DocumentTextCodec.splitForRetry(chunk) else null
            if (halves != null) return fixSplitHalves(halves, instruction, settings, key, gate, depth, partLabel)
            throw AiException("The text is longer than this model's context window. Pick a model with a larger context window, or load the model list to use its real limits.")
        }
    }

    private suspend fun fixSplitHalves(
        halves: Pair<String, String>,
        instruction: String,
        settings: AiSettings,
        key: String,
        gate: Semaphore,
        depth: Int,
        partLabel: String,
    ): String {
        _uiState.update { current ->
            if (current.aiBusyLabel == null) current else current.copy(
                aiBusyLabel = "Fixing with AI (text only): $partLabel was too large for one reply, retrying in 2 smaller parts…",
            )
        }
        val first = fixChunkAdaptive(halves.first, instruction, settings, key, gate, depth + 1, partLabel)
        val second = fixChunkAdaptive(halves.second, instruction, settings, key, gate, depth + 1, partLabel)
        return first + "\n" + second
    }

    private fun formatCount(value: Int): String {
        val digits = value.toString()
        val out = StringBuilder()
        for ((position, char) in digits.withIndex()) {
            if (position > 0 && (digits.length - position) % 3 == 0) out.append(',')
            out.append(char)
        }
        return out.toString()
    }

    private fun previewRules(
        recipes: List<RuleRecipe>,
        targetIndices: Set<Int>?,
        title: String,
        explanation: String,
        sourceLabel: String,
    ) {
        val pages = _uiState.value.pages
        viewModelScope.launch {
            val preview = withContext(Dispatchers.Default) {
                PreviewBuilder.forRules(pages, recipes, targetIndices, title, explanation, sourceLabel)
            }
            _uiState.update { it.copy(pendingPreview = preview) }
        }
    }

    fun dismissPreview() {
        _uiState.update { it.copy(pendingPreview = null) }
    }

    /** Applies the pending preview after the user confirms it. [saveRules] adds rule previews to the library. */
    fun applyPendingPreview(saveRules: Boolean) {
        val state = _uiState.value
        val preview = state.pendingPreview ?: return
        if (preview.pageChanges.isEmpty()) {
            _uiState.update { it.copy(pendingPreview = null) }
            postMessage("No changes to apply.")
            return
        }
        when (preview.kind) {
            PreviewKind.RULES -> {
                val outcome = CleanupEngine.applyRecipes(
                    pages = state.pages,
                    recipes = preview.recipes,
                    targetIndices = preview.targetPageIndices.toSet(),
                )
                if (outcome.changedPages == 0) {
                    _uiState.update { it.copy(pendingPreview = null) }
                    postMessage("No changes to apply.")
                    return
                }
                var rulesChanged = false
                if (saveRules) {
                    val existing = state.rules.map { ruleKey(it.recipe) }.toSet()
                    val additions = preview.recipes
                        .filter { ruleKey(it) !in existing }
                        .map { SavedRule(id = UUID.randomUUID().toString(), recipe = it, enabled = true) }
                    if (additions.isNotEmpty()) {
                        _uiState.update { it.copy(rules = it.rules + additions) }
                        persistRules(_uiState.value.rules)
                        rulesChanged = true
                    }
                }
                val ruleWord = if (preview.recipes.size == 1) "rule" else "rules"
                val pageWord = if (outcome.changedPages == 1) "page" else "pages"
                _uiState.update { it.copy(pendingPreview = null) }
                commitPages(
                    newPages = outcome.pages,
                    message = "Applied ${preview.recipes.size} $ruleWord to ${outcome.changedPages} $pageWord." +
                        if (rulesChanged) " Saved to your rules." else "",
                    clearSelection = true,
                    immediateSave = true,
                )
            }
            PreviewKind.PAGE_CLEAN -> {
                val cleanups: Map<Int, List<String>> = when {
                    preview.pageCleanups.isNotEmpty() -> preview.pageCleanups
                    preview.pageIndex != null -> mapOf(preview.pageIndex to preview.cleanedLines)
                    else -> emptyMap()
                }
                if (cleanups.isEmpty()) {
                    _uiState.update { it.copy(pendingPreview = null) }
                    postMessage("No changes to apply.")
                    return
                }
                val newPages = state.pages.map { page ->
                    cleanups[page.index]?.let { lines -> CleanupEngine.replacePageWithLines(page, lines) } ?: page
                }
                _uiState.update { it.copy(pendingPreview = null) }
                if (newPages == state.pages) {
                    postMessage("No changes to apply.")
                    return
                }
                val pageWord = if (cleanups.size == 1) "page" else "${cleanups.size} pages"
                commitPages(
                    newPages = newPages,
                    message = "AI cleanup applied to $pageWord.",
                    clearSelection = true,
                    immediateSave = true,
                )
            }
            PreviewKind.DOCUMENT_CLEAN -> {
                val newPages = DocumentTextCodec.applyToPages(state.pages, preview.cleanedDocumentText)
                _uiState.update { it.copy(pendingPreview = null) }
                if (newPages == state.pages) {
                    postMessage("No changes to apply.")
                    return
                }
                commitPages(
                    newPages = newPages,
                    message = "AI fix applied to the whole document.",
                    clearSelection = true,
                    immediateSave = true,
                )
            }
            PreviewKind.PHOTO_DESCRIPTIONS -> {
                val descriptions = preview.photoDescriptions
                val newPages = state.pages.map { page ->
                    descriptions[page.index]?.let { description -> PhotoDescriptions.apply(page, description) } ?: page
                }
                _uiState.update { it.copy(pendingPreview = null) }
                if (newPages == state.pages) {
                    postMessage("No changes to apply.")
                    return
                }
                val changed = newPages.zip(state.pages).count { (newPage, oldPage) -> newPage != oldPage }
                val pageWord = if (changed == 1) "page" else "pages"
                commitPages(
                    newPages = newPages,
                    message = "AI description added as invisible text on $changed $pageWord.",
                    clearSelection = true,
                    immediateSave = true,
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // Personal rules drawer
    // ---------------------------------------------------------------------

    private fun ruleKey(recipe: RuleRecipe): String =
        "${recipe.find}\u0000${recipe.replacement}\u0000${recipe.crossLine}\u0000${recipe.ignoreCase}"

    private fun addRule(recipe: RuleRecipe, clearSelection: Boolean = false) {
        val rule = SavedRule(id = UUID.randomUUID().toString(), recipe = recipe, enabled = true)
        _uiState.update { state ->
            state.copy(
                rules = state.rules + rule,
                selection = if (clearSelection) null else state.selection,
                selectionClearTick = if (clearSelection) state.selectionClearTick + 1 else state.selectionClearTick,
            )
        }
        persistRules(_uiState.value.rules)
    }

    private fun persistRules(rules: List<SavedRule>) {
        viewModelScope.launch(ioDispatcher) {
            runCatching { draftStore.saveRules(rules) }
                .onFailure { postMessage("Could not save your rules. Please try again.") }
        }
    }

    fun toggleRule(id: String) {
        val updated = _uiState.value.rules.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        _uiState.update { it.copy(rules = updated) }
        persistRules(updated)
    }

    /** Moves a rule up (direction = -1) or down (direction = +1). */
    fun moveRule(id: String, direction: Int) {
        val rules = _uiState.value.rules.toMutableList()
        val from = rules.indexOfFirst { it.id == id }
        if (from < 0) return
        val to = from + direction
        if (to !in rules.indices) return
        val item = rules.removeAt(from)
        rules.add(to, item)
        val updated = rules.toList()
        _uiState.update { it.copy(rules = updated) }
        persistRules(updated)
    }

    fun deleteRule(id: String) {
        val updated = _uiState.value.rules.filterNot { it.id == id }
        if (updated.size == _uiState.value.rules.size) return
        _uiState.update { it.copy(rules = updated) }
        persistRules(updated)
        postMessage("Rule removed.")
    }

    fun applySavedRule(id: String) {
        val rule = _uiState.value.rules.firstOrNull { it.id == id } ?: return
        previewRules(
            recipes = listOf(rule.recipe),
            targetIndices = null,
            title = rule.recipe.title.ifBlank { "Saved rule" },
            explanation = rule.recipe.explanation.ifBlank { "Apply this saved rule to every page." },
            sourceLabel = "Saved rule",
        )
    }

    fun previewEnabledRules() {
        val enabled = _uiState.value.rules.filter { it.enabled }
        if (enabled.isEmpty()) {
            postMessage("No enabled rules. Turn on at least one rule first.")
            return
        }
        val countWord = if (enabled.size == 1) "rule" else "rules"
        previewRules(
            recipes = enabled.map { it.recipe },
            targetIndices = null,
            title = "Apply ${enabled.size} enabled $countWord",
            explanation = "Enabled rules run in the order shown, from top to bottom.",
            sourceLabel = "Saved rules",
        )
    }

    fun importRulePack(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val text = readTextLimited(uri, MAX_PACK_BYTES)
                    SedPack.import(text, RuleSource.PACK)
                }
            }
            result.onSuccess { pack ->
                if (pack.recipes.isEmpty()) {
                    postMessage("No rules imported. ${pack.errors.firstOrNull() ?: "The pack is empty."}")
                } else {
                    val additions = pack.recipes.map { SavedRule(id = UUID.randomUUID().toString(), recipe = it, enabled = true) }
                    _uiState.update { it.copy(rules = it.rules + additions) }
                    persistRules(_uiState.value.rules)
                    val skipped = if (pack.errors.isEmpty()) "" else " ${pack.errors.size} line(s) skipped: ${pack.errors.first()}"
                    val ruleWord = if (additions.size == 1) "rule" else "rules"
                    postMessage("Imported ${additions.size} $ruleWord.$skipped")
                }
            }.onFailure { error ->
                postMessage("Could not import that rule pack: ${error.message ?: "unknown error"}")
            }
        }
    }

    fun exportRulePack(uri: Uri) {
        val rules = _uiState.value.rules
        if (rules.isEmpty()) {
            postMessage("There are no saved rules to export.")
            return
        }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val content = SedPack.export(rules.map { it.recipe })
                    val stream = app.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("Could not open the chosen file.")
                    stream.use {
                        it.write(content.toByteArray(Charsets.UTF_8))
                        it.flush()
                    }
                }
            }
            result.onSuccess {
                val ruleWord = if (rules.size == 1) "rule" else "rules"
                postMessage("Rule pack exported (${rules.size} $ruleWord).")
            }.onFailure { error ->
                postMessage("Could not export the rule pack: ${error.message ?: "unknown error"}")
            }
        }
    }

    private fun readTextLimited(uri: Uri, limitBytes: Int): String {
        val stream = app.contentResolver.openInputStream(uri)
            ?: throw IOException("Could not open that file.")
        stream.use { input ->
            input.bufferedReader(Charsets.UTF_8).use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(8192)
                var total = 0
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > limitBytes) throw IOException("The rule pack is too large (limit 256 KB).")
                    out.append(buffer, 0, read)
                }
                return out.toString()
            }
        }
    }

    // ---------------------------------------------------------------------
    // AI settings (BYOK)
    // ---------------------------------------------------------------------

    fun saveAiSettings(endpoint: String, model: String, apiKey: String?, removeKey: Boolean) {
        val cleanEndpoint = endpoint.trim()
        val cleanModel = model.trim()
        val url = runCatching { URL(cleanEndpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            postMessage("Enter a valid https:// AI endpoint.")
            return
        }
        if (cleanModel.isEmpty()) {
            postMessage("Enter a model name.")
            return
        }
        val newKey = apiKey?.trim().orEmpty()
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    if (removeKey) {
                        secureKeyStore.clearApiKey()
                    } else if (newKey.isNotEmpty()) {
                        secureKeyStore.saveApiKey(newKey)
                    }
                    appPrefs.edit()
                        .putString(KEY_ENDPOINT, cleanEndpoint)
                        .putString(KEY_MODEL, cleanModel)
                        .apply()
                    AiSettings(
                        endpoint = cleanEndpoint,
                        model = cleanModel,
                        hasKey = secureKeyStore.hasApiKey(),
                    )
                }
            }
            result.onSuccess { settings ->
                val endpointChanged = !_uiState.value.aiSettings.endpoint.trim().equals(cleanEndpoint, ignoreCase = true)
                _uiState.update {
                    it.copy(
                        aiSettings = settings,
                        aiTestStatus = null,
                        aiTesting = false,
                        aiFixError = null,
                        aiModels = if (endpointChanged) emptyList() else it.aiModels,
                        aiModelsEndpoint = if (endpointChanged) "" else it.aiModelsEndpoint,
                        aiModelsError = if (endpointChanged) null else it.aiModelsError,
                        aiModelsLoading = if (endpointChanged) false else it.aiModelsLoading,
                    )
                }
                postMessage(
                    when {
                        removeKey -> "AI key removed from this device."
                        newKey.isNotEmpty() -> "AI settings and key saved safely."
                        else -> "AI settings saved."
                    },
                )
            }.onFailure {
                postMessage("Could not save AI settings: ${it.message ?: "unknown error"}")
            }
        }
    }

    /** Loads the provider's model list so the user can search and pick a model. */
    fun fetchAiModels(endpointText: String, apiKey: String?) {
        val endpoint = AiModelCatalog.chatUrlFor(endpointText)
        val url = runCatching { URL(endpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            _uiState.update { it.copy(aiModelsError = "Enter a valid https:// endpoint URL first.") }
            return
        }
        modelsJob?.cancel()
        modelsJob = viewModelScope.launch {
            _uiState.update { it.copy(aiModelsLoading = true, aiModelsError = null) }
            try {
                val key = withContext(ioDispatcher) {
                    apiKey?.trim()?.takeIf { it.isNotEmpty() } ?: secureKeyStore.loadApiKey()
                } ?: throw AiException("Enter your API key first so PDFixer can load the model list.")
                val models = aiService.listModels(endpoint, key)
                _uiState.update {
                    it.copy(
                        aiModels = models,
                        aiModelsEndpoint = AiModelCatalog.chatUrlFor(endpoint),
                        aiModelsLoading = false,
                        aiModelsError = null,
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiModelsLoading = false) }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        aiModelsLoading = false,
                        aiModelsError = e.message?.takeIf { msg -> msg.isNotBlank() }
                            ?: "Could not load the model list. Try again.",
                    )
                }
            }
        }
    }

    fun clearAiModelsError() {
        _uiState.update { it.copy(aiModelsError = null) }
    }

    /** Tests the endpoint, model and key typed in AI settings. Nothing is saved. */
    fun testAiConnection(endpointText: String, modelText: String, apiKey: String?) {
        val endpoint = endpointText.trim()
        val model = modelText.trim()
        val url = runCatching { URL(endpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            _uiState.update { it.copy(aiTestStatus = "Enter a valid https:// endpoint URL first.") }
            return
        }
        if (model.isEmpty()) {
            _uiState.update { it.copy(aiTestStatus = "Enter a model name first.") }
            return
        }
        if (_uiState.value.aiTesting) return
        viewModelScope.launch {
            _uiState.update { it.copy(aiTesting = true, aiTestStatus = null) }
            try {
                val key = withContext(ioDispatcher) {
                    apiKey?.trim()?.takeIf { it.isNotEmpty() } ?: secureKeyStore.loadApiKey()
                } ?: throw AiException("Enter an API key first.")
                val reply = aiService.testConnection(
                    settings = AiSettings(endpoint = endpoint, model = model, hasKey = true),
                    apiKey = key,
                )
                _uiState.update {
                    it.copy(aiTesting = false, aiTestStatus = "Connection works. Model replied: ${reply.take(80)}")
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(aiTesting = false) }
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        aiTesting = false,
                        aiTestStatus = "Connection failed: ${e.message?.takeIf { msg -> msg.isNotBlank() } ?: "unknown error"}",
                    )
                }
            }
        }
    }

    fun clearAiTestStatus() {
        _uiState.update { it.copy(aiTestStatus = null) }
    }

    // ---------------------------------------------------------------------
    // Export (always a new file through SAF CreateDocument)
    // ---------------------------------------------------------------------

    fun suggestedExportName(format: ExportFormat): String {
        val base = _uiState.value.documentName
            .trim()
            .removeSuffix(".pdf")
            .replace(Regex("[\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .trim('.')
            .ifEmpty { "document" }
            .take(60)
        return "${base}_cleaned.${format.extension}"
    }

    fun exportDocument(uri: Uri, format: ExportFormat) {
        val state = _uiState.value
        if (state.screen != AppScreen.EDITOR || state.pages.isEmpty() || state.exportProgress != null) return
        val pages = state.pages
        val documentName = state.documentName.ifBlank { "Cleaned document" }
        val total = pages.size
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    exportProgress = ProgressInfo(
                        stage = PipelineStage.EXPORT,
                        title = "Exporting new file",
                        detail = "Preparing ${format.label}…",
                        current = 0,
                        total = total,
                    ),
                )
            }
            try {
                withContext(ioDispatcher) {
                    val resolver = app.contentResolver
                    val stream = resolver.openOutputStream(uri, "wt")
                        ?: throw IOException("Could not open the chosen file for writing.")
                    stream.use { output ->
                        when (format) {
                            ExportFormat.PDF -> exporter.exportPdf(pages, output) { written, count ->
                                _uiState.update {
                                    it.copy(
                                        exportProgress = ProgressInfo(
                                            stage = PipelineStage.EXPORT,
                                            title = "Building new searchable PDF",
                                            detail = "Page $written of $count: image plus invisible text",
                                            current = written,
                                            total = count,
                                        ),
                                    )
                                }
                            }
                            ExportFormat.TXT -> {
                                output.write(TextExporter.plainText(pages).toByteArray(Charsets.UTF_8))
                                _uiState.update {
                                    it.copy(
                                        exportProgress = ProgressInfo(
                                            stage = PipelineStage.EXPORT,
                                            title = "Writing text file",
                                            detail = "Pages written: $total of $total",
                                            current = total,
                                            total = total,
                                        ),
                                    )
                                }
                            }
                            ExportFormat.MD -> {
                                output.write(TextExporter.markdown(pages, documentName).toByteArray(Charsets.UTF_8))
                                _uiState.update {
                                    it.copy(
                                        exportProgress = ProgressInfo(
                                            stage = PipelineStage.EXPORT,
                                            title = "Writing Markdown file",
                                            detail = "Pages written: $total of $total",
                                            current = total,
                                            total = total,
                                        ),
                                    )
                                }
                            }
                        }
                        output.flush()
                    }
                }
                exportJob = null
                val doneMessage = when (format) {
                    ExportFormat.PDF -> "New PDF saved. Your original file was not changed."
                    ExportFormat.TXT -> "Text file saved. Your original PDF was not changed."
                    ExportFormat.MD -> "Markdown file saved. Your original PDF was not changed."
                }
                _uiState.update {
                    it.copy(exportProgress = null, message = doneMessage, messageId = nextMessageId())
                }
            } catch (ce: CancellationException) {
                exportJob = null
                _uiState.update { it.copy(exportProgress = null) }
                if (_uiState.value.screen == AppScreen.EDITOR) {
                    postMessage("Export stopped. The selected file may be incomplete.")
                }
            } catch (e: Exception) {
                exportJob = null
                _uiState.update { it.copy(exportProgress = null) }
                postMessage("Export failed: ${e.message?.takeIf { it.isNotBlank() } ?: "unknown error"}")
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    // ---------------------------------------------------------------------
    // Messages and helpers
    // ---------------------------------------------------------------------

    private fun nextMessageId(): Long {
        messageCounter += 1
        return messageCounter
    }

    private fun postMessage(text: String) {
        _uiState.update { it.copy(message = text, messageId = nextMessageId()) }
    }

    fun consumeMessage(id: Long) {
        _uiState.update { state -> if (state.messageId == id) state.copy(message = null) else state }
    }

    private fun cleanDocumentName(raw: String): String {
        val name = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
        return name.take(80).ifEmpty { "Document" }
    }

    override fun onCleared() {
        processingJob?.cancel()
        exportJob?.cancel()
        aiJob?.cancel()
        modelsJob?.cancel()
        saveJob?.cancel()
        runCatching { ocrEngine.close() }
        super.onCleared()
    }

    companion object {
        private const val TAG = "PDFixerViewModel"
        private const val SETTINGS_PREFS = "pdfixer_settings"
        private const val KEY_ENDPOINT = "ai_endpoint"
        private const val KEY_MODEL = "ai_model"
        private const val MAX_HISTORY = 30
        private const val TYPING_COALESCE_MS = 1500L
        private const val MAX_PACK_BYTES = 256 * 1024
        private const val AI_PARALLEL_REQUESTS = 2
        private const val MAX_AI_SPLIT_DEPTH = 4
    }
}
