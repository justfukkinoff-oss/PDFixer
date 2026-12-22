package com.pdfixer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.pdfixer.app.domain.model.NormalizedBox
import com.pdfixer.app.domain.model.OcrLine
import com.pdfixer.app.domain.model.PdfPage
import com.pdfixer.app.engine.BoxDragMode

/**
 * PDF preview with shaded bounding boxes.
 *
 * Every text line in the corrected document has a shaded box on top of the
 * page image. The user can tap a box, drag it to move it, or drag the corner
 * dot to resize it. These positions become the invisible text layer in the
 * exported PDF, which keeps search hits, highlights, and redaction exact.
 */
@Composable
fun BoxPreviewScreen(
    state: UiState,
    viewModel: MainViewModel,
    onExport: () -> Unit,
) {
    val pages = state.pages
    if (pages.isEmpty()) return
    BackHandler { viewModel.closeBoxPreview() }

    var pagePosition by remember { mutableStateOf(0) }
    val safePosition = pagePosition.coerceIn(0, pages.lastIndex)
    val page = pages[safePosition]
    var selectedLineId by remember(page.index) { mutableStateOf<String?>(null) }
    var zoom by remember(page.index) { mutableStateOf(1f) }
    var pan by remember(page.index) { mutableStateOf(Offset.Zero) }
    val bitmap = rememberPageBitmap(page.imagePath, maxDimension = 1600)
    val selectedLine = page.lines.firstOrNull { it.id == selectedLineId }

    LaunchedEffect(page.index, page.lines) {
        if (selectedLineId != null && page.lines.none { it.id == selectedLineId }) {
            selectedLineId = null
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = viewModel::closeBoxPreview) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "Back to editor")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Check text positions",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val boxCount = page.lines.count { it.text.isNotBlank() }
                    Text(
                        text = "Page ${page.index} of ${pages.size} · $boxCount text boxes",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onExport) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export")
                }
            }
            HorizontalDivider()

            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "Shaded boxes show where the text sits for search, highlight, and redaction. Pinch or use + and − to zoom. Tap a box to select it. Drag it up or down; boxes stay aligned to the page margins. Drag the corner dot to change its height.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                val aspect = if (page.heightPx > 0 && page.widthPx > 0) {
                    page.widthPx.toFloat() / page.heightPx.toFloat()
                } else {
                    612f / 792f
                }
                val displayWidth = minOf(maxWidth, maxHeight * aspect)
                val displayHeight = displayWidth / aspect
                val density = LocalDensity.current
                val displayWidthPx = with(density) { displayWidth.toPx() }
                val displayHeightPx = with(density) { displayHeight.toPx() }
                fun clampPan(offset: Offset, scale: Float): Offset {
                    val maxX = (displayWidthPx * (scale - 1f) / 2f).coerceAtLeast(0f)
                    val maxY = (displayHeightPx * (scale - 1f) / 2f).coerceAtLeast(0f)
                    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
                }
                fun applyZoom(next: Float) {
                    zoom = next.coerceIn(MIN_PREVIEW_ZOOM, MAX_PREVIEW_ZOOM)
                    pan = if (zoom <= 1f) Offset.Zero else clampPan(pan, zoom)
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(10.dp))
                        .pointerInput(page.index, displayWidthPx, displayHeightPx) {
                            // Two fingers zoom and pan the page. One finger still
                            // selects and drags text boxes inside BoxOverlay.
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val pressed = event.changes.count { it.pressed }
                                    if (pressed >= 2) {
                                        val zoomChange = event.calculateZoom()
                                        val panChange = event.calculatePan()
                                        if (zoomChange != 1f || panChange != Offset.Zero) {
                                            event.changes.forEach { change ->
                                                if (change.positionChanged()) change.consume()
                                            }
                                            zoom = (zoom * zoomChange).coerceIn(MIN_PREVIEW_ZOOM, MAX_PREVIEW_ZOOM)
                                            pan = if (zoom <= 1f) Offset.Zero else clampPan(pan + panChange, zoom)
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(displayWidth, displayHeight)
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = pan.x
                                translationY = pan.y
                                transformOrigin = TransformOrigin.Center
                            }
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White),
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = "Page ${page.index} image",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.matchParentSize(),
                            )
                        } else {
                            Box(modifier = Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        BoxOverlay(
                            pageIndex = page.index,
                            lines = page.lines,
                            selectedLineId = selectedLineId,
                            onSelect = { selectedLineId = it },
                            onDrag = { lineId, mode, dxNorm, dyNorm ->
                                viewModel.dragLineBox(page.index, lineId, mode, dxNorm, dyNorm)
                            },
                            onDragEnd = viewModel::finishBoxEdit,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    ZoomControls(
                        zoom = zoom,
                        onZoomOut = { applyZoom(zoom / ZOOM_STEP) },
                        onZoomIn = { applyZoom(zoom * ZOOM_STEP) },
                        onFit = {
                            zoom = 1f
                            pan = Offset.Zero
                        },
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    )
                }
            }

            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                            Text(
                                text = if (selectedLine == null) "No box selected" else "Selected text",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = selectedLine?.text?.ifBlank { "(empty line)" }
                                    ?: "Tap a shaded box on the page to select it.",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = { pagePosition = (safePosition - 1).coerceAtLeast(0) },
                            enabled = safePosition > 0,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.KeyboardArrowLeft, contentDescription = "Previous page")
                        }
                        Text(
                            text = "${safePosition + 1} / ${pages.size}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { pagePosition = (safePosition + 1).coerceAtMost(pages.lastIndex) },
                            enabled = safePosition < pages.lastIndex,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = "Next page")
                        }
                        TextButton(onClick = {
                            selectedLineId = null
                            viewModel.resetPageBoxes(page.index)
                        }) {
                            Text("Reset page")
                        }
                    }
                    Button(
                        onClick = onExport,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Looks good · Export corrected PDF")
                    }
                }
            }
        }
    }
}

private const val MIN_PREVIEW_ZOOM = 1f
private const val MAX_PREVIEW_ZOOM = 5f
private const val ZOOM_STEP = 1.35f

@Composable
private fun ZoomControls(
    zoom: Float,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onFit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        tonalElevation = 4.dp,
        shadowElevation = 3.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onZoomOut,
                enabled = zoom > MIN_PREVIEW_ZOOM + 0.001f,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out")
            }
            Text(
                text = "${(zoom * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(46.dp),
            )
            IconButton(
                onClick = onZoomIn,
                enabled = zoom < MAX_PREVIEW_ZOOM - 0.001f,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in")
            }
            TextButton(
                onClick = onFit,
                enabled = zoom > MIN_PREVIEW_ZOOM + 0.001f,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("Fit")
            }
        }
    }
}

@Composable
private fun BoxOverlay(
    pageIndex: Int,
    lines: List<OcrLine>,
    selectedLineId: String?,
    onSelect: (String?) -> Unit,
    onDrag: (lineId: String, mode: BoxDragMode, dxNorm: Float, dyNorm: Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val boxes = remember(lines) { lines.filter { it.text.isNotBlank() } }
    val boxesState = rememberUpdatedState(boxes)
    val selectionState = rememberUpdatedState(selectedLineId)
    val onSelectState = rememberUpdatedState(onSelect)
    val onDragState = rememberUpdatedState(onDrag)
    val onDragEndState = rememberUpdatedState(onDragEnd)
    var dragLineId by remember { mutableStateOf<String?>(null) }
    var dragMode by remember { mutableStateOf(BoxDragMode.MOVE) }
    val dragLineState = rememberUpdatedState(dragLineId)
    val dragModeState = rememberUpdatedState(dragMode)
    val handleRadiusPx = with(LocalDensity.current) { 12.dp.toPx() }
    val tapMarginPx = with(LocalDensity.current) { 8.dp.toPx() }
    val primary = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .pointerInput(pageIndex) {
                detectTapGestures { position ->
                    if (size.width <= 0 || size.height <= 0) return@detectTapGestures
                    val nx = position.x / size.width
                    val ny = position.y / size.height
                    val marginX = tapMarginPx / size.width
                    val marginY = tapMarginPx / size.height
                    val list = boxesState.value
                    val exact = list.lastOrNull { it.box.containsPoint(nx, ny) }
                    val hit = exact ?: list.lastOrNull { it.box.nearPoint(nx, ny, marginX, marginY) }
                    onSelectState.value(hit?.id)
                }
            }
            .pointerInput(pageIndex) {
                detectDragGestures(
                    onDragStart = { start ->
                        if (size.width <= 0 || size.height <= 0) return@detectDragGestures
                        val width = size.width.toFloat()
                        val height = size.height.toFloat()
                        val nx = start.x / width
                        val ny = start.y / height
                        val list = boxesState.value
                        val selected = list.firstOrNull { it.id == selectionState.value }
                        val touchSelected = selected != null &&
                            selected.box.nearPoint(nx, ny, tapMarginPx / width, tapMarginPx / height)
                        if (selected != null && touchSelected) {
                            dragLineId = selected.id
                            dragMode = if (selected.box.nearCorner(start.x, start.y, width, height, handleRadiusPx)) {
                                BoxDragMode.RESIZE
                            } else {
                                BoxDragMode.MOVE
                            }
                        } else {
                            val hit = list.lastOrNull { it.box.containsPoint(nx, ny) }
                                ?: list.lastOrNull { it.box.nearPoint(nx, ny, tapMarginPx / width, tapMarginPx / height) }
                            if (hit != null) {
                                onSelectState.value(hit.id)
                                dragLineId = hit.id
                                dragMode = BoxDragMode.MOVE
                            } else {
                                dragLineId = null
                            }
                        }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val id = dragLineState.value ?: return@detectDragGestures
                        if (size.width <= 0 || size.height <= 0) return@detectDragGestures
                        onDragState.value(
                            id,
                            dragModeState.value,
                            dragAmount.x / size.width.toFloat(),
                            dragAmount.y / size.height.toFloat(),
                        )
                    },
                    onDragEnd = {
                        if (dragLineState.value != null) onDragEndState.value()
                        dragLineId = null
                    },
                    onDragCancel = {
                        if (dragLineState.value != null) onDragEndState.value()
                        dragLineId = null
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            for (line in boxes) {
                val box = line.box
                val left = box.left * size.width
                val top = box.top * size.height
                val width = (box.right - box.left) * size.width
                val height = (box.bottom - box.top) * size.height
                if (width <= 0f || height <= 0f) continue
                val selected = line.id == selectedLineId
                drawRect(
                    color = primary.copy(alpha = if (selected) 0.30f else 0.10f),
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                )
                drawRect(
                    color = primary.copy(alpha = if (selected) 1f else 0.55f),
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    style = Stroke(width = if (selected) 2.5.dp.toPx() else 1.2.dp.toPx()),
                )
                if (selected) {
                    val corner = Offset(left + width, top + height)
                    drawCircle(color = primary, radius = 8.dp.toPx(), center = corner)
                    drawCircle(color = Color.White, radius = 3.5.dp.toPx(), center = corner)
                }
            }
        }
    }
}

private fun NormalizedBox.containsPoint(x: Float, y: Float): Boolean =
    x >= left && x <= right && y >= top && y <= bottom

private fun NormalizedBox.nearPoint(x: Float, y: Float, marginX: Float, marginY: Float): Boolean =
    x >= left - marginX && x <= right + marginX && y >= top - marginY && y <= bottom + marginY

private fun NormalizedBox.nearCorner(px: Float, py: Float, width: Float, height: Float, radius: Float): Boolean {
    val dx = px - right * width
    val dy = py - bottom * height
    return dx * dx + dy * dy <= radius * radius
}
