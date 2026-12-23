package com.pdfixer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.engine.PhotoDescriptions

/**
 * Page picker for AI photo descriptions. Pages with little or no OCR text are
 * pre-selected because they are the most likely photo, scan, or diagram pages.
 * The prompt is editable and the chosen page images go only to the vision model.
 */
@Composable
fun PhotoPickerDialog(
    state: UiState,
    viewModel: MainViewModel,
    onOpenSettings: () -> Unit,
) {
    val pages = state.pages
    if (pages.isEmpty()) return
    val likelyPhotoPages = remember(pages) {
        pages.filter { PhotoDescriptions.looksLikePhotoPage(it) }.map { it.index }.toSet()
    }
    var selected by remember(pages) { mutableStateOf(likelyPhotoPages) }
    var instruction by remember { mutableStateOf(PhotoDescriptions.DEFAULT_PROMPT) }
    val visionModel = state.aiSettings.effectiveVisionModel
    val count = selected.size

    AppDialog(
        onDismissRequest = viewModel::closePhotoPicker,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Describe photo pages")
            }
        },
        dismissButton = {
            TextButton(onClick = viewModel::closePhotoPicker) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = { viewModel.startPhotoDescriptions(selected.toList(), instruction) },
                enabled = state.aiSettings.hasVisionAccess && count > 0 && instruction.isNotBlank(),
            ) {
                Text(if (count == 0) "Describe pages" else "Describe $count ${if (count == 1) "page" else "pages"}")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Pick the pages with photos, charts, or diagrams. Each page image goes to your vision model, and the description is added to that page as searchable text.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!state.aiSettings.hasVisionAccess) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Set a photo provider, API key, and vision model in AI settings to describe photos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenSettings) { Text("AI settings") }
                    }
                }
            }
            Text(
                text = "Vision model: ${visionModel.ifBlank { "not set" }} · provider: ${state.aiSettings.visionProviderName}" +
                    if (state.aiSettings.visionModel.isBlank() && !state.aiSettings.usesLocalText) " (same as text model)" else "",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            if (likelyPhotoPages.isEmpty()) {
                Text(
                    text = "No page has very little text. Pick any page with a photo or diagram below.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (likelyPhotoPages.size == pages.size) {
                Text(
                    text = "Every page has little text, so all pages are selected.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "${likelyPhotoPages.size} ${if (likelyPhotoPages.size == 1) "page" else "pages"} with little text are pre-selected. Tap a page to change the selection.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 270.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(pages, key = { it.index }) { page ->
                        PhotoPageRow(
                            page = page,
                            checked = page.index in selected,
                            likelyPhoto = page.index in likelyPhotoPages,
                            onToggle = {
                                selected = if (page.index in selected) selected - page.index else selected + page.index
                            },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = instruction,
                onValueChange = { instruction = it },
                label = { Text("Description prompt (editable)") },
                enabled = !state.aiRunning,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "Only the page images you pick are sent to ${state.aiSettings.visionProviderName}. Finished pages are saved one by one and never sent again on retry.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PhotoPageRow(
    page: PdfPage,
    checked: Boolean,
    likelyPhoto: Boolean,
    onToggle: () -> Unit,
) {
    val thumbnail = rememberPageBitmap(page.imagePath, maxDimension = 160)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(width = 40.dp, height = 54.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = "Page ${page.index} thumbnail",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Page ${page.index}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val chars = page.lines.sumOf { line -> line.text.count { !it.isWhitespace() } }
            val preview = page.lines.firstOrNull { it.text.isNotBlank() }?.text?.trim().orEmpty()
            Text(
                text = if (likelyPhoto) "Little or no text · likely photo or diagram" else "Has text · $chars characters",
                style = MaterialTheme.typography.labelSmall,
                color = if (likelyPhoto) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (preview.isNotEmpty() && !likelyPhoto) {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
