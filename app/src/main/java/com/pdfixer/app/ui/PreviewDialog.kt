package com.pdfixer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pdfixer.app.domain.model.PagePreview
import com.pdfixer.app.domain.model.PendingPreview
import com.pdfixer.app.domain.model.PreviewKind
import com.pdfixer.app.domain.model.RuleSource
import com.pdfixer.app.engine.TextDiff
import com.pdfixer.app.engine.TextDiffResult

internal fun RuleSource.displayName(): String = when (this) {
    RuleSource.PERSONAL -> "Personal"
    RuleSource.PACK -> "Rule pack"
    RuleSource.OFFLINE -> "Offline recipe"
    RuleSource.AI -> "AI suggestion"
}

@Composable
internal fun SourceTag(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Mandatory before/after preview. "Apply changes" is the only path that edits
 * the document.
 *
 * This screen is drawn inside the main app window, not in a separate dialog
 * window. It pads itself with the real window safe insets, and the summary, the
 * diff cards, and the Cancel / Apply buttons all live in one scrolling list, so
 * the buttons stay reachable above the navigation bar on every screen size.
 */
@Composable
fun PreviewDialog(
    preview: PendingPreview,
    onDismiss: () -> Unit,
    onApply: (saveRules: Boolean) -> Unit,
) {
    var saveRules by remember(preview) { mutableStateOf(false) }
    val hasChanges = preview.pageChanges.isNotEmpty()
    val changeWord = if (preview.totalReplacements == 1) "change" else "changes"
    val pageWord = if (preview.pageChanges.size == 1) "page" else "pages"
    val canSaveRule = preview.kind == PreviewKind.RULES && preview.recipes.isNotEmpty()

    BackHandler { onDismiss() }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Before / After preview",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(8.dp))
                        SourceTag(preview.sourceLabel)
                    }
                    Text(
                        text = preview.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close preview")
                }
            }
            HorizontalDivider()

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = preview.explanation,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = if (hasChanges) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (hasChanges) Icons.Rounded.AutoFixHigh else Icons.Rounded.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = when {
                                        !hasChanges -> "No changes found. Nothing will be changed."
                                        preview.kind == PreviewKind.RULES ->
                                            "Nothing has changed yet. ${preview.totalReplacements} $changeWord on ${preview.pageChanges.size} $pageWord. Check the diff, then tap Apply changes."
                                        else ->
                                            "Nothing has changed yet. ${preview.pageChanges.size} $pageWord ${if (preview.pageChanges.size == 1) "has" else "have"} changes. Check the diff, then tap Apply changes."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }

                if (hasChanges) {
                    items(preview.pageChanges, key = { it.pageIndex }) { change ->
                        PageDiffCard(change)
                    }
                } else {
                    item(key = "no_changes") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "The text already looks clean for this fix.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                item(key = "actions") {
                    Surface(
                        tonalElevation = 2.dp,
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            if (canSaveRule) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { saveRules = !saveRules }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = saveRules, onCheckedChange = { saveRules = it })
                                    Spacer(Modifier.width(4.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Also save to my rules", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            text = "Reuse this fix later from the Saved rules drawer.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = onDismiss) { Text("Cancel") }
                                Spacer(Modifier.width(8.dp))
                                Button(onClick = { onApply(saveRules) }, enabled = hasChanges) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Apply changes")
                                }
                            }
                        }
                    }
                }

                item(key = "bottom_space") {
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun PageDiffCard(change: PagePreview) {
    val diff: TextDiffResult = remember(change.before, change.after) { TextDiff.compare(change.before, change.after) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = "Page ${change.pageIndex}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiffPane(
                    title = "Before",
                    lines = diff.before,
                    changedBackground = MaterialTheme.colorScheme.errorContainer,
                    changedText = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                DiffPane(
                    title = "After",
                    lines = diff.after,
                    changedBackground = MaterialTheme.colorScheme.primaryContainer,
                    changedText = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DiffPane(
    title: String,
    lines: List<com.pdfixer.app.engine.MarkedLine>,
    changedBackground: Color,
    changedText: Color,
    modifier: Modifier = Modifier,
) {
    val limit = 80
    val shown = remember(lines) { lines.take(limit) }
    val changedCount = remember(lines) { lines.count { it.changed } }
    val textStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
    }
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (changedCount == 0) "unchanged" else "$changedCount changed",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(6.dp)) {
                if (shown.isEmpty()) {
                    Text("(empty)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    shown.forEach { line ->
                        Text(
                            text = line.text.ifEmpty { " " },
                            style = textStyle,
                            color = if (line.changed) changedText else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    color = if (line.changed) changedBackground else Color.Transparent,
                                    shape = RoundedCornerShape(3.dp),
                                )
                                .padding(horizontal = 3.dp, vertical = 1.dp),
                        )
                    }
                }
                if (lines.size > limit) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "… preview shortened. All changes still apply.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
