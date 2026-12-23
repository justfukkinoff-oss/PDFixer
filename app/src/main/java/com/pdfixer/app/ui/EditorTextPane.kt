package com.pdfixer.app.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.Spellcheck
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pdfixer.app.domain.model.CleanupAction
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.domain.model.SelectionInfo
import com.pdfixer.app.engine.FindReplaceEngine
import com.pdfixer.app.engine.NaturalLanguageRuleMapper
import com.pdfixer.app.engine.OverlayLayout
import com.pdfixer.app.engine.Spellchecker
import com.pdfixer.app.engine.SuspectSpan

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorTextPane(
    state: UiState,
    viewModel: MainViewModel,
    onOpenAiSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val page = state.currentPage
    if (page == null) {
        Column(
            modifier = modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("This document has no pages.", style = MaterialTheme.typography.bodyLarge)
        }
        return
    }

    val spellchecker = remember { Spellchecker.default() }
    val suspectWords = remember(page.lines, state.spellcheckEnabled) {
        if (state.spellcheckEnabled) {
            page.lines.flatMap { spellchecker.suspectWords(it.text) }.distinct()
        } else {
            emptyList()
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(page.index) {
        listState.scrollToItem(0)
    }

    val selection = state.selection
    val showSelectionActions = selection != null && selection.text.isNotBlank() && selection.pageIndex == page.index

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = 14.dp,
                bottom = if (showSelectionActions) 216.dp else 14.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        item(key = "page_navigator") {
            PageNavigator(state = state, viewModel = viewModel, page = page)
        }
        item(key = "one_tap_actions") {
            OneTapActions(state = state, viewModel = viewModel)
        }
        if (state.spellcheckEnabled) {
            item(key = "spellcheck_summary") {
                SpellcheckSummary(suspectWords = suspectWords)
            }
        }
        item(key = "find_replace") {
            FindReplaceCard(state = state, viewModel = viewModel, page = page)
        }
        item(key = "natural_language") {
            NaturalLanguageCard(state = state, viewModel = viewModel, onOpenAiSettings = onOpenAiSettings)
        }
        item(key = "lines_header") {
            LinesHeader(page = page, onAddLine = viewModel::addLineToCurrentPage)
        }
        if (page.lines.isEmpty()) {
            item(key = "empty_lines") {
                EmptyLinesCard(
                    aiOn = state.aiSettings.hasKey,
                    aiBusy = state.aiBusyLabel != null,
                    onAddLine = viewModel::addLineToCurrentPage,
                    onAiClean = {
                        if (state.aiSettings.hasKey) viewModel.askAiToCleanPage() else onOpenAiSettings()
                    },
                )
            }
        }
        itemsIndexed(page.lines, key = { _, line -> line.id }) { index, line ->
            LineEditor(
                index = index,
                line = line,
                highlightSuspects = state.spellcheckEnabled,
                clearSelectionTick = state.selectionClearTick,
                spellchecker = spellchecker,
                onChange = { newText -> viewModel.updateLineText(page.index, line.id, newText) },
                onSelection = { value ->
                    viewModel.onLineSelection(page.index, line.id, value.text, value.selection.start, value.selection.end)
                },
            )
        }
            item(key = "bottom_space") {
                Spacer(Modifier.height(4.dp))
            }
        }

        // Sticky selection menu: stays visible even when the selected line is far down the list.
        if (selection != null && showSelectionActions) {
            SelectionActions(
                selection = selection,
                viewModel = viewModel,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
            )
        }
    }
}

@Composable
private fun PageNavigator(state: UiState, viewModel: MainViewModel, page: PdfPage) {
    val autoLayout = remember(page) { page.layoutFallback || OverlayLayout.needsFallback(page) }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = viewModel::previousPage, enabled = state.currentPageIndex > 0) {
                    Icon(Icons.Rounded.KeyboardArrowLeft, contentDescription = "Previous page")
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Page ${page.index} of ${state.pages.size}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = if (autoLayout) {
                            "Text layer: automatic layout fallback"
                        } else {
                            "Line boxes kept for the searchable overlay"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                    )
                }
                IconButton(onClick = viewModel::nextPage, enabled = state.currentPageIndex < state.pages.lastIndex) {
                    Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = "Next page")
                }
            }
            if (state.draftRecovered) {
                Text(
                    text = "Draft restored. Every edit saves automatically.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

private fun cleanupIcon(action: CleanupAction): ImageVector = when (action) {
    CleanupAction.FIX_EXTRA_SPACES -> Icons.Rounded.SpaceBar
    CleanupAction.FIX_LINE_BREAK_HYPHENS -> Icons.Rounded.Link
    CleanupAction.FIX_ENCODING_LIGATURES -> Icons.Rounded.TextFields
        CleanupAction.AUTO_CLEAN -> Icons.Rounded.AutoFixHigh
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OneTapActions(state: UiState, viewModel: MainViewModel) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "One-tap fixes",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = viewModel::undo, enabled = state.canUndo) {
                Icon(Icons.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Undo")
            }
            TextButton(onClick = viewModel::redo, enabled = state.canRedo) {
                Icon(Icons.Rounded.Redo, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Redo")
            }
        }
        Text(
            text = "These apply to every page. Undo is always available.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (action in CleanupAction.entries) {
                FilledTonalButton(
                    onClick = { viewModel.applyCleanup(action) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(cleanupIcon(action), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(action.title)
                }
            }
            FilterChip(
                selected = state.spellcheckEnabled,
                onClick = viewModel::toggleSpellcheck,
                label = { Text("Spellcheck highlights") },
                leadingIcon = {
                    Icon(Icons.Rounded.Spellcheck, contentDescription = null, modifier = Modifier.size(18.dp))
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpellcheckSummary(suspectWords: List<String>) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = if (suspectWords.isEmpty()) {
                    "Spellcheck: no suspect words on this page."
                } else {
                    "Spellcheck: ${suspectWords.size} suspect ${if (suspectWords.size == 1) "word" else "words"} on this page"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (suspectWords.isEmpty()) {
                    "Names and special terms may still be flagged on other pages. Nothing is changed automatically."
                } else {
                    "Highlighted words are suspects only. Review them and edit by hand; nothing is corrected automatically."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            if (suspectWords.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (word in suspectWords.take(24)) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Text(
                                text = word,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (suspectWords.size > 24) {
                        Text(
                            text = "+${suspectWords.size - 24} more",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(4.dp),
                        )
                    }
                }
            }
        }
    }
}

private enum class SelectionDialogMode { REPLACE_PAGE, REPLACE_DOCUMENT, SAVE_RULE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectionActions(
    selection: SelectionInfo,
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    var mode by remember { mutableStateOf<SelectionDialogMode?>(null) }
    var replacement by remember { mutableStateOf("") }
    var ruleTitle by remember { mutableStateOf("") }
    val snippet = if (selection.text.length > 90) selection.text.take(87) + "..." else selection.text

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = 8.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.TextFields,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Selected text · choose an action",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = viewModel::clearSelection, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear selection",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Text(
                text = "“$snippet”",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = {
                        replacement = ""
                        mode = SelectionDialogMode.REPLACE_PAGE
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) { Text("Replace on page") }
                FilledTonalButton(
                    onClick = {
                        replacement = ""
                        mode = SelectionDialogMode.REPLACE_DOCUMENT
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) { Text("Replace in document") }
                OutlinedButton(
                    onClick = {
                        replacement = ""
                        ruleTitle = ""
                        mode = SelectionDialogMode.SAVE_RULE
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) { Text("Save as personal fix rule") }
            }
        }
    }

    val currentMode = mode
    if (currentMode != null) {
        val dialogTitle = when (currentMode) {
            SelectionDialogMode.REPLACE_PAGE -> "Replace on this page"
            SelectionDialogMode.REPLACE_DOCUMENT -> "Replace in the whole document"
            SelectionDialogMode.SAVE_RULE -> "Save as personal fix rule"
        }
        val confirmLabel = when (currentMode) {
            SelectionDialogMode.REPLACE_PAGE -> "Replace on page"
            SelectionDialogMode.REPLACE_DOCUMENT -> "Replace in document"
            SelectionDialogMode.SAVE_RULE -> "Save rule"
        }
        AlertDialog(
            onDismissRequest = { mode = null },
            title = { Text(dialogTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Selected text", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp)) {
                        Text(
                            text = "“${selection.text}”",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                        )
                    }
                    OutlinedTextField(
                        value = replacement,
                        onValueChange = { replacement = it },
                        label = { Text("Replace with (leave empty to delete)") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (currentMode == SelectionDialogMode.SAVE_RULE) {
                        OutlinedTextField(
                            value = ruleTitle,
                            onValueChange = { ruleTitle = it },
                            label = { Text("Rule name (optional)") },
                            placeholder = { Text("Name this fix") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Saving does not change the page yet. The rule is added to Saved rules so you can reuse it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val chosen = currentMode
                        mode = null
                        when (chosen) {
                            SelectionDialogMode.REPLACE_PAGE -> viewModel.replaceSelectedText(replacement, true)
                            SelectionDialogMode.REPLACE_DOCUMENT -> viewModel.replaceSelectedText(replacement, false)
                            SelectionDialogMode.SAVE_RULE -> viewModel.saveSelectionAsRule(ruleTitle, replacement)
                        }
                    },
                ) { Text(confirmLabel) }
            },
            dismissButton = {
                TextButton(onClick = { mode = null }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindReplaceCard(state: UiState, viewModel: MainViewModel, page: PdfPage) {
    val options = state.findOptions
    var regexExpanded by rememberSaveable { mutableStateOf(false) }
    val error = remember(options) { FindReplaceEngine.findError(options) }
    val pageMatches = remember(page.text(), options, error) {
        if (error != null) 0 else FindReplaceEngine.count(page.text(), options)
    }
    val documentMatches = remember(state.pages, options, error) {
        if (error != null) 0 else FindReplaceEngine.countInPages(state.pages, options, null)
    }
    val countText = when {
        options.find.isEmpty() -> "Type something to find."
        error != null -> "The pattern is not valid yet."
        else -> "$pageMatches on this page · $documentMatches in the whole document"
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Find & Replace", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = options.find,
                onValueChange = { value -> viewModel.updateFindOptions { it.copy(find = value) } },
                label = { Text("Find") },
                placeholder = { Text("Text to find") },
                singleLine = true,
                isError = regexExpanded && error != null,
                supportingText = if (regexExpanded && error != null) {
                    { Text("Pattern error: ${error ?: "invalid pattern"}") }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = options.replaceWith,
                onValueChange = { value -> viewModel.updateFindOptions { it.copy(replaceWith = value) } },
                label = { Text("Replace with") },
                placeholder = { Text("Leave empty to delete") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = options.matchCase,
                    onClick = { viewModel.updateFindOptions { it.copy(matchCase = !it.matchCase) } },
                    label = { Text("Match case") },
                    leadingIcon = {
                        if (options.matchCase) Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                )
                FilterChip(
                    selected = options.wholeWord,
                    onClick = { viewModel.updateFindOptions { it.copy(wholeWord = !it.wholeWord) } },
                    label = { Text("Whole word") },
                    leadingIcon = {
                        if (options.wholeWord) Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                )
                FilterChip(
                    selected = regexExpanded,
                    onClick = {
                        if (regexExpanded) {
                            regexExpanded = false
                            viewModel.updateFindOptions { it.copy(regex = false) }
                        } else {
                            regexExpanded = true
                        }
                    },
                    label = { Text(if (regexExpanded) "Hide regex" else "Regex") },
                    leadingIcon = {
                        Icon(
                            imageVector = if (regexExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }
            if (regexExpanded) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = options.regex,
                            onCheckedChange = { checked -> viewModel.updateFindOptions { it.copy(regex = checked) } },
                        )
                        Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                            Text("Use regular expression", style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "Optional advanced matching. Use \\d for digits, \\s for spaces, and \$1, \$2 in Replace with for groups.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = countText,
                style = MaterialTheme.typography.labelMedium,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            val canReplace = options.find.isNotEmpty() && error == null
            OutlinedButton(
                onClick = { viewModel.replaceWithFindOptions(pageOnly = true) },
                enabled = canReplace,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Replace all on this page")
            }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = { viewModel.replaceWithFindOptions(pageOnly = false) },
                enabled = canReplace,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Replace in whole document")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NaturalLanguageCard(
    state: UiState,
    viewModel: MainViewModel,
    onOpenAiSettings: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Tell PDFixer what to fix", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Type a simple English instruction. Common requests work offline first. You always see a before/after preview before anything changes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.nlInstruction,
                onValueChange = viewModel::updateNlInstruction,
                label = { Text("What should I fix?") },
                placeholder = { Text("Example: remove page numbers") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.nlInstruction.isBlank() && state.nlError == null) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (phrase in NaturalLanguageRuleMapper.examplePhrases.take(4)) {
                        SuggestionChip(
                            onClick = { viewModel.updateNlInstruction(phrase) },
                            label = { Text(phrase) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = viewModel::submitNaturalLanguage,
                    enabled = state.aiBusyLabel == null,
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Preview fix")
                }
                OutlinedButton(
                    onClick = { if (state.aiSettings.hasKey) viewModel.askAiForRule() else onOpenAiSettings() },
                    enabled = state.aiBusyLabel == null,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ask AI")
                }
                TextButton(
                    onClick = { if (state.aiSettings.hasKey) viewModel.askAiToCleanPage() else onOpenAiSettings() },
                    enabled = state.aiBusyLabel == null,
                ) {
                    Text(if (state.aiSettings.hasKey) "AI clean this page" else "AI clean page · set up")
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (state.aiSettings.hasKey) {
                    "AI is on (${state.aiSettings.model}). Only the AI buttons send text or this page image to your provider. Offline fixes never send anything."
                } else {
                    "AI is optional and off. Offline fixes work without a key."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val busyLabel = state.aiBusyLabel
            if (busyLabel != null) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(busyLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            val error = state.nlError
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        if (!state.aiSettings.hasKey) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "To ask AI for unusual instructions, open AI settings and add your own key.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
            if (state.nlSuggestions.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Try one of these:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (phrase in state.nlSuggestions) {
                        SuggestionChip(
                            onClick = { viewModel.updateNlInstruction(phrase) },
                            label = { Text(phrase) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinesHeader(page: PdfPage, onAddLine: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Extracted text", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = "${page.lines.size} ${if (page.lines.size == 1) "line" else "lines"} · tap a line to edit. Select words for more actions.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onAddLine) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Add line")
        }
    }
}

@Composable
private fun EmptyLinesCard(
    aiOn: Boolean,
    aiBusy: Boolean,
    onAddLine: () -> Unit,
    onAiClean: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                text = "No text was found on this page",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "The page image still exports normally. You can add a text line by hand, or let AI read the page image and transcribe it for you.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onAddLine) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add a text line")
                }
                OutlinedButton(onClick = onAiClean, enabled = !aiBusy) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (aiOn) "AI read this page" else "AI read page · set up")
                }
            }
        }
    }
}

@Composable
private fun LineEditor(
    index: Int,
    line: OcrLine,
    highlightSuspects: Boolean,
    clearSelectionTick: Long,
    spellchecker: Spellchecker,
    onChange: (String) -> Unit,
    onSelection: (TextFieldValue) -> Unit,
) {
    var value by remember(line.id) {
        mutableStateOf(TextFieldValue(line.text, TextRange(line.text.length)))
    }
    LaunchedEffect(line.text) {
        if (value.text != line.text) {
            value = TextFieldValue(line.text, TextRange(line.text.length))
        }
    }
    LaunchedEffect(clearSelectionTick) {
        if (!value.selection.collapsed) {
            value = value.copy(selection = TextRange(value.selection.end))
        }
    }
    val spans = remember(value.text, highlightSuspects) {
        if (highlightSuspects) spellchecker.suspects(value.text) else emptyList()
    }
    val transformation = remember(spans) { SuspectHighlightTransformation(spans) }

    OutlinedTextField(
        value = value,
        onValueChange = { next ->
            value = next
            onSelection(next)
            if (next.text != line.text) onChange(next.text)
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Line $index") },
        visualTransformation = transformation,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
        shape = RoundedCornerShape(12.dp),
        maxLines = 8,
    )
}

/** Paints suspect words with a yellow underline. Text offsets are unchanged. */
private class SuspectHighlightTransformation(
    private val spans: List<SuspectSpan>,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (spans.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val annotated = buildAnnotatedString {
            append(text)
            for (span in spans) {
                if (span.start >= 0 && span.end <= text.length && span.start < span.end) {
                    addStyle(
                        style = SpanStyle(
                            background = Color(0xFFFFE082),
                            color = Color(0xFF3B2B00),
                            textDecoration = TextDecoration.Underline,
                        ),
                        start = span.start,
                        end = span.end,
                    )
                }
            }
        }
        return TransformedText(annotated, OffsetMapping.Identity)
    }
}
