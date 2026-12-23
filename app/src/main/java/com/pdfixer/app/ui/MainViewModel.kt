package com.pdfixer.app.ui

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import com.pdfixer.app.data.DraftStore
import com.pdfixer.app.domain.model.AiChunk
import com.pdfixer.app.domain.model.AiModelInfo
import com.pdfixer.app.domain.model.AiReasoningLevel
import com.pdfixer.app.domain.model.AiSession
import com.pdfixer.app.domain.model.AiSettings
import com.pdfixer.app.domain.model.AiTextBackend
import com.pdfixer.app.domain.model.ChunkStatus
import com.pdfixer.app.domain.model.ExportFormat
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PhotoChunk
import com.pdfixer.app.domain.model.PhotoSession
import com.pdfixer.app.domain.model.PipelineStage
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.domain.model.ProjectDraft
import com.pdfixer.app.domain.model.SessionStatus
import com.pdfixer.app.domain.model.TextTool
import com.pdfixer.app.domain.model.ThemeMode
import com.pdfixer.app.engine.AiImageEncoder
import com.pdfixer.app.engine.BoxDragMode
import com.pdfixer.app.engine.BoxEditor
import com.pdfixer.app.engine.CleanupEngine
import com.pdfixer.app.engine.DocumentTextCodec
import com.pdfixer.app.engine.FindOptions
import com.pdfixer.app.engine.FindReplaceEngine
import com.pdfixer.app.engine.LineLayout
import com.pdfixer.app.engine.PhotoDescriptions
import com.pdfixer.app.engine.Spellchecker
import com.pdfixer.app.engine.TextExporter
import com.pdfixer.app.engine.ai.AiContextTooLongException
import com.pdfixer.app.engine.ai.AiException
import com.pdfixer.app.engine.ai.AiModelCatalog
import com.pdfixer.app.engine.ai.AiRuleParser
import com.pdfixer.app.engine.ai.AiService
import com.pdfixer.app.engine.ai.AiStreamUpdate
import com.pdfixer.app.engine.ai.AiTruncatedException
import com.pdfixer.app.engine.ai.OpenAiCompatibleAiService
import com.pdfixer.app.localai.LocalModelHub
import com.pdfixer.app.localai.LocalTextService
import com.pdfixer.app.ocr.MlKitOcrEngine
import com.pdfixer.app.ocr.OcrEngine
import com.pdfixer.app.pdf.PdfExporter
import com.pdfixer.app.pdf.PdfFlattener
import com.pdfixer.app.pdf.PdfTextLayerReader
import com.pdfixer.app.security.SecureKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL
import java.util.UUID

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val ioDispatcher = Dispatchers.IO
    private val draftStore = DraftStore(application)
    private val flattener = PdfFlattener(application.contentResolver)
    private val exporter = PdfExporter()
    private val ocrEngine: OcrEngine = MlKitOcrEngine()
    private val secureKeyStore = SecureKeyStore(application)
    private val aiService: AiService = OpenAiCompatibleAiService()
    private val localTextService = LocalTextService()
    private val appPrefs = application.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)

    private val _uiState: MutableStateFlow<UiState> = EditorSession.state
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private data class TextSnapshot(val text: String, val pages: List<PdfPage>)

    private val undoStack = ArrayDeque<TextSnapshot>()
    private val redoStack = ArrayDeque<TextSnapshot>()
    private var lastTypingKey: String? = null
    private var lastTypingAt = 0L
    private var lastDraftSaveAt = 0L

    private data class ImportResult(
        val pages: List<PdfPage>,
        val blankPages: Int,
        val emptyPages: Int,
        val totalLines: Int,
        val usedTextLayer: Boolean,
    )

    init {
        if (!EditorSession.initialized) {
            EditorSession.initialized = true
            EditorSession.app = application
            LocalModelHub.init(application)
            initialize()
        }
    }

    // ---------------------------------------------------------------------
    // Startup and draft recovery
    // ---------------------------------------------------------------------

    private fun initialize() {
        EditorSession.scope.launch {
            val loaded = withContext(ioDispatcher) {
                val endpoint = appPrefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } ?: AiSettings.DEFAULT_ENDPOINT
                val model = appPrefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: AiSettings.DEFAULT_MODEL
                val visionModel = appPrefs.getString(KEY_VISION_MODEL, null)?.takeIf { it.isNotBlank() }.orEmpty()
                val visionEndpoint = appPrefs.getString(KEY_VISION_ENDPOINT, null)?.takeIf { it.isNotBlank() }.orEmpty()
                val textBackend = runCatching {
                    AiTextBackend.valueOf(appPrefs.getString(KEY_TEXT_BACKEND, null) ?: AiTextBackend.PROVIDER.name)
                }.getOrDefault(AiTextBackend.PROVIDER)
                val localModel = appPrefs.getString(KEY_LOCAL_MODEL, null)?.takeIf { it.isNotBlank() }.orEmpty()
                val reasoningLevel = AiReasoningLevel.fromName(appPrefs.getString(KEY_REASONING_LEVEL, null))
                val hasKey = runCatching { secureKeyStore.hasApiKey() }.getOrDefault(false)
                val hasVisionKey = runCatching { secureKeyStore.hasVisionKey() }.getOrDefault(false)
                val settings = AiSettings(
                    textBackend = textBackend,
                    endpoint = endpoint,
                    model = model,
                    reasoningLevel = reasoningLevel,
                    localModel = localModel,
                    visionEndpoint = visionEndpoint,
                    visionModel = visionModel,
                    hasKey = hasKey,
                    hasVisionKey = hasVisionKey,
                )
                // Repair drafts saved while a layout bug piled edited boxes in the
                // top margin, so an old draft opens with usable boxes again.
                val draft = runCatching { draftStore.loadDraft() }.getOrNull()?.let { loadedDraft ->
                    loadedDraft.copy(pages = loadedDraft.pages.map { LineLayout.repairPiledBoxes(it) })
                }
                val themeName = appPrefs.getString(KEY_THEME, ThemeMode.DARK.name) ?: ThemeMode.DARK.name
                val themeMode = runCatching { ThemeMode.valueOf(themeName) }.getOrDefault(ThemeMode.DARK)
                Triple(settings, draft, themeMode)
            }
            val (settings, draft, themeMode) = loaded
            if (draft != null && draft.pages.isNotEmpty()) {
                val savedText = draft.editorText.ifEmpty { DocumentTextCodec.encode(draft.pages) }
                val savedSession = draft.aiSession
                val messages = ArrayList<AiChatMessage>()
                val session: AiSession? = savedSession?.let { saved ->
                    // Keep restored message ids unique, so retry updates only the AI reply.
                    if (saved.messageId > EditorSession.chatMessageCounter) EditorSession.chatMessageCounter = saved.messageId
                    val paused = saved.copy(
                        status = if (saved.status == SessionStatus.RUNNING) SessionStatus.PAUSED else saved.status,
                        messageId = saved.messageId.takeIf { it != 0L } ?: nextChatId(),
                    )
                    val done = paused.completedCount
                    val total = paused.chunks.size
                    val pending = total - done
                    messages += AiChatMessage(
                        id = nextChatId(),
                        role = ChatRole.USER,
                        text = paused.instruction,
                    )
                    messages += AiChatMessage(
                        id = paused.messageId,
                        role = ChatRole.ASSISTANT,
                        text = "AI fix restored from your draft. Corrected text is in the editor and saved.",
                        isStreaming = false,
                        progressLabel = if (pending > 0) "$done of $total parts corrected · $pending left" else "$done of $total parts corrected",
                        canRetry = pending > 0,
                        completedChunks = done,
                        totalChunks = total,
                    )
                    paused
                }
                val savedPhoto = draft.photoSession
                val photoSession: PhotoSession? = savedPhoto?.let { saved ->
                    if (saved.messageId > EditorSession.chatMessageCounter) EditorSession.chatMessageCounter = saved.messageId
                    val paused = saved.copy(
                        status = if (saved.status == SessionStatus.RUNNING) SessionStatus.PAUSED else saved.status,
                        messageId = saved.messageId.takeIf { it != 0L } ?: nextChatId(),
                    )
                    val done = paused.completedCount
                    val total = paused.items.size
                    val pending = total - done
                    messages += AiChatMessage(
                        id = nextChatId(),
                        role = ChatRole.USER,
                        text = "Describe photos on pages ${paused.items.joinToString(", ") { it.pageIndex.toString() }}",
                    )
                    messages += AiChatMessage(
                        id = paused.messageId,
                        role = ChatRole.ASSISTANT,
                        text = "Photo descriptions restored from your draft. Finished descriptions are in the editor and saved.",
                        isStreaming = false,
                        progressLabel = if (pending > 0) "$done of $total photo pages described · $pending left" else "$done of $total photo pages described",
                        canRetry = pending > 0,
                        completedChunks = done,
                        totalChunks = total,
                    )
                    paused
                }
                // A half-streamed part is not saved as corrected: put its original text back.
                val text = revertPendingChunks(savedText, session)
                _uiState.update {
                    it.copy(
                        initializing = false,
                        themeMode = themeMode,
                        aiSettings = settings,
                        dpi = draft.dpi.coerceIn(200, 300),
                        documentName = draft.documentName.ifBlank { "Document" },
                        pages = draft.pages,
                        editorText = text,
                        draftRecovered = true,
                        aiSession = session,
                        photoSession = photoSession,
                        aiMessages = messages,
                        message = "Draft restored. Your edits are safe.",
                        messageId = nextMessageId(),
                    )
                }
                if (text != DocumentTextCodec.encode(draft.pages)) schedulePagesSync(0)
            } else {
                _uiState.update {
                    it.copy(
                        initializing = false,
                        themeMode = themeMode,
                        aiSettings = settings,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Theme and preferences
    // ---------------------------------------------------------------------

    fun setThemeMode(mode: ThemeMode) {
        appPrefs.edit().putString(KEY_THEME, mode.name).apply()
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun onDpiChange(dpi: Int) {
        if (_uiState.value.importing || _uiState.value.hasDocument) return
        _uiState.update { it.copy(dpi = dpi.coerceIn(200, 300)) }
    }

    // ---------------------------------------------------------------------
    // Import: split PDF into page images, then reuse its text layer or OCR
    // ---------------------------------------------------------------------

    fun cancelProcessing() {
        EditorSession.processingJob?.cancel()
    }

    fun importPdf(uri: Uri) {
        val state = _uiState.value
        if (state.importing) return
        val dpi = state.dpi.coerceIn(200, 300)
        EditorSession.processingJob?.cancel()
        EditorSession.exportJob?.cancel()
        EditorSession.aiJob?.cancel()
        EditorSession.photoJob?.cancel()
        EditorSession.saveJob?.cancel()
        EditorSession.syncJob?.cancel()
        AiRunService.stop(app)
        EditorSession.aiGeneration += 1
        undoStack.clear()
        redoStack.clear()
        lastTypingKey = null
        lastTypingAt = 0L
        _uiState.update {
            it.copy(
                importing = true,
                pages = emptyList(),
                documentName = "",
                editorText = "",
                canUndo = false,
                canRedo = false,
                findOpen = false,
                findError = null,
                findMatchCount = 0,
                spellcheckEnabled = false,
                aiChatOpen = false,
                aiMessages = emptyList(),
                aiSession = null,
                photoSession = null,
                photoPickerOpen = false,
                aiRunning = false,
                aiStatus = null,
                aiDonePrompt = false,
                boxPreviewOpen = false,
                exportProgress = null,
                draftRecovered = false,
                processing = ProgressInfo(
                    stage = PipelineStage.FLATTEN,
                    title = "Splitting PDF into pages",
                    detail = "Opening your PDF…",
                    current = 0,
                    total = 0,
                ),
            )
        }

        EditorSession.processingJob = EditorSession.scope.launch {
            var documentName = "Document"
            try {
                val result = withContext(ioDispatcher) {
                    draftStore.resetWorkspace()
                    val rawName = flattener.copySource(uri, draftStore.sourcePdfFile, "Document")
                    documentName = cleanDocumentName(rawName)
                    val count = flattener.pageCount(draftStore.sourcePdfFile)
                    updateProcessing(
                        ProgressInfo(
                            stage = PipelineStage.FLATTEN,
                            title = "Splitting PDF into pages",
                            detail = "0 of $count pages converted to images",
                            current = 0,
                            total = count,
                        ),
                    )
                    val rasters = flattener.rasterize(
                        sourceFile = draftStore.sourcePdfFile,
                        outputDir = draftStore.draftDirectory,
                        dpi = dpi,
                        totalPages = count,
                    ) { raster ->
                        updateProcessing(
                            ProgressInfo(
                                stage = PipelineStage.FLATTEN,
                                title = "Splitting PDF into pages",
                                detail = "Page ${raster.index} of $count converted at $dpi DPI",
                                current = raster.index,
                                total = count,
                            ),
                        )
                    }

                    // PDFixer exports hold their cleaned text as real PDF text.
                    // Read that layer back so a re-uploaded export needs no OCR.
                    val textLayer = PdfTextLayerReader.read(draftStore.sourcePdfFile)
                        ?.takeIf { it.pages.size == rasters.size }
                        // Wrong or piled text-layer boxes are worse than OCR. When the
                        // layer does not look like normal lines, OCR runs instead.
                        ?.takeIf { layer -> layer.pages.none { LineLayout.looksPiled(it.lines) } }
                    val usingTextLayer = textLayer != null
                    updateProcessing(
                        ProgressInfo(
                            stage = PipelineStage.OCR,
                            title = if (usingTextLayer) "Reading embedded text" else "Reading text with OCR",
                            detail = if (usingTextLayer) {
                                "Using the PDF text layer. OCR is not needed."
                            } else {
                                "Starting on-device text recognition…"
                            },
                            current = 0,
                            total = rasters.size,
                        ),
                    )
                    val pages = ArrayList<PdfPage>(rasters.size)
                    var blankPages = 0
                    var emptyPages = 0
                    var totalLines = 0
                    for ((position, raster) in rasters.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        val lines: List<OcrLine>
                        if (textLayer != null) {
                            lines = textLayer.pages[position].lines
                            if (lines.isEmpty()) emptyPages += 1
                        } else {
                            val bitmap = try {
                                BitmapFactory.decodeFile(raster.imagePath)
                            } catch (e: OutOfMemoryError) {
                                null
                            } ?: throw IOException(
                                "Page ${raster.index} was too large to read on this phone. Close other apps, or pick a lower OCR quality (DPI) and import again.",
                            )
                            val ocr = try {
                                ocrEngine.recognize(bitmap, raster.index)
                            } finally {
                                bitmap.recycle()
                            }
                            currentCoroutineContext().ensureActive()
                            if (ocr.wasBlank) {
                                blankPages += 1
                            } else if (ocr.lines.isEmpty()) {
                                emptyPages += 1
                            }
                            lines = ocr.lines
                        }
                        totalLines += lines.size
                        pages += PdfPage(
                            index = raster.index,
                            imagePath = raster.imagePath,
                            widthPx = raster.widthPx,
                            heightPx = raster.heightPx,
                            widthPt = raster.widthPt,
                            heightPt = raster.heightPt,
                            lines = lines,
                        )
                        updateProcessing(
                            ProgressInfo(
                                stage = PipelineStage.OCR,
                                title = if (usingTextLayer) "Reading embedded text" else "Reading text with OCR",
                                detail = if (usingTextLayer) {
                                    "Page ${position + 1} of ${rasters.size} read from text layer · $totalLines text lines"
                                } else {
                                    "Page ${position + 1} of ${rasters.size} read · $totalLines text lines"
                                },
                                current = position + 1,
                                total = rasters.size,
                            ),
                        )
                    }
                    // Release the recognizer and large page bitmaps before the editor starts using memory again.
                    runCatching { ocrEngine.close() }
                    runCatching { Runtime.getRuntime().gc() }
                    val draft = ProjectDraft(
                        documentName = documentName,
                        dpi = dpi,
                        pages = pages,
                        editorText = DocumentTextCodec.encode(pages),
                    )
                    draftStore.saveDraft(draft)
                    ImportResult(pages, blankPages, emptyPages, totalLines, usingTextLayer)
                }
                EditorSession.processingJob = null
                val pages = result.pages
                val text = DocumentTextCodec.encode(pages)
                val notes = buildList {
                    if (result.blankPages > 0) add("${result.blankPages} blank")
                    if (result.emptyPages > 0) {
                        add(
                            if (result.usedTextLayer) "${result.emptyPages} with no text"
                            else "${result.emptyPages} with no readable text",
                        )
                    }
                }
                val suffix = if (notes.isEmpty()) "" else " (${notes.joinToString(", ")})"
                val pageWord = if (pages.size == 1) "page" else "pages"
                val readSummary = if (result.usedTextLayer) {
                    "read from the PDF text layer. No OCR needed"
                } else {
                    "read on this device"
                }
                _uiState.update {
                    it.copy(
                        importing = false,
                        pages = pages,
                        documentName = documentName,
                        editorText = text,
                        processing = null,
                        draftRecovered = false,
                        canUndo = false,
                        canRedo = false,
                        message = "Ready. ${pages.size} $pageWord $readSummary$suffix.",
                        messageId = nextMessageId(),
                    )
                }
            } catch (ce: CancellationException) {
                runCatching { ocrEngine.close() }
                withContext(NonCancellable + ioDispatcher) { runCatching { draftStore.deleteDraft() } }
                EditorSession.processingJob = null
                _uiState.update {
                    it.copy(
                        importing = false,
                        pages = emptyList(),
                        documentName = "",
                        editorText = "",
                        processing = null,
                        canUndo = false,
                        canRedo = false,
                        message = "Stopped. Your original PDF was not changed. Nothing was saved.",
                        messageId = nextMessageId(),
                    )
                }
            } catch (e: Exception) {
                runCatching { ocrEngine.close() }
                withContext(NonCancellable + ioDispatcher) { runCatching { draftStore.deleteDraft() } }
                EditorSession.processingJob = null
                _uiState.update {
                    it.copy(
                        importing = false,
                        pages = emptyList(),
                        documentName = "",
                        editorText = "",
                        processing = null,
                        canUndo = false,
                        canRedo = false,
                        message = e.message?.takeIf { it.isNotBlank() } ?: "Something went wrong while reading this PDF.",
                        messageId = nextMessageId(),
                    )
                }
            } catch (e: OutOfMemoryError) {
                runCatching { ocrEngine.close() }
                withContext(NonCancellable + ioDispatcher) { runCatching { draftStore.deleteDraft() } }
                EditorSession.processingJob = null
                _uiState.update {
                    it.copy(
                        importing = false,
                        pages = emptyList(),
                        documentName = "",
                        editorText = "",
                        processing = null,
                        canUndo = false,
                        canRedo = false,
                        message = "The phone ran out of memory while reading this PDF. Close other apps, or pick a lower OCR quality (DPI), then try again.",
                        messageId = nextMessageId(),
                    )
                }
            }
        }
    }

    private fun updateProcessing(info: ProgressInfo) {
        _uiState.update { if (it.importing) it.copy(processing = info) else it }
    }

    /** Discards the current draft and returns to the empty editor. The original file is untouched. */
    fun startOver() {
        EditorSession.processingJob?.cancel()
        EditorSession.exportJob?.cancel()
        EditorSession.aiJob?.cancel()
        EditorSession.photoJob?.cancel()
        EditorSession.modelsJob?.cancel()
        EditorSession.saveJob?.cancel()
        EditorSession.syncJob?.cancel()
        AiRunService.stop(app)
        EditorSession.aiGeneration += 1
        undoStack.clear()
        redoStack.clear()
        lastTypingKey = null
        lastTypingAt = 0L
        _uiState.update {
            it.copy(
                importing = false,
                processing = null,
                pages = emptyList(),
                documentName = "",
                editorText = "",
                canUndo = false,
                canRedo = false,
                findOpen = false,
                findOptions = FindOptions(),
                findError = null,
                findMatchCount = 0,
                spellcheckEnabled = false,
                aiChatOpen = false,
                aiMessages = emptyList(),
                aiSession = null,
                photoSession = null,
                photoPickerOpen = false,
                aiRunning = false,
                aiStatus = null,
                aiDonePrompt = false,
                boxPreviewOpen = false,
                exportProgress = null,
                draftRecovered = false,
                message = null,
            )
        }
        EditorSession.scope.launch(ioDispatcher) { runCatching { draftStore.deleteDraft() } }
    }

    // ---------------------------------------------------------------------
    // Draft autosave
    // ---------------------------------------------------------------------

    private fun scheduleDraftSave(immediate: Boolean = false) {
        val state = _uiState.value
        if (state.pages.isEmpty() || state.importing) return
        if (immediate) {
            EditorSession.saveJob?.cancel()
            EditorSession.saveJob = EditorSession.scope.launch { saveDraftLoop(startDelayMs = 0L) }
            return
        }
        if (EditorSession.saveJob?.isActive == true) return
        EditorSession.saveJob = EditorSession.scope.launch { saveDraftLoop(startDelayMs = 250L) }
    }

    /**
     * Writes the draft now and again while changes keep arriving. AI streaming
     * calls this many times a second, so the loop spaces disk writes out and
     * still saves at least once per [DRAFT_SAVE_INTERVAL_MS] during a stream.
     */
    private suspend fun saveDraftLoop(startDelayMs: Long) {
        var waitMs = startDelayMs
        while (true) {
            if (waitMs > 0) delay(waitMs)
            val snapshot = _uiState.value
            if (snapshot.pages.isEmpty() || snapshot.importing) return
            lastDraftSaveAt = SystemClock.elapsedRealtime()
            val draft = ProjectDraft(
                documentName = snapshot.documentName,
                dpi = snapshot.dpi,
                pages = snapshot.pages,
                currentPageIndex = 0,
                editorText = snapshot.editorText,
                aiSession = snapshot.aiSession,
                photoSession = snapshot.photoSession,
                updatedAt = System.currentTimeMillis(),
            )
            withContext(NonCancellable + ioDispatcher) {
                runCatching { draftStore.saveDraft(draft) }
                    .onFailure { Log.w(TAG, "Draft autosave failed", it) }
            }
            val after = _uiState.value
            val unchanged = after.editorText == snapshot.editorText &&
                after.pages == snapshot.pages &&
                after.aiSession == snapshot.aiSession &&
                after.photoSession == snapshot.photoSession &&
                after.documentName == snapshot.documentName
            if (unchanged) return
            val since = SystemClock.elapsedRealtime() - lastDraftSaveAt
            waitMs = (DRAFT_SAVE_INTERVAL_MS - since).coerceAtLeast(120L)
        }
    }

    // ---------------------------------------------------------------------
    // Editor text, page sync, undo and redo
    // ---------------------------------------------------------------------

    private fun pushUndo(coalesceKey: String?) {
        val state = _uiState.value
        val now = SystemClock.elapsedRealtime()
        val coalesce = coalesceKey != null &&
            coalesceKey == lastTypingKey &&
            now - lastTypingAt <= TYPING_COALESCE_MS
        if (!coalesce) {
            undoStack.addLast(TextSnapshot(state.editorText, state.pages))
            trimHistory(undoStack)
            redoStack.clear()
        }
        lastTypingKey = coalesceKey
        lastTypingAt = if (coalesceKey != null) now else 0L
    }

    /** Limits undo history by step count and by total text held in memory. */
    private fun trimHistory(stack: ArrayDeque<TextSnapshot>) {
        var chars = 0L
        for (snapshot in stack) chars += snapshot.text.length
        while (stack.isNotEmpty() && (stack.size > MAX_HISTORY || (chars > MAX_HISTORY_CHARS && stack.size > 1))) {
            val removed = stack.removeFirst()
            chars -= removed.text.length
        }
    }

    fun onEditorTextChange(text: String) {
        val state = _uiState.value
        if (state.importing || state.aiRunning) return
        if (text == state.editorText) return
        pushUndo("typing")
        _uiState.update {
            it.copy(
                editorText = text,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        if (_uiState.value.findOpen) refreshFindState(text)
        schedulePagesSync()
        scheduleDraftSave()
    }

    /** Applies a tool, replace, or other full-text edit with one undo step. */
    private fun applyTextEdit(newText: String, message: String? = null, coalesceKey: String? = null) {
        val state = _uiState.value
        if (state.importing || state.aiRunning) return
        if (newText == state.editorText) {
            if (message != null) postMessage(message)
            return
        }
        pushUndo(coalesceKey)
        _uiState.update {
            it.copy(
                editorText = newText,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        if (_uiState.value.findOpen) refreshFindState(newText)
        schedulePagesSync(0)
        scheduleDraftSave(immediate = true)
        if (message != null) postMessage(message)
    }

    /** Maps edited text back onto the pages in the background, then saves the draft. */
    private fun schedulePagesSync(delayMs: Long = 450L) {
        EditorSession.syncJob?.cancel()
        EditorSession.syncJob = EditorSession.scope.launch {
            if (delayMs > 0) delay(delayMs)
            val snapshot = _uiState.value
            if (snapshot.pages.isEmpty() || snapshot.importing || snapshot.aiRunning) return@launch
            val synced = withContext(Dispatchers.Default) {
                DocumentTextCodec.applyToPages(snapshot.pages, snapshot.editorText)
            }
            if (_uiState.value.editorText == snapshot.editorText && _uiState.value.pages != synced) {
                _uiState.update { it.copy(pages = synced) }
                scheduleDraftSave()
            }
        }
    }

    private suspend fun syncedPages(text: String = _uiState.value.editorText): List<PdfPage> {
        val state = _uiState.value
        if (state.pages.isEmpty()) return emptyList()
        val synced = withContext(Dispatchers.Default) {
            DocumentTextCodec.applyToPages(state.pages, text)
        }
        if (synced != state.pages) {
            _uiState.update { if (it.editorText == text) it.copy(pages = synced) else it }
        }
        return synced
    }

    fun undo() {
        val state = _uiState.value
        if (state.aiRunning || state.importing) return
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(TextSnapshot(state.editorText, state.pages))
        trimHistory(redoStack)
        lastTypingKey = null
        lastTypingAt = 0L
        EditorSession.syncJob?.cancel()
        _uiState.update {
            it.copy(
                editorText = previous.text,
                pages = previous.pages,
                canUndo = undoStack.isNotEmpty(),
                canRedo = true,
            )
        }
        if (_uiState.value.findOpen) refreshFindState(previous.text)
        schedulePagesSync(0)
        scheduleDraftSave(immediate = true)
        postMessage("Undone.")
    }

    fun redo() {
        val state = _uiState.value
        if (state.aiRunning || state.importing) return
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(TextSnapshot(state.editorText, state.pages))
        trimHistory(undoStack)
        lastTypingKey = null
        lastTypingAt = 0L
        EditorSession.syncJob?.cancel()
        _uiState.update {
            it.copy(
                editorText = next.text,
                pages = next.pages,
                canUndo = true,
                canRedo = redoStack.isNotEmpty(),
            )
        }
        if (_uiState.value.findOpen) refreshFindState(next.text)
        schedulePagesSync(0)
        scheduleDraftSave(immediate = true)
        postMessage("Redone.")
    }

    // ---------------------------------------------------------------------
    // Built-in text tools (no AI)
    // ---------------------------------------------------------------------

    fun removeExtraSpaces() = runTextTool(TextTool.EXTRA_SPACES)

    fun runTextTool(tool: TextTool) {
        val state = _uiState.value
        if (state.importing || state.aiRunning || state.editorText.isEmpty()) return
        val before = state.editorText
        val after = when (tool) {
            TextTool.EXTRA_SPACES -> CleanupEngine.fixExtraSpaces(before)
            TextTool.JOIN_HYPHENS -> CleanupEngine.fixLineBreakHyphens(before)
            TextTool.FIX_LIGATURES -> CleanupEngine.fixEncodingAndLigatures(before)
            TextTool.REMOVE_BLANK_LINES -> before
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split("\n")
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }
        if (after == before) {
            postMessage("${tool.title}: nothing to change.")
            return
        }
        applyTextEdit(after, "${tool.title}: done. You can undo this change.")
    }

    // ---------------------------------------------------------------------
    // Spellcheck and find / replace
    // ---------------------------------------------------------------------

    fun toggleSpellcheck() {
        val next = !_uiState.value.spellcheckEnabled
        _uiState.update { it.copy(spellcheckEnabled = next) }
    }

    fun openFind() {
        _uiState.update { it.copy(findOpen = true) }
        refreshFindState()
    }

    fun closeFind() {
        _uiState.update { it.copy(findOpen = false, findError = null) }
    }

    fun updateFindOptions(transform: (FindOptions) -> FindOptions) {
        _uiState.update { it.copy(findOptions = transform(it.findOptions)) }
        refreshFindState()
    }

    private fun refreshFindState(text: String = _uiState.value.editorText) {
        val state = _uiState.value
        val options = state.findOptions
        val error = FindReplaceEngine.findError(options)
        val count = if (error == null && options.find.isNotEmpty()) {
            runCatching { FindReplaceEngine.count(text, options) }.getOrDefault(0)
        } else {
            0
        }
        if (state.findError != error || state.findMatchCount != count) {
            _uiState.update { it.copy(findError = error, findMatchCount = count) }
        }
    }

    fun replaceAllInEditor() {
        val state = _uiState.value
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
        val count = FindReplaceEngine.count(state.editorText, options)
        if (count == 0) {
            postMessage("No matches found.")
            return
        }
        val replaced = FindReplaceEngine.replaceAll(state.editorText, options)
        val matchWord = if (count == 1) "match" else "matches"
        applyTextEdit(replaced, "Replaced $count $matchWord.")
    }

    fun replaceFirstInEditor() {
        val state = _uiState.value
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
        val count = FindReplaceEngine.count(state.editorText, options)
        if (count == 0) {
            postMessage("No matches found.")
            return
        }
        val replaced = FindReplaceEngine.replaceFirst(state.editorText, options)
        applyTextEdit(replaced, "Replaced the first match.")
    }

    // ---------------------------------------------------------------------
    // Preview, text box adjustments, export
    // ---------------------------------------------------------------------

    fun openBoxPreview() {
        val state = _uiState.value
        if (state.pages.isEmpty() || state.aiRunning || state.importing) return
        EditorSession.scope.launch {
            syncedPages()
            _uiState.update { it.copy(boxPreviewOpen = true) }
        }
    }

    /** Closes the "AI fix finished" question and stays in the editor. */
    fun chooseReturnToEditor() {
        _uiState.update { it.copy(aiDonePrompt = false) }
    }

    /** Closes the "AI fix finished" question and opens the PDF preview / export screen. */
    fun chooseExportAfterAi() {
        _uiState.update { it.copy(aiDonePrompt = false) }
        openBoxPreview()
    }

    fun closeBoxPreview() {
        _uiState.update { it.copy(boxPreviewOpen = false) }
    }

    /**
     * Moves one text box, or changes its height, in the page preview. A box with
     * OCR corners keeps its own tilt. Straight boxes keep their side edges
     * locked to the page text column.
     */
    fun dragLineBox(pageIndex: Int, lineId: String, mode: BoxDragMode, dxNorm: Float, dyNorm: Float) {
        val state = _uiState.value
        if (state.importing || state.aiRunning) return
        if (dxNorm == 0f && dyNorm == 0f) return
        val page = state.pages.firstOrNull { it.index == pageIndex } ?: return
        if (page.isRedactionMode) return
        val line = page.lines.firstOrNull { it.id == lineId } ?: return
        val updatedLine = if (line.hasCorners) {
            when (mode) {
                BoxDragMode.MOVE -> BoxEditor.moveLine(line, dxNorm, dyNorm)
                BoxDragMode.RESIZE -> BoxEditor.resizeLine(line, dyNorm)
            }
        } else {
            val (columnLeft, columnRight) = LineLayout.textColumn(page.lines)
            val newBox = when (mode) {
                BoxDragMode.MOVE -> BoxEditor.moveVertical(line.box, dyNorm, columnLeft, columnRight)
                BoxDragMode.RESIZE -> BoxEditor.resizeVertical(line.box, dyNorm, columnLeft, columnRight)
            }
            if (newBox == line.box) {
                line
            } else {
                line.copy(
                    box = newBox,
                    words = BoxEditor.transformWords(line.words.orEmpty(), line.box, newBox),
                )
            }
        }
        if (updatedLine == line) return
        pushUndo("box:$pageIndex:$lineId")
        val newPages = state.pages.map { item ->
            if (item.index != pageIndex) {
                item
            } else {
                item.copy(
                    lines = item.lines.map { current ->
                        if (current.id == lineId) updatedLine else current
                    },
                    layoutFallback = false,
                )
            }
        }
        _uiState.update {
            it.copy(
                pages = newPages,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave()
    }

    fun finishBoxEdit() {
        lastTypingKey = null
        lastTypingAt = 0L
        scheduleDraftSave(immediate = true)
    }

    /** Spreads the page's text boxes again over the page text area. */
    fun resetPageBoxes(pageIndex: Int) {
        val state = _uiState.value
        if (state.importing || state.aiRunning) return
        val page = state.pages.firstOrNull { it.index == pageIndex } ?: return
        if (page.lines.isEmpty()) return
        if (page.isRedactionMode) {
            postMessage("Redaction mode is on. Boxes are locked to the scan.")
            return
        }
        pushUndo(null)
        val newLines = LineLayout.spread(page.lines, page.lines.map { it.text }, page.index, "reset")
        val newPages = state.pages.map { if (it.index == pageIndex) it.copy(lines = newLines, layoutFallback = true) else it }
        _uiState.update {
            it.copy(
                pages = newPages,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave(immediate = true)
        postMessage("Page ${page.index} boxes reset.")
    }

    /**
     * Turns redaction anchoring on or off for one page. When on, boxes never
     * move: text edits stay inside the original OCR box and the exporter never
     * falls back to a single-column layout.
     */
    fun setPageRedactionMode(pageIndex: Int, enabled: Boolean) {
        val state = _uiState.value
        if (state.importing || state.aiRunning) return
        val page = state.pages.firstOrNull { it.index == pageIndex } ?: return
        if (page.isRedactionMode == enabled) return
        pushUndo(null)
        val newPages = state.pages.map { if (it.index == pageIndex) it.copy(isRedactionMode = enabled) else it }
        _uiState.update {
            it.copy(
                pages = newPages,
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave(immediate = true)
        postMessage(
            if (enabled) {
                "Redaction mode on: boxes on page ${page.index} are locked to the scan."
            } else {
                "Redaction mode off for page ${page.index}."
            },
        )
    }

    fun suggestedExportName(format: ExportFormat): String {
        val base = _uiState.value.documentName
            .trim()
            .removeSuffix(".pdf")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .trim('.')
            .ifEmpty { "document" }
            .take(60)
        return "${base}_cleaned.${format.extension}"
    }

    fun exportDocument(uri: Uri, format: ExportFormat) {
        val state = _uiState.value
        if (state.pages.isEmpty() || state.exportProgress != null) return
        if (state.importing || state.aiRunning) {
            postMessage("Wait for the current work to finish before exporting.")
            return
        }
        val documentName = state.documentName.ifBlank { "Cleaned document" }
        val textAtStart = state.editorText
        EditorSession.exportJob?.cancel()
        EditorSession.exportJob = EditorSession.scope.launch {
            _uiState.update {
                it.copy(
                    exportProgress = ProgressInfo(
                        stage = PipelineStage.EXPORT,
                        title = "Exporting new file",
                        detail = "Preparing ${format.label}…",
                        current = 0,
                        total = state.pages.size,
                    ),
                )
            }
            try {
                val pages = syncedPages(textAtStart)
                val total = pages.size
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
                                            title = "Building searchable PDF",
                                            detail = "Page $written of $count: compressed page image plus word-level text layer",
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
                EditorSession.exportJob = null
                val doneMessage = when (format) {
                    ExportFormat.PDF -> "New PDF saved. Your original file was not changed."
                    ExportFormat.TXT -> "Text file saved. Your original PDF was not changed."
                    ExportFormat.MD -> "Markdown file saved. Your original PDF was not changed."
                }
                _uiState.update {
                    it.copy(exportProgress = null, message = doneMessage, messageId = nextMessageId())
                }
            } catch (ce: CancellationException) {
                EditorSession.exportJob = null
                _uiState.update { it.copy(exportProgress = null) }
                postMessage("Export stopped. The selected file may be incomplete.")
            } catch (e: Exception) {
                EditorSession.exportJob = null
                _uiState.update { it.copy(exportProgress = null) }
                postMessage("Export failed: ${e.message?.takeIf { it.isNotBlank() } ?: "unknown error"}")
            }
        }
    }

    fun cancelExport() {
        EditorSession.exportJob?.cancel()
    }

    // ---------------------------------------------------------------------
    // Fix with AI: chat, streaming into the editor, retry of remaining parts
    // ---------------------------------------------------------------------

    private fun textAiReady(settings: AiSettings): Boolean =
        if (settings.usesLocalText) LocalModelHub.hasModel(settings.localModel) else settings.hasKey

    private fun textsUnavailableMessage(settings: AiSettings): String = when {
        settings.usesLocalText && settings.localModel.isNotBlank() ->
            "The selected local model is not on this phone. Download it again in AI settings."
        settings.usesLocalText -> "Download or pick a local model in AI settings first."
        else -> "Add an AI key in AI settings first. Your key stays on this device."
    }

    private fun visionUnavailableMessage(settings: AiSettings): String = when {
        settings.effectiveVisionModel.isBlank() ->
            "Set a photo provider and vision model in AI settings first."
        settings.visionUsesTextProvider && !settings.hasKey && !settings.hasVisionKey ->
            "Add an AI key in AI settings first. Your key stays on this device."
        !settings.hasVisionKey ->
            "Add the API key for the photo provider in AI settings first."
        else -> "Set a photo provider and vision model in AI settings first."
    }

    private fun modelInfoFor(settings: AiSettings, model: String): AiModelInfo? {
        val state = _uiState.value
        val endpoint = AiModelCatalog.chatUrlFor(settings.endpoint)
        if (state.aiModelsEndpoint.isBlank() ||
            !state.aiModelsEndpoint.equals(endpoint, ignoreCase = true)
        ) {
            return null
        }
        return state.aiModels.firstOrNull { it.id.equals(model.trim(), ignoreCase = true) }
    }

    fun openAiChat() {
        _uiState.update { it.copy(aiChatOpen = true) }
    }

    fun closeAiChat() {
        _uiState.update { it.copy(aiChatOpen = false) }
    }

    fun sendAiInstruction(instruction: String) {
        val state = _uiState.value
        val clean = instruction.trim()
        if (clean.isEmpty()) {
            postMessage("Type what the AI should fix first.")
            return
        }
        if (state.importing || state.aiRunning) return
        if (state.editorText.isBlank()) {
            postMessage("Upload a PDF or type some text first.")
            return
        }
        if (!textAiReady(state.aiSettings)) {
            val userId = nextChatId()
            val replyId = nextChatId()
            _uiState.update {
                it.copy(
                    aiChatOpen = true,
                    aiMessages = it.aiMessages +
                        AiChatMessage(id = userId, role = ChatRole.USER, text = clean) +
                        AiChatMessage(
                            id = replyId,
                            role = ChatRole.ASSISTANT,
                            text = textsUnavailableMessage(state.aiSettings),
                            isError = true,
                            error = if (state.aiSettings.hasTextAccess) "Local model file missing." else "AI is not set up yet.",
                        ),
                )
            }
            return
        }

        EditorSession.aiJob?.cancel()
        EditorSession.aiGeneration += 1
        val generation = EditorSession.aiGeneration
        val userId = nextChatId()
        val assistantId = nextChatId()
        val baseText = state.editorText
        val local = state.aiSettings.usesLocalText
        val modelLabel = state.aiSettings.textModelLabel
        val modelInfo = if (local) null else modelInfoFor(state.aiSettings, state.aiSettings.model)
        val maxChars = if (local) {
            AiModelCatalog.maxFixChunkChars(
                model = "local",
                contextTokens = LocalTextService.CONTEXT_TOKENS,
                maxOutputTokens = LocalTextService.MAX_OUTPUT_TOKENS,
            )
        } else {
            AiModelCatalog.maxFixChunkChars(
                model = state.aiSettings.model,
                contextTokens = modelInfo?.contextTokens,
                maxOutputTokens = modelInfo?.maxOutputTokens,
            )
        }
        val chunkSpecs = DocumentTextCodec.sectionChunks(baseText, maxChars)
        if (chunkSpecs.isEmpty()) {
            postMessage("There is no text to fix yet.")
            return
        }
        val session = AiSession(
            id = UUID.randomUUID().toString(),
            instruction = clean,
            chunks = chunkSpecs.mapIndexed { index, chunk ->
                AiChunk(
                    id = index,
                    startSection = chunk.startSection,
                    endSection = chunk.endSection,
                    originalText = chunk.text,
                )
            },
            status = SessionStatus.RUNNING,
            model = modelLabel,
            messageId = assistantId,
        )
        val partCount = chunkSpecs.size
        val partWord = if (partCount == 1) "1 part" else "$partCount parts"
        pushUndo(null)
        _uiState.update {
            it.copy(
                aiChatOpen = true,
                photoPickerOpen = false,
                aiDonePrompt = false,
                aiRunning = true,
                aiSession = session,
                aiStatus = "Part 1 of $partCount · streaming into editor",
                aiMessages = it.aiMessages +
                    AiChatMessage(id = userId, role = ChatRole.USER, text = clean) +
                    AiChatMessage(
                        id = assistantId,
                        role = ChatRole.ASSISTANT,
                        text = "Fixing ${formatCount(baseText.length)} characters in $partWord with $modelLabel. Corrected text streams into the editor and saves as it arrives.",
                        isStreaming = true,
                        progressLabel = "Starting part 1 of $partCount…",
                        completedChunks = 0,
                        totalChunks = partCount,
                    ),
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave(immediate = true)
        AiRunService.start(
            app,
            "AI fix is running",
            "Part 1 of $partCount · corrected text is saved as it arrives.",
        )

        EditorSession.aiJob = EditorSession.scope.launch {
            try {
                val key = withContext(ioDispatcher) {
                    if (state.aiSettings.usesLocalText) null else secureKeyStore.loadApiKey()
                }
                if (!state.aiSettings.usesLocalText && key == null) {
                    throw AiException("No saved AI key could be read. Add it again in AI settings.")
                }
                runAiSession(generation, assistantId, key)
            } catch (ce: CancellationException) {
                if (generation == EditorSession.aiGeneration) pauseAi(assistantId, "stopped. Retry sends only the remaining parts.")
                throw ce
            } catch (e: Exception) {
                if (generation == EditorSession.aiGeneration) {
                    finishAiWithError(assistantId, e.message?.takeIf { it.isNotBlank() } ?: "The AI request failed. Try again.")
                }
            } catch (e: OutOfMemoryError) {
                if (generation == EditorSession.aiGeneration) {
                    finishAiWithError(assistantId, "The phone ran low on memory during the AI fix. Finished parts are saved. Close other apps and retry the remaining parts.")
                }
            }
        }
    }

    fun stopAi() {
        if (!_uiState.value.aiRunning) return
        EditorSession.aiJob?.cancel()
        EditorSession.photoJob?.cancel()
    }

    /** Retries only the parts that are not done. Corrected parts are never sent again. */
    fun retryAiSession() {
        val state = _uiState.value
        if (state.aiRunning || state.importing) return
        val session = refreshPendingOriginals(state.editorText, state.aiSession ?: return)
        val pending = session.pendingCount
        if (pending == 0) {
            postMessage("All parts are already corrected.")
            return
        }
        if (!textAiReady(state.aiSettings)) {
            postMessage(textsUnavailableMessage(state.aiSettings))
            return
        }
        EditorSession.aiGeneration += 1
        val generation = EditorSession.aiGeneration
        val assistantId = session.messageId.takeIf { id -> id != 0L && state.aiMessages.any { it.id == id } }
            ?: nextChatId()
        val updatedSession = session.copy(
            status = SessionStatus.RUNNING,
            error = null,
            messageId = assistantId,
            model = state.aiSettings.textModelLabel,
        )
        if (updatedSession != state.aiSession) {
            _uiState.update { it.copy(aiSession = updatedSession) }
        }
        val partWord = if (pending == 1) "1 remaining part" else "$pending remaining parts"
        pushUndo(null)
        _uiState.update { current ->
            val messages = if (current.aiMessages.any { it.id == assistantId }) {
                current.aiMessages.map { message ->
                    if (message.id != assistantId) {
                        message
                    } else {
                        message.copy(
                            isStreaming = true,
                            isError = false,
                            error = null,
                            canRetry = false,
                            text = "Retrying $partWord for ${state.aiSettings.textModelLabel}. Corrected text streams into the editor and saves as it arrives.",
                            progressLabel = "Retrying $partWord…",
                            completedChunks = updatedSession.completedCount,
                            totalChunks = updatedSession.chunks.size,
                        )
                    }
                }
            } else {
                current.aiMessages + AiChatMessage(
                    id = assistantId,
                    role = ChatRole.ASSISTANT,
                    text = "Retrying $partWord for ${state.aiSettings.textModelLabel}.",
                    isStreaming = true,
                    progressLabel = "Retrying $partWord…",
                    completedChunks = updatedSession.completedCount,
                    totalChunks = updatedSession.chunks.size,
                )
            }
            current.copy(
                aiChatOpen = true,
                photoPickerOpen = false,
                aiDonePrompt = false,
                aiRunning = true,
                aiSession = updatedSession,
                aiMessages = messages,
                aiStatus = "Retrying $partWord…",
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave(immediate = true)
        AiRunService.start(app, "AI fix is running", "Retrying $partWord · finished parts are already saved.")
        EditorSession.aiJob = EditorSession.scope.launch {
            try {
                val key = withContext(ioDispatcher) {
                    if (state.aiSettings.usesLocalText) null else secureKeyStore.loadApiKey()
                }
                if (!state.aiSettings.usesLocalText && key == null) {
                    throw AiException("No saved AI key could be read. Add it again in AI settings.")
                }
                runAiSession(generation, assistantId, key)
            } catch (ce: CancellationException) {
                if (generation == EditorSession.aiGeneration) pauseAi(assistantId, "stopped. Retry sends only the remaining parts.")
                throw ce
            } catch (e: Exception) {
                if (generation == EditorSession.aiGeneration) {
                    finishAiWithError(assistantId, e.message?.takeIf { it.isNotBlank() } ?: "The AI request failed. Try again.")
                }
            }
        }
    }

    private suspend fun runAiSession(generation: Long, assistantId: Long, key: String?) {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (generation != EditorSession.aiGeneration) return
            val state = _uiState.value
            val session = state.aiSession ?: return
            val settings = state.aiSettings
            val index = session.chunks.indexOfFirst { it.status == ChunkStatus.PENDING }
            if (index < 0) break
            val chunk = session.chunks[index]
            val partLabel = "Part ${index + 1} of ${session.chunks.size}"
            AiRunService.update(
                app,
                "AI fix is running",
                "$partLabel · corrected text streams into the editor and is saved.",
            )

            // Start this part from its uncorrected text, so no half reply from an older try stays mixed in.
            val docBefore = _uiState.value.editorText
            val resetDoc = DocumentTextCodec.replaceSections(docBefore, chunk.startSection, chunk.endSection, chunk.originalText)
            if (resetDoc != null && resetDoc != docBefore) {
                _uiState.update { if (generation == EditorSession.aiGeneration) it.copy(editorText = resetDoc) else it }
                scheduleDraftSave()
            }
            _uiState.update { current ->
                if (generation != EditorSession.aiGeneration) {
                    current
                } else {
                    current.copy(
                        aiStatus = "$partLabel · streaming into editor",
                        aiMessages = current.aiMessages.map { message ->
                            if (message.id != assistantId) {
                                message
                            } else {
                                message.copy(
                                    isStreaming = true,
                                    isError = false,
                                    error = null,
                                    canRetry = false,
                                    progressLabel = "$partLabel · waiting for the model",
                                    completedChunks = session.completedCount,
                                    totalChunks = session.chunks.size,
                                )
                            }
                        },
                    )
                }
            }

            var lastThinking = ""
            try {
                val onUpdate: (AiStreamUpdate) -> Unit = { update ->
                    lastThinking = update.thinking
                    applyStreamUpdate(generation, assistantId, chunk, update, index, session.chunks.size)
                }
                val reply = if (settings.usesLocalText) {
                    localTextService.fixText(
                        text = chunk.originalText,
                        instruction = session.instruction,
                        settings = settings,
                        onStream = onUpdate,
                    )
                } else {
                    val apiKey = key ?: throw AiException("No saved AI key could be read. Add it again in AI settings.")
                    aiService.fixText(
                        text = chunk.originalText,
                        instruction = session.instruction,
                        settings = settings,
                        apiKey = apiKey,
                        onStream = onUpdate,
                        modelInfo = modelInfoFor(settings, settings.model),
                    )
                }
                val fixed = AiRuleParser.parseCleanedText(reply)
                val currentDoc = _uiState.value.editorText
                val valid = DocumentTextCodec.keepsPageText(chunk.originalText, fixed)
                val replaced = if (valid) {
                    DocumentTextCodec.replaceSections(currentDoc, chunk.startSection, chunk.endSection, fixed)
                } else {
                    null
                }
                if (replaced == null) {
                    // Never keep a bad reply. Put the original text back for this part.
                    val reverted = DocumentTextCodec.replaceSections(currentDoc, chunk.startSection, chunk.endSection, chunk.originalText) ?: currentDoc
                    _uiState.update { if (generation == EditorSession.aiGeneration) it.copy(editorText = reverted) else it }
                    val reason = if (!DocumentTextCodec.keepsPageMarkers(chunk.originalText, fixed)) {
                        "The AI reply changed or removed page breaks, so that part was not applied."
                    } else {
                        "The AI reply skipped text on some pages, so that part was not applied."
                    }
                    if (trySplitChunk(generation, assistantId, chunk)) continue
                    throw AiException("$reason Try again, or pick a model with a larger output limit.")
                }

                // The fixed text is already in the editor and the saved draft. Drop the
                // duplicate copies so a long document does not sit in memory three times.
                val doneChunk = chunk.copy(status = ChunkStatus.DONE, originalText = "", text = "", error = null)
                _uiState.update { current ->
                    if (generation != EditorSession.aiGeneration) {
                        current
                    } else {
                        val updatedSession = current.aiSession?.let { active ->
                            active.copy(chunks = active.chunks.map { if (it.id == chunk.id) doneChunk else it })
                        }
                        val done = updatedSession?.completedCount ?: 0
                        val total = updatedSession?.chunks?.size ?: session.chunks.size
                        current.copy(
                            editorText = replaced,
                            aiSession = updatedSession,
                            aiMessages = current.aiMessages.map { message ->
                                if (message.id != assistantId) {
                                    message
                                } else {
                                    message.copy(
                                        streamingText = previewTail(fixed),
                                        thinking = lastThinking.takeLast(MAX_THINKING_CHARS),
                                        isStreaming = true,
                                        progressLabel = "$partLabel done · $done of $total parts corrected",
                                        completedChunks = done,
                                        totalChunks = total,
                                    )
                                }
                            },
                        )
                    }
                }
                scheduleDraftSave()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: AiTruncatedException) {
                revertChunkRegion(generation, chunk)
                if (trySplitChunk(generation, assistantId, chunk)) continue
                throw AiException("The AI reply was cut off at this model's output limit. Pick a model with a larger output limit, or try again.")
            } catch (e: AiContextTooLongException) {
                revertChunkRegion(generation, chunk)
                if (trySplitChunk(generation, assistantId, chunk)) continue
                throw AiException("This text is longer than this model's context window. Pick a model with a larger context window, or load the model list to use its real limits.")
            }
        }
        finishAiSuccess(generation, assistantId)
    }

    private fun revertChunkRegion(generation: Long, chunk: AiChunk) {
        val currentDoc = _uiState.value.editorText
        val reverted = DocumentTextCodec.replaceSections(currentDoc, chunk.startSection, chunk.endSection, chunk.originalText) ?: currentDoc
        _uiState.update { if (generation == EditorSession.aiGeneration) it.copy(editorText = reverted) else it }
    }

    /** Writes the partial streamed reply of [chunk] into the editor and the chat bubble. */
    private fun applyStreamUpdate(
        generation: Long,
        assistantId: Long,
        chunk: AiChunk,
        update: AiStreamUpdate,
        chunkIndex: Int,
        totalChunks: Int,
    ) {
        if (generation != EditorSession.aiGeneration) return
        val current = _uiState.value
        if (!current.aiRunning) return
        val newDoc = DocumentTextCodec.streamPartialSections(
            text = current.editorText,
            startSection = chunk.startSection,
            endSection = chunk.endSection,
            partialReply = update.content,
        ) ?: current.editorText
        val done = current.aiSession?.completedCount ?: 0
        val partChars = update.content.length
        _uiState.update { state ->
            if (generation != EditorSession.aiGeneration || !state.aiRunning) {
                state
            } else {
                state.copy(
                    editorText = newDoc,
                    aiMessages = state.aiMessages.map { message ->
                        if (message.id != assistantId) {
                            message
                        } else {
                            message.copy(
                                streamingText = previewTail(update.content),
                                thinking = update.thinking.takeLast(MAX_THINKING_CHARS),
                                isStreaming = true,
                                progressLabel = "Part ${chunkIndex + 1} of $totalChunks · ${formatCount(partChars)} characters received",
                                completedChunks = done,
                                totalChunks = totalChunks,
                            )
                        }
                    },
                )
            }
        }
        scheduleDraftSave()
    }

    private fun trySplitChunk(generation: Long, assistantId: Long, chunk: AiChunk): Boolean {
        if (chunk.depth >= MAX_AI_SPLIT_DEPTH) return false
        val sectionCount = chunk.endSection - chunk.startSection
        if (sectionCount < 2) return false
        val session = _uiState.value.aiSession ?: return false
        val sections = DocumentTextCodec.parsePageSections(chunk.originalText)
        if (sections.size != sectionCount) return false
        val mid = sectionCount / 2
        val firstText = DocumentTextCodec.joinPageSections(sections.subList(0, mid))
        val secondText = DocumentTextCodec.joinPageSections(sections.subList(mid, sectionCount))
        if (firstText.isBlank() || secondText.isBlank()) return false
        val nextId = (session.chunks.maxOfOrNull { it.id } ?: 0) + 1
        val first = AiChunk(
            id = nextId,
            startSection = chunk.startSection,
            endSection = chunk.startSection + mid,
            depth = chunk.depth + 1,
            originalText = firstText,
        )
        val second = AiChunk(
            id = nextId + 1,
            startSection = chunk.startSection + mid,
            endSection = chunk.endSection,
            depth = chunk.depth + 1,
            originalText = secondText,
        )
        _uiState.update { current ->
            if (generation != EditorSession.aiGeneration) {
                current
            } else {
                val active = current.aiSession ?: return@update current
                val newChunks = active.chunks.flatMap { if (it.id == chunk.id) listOf(first, second) else listOf(it) }
                val updated = active.copy(chunks = newChunks)
                current.copy(
                    aiSession = updated,
                    aiStatus = "Part was too large for one reply · retrying it in 2 smaller parts",
                    aiMessages = current.aiMessages.map { message ->
                        if (message.id != assistantId) {
                            message
                        } else {
                            message.copy(
                                progressLabel = "Too large for one reply · splitting into 2 smaller parts…",
                                completedChunks = updated.completedCount,
                                totalChunks = updated.chunks.size,
                            )
                        }
                    },
                )
            }
        }
        scheduleDraftSave(immediate = true)
        return true
    }

    private suspend fun finishAiSuccess(generation: Long, assistantId: Long) {
        if (generation != EditorSession.aiGeneration) return
        val current = _uiState.value
        val session = current.aiSession ?: return
        val total = session.chunks.size
        val completed = session.copy(status = SessionStatus.COMPLETED, error = null)
        val synced = withContext(Dispatchers.Default) {
            DocumentTextCodec.applyToPages(current.pages, current.editorText)
        }
        if (generation != EditorSession.aiGeneration) return
        AiRunService.stop(app)
        lastTypingKey = null
        lastTypingAt = 0L
        _uiState.update { state ->
            if (generation != EditorSession.aiGeneration) {
                state
            } else {
                state.copy(
                    pages = synced,
                    aiSession = completed,
                    aiRunning = false,
                    aiStatus = null,
                    aiChatOpen = false,
                    aiDonePrompt = true,
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = false,
                    aiMessages = state.aiMessages.map { message ->
                        if (message.id != assistantId) {
                            message
                        } else {
                            message.copy(
                                text = "The corrected text is in the editor and saved.",
                                isStreaming = false,
                                isError = false,
                                error = null,
                                canRetry = false,
                                progressLabel = "Done · $total of $total parts corrected",
                                completedChunks = total,
                                totalChunks = total,
                            )
                        }
                    },
                )
            }
        }
        scheduleDraftSave(immediate = true)
    }

    /** Puts the original text back for every part that is not done yet. */
    private fun revertPendingChunks(text: String, session: AiSession?): String {
        if (session == null) return text
        var doc = text
        for (chunk in session.chunks) {
            if (chunk.status == ChunkStatus.DONE) continue
            val reverted = DocumentTextCodec.replaceSections(doc, chunk.startSection, chunk.endSection, chunk.originalText)
            if (reverted != null) doc = reverted
        }
        return doc
    }

    /**
     * Uses the latest editor text as the input for pending parts, so manual
     * edits made while an AI fix was paused are not lost on retry.
     */
    private fun refreshPendingOriginals(text: String, session: AiSession): AiSession {
        val sections = DocumentTextCodec.parsePageSections(text)
        if (sections.isEmpty()) return session
        val chunks = session.chunks.map { chunk ->
            if (chunk.status == ChunkStatus.DONE) return@map chunk
            if (chunk.startSection < 0 || chunk.endSection > sections.size || chunk.startSection >= chunk.endSection) {
                return@map chunk
            }
            val typed = DocumentTextCodec.joinPageSections(sections.subList(chunk.startSection, chunk.endSection))
            if (typed == chunk.originalText) chunk else chunk.copy(originalText = typed)
        }
        return session.copy(chunks = chunks)
    }

    private fun pauseAi(assistantId: Long, reason: String) {
        AiRunService.stop(app)
        val state = _uiState.value
        val session = state.aiSession
        val done = session?.completedCount ?: 0
        val total = session?.chunks?.size ?: 0
        val pending = total - done
        val updatedSession = session?.copy(status = SessionStatus.PAUSED, error = null)
        val revertedText = revertPendingChunks(state.editorText, session)
        _uiState.update { current ->
            current.copy(
                editorText = revertedText,
                aiRunning = false,
                aiStatus = null,
                aiSession = updatedSession,
                aiMessages = current.aiMessages.map { message ->
                    if (message.id != assistantId) {
                        message
                    } else {
                        message.copy(
                            isStreaming = false,
                            isError = false,
                            error = null,
                            canRetry = pending > 0,
                            progressLabel = "$done of $total parts corrected · $pending left · $reason",
                            completedChunks = done,
                            totalChunks = total,
                        )
                    }
                },
            )
        }
        syncPagesAfterAi()
    }

    /** Re-syncs the page boxes and saves the draft after an AI run stops or fails. */
    private fun syncPagesAfterAi() {
        EditorSession.scope.launch {
            val latest = _uiState.value
            val synced = withContext(Dispatchers.Default) {
                DocumentTextCodec.applyToPages(latest.pages, latest.editorText)
            }
            if (_uiState.value.editorText == latest.editorText) {
                _uiState.update { it.copy(pages = synced) }
            }
            scheduleDraftSave(immediate = true)
        }
    }

    private fun finishAiWithError(assistantId: Long, error: String) {
        AiRunService.stop(app)
        val state = _uiState.value
        val session = state.aiSession
        val done = session?.completedCount ?: 0
        val total = session?.chunks?.size ?: 0
        val pending = total - done
        val updatedSession = session?.copy(status = SessionStatus.FAILED, error = error)
        val revertedText = revertPendingChunks(state.editorText, session)
        _uiState.update { current ->
            current.copy(
                editorText = revertedText,
                aiRunning = false,
                aiStatus = null,
                aiSession = updatedSession,
                aiMessages = current.aiMessages.map { message ->
                    if (message.id != assistantId) {
                        message
                    } else {
                        message.copy(
                            isStreaming = false,
                            isError = true,
                            error = error,
                            canRetry = pending > 0,
                            progressLabel = if (pending > 0) "$done of $total parts corrected · $pending left" else null,
                            completedChunks = done,
                            totalChunks = total,
                        )
                    }
                },
            )
        }
        syncPagesAfterAi()
    }

    // ---------------------------------------------------------------------
    // Photo and diagram descriptions (separate vision model)
    // ---------------------------------------------------------------------

    fun openPhotoPicker() {
        val state = _uiState.value
        if (!state.hasDocument || state.importing || state.aiRunning) return
        _uiState.update { it.copy(photoPickerOpen = true) }
    }

    fun closePhotoPicker() {
        _uiState.update { it.copy(photoPickerOpen = false) }
    }

    /** Sends the chosen page images to the vision model. Each finished description is saved at once. */
    fun startPhotoDescriptions(pageIndices: List<Int>, instruction: String) {
        try {
            startPhotoDescriptionsInternal(pageIndices, instruction)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Keep the app open and show the reason instead of closing silently.
            postMessage("Could not start photo descriptions: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}")
        }
    }

    private fun startPhotoDescriptionsInternal(pageIndices: List<Int>, instruction: String) {
        val state = _uiState.value
        if (state.importing || state.aiRunning) return
        val pages = state.pages
        if (pages.isEmpty()) {
            postMessage("Upload a PDF first.")
            return
        }
        val chosen = pageIndices.distinct().sorted().mapNotNull { index -> pages.firstOrNull { it.index == index } }
        if (chosen.isEmpty()) {
            postMessage("Pick at least one page to describe.")
            return
        }
        if (!state.aiSettings.hasVisionAccess) {
            postMessage(visionUnavailableMessage(state.aiSettings))
            return
        }
        val sections = DocumentTextCodec.parsePageSections(state.editorText)
        if (sections.isEmpty()) {
            postMessage("There is no text to place descriptions into.")
            return
        }
        val items = ArrayList<PhotoChunk>(chosen.size)
        for ((position, page) in chosen.withIndex()) {
            val pagePosition = pages.indexOfFirst { it.index == page.index }
            val sectionIndex = if (sections.size == pages.size) {
                pagePosition
            } else {
                val marker = DocumentTextCodec.marker(page.index)
                sections.indexOfFirst { it.marker?.trim()?.equals(marker, ignoreCase = true) == true }
            }
            if (sectionIndex !in sections.indices) {
                postMessage("Page ${page.index} could not be matched to the editor text. Keep the page marker lines and try again.")
                return
            }
            items += PhotoChunk(id = position, pageIndex = page.index, sectionIndex = sectionIndex)
        }
        val cleanInstruction = instruction.trim().ifEmpty { PhotoDescriptions.DEFAULT_PROMPT }
        val visionModel = state.aiSettings.effectiveVisionModel
        EditorSession.photoJob?.cancel()
        EditorSession.aiGeneration += 1
        val generation = EditorSession.aiGeneration
        val userId = nextChatId()
        val assistantId = nextChatId()
        val session = PhotoSession(
            id = UUID.randomUUID().toString(),
            instruction = cleanInstruction,
            items = items,
            status = SessionStatus.RUNNING,
            model = visionModel,
            messageId = assistantId,
        )
        val pageWord = if (items.size == 1) "1 page" else "${items.size} pages"
        pushUndo(null)
        _uiState.update {
            it.copy(
                photoPickerOpen = false,
                aiChatOpen = true,
                aiDonePrompt = false,
                aiRunning = true,
                photoSession = session,
                aiStatus = "Describing photo page 1 of ${items.size} with $visionModel",
                aiMessages = it.aiMessages +
                    AiChatMessage(
                        id = userId,
                        role = ChatRole.USER,
                        text = "Describe photos on ${pageLabel(items.map { item -> item.pageIndex })}",
                    ) +
                    AiChatMessage(
                        id = assistantId,
                        role = ChatRole.ASSISTANT,
                        text = "Using $visionModel to describe $pageWord. Each description is added to its page as searchable text and saved when it is done.",
                        isStreaming = true,
                        progressLabel = "Starting photo 1 of ${items.size}…",
                        completedChunks = 0,
                        totalChunks = items.size,
                    ),
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave(immediate = true)
        AiRunService.start(
            app,
            "Describing photos with AI",
            "$pageWord · $visionModel · finished pages are saved as they arrive.",
        )
        launchPhotoJob(generation, assistantId)
    }

    /** Retries only the pages that are not described yet. Finished pages are never sent again. */
    fun retryPhotoSession() {
        val state = _uiState.value
        if (state.aiRunning || state.importing) return
        val session = state.photoSession ?: return
        val pending = session.pendingCount
        if (pending == 0) {
            postMessage("All photo pages are already described.")
            return
        }
        if (!state.aiSettings.hasVisionAccess) {
            postMessage(visionUnavailableMessage(state.aiSettings))
            return
        }
        EditorSession.photoJob?.cancel()
        EditorSession.aiGeneration += 1
        val generation = EditorSession.aiGeneration
        val assistantId = session.messageId.takeIf { id -> id != 0L && state.aiMessages.any { it.id == id } }
            ?: nextChatId()
        val visionModel = state.aiSettings.effectiveVisionModel
        val updatedSession = session.copy(
            status = SessionStatus.RUNNING,
            error = null,
            messageId = assistantId,
            model = visionModel,
        )
        if (updatedSession != state.photoSession) {
            _uiState.update { it.copy(photoSession = updatedSession) }
        }
        val pageWord = if (pending == 1) "1 remaining page" else "$pending remaining pages"
        pushUndo(null)
        _uiState.update { current ->
            val messages = if (current.aiMessages.any { it.id == assistantId }) {
                current.aiMessages.map { message ->
                    if (message.id != assistantId) {
                        message
                    } else {
                        message.copy(
                            isStreaming = true,
                            isError = false,
                            error = null,
                            canRetry = false,
                            streamingText = "",
                            thinking = "",
                            text = "Retrying $pageWord with $visionModel. Finished descriptions are already saved.",
                            progressLabel = "Retrying $pageWord…",
                            completedChunks = updatedSession.completedCount,
                            totalChunks = updatedSession.items.size,
                        )
                    }
                }
            } else {
                current.aiMessages + AiChatMessage(
                    id = assistantId,
                    role = ChatRole.ASSISTANT,
                    text = "Retrying $pageWord with $visionModel.",
                    isStreaming = true,
                    progressLabel = "Retrying $pageWord…",
                    completedChunks = updatedSession.completedCount,
                    totalChunks = updatedSession.items.size,
                )
            }
            current.copy(
                aiChatOpen = true,
                photoPickerOpen = false,
                aiDonePrompt = false,
                aiRunning = true,
                photoSession = updatedSession,
                aiMessages = messages,
                aiStatus = "Retrying $pageWord…",
                canUndo = undoStack.isNotEmpty(),
                canRedo = false,
            )
        }
        scheduleDraftSave(immediate = true)
        AiRunService.start(
            app,
            "Describing photos with AI",
            "$pageWord · $visionModel · finished pages are saved as they arrive.",
        )
        launchPhotoJob(generation, assistantId)
    }

    private fun launchPhotoJob(generation: Long, assistantId: Long) {
        EditorSession.photoJob = EditorSession.scope.launch {
            try {
                val settings = _uiState.value.aiSettings
                val key = withContext(ioDispatcher) {
                    if (settings.visionUsesTextProvider) {
                        val textKey = secureKeyStore.loadApiKey()
                        if (textKey != null) textKey else secureKeyStore.loadVisionKey()
                    } else {
                        secureKeyStore.loadVisionKey()
                    }
                } ?: throw AiException("No saved API key could be read for the photo provider. Add it again in AI settings.")
                runPhotoSession(generation, assistantId, key)
            } catch (ce: CancellationException) {
                if (generation == EditorSession.aiGeneration) {
                    pausePhoto(assistantId, "stopped. Retry sends only the remaining pages.")
                }
                throw ce
            } catch (e: Exception) {
                if (generation == EditorSession.aiGeneration) {
                    finishPhotoWithError(assistantId, e.message?.takeIf { it.isNotBlank() } ?: "The photo description failed. Try again.")
                }
            } catch (e: OutOfMemoryError) {
                if (generation == EditorSession.aiGeneration) {
                    finishPhotoWithError(assistantId, "The phone ran low on memory while preparing the page image. Finished pages are saved. Close other apps and retry the remaining pages.")
                }
            }
        }
    }

    private suspend fun runPhotoSession(generation: Long, assistantId: Long, key: String) {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (generation != EditorSession.aiGeneration) return
            val state = _uiState.value
            val session = state.photoSession ?: return
            val index = session.items.indexOfFirst { it.status == ChunkStatus.PENDING }
            if (index < 0) break
            val item = session.items[index]
            val partLabel = "Photo ${index + 1} of ${session.items.size} · page ${item.pageIndex}"
            val visionModel = session.model.ifBlank { state.aiSettings.effectiveVisionModel }
            AiRunService.update(app, "Describing photos with AI", "$partLabel · $visionModel")
            _uiState.update { current ->
                if (generation != EditorSession.aiGeneration) {
                    current
                } else {
                    current.copy(
                        aiStatus = "Describing $partLabel",
                        aiMessages = current.aiMessages.map { message ->
                            if (message.id != assistantId) {
                                message
                            } else {
                                message.copy(
                                    isStreaming = true,
                                    isError = false,
                                    error = null,
                                    canRetry = false,
                                    streamingText = "",
                                    thinking = "",
                                    progressLabel = "$partLabel · waiting for the model",
                                    completedChunks = session.completedCount,
                                    totalChunks = session.items.size,
                                )
                            }
                        },
                    )
                }
            }
            val page = state.pages.firstOrNull { it.index == item.pageIndex }
                ?: throw AiException("Page ${item.pageIndex} is no longer in the document.")
            val jpeg = withContext(ioDispatcher) { AiImageEncoder.encodeForAi(page.imagePath) }
                ?: throw AiException(
                    "Could not read the image for page ${item.pageIndex}. Close other apps to free memory, then retry.",
                )
            var lastThinking = ""
            val visionSettings = state.aiSettings.forVision().copy(model = visionModel)
            val reply = aiService.describeImage(
                pageImageJpeg = jpeg,
                instruction = session.instruction,
                pageText = page.lines.joinToString("\n") { it.text },
                settings = visionSettings,
                apiKey = key,
                onStream = { update ->
                    lastThinking = update.thinking
                    applyPhotoStreamUpdate(generation, assistantId, index, session.items.size, update)
                },
                modelInfo = modelInfoFor(visionSettings, visionModel),
            )
            val description = AiRuleParser.parseDescription(reply)
            val currentDoc = _uiState.value.editorText
            val newDoc = DocumentTextCodec.appendToSection(currentDoc, item.sectionIndex, description.split("\n"))
                ?: throw AiException(
                    "Page ${item.pageIndex} could not be updated. Keep the page marker lines and try again.",
                )
            if (generation != EditorSession.aiGeneration) return
            val pagesBefore = _uiState.value.pages
            val synced = withContext(Dispatchers.Default) {
                DocumentTextCodec.applyToPages(pagesBefore, newDoc)
            }
            val doneItem = item.copy(status = ChunkStatus.DONE, description = "", error = null)
            _uiState.update { current ->
                if (generation != EditorSession.aiGeneration) {
                    current
                } else {
                    val updatedSession = current.photoSession?.let { active ->
                        active.copy(items = active.items.map { if (it.id == doneItem.id) doneItem else it })
                    }
                    val done = updatedSession?.completedCount ?: 0
                    val total = updatedSession?.items?.size ?: session.items.size
                    current.copy(
                        editorText = if (current.editorText == currentDoc) newDoc else current.editorText,
                        pages = if (current.editorText == currentDoc) synced else current.pages,
                        photoSession = updatedSession,
                        aiMessages = current.aiMessages.map { message ->
                            if (message.id != assistantId) {
                                message
                            } else {
                                message.copy(
                                    streamingText = previewTail(description),
                                    thinking = lastThinking.takeLast(MAX_THINKING_CHARS),
                                    isStreaming = true,
                                    progressLabel = "$partLabel done · $done of $total photo pages described",
                                    completedChunks = done,
                                    totalChunks = total,
                                )
                            }
                        },
                    )
                }
            }
            scheduleDraftSave()
        }
        finishPhotoSuccess(generation, assistantId)
    }

    private fun applyPhotoStreamUpdate(
        generation: Long,
        assistantId: Long,
        index: Int,
        total: Int,
        update: AiStreamUpdate,
    ) {
        if (generation != EditorSession.aiGeneration) return
        val current = _uiState.value
        if (!current.aiRunning) return
        val done = current.photoSession?.completedCount ?: 0
        val chars = update.content.length
        _uiState.update { state ->
            if (generation != EditorSession.aiGeneration || !state.aiRunning) {
                state
            } else {
                state.copy(
                    aiMessages = state.aiMessages.map { message ->
                        if (message.id != assistantId) {
                            message
                        } else {
                            message.copy(
                                streamingText = previewTail(update.content),
                                thinking = update.thinking.takeLast(MAX_THINKING_CHARS),
                                isStreaming = true,
                                progressLabel = "Photo ${index + 1} of $total · ${formatCount(chars)} characters received",
                                completedChunks = done,
                                totalChunks = total,
                            )
                        }
                    },
                )
            }
        }
    }

    private suspend fun finishPhotoSuccess(generation: Long, assistantId: Long) {
        if (generation != EditorSession.aiGeneration) return
        val current = _uiState.value
        val session = current.photoSession ?: return
        val total = session.items.size
        val completed = session.copy(status = SessionStatus.COMPLETED, error = null)
        val synced = withContext(Dispatchers.Default) {
            DocumentTextCodec.applyToPages(current.pages, current.editorText)
        }
        if (generation != EditorSession.aiGeneration) return
        AiRunService.stop(app)
        lastTypingKey = null
        lastTypingAt = 0L
        _uiState.update { state ->
            if (generation != EditorSession.aiGeneration) {
                state
            } else {
                state.copy(
                    pages = synced,
                    photoSession = completed,
                    aiRunning = false,
                    aiStatus = null,
                    aiChatOpen = false,
                    aiDonePrompt = true,
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = false,
                    aiMessages = state.aiMessages.map { message ->
                        if (message.id != assistantId) {
                            message
                        } else {
                            message.copy(
                                text = "Photo descriptions are in the editor and saved.",
                                isStreaming = false,
                                isError = false,
                                error = null,
                                canRetry = false,
                                progressLabel = "Done · $total of $total photo pages described",
                                completedChunks = total,
                                totalChunks = total,
                            )
                        }
                    },
                )
            }
        }
        scheduleDraftSave(immediate = true)
    }

    private fun pausePhoto(assistantId: Long, reason: String) {
        AiRunService.stop(app)
        val state = _uiState.value
        val session = state.photoSession
        val done = session?.completedCount ?: 0
        val total = session?.items?.size ?: 0
        val pending = total - done
        val updatedSession = session?.copy(status = SessionStatus.PAUSED, error = null)
        _uiState.update { current ->
            current.copy(
                aiRunning = false,
                aiStatus = null,
                photoSession = updatedSession,
                aiMessages = current.aiMessages.map { message ->
                    if (message.id != assistantId) {
                        message
                    } else {
                        message.copy(
                            isStreaming = false,
                            isError = false,
                            error = null,
                            canRetry = pending > 0,
                            progressLabel = "$done of $total photo pages described · $pending left · $reason",
                            completedChunks = done,
                            totalChunks = total,
                        )
                    }
                },
            )
        }
        syncPagesAfterAi()
    }

    private fun finishPhotoWithError(assistantId: Long, error: String) {
        AiRunService.stop(app)
        val state = _uiState.value
        val session = state.photoSession
        val done = session?.completedCount ?: 0
        val total = session?.items?.size ?: 0
        val pending = total - done
        val updatedSession = session?.copy(status = SessionStatus.FAILED, error = error)
        _uiState.update { current ->
            current.copy(
                aiRunning = false,
                aiStatus = null,
                photoSession = updatedSession,
                aiMessages = current.aiMessages.map { message ->
                    if (message.id != assistantId) {
                        message
                    } else {
                        message.copy(
                            isStreaming = false,
                            isError = true,
                            error = error,
                            canRetry = pending > 0,
                            progressLabel = if (pending > 0) "$done of $total photo pages described · $pending left" else null,
                            completedChunks = done,
                            totalChunks = total,
                        )
                    }
                },
            )
        }
        syncPagesAfterAi()
    }

    private fun pageLabel(indices: List<Int>): String =
        if (indices.size == 1) "page ${indices[0]}" else "pages ${indices.joinToString(", ")}"

    private fun previewTail(text: String): String =
        if (text.length <= MAX_STREAM_PREVIEW_CHARS) text else "…" + text.takeLast(MAX_STREAM_PREVIEW_CHARS)

    private fun formatCount(value: Int): String {
        val digits = value.toString()
        val out = StringBuilder()
        for ((position, char) in digits.withIndex()) {
            if (position > 0 && (digits.length - position) % 3 == 0) out.append(',')
            out.append(char)
        }
        return out.toString()
    }

    // ---------------------------------------------------------------------
    // AI settings (BYOK)
    // ---------------------------------------------------------------------

    fun saveAiSettings(
        newSettings: AiSettings,
        textApiKey: String?,
        removeTextKey: Boolean,
        visionApiKey: String?,
        removeVisionKey: Boolean,
    ) {
        val usingLocal = newSettings.usesLocalText
        val cleanEndpoint = newSettings.endpoint.trim()
        val cleanModel = newSettings.model.trim()
        val cleanVisionEndpoint = newSettings.visionEndpoint.trim()
        val cleanLocalModel = newSettings.localModel.trim()
        if (!usingLocal) {
            val url = runCatching { URL(cleanEndpoint) }.getOrNull()
            if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
                postMessage("Enter a valid https:// AI endpoint.")
                return
            }
            if (cleanModel.isEmpty()) {
                postMessage("Enter a model name.")
                return
            }
        } else {
            if (cleanLocalModel.isEmpty()) {
                postMessage("Download or pick a local model first.")
                return
            }
            if (!LocalModelHub.hasModel(cleanLocalModel)) {
                postMessage("The picked local model is not on this phone. Download it again.")
                return
            }
        }
        if (cleanVisionEndpoint.isNotEmpty()) {
            val url = runCatching { URL(cleanVisionEndpoint) }.getOrNull()
            if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
                postMessage("Enter a valid https:// URL for the photo provider.")
                return
            }
        }
        val newKey = textApiKey?.trim().orEmpty()
        val newVisionKey = visionApiKey?.trim().orEmpty()
        EditorSession.scope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    if (removeTextKey) {
                        secureKeyStore.clearApiKey()
                    } else if (newKey.isNotEmpty()) {
                        secureKeyStore.saveApiKey(newKey)
                    }
                    if (removeVisionKey) {
                        secureKeyStore.clearVisionKey()
                    } else if (newVisionKey.isNotEmpty()) {
                        secureKeyStore.saveVisionKey(newVisionKey)
                    }
                    val stored = newSettings.copy(
                        endpoint = if (usingLocal) cleanEndpoint else AiModelCatalog.chatUrlFor(cleanEndpoint),
                        model = cleanModel,
                        localModel = cleanLocalModel,
                        visionEndpoint = if (cleanVisionEndpoint.isEmpty()) "" else AiModelCatalog.chatUrlFor(cleanVisionEndpoint),
                        visionModel = newSettings.visionModel.trim(),
                        hasKey = secureKeyStore.hasApiKey(),
                        hasVisionKey = secureKeyStore.hasVisionKey(),
                    )
                    appPrefs.edit()
                        .putString(KEY_TEXT_BACKEND, stored.textBackend.name)
                        .putString(KEY_ENDPOINT, stored.endpoint)
                        .putString(KEY_MODEL, stored.model)
                        .putString(KEY_REASONING_LEVEL, stored.reasoningLevel.name)
                        .putString(KEY_LOCAL_MODEL, stored.localModel)
                        .putString(KEY_VISION_ENDPOINT, stored.visionEndpoint)
                        .putString(KEY_VISION_MODEL, stored.visionModel)
                        .apply()
                    stored
                }
            }
            result.onSuccess { settings ->
                val endpointChanged = !_uiState.value.aiSettings.endpoint.trim().equals(settings.endpoint, ignoreCase = true)
                _uiState.update {
                    it.copy(
                        aiSettings = settings,
                        aiTestStatus = null,
                        aiTesting = false,
                        aiModels = if (endpointChanged) emptyList() else it.aiModels,
                        aiModelsEndpoint = if (endpointChanged) "" else it.aiModelsEndpoint,
                        aiModelsError = if (endpointChanged) null else it.aiModelsError,
                        aiModelsLoading = if (endpointChanged) false else it.aiModelsLoading,
                    )
                }
                val hadNewKey = newKey.isNotEmpty() || newVisionKey.isNotEmpty()
                postMessage(
                    when {
                        removeTextKey && removeVisionKey -> "Saved API keys removed from this device."
                        removeTextKey -> "Text API key removed from this device."
                        removeVisionKey -> "Photo provider API key removed from this device."
                        hadNewKey -> "AI settings and keys saved safely."
                        else -> "AI settings saved."
                    },
                )
            }.onFailure {
                postMessage("Could not save AI settings: ${it.message ?: "unknown error"}")
            }
        }
    }

    /** Loads the provider's model list so the user can search and pick a model. */
    fun fetchAiModels(endpointText: String, apiKey: String?, useVisionKey: Boolean = false) {
        val endpoint = AiModelCatalog.chatUrlFor(endpointText)
        val url = runCatching { URL(endpoint) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isNullOrBlank()) {
            _uiState.update { it.copy(aiModelsError = "Enter a valid https:// endpoint URL first.") }
            return
        }
        EditorSession.modelsJob?.cancel()
        EditorSession.modelsJob = EditorSession.scope.launch {
            _uiState.update { it.copy(aiModelsLoading = true, aiModelsError = null) }
            try {
                val key = withContext(ioDispatcher) {
                    val typed = apiKey?.trim()?.takeIf { it.isNotEmpty() }
                    if (typed != null) {
                        typed
                    } else if (useVisionKey) {
                        val sameAsText = AiModelCatalog.chatUrlFor(endpointText).equals(
                            AiModelCatalog.chatUrlFor(_uiState.value.aiSettings.endpoint),
                            ignoreCase = true,
                        )
                        secureKeyStore.loadVisionKey() ?: if (sameAsText) secureKeyStore.loadApiKey() else null
                    } else {
                        secureKeyStore.loadApiKey()
                    }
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
    fun testAiConnection(
        endpointText: String,
        modelText: String,
        apiKey: String?,
        reasoningLevel: AiReasoningLevel = AiReasoningLevel.DEFAULT,
        useVisionKey: Boolean = false,
    ) {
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
        EditorSession.scope.launch {
            _uiState.update { it.copy(aiTesting = true, aiTestStatus = null) }
            try {
                val key = withContext(ioDispatcher) {
                    val typed = apiKey?.trim()?.takeIf { it.isNotEmpty() }
                    if (typed != null) {
                        typed
                    } else if (useVisionKey) {
                        val sameAsText = AiModelCatalog.chatUrlFor(endpoint).equals(
                            AiModelCatalog.chatUrlFor(_uiState.value.aiSettings.endpoint),
                            ignoreCase = true,
                        )
                        secureKeyStore.loadVisionKey() ?: if (sameAsText) secureKeyStore.loadApiKey() else null
                    } else {
                        secureKeyStore.loadApiKey()
                    }
                } ?: throw AiException("Enter an API key first.")
                val testSettings = AiSettings(endpoint = endpoint, model = model, reasoningLevel = reasoningLevel, hasKey = true)
                val reply = aiService.testConnection(
                    settings = testSettings,
                    apiKey = key,
                    modelInfo = modelInfoFor(testSettings, model),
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
    // Messages and helpers
    // ---------------------------------------------------------------------

    private fun nextMessageId(): Long {
        EditorSession.messageCounter += 1
        return EditorSession.messageCounter
    }

    private fun nextChatId(): Long {
        EditorSession.chatMessageCounter += 1
        return EditorSession.chatMessageCounter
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
        // Work runs in the process-wide EditorSession, so leaving the screen does
        // not cancel an import, an export, or an AI reply. Jobs are cancelled by
        // Stop, a new import, or Start over.
        super.onCleared()
    }

    companion object {
        private const val TAG = "PDFixerViewModel"
        private const val SETTINGS_PREFS = "pdfixer_settings"
        private const val KEY_ENDPOINT = "ai_endpoint"
        private const val KEY_MODEL = "ai_model"
        private const val KEY_VISION_MODEL = "ai_vision_model"
        private const val KEY_VISION_ENDPOINT = "ai_vision_endpoint"
        private const val KEY_TEXT_BACKEND = "ai_text_backend"
        private const val KEY_LOCAL_MODEL = "ai_local_model"
        private const val KEY_REASONING_LEVEL = "ai_reasoning_level"
        private const val KEY_THEME = "theme_mode"
        private const val MAX_HISTORY = 25
        private const val MAX_HISTORY_CHARS = 4_000_000L
        private const val TYPING_COALESCE_MS = 1500L
        private const val DRAFT_SAVE_INTERVAL_MS = 1200L
        private const val MAX_AI_SPLIT_DEPTH = 3
        private const val MAX_THINKING_CHARS = 8_000
        private const val MAX_STREAM_PREVIEW_CHARS = 6_000
    }
}
