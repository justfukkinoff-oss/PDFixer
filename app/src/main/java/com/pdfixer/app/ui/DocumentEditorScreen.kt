package com.pdfixer.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pdfixer.app.domain.model.ExportFormat
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.engine.ai.AiCleanupPresets
import com.pdfixer.app.engine.ai.AiModelCatalog

/**
 * Clean, full-screen document editor.
 *
 * All pages are edited in one text box. Page breaks are visible marker lines
 * such as `=== PAGE 2 ===`. The bottom bar has the two main actions: AI Cleanup
 * (preset image+text cleanup, preset text fixes, or a custom instruction) and
 * Export.
 *
 * Every dialog is drawn inside the main window above the system bars, so no
 * button can hide behind the navigation bar.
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
    var showAiCleanup by remember { mutableStateOf(false) }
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
            showAiCleanup = false
            showPhotoDescribe = false
        }
    }

    fun openPhotoDescribe() {
        viewModel.clearPhotoDescribeError()
        showAiCleanup = false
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
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(
                            onClick = { showAiCleanup = true },
                            enabled = state.aiBusyLabel == null && state.pages.isNotEmpty(),
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("AI Cleanup")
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

    if (showAiCleanup && state.pendingPreview == null) {
        AiCleanupDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAiCleanup = false },
            onOpenSettings = {
                showAiCleanup = false
                showAiSettings = true
            },
            onOpenPhotoDescribe = { openPhotoDescribe() },
        )
    }

    if (showPhotoDescribe && state.pendingPreview == null) {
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
            models = state.aiModels,
            modelsLoading = state.aiModelsLoading,
            modelsError = state.aiModelsError,
            modelsEndpoint = state.aiModelsEndpoint,
            onLoadModels = viewModel::fetchAiModels,
            testing = state.aiTesting,
            testStatus = state.aiTestStatus,
            onTest = viewModel::testAiConnection,
            onClearTest = viewModel::clearAiTestStatus,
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
        AppDialog(
            onDismissRequest = { showStartOverConfirm = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.NoteAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Start a new PDF?")
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartOverConfirm = false }) { Text("Keep editing") }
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
        ) {
            Text("Your current draft and edits will be discarded. The original PDF and any files you already exported are not touched.")
        }
    }
}

@Composable
private fun AiCleanupDialog(
    state: UiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPhotoDescribe: () -> Unit,
) {
    val busy = state.aiBusyLabel != null
    val hasKey = state.aiSettings.hasKey
    val canRun = hasKey && !busy
    val modelInfo = remember(state.aiModels, state.aiSettings.model) {
        state.aiModels.firstOrNull { it.id.equals(state.aiSettings.model, ignoreCase = true) }
    }
    val imageSupport = remember(modelInfo, state.aiSettings.model) {
        AiModelCatalog.supportsImages(state.aiSettings.model, modelInfo)
    }
    val imageBlocked = imageSupport == false

    AppDialog(
        onDismissRequest = onDismiss,
        canDismiss = !busy,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("AI Cleanup")
            }
        },
        dismissButton = {
            if (!busy) {
                TextButton(onClick = onOpenSettings) {
                    Text(if (hasKey) "AI settings" else "Add AI key")
                }
            }
        },
        confirmButton = {
            if (busy) {
                TextButton(onClick = viewModel::cancelAiFix) { Text("Cancel") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Pick a fix. Each card says what goes to your AI provider. You always see a before/after preview before anything changes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(
                        text = if (hasKey) {
                            "Provider: ${state.aiSettings.providerName} · ${state.aiSettings.model}"
                        } else {
                            "No AI key saved yet"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = if (hasKey) {
                            "Only what a card lists is sent to this provider. Nothing is sent to PDFixer."
                        } else {
                            "Add your key in AI settings to use these fixes. Manual editing and export work without AI."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            CleanupSectionLabel("Clean OCR text with page images")
            Text(
                text = "Each page's image and its OCR text are sent to the provider together. The model reads the page image to correct misread words, names, and numbers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hasKey && imageBlocked) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = "${state.aiSettings.model} is a text-only model. Pick a vision model in AI settings to use page-image cleanup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                    )
                }
            }
            for (preset in AiCleanupPresets.imagePresets) {
                AiPresetCard(
                    title = preset.title,
                    description = preset.description,
                    tag = "Sends page image + text",
                    icon = Icons.Rounded.Image,
                    enabled = canRun && !imageBlocked,
                    disabledNote = if (hasKey && imageBlocked) "Needs a vision model" else null,
                    onClick = { viewModel.startAiCleanupWithImages(preset) },
                )
            }

            CleanupSectionLabel("Fix all page text")
            Text(
                text = "Only the document text is sent. The whole document goes in one request when it fits the selected model.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (preset in AiCleanupPresets.textPresets) {
                AiPresetCard(
                    title = preset.title,
                    description = preset.description,
                    tag = "Sends text only",
                    icon = Icons.Rounded.TextSnippet,
                    enabled = canRun,
                    onClick = { viewModel.startAiFix(preset.instruction) },
                )
            }

            CleanupSectionLabel("Photo & diagram pages")
            AiPresetCard(
                title = "Describe photo pages",
                description = "Pick pages with photos, diagrams, or little text. Only the chosen page images are sent, and the description is added as invisible searchable text.",
                tag = "Sends page images",
                icon = Icons.Rounded.AutoFixHigh,
                enabled = canRun,
                onClick = onOpenPhotoDescribe,
            )

            if (busy) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = state.aiBusyLabel ?: "Working…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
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

            CleanupSectionLabel("Custom instruction (text only)")
            OutlinedTextField(
                value = state.aiFixInstruction,
                onValueChange = viewModel::updateAiFixInstruction,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("What should the AI fix?") },
                placeholder = { Text("Example: Join line numbers with their text. Keep all paragraph breaks.") },
                minLines = 3,
                maxLines = 6,
            )
            Button(
                onClick = viewModel::startAiFix,
                enabled = canRun && state.aiFixInstruction.isNotBlank() && state.pages.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (busy) "Fixing…" else "Run custom text fix")
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun CleanupSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun AiPresetCard(
    title: String,
    description: String,
    tag: String,
    icon: ImageVector,
    enabled: Boolean,
    disabledNote: String? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(8.dp).size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceTag(tag)
                    if (disabledNote != null) {
                        Text(
                            text = disabledNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DescribePhotosDialog(
    state: UiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val busy = state.aiBusyLabel != null
    val hasKey = state.aiSettings.hasKey
    val photoLike = remember(state.pages) {
        state.pages.filter { com.pdfixer.app.engine.PhotoDescriptions.looksLikePhotoPage(it) }.map { it.index }.toSet()
    }
    val snippets = remember(state.pages) {
        state.pages.associate { page ->
            page.index to page.text().replace(Regex("\\s+"), " ").trim()
        }
    }
    var selected by remember(state.pages) { mutableStateOf(photoLike) }
    var instruction by remember { mutableStateOf(com.pdfixer.app.engine.PhotoDescriptions.DEFAULT_PROMPT) }

    AppDialog(
        onDismissRequest = onDismiss,
        canDismiss = !busy,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Describe photo pages")
            }
        },
        dismissButton = {
            if (busy) {
                TextButton(onClick = viewModel::cancelAiFix) { Text("Cancel") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        confirmButton = {
            if (hasKey) {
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
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Send page images to your AI provider and ask for a detailed description. The description is added as invisible searchable text over the page image. The image itself does not change.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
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
                Text(
                    text = if (hasKey) {
                        "Provider: ${state.aiSettings.providerName} · ${state.aiSettings.model}. Requires a model that can read images. Only the selected page images go to this provider."
                    } else {
                        "No AI key saved yet. Add an AI key in AI settings first."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                )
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
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun PageImageDialog(pages: List<PdfPage>, startPage: PdfPage?, onDismiss: () -> Unit) {
    if (pages.isEmpty()) return
    BackHandler { onDismiss() }
    var index by remember {
        mutableStateOf(
            (startPage?.let { p -> pages.indexOfFirst { it.index == p.index } } ?: 0)
                .coerceIn(0, pages.lastIndex),
        )
    }
    val page = pages[index]
    val bitmap = rememberPageBitmap(page.imagePath, maxDimension = 2600)

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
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

@Composable
private fun DocumentExportDialog(onDismiss: () -> Unit, onPick: (ExportFormat) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export a new file") },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    ) {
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
    }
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
    AppDialog(
        onDismissRequest = { },
        canDismiss = false,
        title = {
            Text(
                text = progress.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        },
        confirmButton = {
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text("Cancel export")
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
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
        }
    }
}
