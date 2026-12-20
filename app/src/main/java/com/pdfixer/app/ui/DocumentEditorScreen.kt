package com.pdfixer.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pdfixer.app.domain.model.ExportFormat
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.engine.PhotoDescriptions

/**
 * Clean, full-screen document editor.
 *
 * All pages are edited in one text box. Page breaks are visible marker lines
 * such as `=== PAGE 2 ===`. The bottom bar has the two main actions: Fix with
 * AI (with the user's own instruction) and Export.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentEditorScreen(
    state: UiState,
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
) {
    var showAiSettings by remember { mutableStateOf(false) }
    var showRules by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var showAiFix by remember { mutableStateOf(false) }
    var showStartOverConfirm by remember { mutableStateOf(false) }
    var showPageImage by remember { mutableStateOf(false) }
    var showPhotoDescribe by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

    val pdfExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.exportDocument(uri, ExportFormat.PDF)
    }
    val txtExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) viewModel.exportDocument(uri, ExportFormat.TXT)
    }
    val mdExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) viewModel.exportDocument(uri, ExportFormat.MD)
    }
    val importPackLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importRulePack(uri)
    }
    val exportPackLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) viewModel.exportRulePack(uri)
    }

    fun startExport(format: ExportFormat) {
        showExport = false
        val name = viewModel.suggestedExportName(format)
        when (format) {
            ExportFormat.PDF -> pdfExportLauncher.launch(name)
            ExportFormat.TXT -> txtExportLauncher.launch(name)
            ExportFormat.MD -> mdExportLauncher.launch(name)
        }
    }

    LaunchedEffect(state.pendingPreview) {
        if (state.pendingPreview != null) {
            showAiFix = false
            showPhotoDescribe = false
        }
    }

    fun openPhotoDescribe() {
        viewModel.clearPhotoDescribeError()
        showAiFix = false
        showPhotoDescribe = true
    }

    val pageWord = if (state.pages.size == 1) "page" else "pages"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.documentName.ifBlank { "Document" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${state.pages.size} $pageWord · saved automatically",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::undo, enabled = state.canUndo) {
                        Icon(Icons.Rounded.Undo, contentDescription = "Undo")
                    }
                    IconButton(onClick = viewModel::redo, enabled = state.canRedo) {
                        Icon(Icons.Rounded.Redo, contentDescription = "Redo")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Saved rules") },
                                leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    showRules = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("View page image") },
                                leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    showPageImage = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Describe photo pages (AI)") },
                                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    openPhotoDescribe()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("AI settings") },
                                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    showAiSettings = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Start a new PDF") },
                                leadingIcon = { Icon(Icons.Rounded.NoteAdd, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    showStartOverConfirm = true
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.aiBusyLabel?.let { label ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(
                            onClick = { showAiFix = true },
                            enabled = state.aiBusyLabel == null && state.pages.isNotEmpty(),
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Fix with AI")
                        }
                        Button(
                            onClick = { showExport = true },
                            enabled = !state.hasBusyExport && state.pages.isNotEmpty(),
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export")
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.pages.size > 1) {
                Text(
                    text = "All pages are in one text box. Lines like === PAGE 2 === mark page breaks.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
                )
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                BasicTextField(
                    value = state.editorText,
                    onValueChange = viewModel::onEditorTextChange,
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }

    state.pendingPreview?.let { preview ->
        PreviewDialog(
            preview = preview,
            onDismiss = viewModel::dismissPreview,
            onApply = viewModel::applyPendingPreview,
        )
    }

    if (showAiFix) {
        AiFixDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAiFix = false },
            onOpenSettings = {
                showAiFix = false
                showAiSettings = true
            },
            onOpenPhotoDescribe = { openPhotoDescribe() },
        )
    }

    if (showPhotoDescribe) {
        DescribePhotosDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showPhotoDescribe = false },
            onOpenSettings = {
                showPhotoDescribe = false
                showAiSettings = true
            },
        )
    }

    if (showAiSettings) {
        AiSettingsDialog(
            settings = state.aiSettings,
            onDismiss = { showAiSettings = false },
            onSave = { endpoint, model, apiKey, removeKey ->
                viewModel.saveAiSettings(endpoint, model, apiKey, removeKey)
            },
            testing = state.aiTesting,
            testStatus = state.aiTestStatus,
            onTest = viewModel::testAiConnection,
            onClearTest = viewModel::clearAiTestStatus,
            models = state.aiModels,
            fetchingModels = state.aiFetchingModels,
            modelsStatus = state.aiModelsStatus,
            onFetchModels = viewModel::fetchAiModels,
            onClearModels = viewModel::clearAiModels,
        )
    }

    if (showRules) {
        RulesSheet(
            rules = state.rules,
            onDismiss = { showRules = false },
            onToggle = viewModel::toggleRule,
            onMove = viewModel::moveRule,
            onApplyRule = { id ->
                showRules = false
                viewModel.applySavedRule(id)
            },
            onApplyEnabled = {
                showRules = false
                viewModel.previewEnabledRules()
            },
            onDelete = viewModel::deleteRule,
            onImportPack = {
                showRules = false
                importPackLauncher.launch(arrayOf("text/*", "application/octet-stream"))
            },
            onExportPack = {
                showRules = false
                exportPackLauncher.launch("pdfixer-rules.sed")
            },
        )
    }

    if (showExport) {
        DocumentExportDialog(
            onDismiss = { showExport = false },
            onPick = { format -> startExport(format) },
        )
    }

    state.exportProgress?.let { progress ->
        DocumentExportProgressDialog(progress = progress, onCancel = viewModel::cancelExport)
    }

    if (showPageImage) {
        PageImageDialog(
            pages = state.pages,
            startPage = state.currentPage,
            onDismiss = { showPageImage = false },
        )
    }

    if (showStartOverConfirm) {
        AlertDialog(
            onDismissRequest = { showStartOverConfirm = false },
            icon = { Icon(Icons.Rounded.NoteAdd, contentDescription = null) },
            title = { Text("Start a new PDF?") },
            text = {
                Text("Your current draft and edits will be discarded. The original PDF and any files you already exported are not touched.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStartOverConfirm = false
                        viewModel.confirmStartOver()
                    },
                ) {
                    Text("Discard draft", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartOverConfirm = false }) { Text("Keep editing") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiFixDialog(
    state: UiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPhotoDescribe: () -> Unit,
) {
    val busy = state.aiBusyLabel != null
    var armedPreset by remember { mutableStateOf<String?>(null) }
    val suggestions = listOf(
        "Fix OCR spelling and reading mistakes, keeping the original wording",
        "Join line numbers with their text on one line",
        "Join words split across line breaks and remove stray hyphens",
        "Restore paragraph breaks: one blank line between paragraphs, none inside a paragraph",
        "Remove headers and footers that repeat on every page",
        "Remove page numbers and lines like 'Page 3 of 12'",
        "Fix spacing, punctuation, and capitalization",
        "Fix dates, times, and numbers that OCR read wrong",
        "Fix ligatures and broken characters like \uFB01, \uFB02, and mojibake like \u00E2\u20AC\u2122",
        "Remove watermark and stamp text such as DRAFT, COPY, or CONFIDENTIAL",
        "Clean up table text: one line per row, cells separated by ' | '",
        "Tidy bullet lists: one item per line, keep the item text",
        "Collapse repeated blank lines and trim trailing spaces",
        "Turn ALL-CAPS headings into sentence case",
    )

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Fix with AI")
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Write what the AI should fix in your own words. You will see a before/after preview before anything changes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextFieldCompat(
                    value = state.aiFixInstruction,
                    onValueChange = viewModel::updateAiFixInstruction,
                    enabled = !busy,
                    placeholder = "Example: Join line numbers with their text. Fix OCR mistakes like CLEVElANdI222.",
                )
                Text(
                    text = "Tap a preset once to fill the box, tap it again to run it:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (suggestion in suggestions) {
                        SuggestionChip(
                            onClick = {
                                if (busy) return@SuggestionChip
                                if (armedPreset == suggestion && state.aiFixInstruction == suggestion) {
                                    armedPreset = null
                                    viewModel.startAiFix()
                                } else {
                                    armedPreset = suggestion
                                    viewModel.updateAiFixInstruction(suggestion)
                                }
                            },
                            enabled = !busy,
                            label = { Text(suggestion) },
                        )
                    }
                }
                OutlinedButton(
                    onClick = onOpenPhotoDescribe,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Describe photo pages with AI")
                }
                Text(
                    text = "For pages with a photo or diagram and little or no text. Sends the chosen page images to your provider and adds the description as invisible searchable text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            text = if (state.aiSettings.hasKey) {
                                "Provider: ${state.aiSettings.providerName} · ${state.aiSettings.model}"
                            } else {
                                "No AI key saved yet"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Only the text you fix is sent to this provider. It does not go to PDFixer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        TextButton(onClick = onOpenSettings) {
                            Text(if (state.aiSettings.hasKey) "Change provider, model, or key" else "Add an API key")
                        }
                    }
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = state.aiBusyLabel ?: "Working…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                state.aiFixError?.let { error ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (state.aiSettings.hasKey) {
                Button(
                    onClick = viewModel::startAiFix,
                    enabled = !busy && state.aiFixInstruction.isNotBlank() && state.pages.isNotEmpty(),
                ) {
                    Text(if (busy) "Fixing…" else "Fix with AI")
                }
            } else {
                Button(onClick = onOpenSettings) { Text("Open AI settings") }
            }
        },
        dismissButton = {
            if (busy) {
                TextButton(onClick = viewModel::cancelAiFix) { Text("Cancel") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
private fun DescribePhotosDialog(
    state: UiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val busy = state.aiBusyLabel != null
    val photoLike = remember(state.pages) {
        state.pages.filter { PhotoDescriptions.looksLikePhotoPage(it) }.map { it.index }.toSet()
    }
    val snippets = remember(state.pages) {
        state.pages.associate { page ->
            page.index to page.text().replace(Regex("\\s+"), " ").trim()
        }
    }
    var selected by remember(state.pages) { mutableStateOf(photoLike) }
    var instruction by remember { mutableStateOf(PhotoDescriptions.DEFAULT_PROMPT) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Describe photo pages")
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Send page images to your AI provider and ask for a detailed description. The description is added as invisible searchable text over the page image. The image itself does not change.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("What should the AI describe?") },
                    minLines = 3,
                    maxLines = 6,
                )
                Text(
                    text = if (photoLike.isEmpty()) {
                        "No mostly-empty pages found. Pick the pages to describe:"
                    } else {
                        "Pages with little or no text are selected. Pick any page:"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                for (page in state.pages) {
                    val checked = page.index in selected
                    val snippet = snippets[page.index].orEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) {
                                selected = if (checked) selected - page.index else selected + page.index
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { nowChecked ->
                                selected = if (nowChecked) selected + page.index else selected - page.index
                            },
                            enabled = !busy,
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Page ${page.index}" + if (page.index in photoLike) " · photo / diagram" else "",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (snippet.isEmpty()) {
                                    "No OCR text"
                                } else {
                                    snippet.take(90) + if (snippet.length > 90) "…" else ""
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            text = if (state.aiSettings.hasKey) {
                                "Provider: ${state.aiSettings.providerName} · ${state.aiSettings.model}"
                            } else {
                                "No AI key saved yet"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Requires a model that can read images. Text-only models return an error. Only the selected page images go to this provider.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        TextButton(onClick = onOpenSettings) {
                            Text(if (state.aiSettings.hasKey) "Change provider, model, or key" else "Add an API key")
                        }
                    }
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = state.aiBusyLabel ?: "Working…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                state.photoDescribeError?.let { error ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (state.aiSettings.hasKey) {
                Button(
                    onClick = { viewModel.startPhotoDescribe(selected.toList(), instruction) },
                    enabled = !busy && selected.isNotEmpty() && instruction.isNotBlank() && state.pages.isNotEmpty(),
                ) {
                    Text(if (busy) "Describing…" else "Describe selected")
                }
            } else {
                Button(onClick = onOpenSettings) { Text("Open AI settings") }
            }
        },
        dismissButton = {
            if (busy) {
                TextButton(onClick = viewModel::cancelAiFix) { Text("Cancel") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
private fun OutlinedTextFieldCompat(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    placeholder: String,
) {
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("What should the AI fix?") },
        placeholder = { Text(placeholder) },
        minLines = 3,
        maxLines = 6,
    )
}

@Composable
private fun PageImageDialog(pages: List<PdfPage>, startPage: PdfPage?, onDismiss: () -> Unit) {
    if (pages.isEmpty()) return
    var index by remember { mutableStateOf((startPage?.let { p -> pages.indexOfFirst { it.index == p.index } } ?: 0).coerceIn(0, pages.lastIndex)) }
    val page = pages[index]
    val bitmap = rememberPageBitmap(page.imagePath, maxDimension = 2600)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
            Box(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "Page ${page.index} image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(8.dp),
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center).size(36.dp),
                        color = Color.White,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                ) {
                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.6f)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close page image",
                            tint = Color.White,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { if (index > 0) index -= 1 }, enabled = index > 0) {
                        Icon(Icons.Rounded.KeyboardArrowLeft, contentDescription = "Previous page", tint = Color.White)
                    }
                    Text(
                        text = "Page ${page.index} of ${pages.size}",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { if (index < pages.lastIndex) index += 1 }, enabled = index < pages.lastIndex) {
                        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = "Next page", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun DocumentExportDialog(onDismiss: () -> Unit, onPick: (ExportFormat) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export a new file") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "PDFixer creates a new file in the folder you choose. Your original PDF and current draft are not changed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DocumentExportChoice(
                    icon = Icons.Rounded.PictureAsPdf,
                    title = "New searchable PDF",
                    description = "Flattened page images plus invisible text you can search, select, and copy.",
                    primary = true,
                    onClick = { onPick(ExportFormat.PDF) },
                )
                DocumentExportChoice(
                    icon = Icons.Rounded.TextSnippet,
                    title = "Plain text (.txt)",
                    description = "Cleaned text only. A form-feed character separates pages.",
                    primary = false,
                    onClick = { onPick(ExportFormat.TXT) },
                )
                DocumentExportChoice(
                    icon = Icons.Rounded.Description,
                    title = "Markdown (.md)",
                    description = "Cleaned text with a heading for each page. Good for notes and Markdown apps.",
                    primary = false,
                    onClick = { onPick(ExportFormat.MD) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun DocumentExportChoice(
    icon: ImageVector,
    title: String,
    description: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val container = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
    val content = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = container,
        tonalElevation = if (primary) 0.dp else 1.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = content)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = content)
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = content.copy(alpha = 0.86f),
                )
            }
        }
    }
}

@Composable
private fun DocumentExportProgressDialog(progress: ProgressInfo, onCancel: () -> Unit) {
    Dialog(
        onDismissRequest = { },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().padding(8.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = progress.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = progress.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction ?: 0f },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Stage: ${com.pdfixer.app.domain.model.PipelineStage.EXPORT.title}. Page ${progress.current} of ${progress.total}.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel export")
                }
            }
        }
    }
}
