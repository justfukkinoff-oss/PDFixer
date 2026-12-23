package com.pdfixer.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.Spellcheck
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pdfixer.app.domain.model.ExportFormat
import com.pdfixer.app.domain.model.PipelineStage
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.domain.model.TextTool
import com.pdfixer.app.domain.model.ThemeMode
import com.pdfixer.app.engine.FindReplaceEngine
import com.pdfixer.app.engine.PhotoDescriptions
import com.pdfixer.app.engine.Spellchecker
import com.pdfixer.app.engine.SuspectSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The main screen. It opens straight into a full-screen text editor.
 * With no document it shows an Upload PDF button in the center. While a PDF is
 * imported, a live status bar shows splitting and OCR progress. When the text is
 * ready it loads into the editor.
 *
 * The bottom toolbar holds the manual (non-AI) tools: undo, redo, find and
 * replace, spellcheck, remove extra spaces, and more text tools. "Fix with AI"
 * opens the chat, and "Preview & Export" opens the PDF box preview.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentEditorScreen(
    state: UiState,
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
) {
    var showAiSettings by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    var showStartOver by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var themeMenuOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val spellSuspects by produceState(
        initialValue = emptyList<SuspectSpan>(),
        key1 = state.editorText,
        key2 = state.spellcheckEnabled,
        key3 = state.aiRunning,
    ) {
        if (!state.spellcheckEnabled || state.aiRunning) {
            value = emptyList()
            return@produceState
        }
        delay(300)
        val text = state.editorText
        value = withContext(Dispatchers.Default) {
            runCatching { Spellchecker.default().suspects(text) }.getOrDefault(emptyList())
        }
    }
    val photoCandidates = remember(state.pages) {
        state.pages.filter { PhotoDescriptions.looksLikePhotoPage(it) }
    }
    var photoBannerDismissed by remember(state.documentName) { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var askedNotification by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.aiRunning) {
        if (state.aiRunning && !askedNotification && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                askedNotification = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importPdf(uri)
    }
    val pdfExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.exportDocument(uri, ExportFormat.PDF)
    }
    val txtExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) viewModel.exportDocument(uri, ExportFormat.TXT)
    }
    val mdExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) viewModel.exportDocument(uri, ExportFormat.MD)
    }

    fun startUpload() {
        pdfPicker.launch(arrayOf("application/pdf"))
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

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primary) {
                                Icon(
                                    imageVector = Icons.Rounded.PictureAsPdf,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(6.dp).size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (state.hasDocument) state.documentName.ifBlank { "Document" } else "PDFixer",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when {
                                        state.importing -> "Reading your PDF…"
                                        state.hasDocument -> {
                                            val pageWord = if (state.pages.size == 1) "page" else "pages"
                                            "${state.pages.size} $pageWord · ${formatNumber(state.editorText.length)} characters · saved"
                                        }
                                        else -> "Editor ready · upload a PDF to begin"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { themeMenuOpen = true }) {
                                Icon(Icons.Rounded.Palette, contentDescription = "Theme")
                            }
                            DropdownMenu(expanded = themeMenuOpen, onDismissRequest = { themeMenuOpen = false }) {
                                for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM)) {
                                    DropdownMenuItem(
                                        text = { Text(themeLabel(mode)) },
                                        leadingIcon = {
                                            if (state.themeMode == mode) {
                                                Icon(Icons.Rounded.Check, contentDescription = "Selected")
                                            } else {
                                                Spacer(Modifier.size(24.dp))
                                            }
                                        },
                                        onClick = {
                                            themeMenuOpen = false
                                            viewModel.setThemeMode(mode)
                                        },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = { showAiSettings = true }) {
                            Icon(Icons.Rounded.Settings, contentDescription = "AI settings")
                        }
                        Box {
                            IconButton(onClick = { moreMenuOpen = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Upload new PDF") },
                                    leadingIcon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                                    enabled = !state.importing && !state.aiRunning,
                                    onClick = {
                                        moreMenuOpen = false
                                        if (state.hasDocument) showStartOver = true else startUpload()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Find & replace") },
                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                    enabled = state.hasDocument && !state.aiRunning,
                                    onClick = {
                                        moreMenuOpen = false
                                        viewModel.openFind()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Text tools") },
                                    leadingIcon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                                    enabled = state.hasDocument && !state.aiRunning,
                                    onClick = {
                                        moreMenuOpen = false
                                        showTools = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Describe photos with AI") },
                                    leadingIcon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null) },
                                    enabled = state.hasDocument && !state.aiRunning && !state.importing,
                                    onClick = {
                                        moreMenuOpen = false
                                        viewModel.openPhotoPicker()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("AI settings") },
                                    leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                    onClick = {
                                        moreMenuOpen = false
                                        showAiSettings = true
                                    },
                                )
                                if (state.hasDocument) {
                                    DropdownMenuItem(
                                        text = { Text("Close document") },
                                        leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                                        enabled = !state.aiRunning && !state.importing,
                                        onClick = {
                                            moreMenuOpen = false
                                            showStartOver = true
                                        },
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            },
            bottomBar = {
                if (state.hasDocument && !state.importing) {
                    EditorBottomBar(
                        state = state,
                        viewModel = viewModel,
                        onFind = viewModel::openFind,
                        onTools = { showTools = true },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                if (state.importing) {
                    ImportStatusBar(state.processing)
                }
                if (state.spellcheckEnabled && state.hasDocument) {
                    SpellcheckBar(count = spellSuspects.size, onDisable = viewModel::toggleSpellcheck)
                }
                if (state.hasDocument && !state.importing && !state.aiRunning &&
                    photoCandidates.isNotEmpty() && !photoBannerDismissed &&
                    state.aiSettings.hasVisionAccess
                ) {
                    PhotoHintBanner(
                        count = photoCandidates.size,
                        visionModel = state.aiSettings.effectiveVisionModel,
                        onDescribe = viewModel::openPhotoPicker,
                        onDismiss = { photoBannerDismissed = true },
                    )
                }
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        state.importing -> ImportCenterPanel(
                            progress = state.processing,
                            onCancel = viewModel::cancelProcessing,
                        )
                        !state.hasDocument -> UploadEmptyState(
                            dpi = state.dpi,
                            onDpiChange = viewModel::onDpiChange,
                            onUpload = ::startUpload,
                        )
                        else -> EditorPane(state = state, viewModel = viewModel, suspects = spellSuspects)
                    }
                }
            }
        }

        if (state.aiChatOpen) {
            AiChatOverlay(
                state = state,
                viewModel = viewModel,
                onOpenSettings = { showAiSettings = true },
            )
        }

        if (state.boxPreviewOpen) {
            BoxPreviewScreen(
                state = state,
                viewModel = viewModel,
                onExport = { showExport = true },
            )
        }

        if (showExport) {
            ExportOptionsDialog(
                onDismiss = { showExport = false },
                onPick = ::startExport,
            )
        }

        if (state.findOpen && !state.aiChatOpen && !state.boxPreviewOpen) {
            FindReplaceDialog(
                state = state,
                viewModel = viewModel,
                onDismiss = viewModel::closeFind,
            )
        }

        if (showTools) {
            EditorToolsDialog(
                onDismiss = { showTools = false },
                onPick = { tool ->
                    showTools = false
                    viewModel.runTextTool(tool)
                },
            )
        }

        if (state.photoPickerOpen) {
            PhotoPickerDialog(
                state = state,
                viewModel = viewModel,
                onOpenSettings = { showAiSettings = true },
            )
        }

        if (state.aiDonePrompt && !state.photoPickerOpen) {
            AiDoneDialog(
                onReturnToEditor = viewModel::chooseReturnToEditor,
                onExport = viewModel::chooseExportAfterAi,
            )
        }

        if (showAiSettings) {
            AiSettingsDialog(
                settings = state.aiSettings,
                onDismiss = { showAiSettings = false },
                onSave = { settings, textKey, removeTextKey, visionKey, removeVisionKey ->
                    viewModel.saveAiSettings(settings, textKey, removeTextKey, visionKey, removeVisionKey)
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

        if (showStartOver) {
            AppDialog(
                onDismissRequest = { showStartOver = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.NoteAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Upload a new PDF?")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showStartOver = false }) { Text("Keep current") }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showStartOver = false
                            startUpload()
                        },
                    ) {
                        Text("Choose PDF")
                    }
                },
            ) {
                Text("Your current draft and edits will be discarded as soon as you pick a new PDF. Files you already exported are not changed.")
            }
        }

        state.exportProgress?.let { progress ->
            ExportProgressDialog(progress = progress, onCancel = viewModel::cancelExport)
        }
    }
}

private fun themeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.DARK -> "Dark"
    ThemeMode.LIGHT -> "Light"
    ThemeMode.SYSTEM -> "Follow system"
}

private fun formatNumber(value: Int): String {
    val digits = value.toString()
    val out = StringBuilder()
    for ((position, char) in digits.withIndex()) {
        if (position > 0 && (digits.length - position) % 3 == 0) out.append(',')
        out.append(char)
    }
    return out.toString()
}

// -------------------------------------------------------------------------
// Import status and upload screen
// -------------------------------------------------------------------------

@Composable
private fun ImportStatusBar(progress: ProgressInfo?) {
    val stage = progress?.stage ?: PipelineStage.FLATTEN
    val isOcr = stage == PipelineStage.OCR
    val step = if (isOcr) 2 else 1
    val stageLabel = if (isOcr) "Reading text" else "Splitting PDF"
    val fraction = progress?.fraction
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Step $step of 2 · $stageLabel",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = fraction?.let { "${(it * 100).roundToInt()}%" } ?: "…",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(6.dp))
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = progress?.detail ?: "Preparing…",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ImportCenterPanel(progress: ProgressInfo?, onCancel: () -> Unit) {
    val stage = progress?.stage ?: PipelineStage.FLATTEN
    val isOcr = stage == PipelineStage.OCR
    val fraction = progress?.fraction
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(64.dp),
                        strokeWidth = 5.dp,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Icon(
                        imageVector = if (isOcr) Icons.Rounded.TextSnippet else Icons.Rounded.PictureAsPdf,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = progress?.title ?: "Working…",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = progress?.detail ?: "Please wait…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(5.dp)),
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(5.dp)),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (progress != null && progress.total > 0) {
                            "Page ${progress.current} of ${progress.total}"
                        } else {
                            "Opening your file…"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = if (isOcr) "Stage 2 of 2" else "Stage 1 of 2",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StagePill(
                        number = 1,
                        label = "Split pages",
                        state = if (isOcr) StagePillState.DONE else StagePillState.ACTIVE,
                        modifier = Modifier.weight(1f),
                    )
                    StagePill(
                        number = 2,
                        label = "Read text",
                        state = if (isOcr) StagePillState.ACTIVE else StagePillState.WAITING,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Every page is rendered, then its text is read on this device. PDFixer exports keep their text layer, so they are read again without OCR.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Cancel import")
        }
    }
}

private enum class StagePillState { WAITING, ACTIVE, DONE }

@Composable
private fun StagePill(
    number: Int,
    label: String,
    state: StagePillState,
    modifier: Modifier = Modifier,
) {
    val container = when (state) {
        StagePillState.ACTIVE -> MaterialTheme.colorScheme.primary
        StagePillState.DONE -> MaterialTheme.colorScheme.primaryContainer
        StagePillState.WAITING -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when (state) {
        StagePillState.ACTIVE -> MaterialTheme.colorScheme.onPrimary
        StagePillState.DONE -> MaterialTheme.colorScheme.onPrimaryContainer
        StagePillState.WAITING -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(modifier = modifier, shape = RoundedCornerShape(12.dp), color = container) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state == StagePillState.DONE) {
                Icon(Icons.Rounded.Check, contentDescription = "Done", tint = content, modifier = Modifier.size(16.dp))
            } else {
                Text(
                    text = number.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = content,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (state == StagePillState.ACTIVE) FontWeight.Bold else FontWeight.Normal,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun UploadEmptyState(
    dpi: Int,
    onDpiChange: (Int) -> Unit,
    onUpload: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(
                imageVector = Icons.Rounded.PictureAsPdf,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(18.dp).size(46.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = "Upload a PDF to start",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "PDFixer splits the file into pages, reads the text on this device, and loads it into the editor for you.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onUpload,
            modifier = Modifier.fillMaxWidth().widthIn(max = 380.dp).heightIn(min = 60.dp),
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
        ) {
            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Text("Upload PDF", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(22.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "OCR quality",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val options = listOf(200 to "Fast", 250 to "Balanced", 300 to "Sharp")
                    for ((value, label) in options) {
                        FilterChip(
                            selected = dpi == value,
                            onClick = { onDpiChange(value) },
                            label = { Text("$label · $value DPI") },
                        )
                    }
                }
                Text(
                    text = "Sharp reads small print best and uses more memory on large PDFs. You can change this before you upload.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.widthIn(max = 420.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Splitting and OCR run on this device. Nothing is uploaded unless you use Fix with AI, and then only to the provider you set.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// -------------------------------------------------------------------------
// Editor and bottom toolbar
// -------------------------------------------------------------------------

@Composable
private fun SpellcheckBar(count: Int, onDisable: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Spellcheck,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when (count) {
                    0 -> "Spellcheck is on · no suspect words"
                    1 -> "Spellcheck is on · 1 suspect word underlined"
                    else -> "Spellcheck is on · $count suspect words underlined"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Turn off",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(onClick = onDisable).padding(4.dp),
            )
        }
    }
}

@Composable
private fun EditorPane(state: UiState, viewModel: MainViewModel, suspects: List<SuspectSpan>) {
    val matchRanges by produceState(
        initialValue = emptyList<IntRange>(),
        key1 = state.editorText,
        key2 = state.findOptions,
        key3 = state.findOpen,
    ) {
        if (!state.findOpen || state.findOptions.find.isEmpty() || state.findError != null) {
            value = emptyList()
            return@produceState
        }
        val text = state.editorText
        val options = state.findOptions
        value = withContext(Dispatchers.Default) {
            runCatching {
                val regex = FindReplaceEngine.compile(options)
                regex.findAll(text).take(MAX_FIND_HIGHLIGHTS).map { it.range }.toList()
            }.getOrDefault(emptyList())
        }
    }
    val spellColor = MaterialTheme.colorScheme.error
    val matchColor = MaterialTheme.colorScheme.primaryContainer
    val transformation: VisualTransformation = remember(
        state.spellcheckEnabled,
        suspects,
        matchRanges,
        spellColor,
        matchColor,
    ) {
        if (suspects.isEmpty() && matchRanges.isEmpty()) {
            VisualTransformation.None
        } else {
            HighlightTransformation(
                suspectColor = spellColor,
                suspects = suspects,
                matchBackground = matchColor,
                matchRanges = matchRanges,
            )
        }
    }
    Surface(
        modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        BasicTextField(
            value = state.editorText,
            onValueChange = viewModel::onEditorTextChange,
            readOnly = state.aiRunning,
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
            textStyle = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                lineHeight = 23.sp,
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = transformation,
        )
    }
}

private const val MAX_FIND_HIGHLIGHTS = 2000

private class HighlightTransformation(
    private val suspectColor: Color,
    private val suspects: List<SuspectSpan>,
    private val matchBackground: Color,
    private val matchRanges: List<IntRange>,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text)
        val length = text.length
        for (range in matchRanges) {
            if (range.first >= 0 && range.last < length && range.first <= range.last) {
                builder.addStyle(SpanStyle(background = matchBackground), range.first, range.last + 1)
            }
        }
        for (span in suspects) {
            if (span.start >= 0 && span.end <= length && span.start < span.end) {
                builder.addStyle(
                    SpanStyle(
                        color = suspectColor,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Medium,
                    ),
                    span.start,
                    span.end,
                )
            }
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }
}

@Composable
private fun EditorBottomBar(
    state: UiState,
    viewModel: MainViewModel,
    onFind: () -> Unit,
    onTools: () -> Unit,
) {
    Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            state.aiStatus?.let { status ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = viewModel::stopAi) { Text("Stop") }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarItem(
                    icon = Icons.Rounded.Undo,
                    label = "Undo",
                    enabled = state.canUndo && !state.aiRunning,
                    onClick = viewModel::undo,
                )
                ToolbarItem(
                    icon = Icons.Rounded.Redo,
                    label = "Redo",
                    enabled = state.canRedo && !state.aiRunning,
                    onClick = viewModel::redo,
                )
                ToolbarItem(
                    icon = Icons.Rounded.Search,
                    label = "Find",
                    enabled = !state.aiRunning,
                    active = state.findOpen,
                    onClick = onFind,
                )
                ToolbarItem(
                    icon = Icons.Rounded.Spellcheck,
                    label = "Spell",
                    enabled = !state.aiRunning,
                    active = state.spellcheckEnabled,
                    onClick = viewModel::toggleSpellcheck,
                )
                ToolbarItem(
                    icon = Icons.Rounded.SpaceBar,
                    label = "Spaces",
                    enabled = !state.aiRunning,
                    onClick = viewModel::removeExtraSpaces,
                )
                ToolbarItem(
                    icon = Icons.Rounded.Build,
                    label = "Tools",
                    enabled = !state.aiRunning,
                    onClick = onTools,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = viewModel::openAiChat,
                    enabled = state.hasDocument,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.aiRunning) "AI running" else "Fix with AI")
                }
                FilledTonalButton(
                    onClick = viewModel::openBoxPreview,
                    enabled = !state.aiRunning && !state.hasBusyExport,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Preview & Export")
                }
            }
        }
    }
}

@Composable
private fun ToolbarItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 4.dp)
            .widthIn(min = 46.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
        )
    }
}

// -------------------------------------------------------------------------
// Find & replace and text tools
// -------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindReplaceDialog(state: UiState, viewModel: MainViewModel, onDismiss: () -> Unit) {
    val options = state.findOptions
    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Find & replace")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
        confirmButton = {
            Button(
                onClick = { viewModel.replaceAllInEditor() },
                enabled = options.find.isNotEmpty() && state.findError == null && state.findMatchCount > 0,
            ) {
                Text("Replace all")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = options.find,
                onValueChange = { value -> viewModel.updateFindOptions { it.copy(find = value) } },
                label = { Text("Find") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = options.replaceWith,
                onValueChange = { value -> viewModel.updateFindOptions { it.copy(replaceWith = value) } },
                label = { Text("Replace with") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                FilterChip(
                    selected = options.matchCase,
                    onClick = { viewModel.updateFindOptions { it.copy(matchCase = !it.matchCase) } },
                    label = { Text("Match case") },
                )
                FilterChip(
                    selected = options.wholeWord,
                    onClick = { viewModel.updateFindOptions { it.copy(wholeWord = !it.wholeWord) } },
                    label = { Text("Whole word") },
                )
                FilterChip(
                    selected = options.regex,
                    onClick = { viewModel.updateFindOptions { it.copy(regex = !it.regex) } },
                    label = { Text("Regex") },
                )
            }
            state.findError?.let { error ->
                Text(
                    text = "Pattern error: $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (state.findError == null) {
                val message = when {
                    options.find.isEmpty() -> "Type text to find. Matches are highlighted in the editor."
                    state.findMatchCount == 0 -> "No matches."
                    state.findMatchCount == 1 -> "1 match highlighted in the editor."
                    else -> "${state.findMatchCount} matches highlighted in the editor."
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.findMatchCount == 0 && options.find.isNotEmpty()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            OutlinedButton(
                onClick = { viewModel.replaceFirstInEditor() },
                enabled = state.findMatchCount > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Replace first match")
            }
        }
    }
}

@Composable
private fun EditorToolsDialog(onDismiss: () -> Unit, onPick: (TextTool) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Build, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Text tools")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Built-in tools run on this device. Each change can be undone and does not need AI.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ToolRow(
                icon = Icons.Rounded.SpaceBar,
                title = "Remove extra spaces",
                description = "Collapse repeated spaces, trim lines, and limit blank lines.",
                onClick = { onPick(TextTool.EXTRA_SPACES) },
            )
            ToolRow(
                icon = Icons.Rounded.Link,
                title = "Join line-break hyphens",
                description = "Join words split at a line end, such as \"docu-\" and \"ment\".",
                onClick = { onPick(TextTool.JOIN_HYPHENS) },
            )
            ToolRow(
                icon = Icons.Rounded.CleaningServices,
                title = "Fix ligatures & encoding",
                description = "Repair ﬁ/ﬂ ligatures, broken accents, and odd spaces.",
                onClick = { onPick(TextTool.FIX_LIGATURES) },
            )
            ToolRow(
                icon = Icons.Rounded.DeleteSweep,
                title = "Remove empty lines",
                description = "Delete blank lines and keep every text line and page marker.",
                onClick = { onPick(TextTool.REMOVE_BLANK_LINES) },
            )
        }
    }
}

@Composable
private fun ToolRow(icon: ImageVector, title: String, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(8.dp).size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// -------------------------------------------------------------------------
// Photo hint and AI completion prompt
// -------------------------------------------------------------------------

@Composable
private fun PhotoHintBanner(
    count: Int,
    visionModel: String,
    onDescribe: () -> Unit,
    onDismiss: () -> Unit,
) {
    val label = if (count == 1) "1 page looks like a photo or diagram" else "$count pages look like photos or diagrams"
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.PhotoCamera,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = "Add searchable descriptions with the vision model ($visionModel).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                )
            }
            Spacer(Modifier.width(6.dp))
            FilledTonalButton(
                onClick = onDescribe,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Describe")
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Hide photo tip",
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
private fun AiDoneDialog(onReturnToEditor: () -> Unit, onExport: () -> Unit) {
    AppDialog(
        onDismissRequest = onReturnToEditor,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("AI steps finished")
            }
        },
        dismissButton = {
            TextButton(onClick = onReturnToEditor) { Text("Return to editor") }
        },
        confirmButton = {
            Button(onClick = onExport) {
                Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export PDF")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("All AI steps are done. The corrected text is in the editor and saved.")
            Text(
                text = "Return to the editor to review or edit the text. Choose Export PDF to check the text boxes and create the new PDF.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// -------------------------------------------------------------------------
// Export dialogs
// -------------------------------------------------------------------------

@Composable
internal fun ExportOptionsDialog(onDismiss: () -> Unit, onPick: (ExportFormat) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.FileDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Export options")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "PDFixer creates a new file. Your original PDF and current draft are not changed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ExportChoice(
                icon = Icons.Rounded.PictureAsPdf,
                title = "Searchable PDF with corrected text",
                description = "Small compressed page images plus corrected text placed word by word. Search, copy, highlight, and redact in other PDF tools. Upload it to PDFixer again and OCR is skipped.",
                primary = true,
                onClick = { onPick(ExportFormat.PDF) },
            )
            ExportChoice(
                icon = Icons.Rounded.TextSnippet,
                title = "Plain text (.txt)",
                description = "Corrected text only. A form-feed character separates pages.",
                primary = false,
                onClick = { onPick(ExportFormat.TXT) },
            )
            ExportChoice(
                icon = Icons.Rounded.Description,
                title = "Markdown (.md)",
                description = "Corrected text with a heading for each page. Good for notes and Markdown apps.",
                primary = false,
                onClick = { onPick(ExportFormat.MD) },
            )
        }
    }
}

@Composable
private fun ExportChoice(
    icon: ImageVector,
    title: String,
    description: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val container = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val content = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = container,
        border = if (primary) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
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
private fun ExportProgressDialog(progress: ProgressInfo, onCancel: () -> Unit) {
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
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(5.dp)),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Page ${progress.current} of ${progress.total} · ${progress.fraction?.let { "${(it * 100).roundToInt()}%" } ?: "working"}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
