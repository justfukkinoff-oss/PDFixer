package com.pdfixer.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pdfixer.app.domain.model.ExportFormat
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.PipelineStage
import com.pdfixer.app.domain.model.ProgressInfo
import com.pdfixer.app.engine.OverlayLayout

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(
    state: UiState,
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
) {
    var showAiSettings by remember { mutableStateOf(false) }
    var showRules by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var showStartOverConfirm by remember { mutableStateOf(false) }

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

    val page = state.currentPage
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
                            text = "${state.pages.size} $pageWord · draft saves automatically",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showRules = true }) {
                        BadgedBox(
                            badge = {
                                if (state.enabledRuleCount > 0) {
                                    Badge { Text(state.enabledRuleCount.toString()) }
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = "Saved rules")
                        }
                    }
                    IconButton(onClick = { showAiSettings = true }) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = "AI settings")
                    }
                    IconButton(onClick = { showStartOverConfirm = true }) {
                        Icon(Icons.Rounded.NoteAdd, contentDescription = "Start a new PDF")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ready to save?", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Exports a new file. Original untouched.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { showExport = true },
                        enabled = !state.hasBusyExport,
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export")
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding)) {
            val wideLayout = maxWidth >= 840.dp
            if (wideLayout) {
                Row(modifier = Modifier.fillMaxSize()) {
                    PagePane(
                        page = page,
                        modifier = Modifier.weight(0.42f).fillMaxHeight(),
                    )
                    VerticalDivider()
                    EditorTextPane(
                        state = state,
                        viewModel = viewModel,
                        onOpenAiSettings = { showAiSettings = true },
                        modifier = Modifier.weight(0.58f).fillMaxHeight(),
                    )
                }
            } else {
                // Collapse the compact page preview while the keyboard is visible so
                // there is always room to type. The text pane keeps its state because
                // the column slot structure does not change.
                val density = LocalDensity.current
                val imeVisible = WindowInsets.ime.getBottom(density) > 0
                val previewHeight by animateDpAsState(
                    targetValue = if (imeVisible) 0.dp else 196.dp,
                    label = "compactPagePreviewHeight",
                )
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxWidth().height(previewHeight).clipToBounds()) {
                        PagePane(
                            page = page,
                            modifier = Modifier.fillMaxWidth().height(196.dp),
                        )
                    }
                    HorizontalDivider()
                    EditorTextPane(
                        state = state,
                        viewModel = viewModel,
                        onOpenAiSettings = { showAiSettings = true },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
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

    if (showAiSettings) {
        AiSettingsDialog(
            settings = state.aiSettings,
            onDismiss = { showAiSettings = false },
            onSave = { endpoint, model, apiKey, removeKey ->
                viewModel.saveAiSettings(endpoint, model, apiKey, removeKey)
            },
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
        ExportDialog(
            onDismiss = { showExport = false },
            onPick = { format -> startExport(format) },
        )
    }

    state.exportProgress?.let { progress ->
        ExportProgressDialog(progress = progress, onCancel = viewModel::cancelExport)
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

@Composable
private fun PagePane(page: PdfPage?, modifier: Modifier = Modifier) {
    var fullScreen by remember { mutableStateOf(false) }
    val bitmap = rememberPageBitmap(page?.imagePath.orEmpty(), maxDimension = 1400)
    val autoLayout = remember(page) {
        page != null && (page.layoutFallback || OverlayLayout.needsFallback(page))
    }

    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceVariant) {
        if (page == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No page selected", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable { fullScreen = true },
                    contentAlignment = Alignment.Center,
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Page ${page.index} image. Tap to open full size.",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(4.dp),
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
                    }
                }
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(18.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    tonalElevation = 2.dp,
                ) {
                    Text(
                        text = "Page ${page.index} · image",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (autoLayout) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomStart).padding(18.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            text = "Text layer: automatic layout",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }

    if (fullScreen && page != null) {
        ZoomedPageDialog(page = page, onDismiss = { fullScreen = false })
    }
}

@Composable
private fun ZoomedPageDialog(page: PdfPage, onDismiss: () -> Unit) {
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
                        contentDescription = "Page ${page.index} full image",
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
                            contentDescription = "Close full page image",
                            tint = Color.White,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                Text(
                    text = "Page ${page.index} · tap the close button to return",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(14.dp),
                )
            }
        }
    }
}

@Composable
private fun ExportDialog(onDismiss: () -> Unit, onPick: (ExportFormat) -> Unit) {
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
                ExportChoice(
                    icon = Icons.Rounded.PictureAsPdf,
                    title = "New searchable PDF",
                    description = "Flattened page images plus invisible text you can search, select, and copy.",
                    primary = true,
                    onClick = { onPick(ExportFormat.PDF) },
                )
                ExportChoice(
                    icon = Icons.Rounded.TextSnippet,
                    title = "Plain text (.txt)",
                    description = "Cleaned text only. A form-feed character separates pages.",
                    primary = false,
                    onClick = { onPick(ExportFormat.TXT) },
                )
                ExportChoice(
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
private fun ExportChoice(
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
private fun ExportProgressDialog(progress: ProgressInfo, onCancel: () -> Unit) {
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
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(5.dp)),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Stage: ${PipelineStage.EXPORT.title}. Page ${progress.current} of ${progress.total}.",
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
