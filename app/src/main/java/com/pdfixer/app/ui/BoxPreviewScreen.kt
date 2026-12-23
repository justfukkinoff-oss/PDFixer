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
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import com.pdfixer.app.domain.model.NormalizedPoint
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
                        text = "Shaded boxes show where the text sits for search, highlight, and redaction. Pinch or use + and − to zoom. Tap a box to select it. Drag a box to move it, or drag the corner dot to change its height. Rotated scans keep their tilt. Turn on Redaction mode to lock boxes to the scan.",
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
                            locked = page.isRedactionMode,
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
                        TextButton(
                            onClick = {
                                selectedLineId = null
                                viewModel.resetPageBoxes(page.index)
                            },
                            enabled = !page.isRedactionMode,
                        ) {
                            Text("Reset page")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Redaction mode",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (page.isRedactionMode) {
                                    "Boxes are locked to the scan. Edits stay in the original box."
                                } else {
                                    "Lock every box to its scan position for redaction."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = page.isRedactionMode,
                            onCheckedChange = { viewModel.setPageRedactionMode(page.index, it) },
                        )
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
    locked: Boolean,
    onSelect: (String?) -> Unit,
    onDrag: (lineId: String, mode: BoxDragMode, dxNorm: Float, dyNorm: Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val boxes = remember(lines) { lines.filter { it.text.isNotBlank() } }
    val boxesState = rememberUpdatedState(boxes)
    val selectionState = rememberUpdatedState(selectedLineId)
    val lockedState = rememberUpdatedState(locked)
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
                    val hit = pickLine(
                        lines = boxesState.value,
                        px = position.x,
                        py = position.y,
                        width = size.width.toFloat(),
                        height = size.height.toFloat(),
                        marginPx = tapMarginPx,
                    )
                    onSelectState.value(hit?.id)
                }
            }
            .pointerInput(pageIndex) {
                detectDragGestures(
                    onDragStart = { start ->
                        if (size.width <= 0 || size.height <= 0) return@detectDragGestures
                        if (lockedState.value) {
                            dragLineId = null
                            return@detectDragGestures
                        }
                        val width = size.width.toFloat()
                        val height = size.height.toFloat()
                        val list = boxesState.value
                        val selected = list.firstOrNull { it.id == selectionState.value }
                        val touchSelected = selected != null &&
                            distanceToPolygonPx(cornersOf(selected), start.x, start.y, width, height) <= tapMarginPx
                        if (selected != null && touchSelected) {
                            dragLineId = selected.id
                            dragMode = if (nearBottomRightCorner(cornersOf(selected), start.x, start.y, width, height, handleRadiusPx)) {
                                BoxDragMode.RESIZE
                            } else {
                                BoxDragMode.MOVE
                            }
                        } else {
                            val hit = pickLine(list, start.x, start.y, width, height, tapMarginPx)
                            if (hit != null) {
                                onSelectState.value(hit.id)
                                dragLineId = hit.id
                                dragMode = if (nearBottomRightCorner(cornersOf(hit), start.x, start.y, width, height, handleRadiusPx)) {
                                    BoxDragMode.RESIZE
                                } else {
                                    BoxDragMode.MOVE
                                }
                            } else {
                                dragLineId = null
                            }
                        }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val id = dragLineState.value ?: return@detectDragGestures
                        if (lockedState.value) return@detectDragGestures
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
                val pts = cornersOf(line)
                if (abs(polygonAreaPx(pts, size.width, size.height)) <= 0.5f) continue
                val path = Path().apply {
                    val first = Offset(pts[0].x * size.width, pts[0].y * size.height)
                    moveTo(first.x, first.y)
                    for (index in 1 until pts.size) {
                        val point = Offset(pts[index].x * size.width, pts[index].y * size.height)
                        lineTo(point.x, point.y)
                    }
                    close()
                }
                val selected = line.id == selectedLineId
                drawPath(
                    path = path,
                    color = primary.copy(alpha = if (selected) 0.30f else 0.10f),
                )
                drawPath(
                    path = path,
                    color = primary.copy(alpha = if (selected) 1f else 0.55f),
                    style = Stroke(width = if (selected) 2.5.dp.toPx() else 1.2.dp.toPx()),
                )
                if (selected) {
                    val corner = Offset(pts[2].x * size.width, pts[2].y * size.height)
                    drawCircle(color = primary, radius = 8.dp.toPx(), center = corner)
                    drawCircle(color = Color.White, radius = 3.5.dp.toPx(), center = corner)
                }
            }
        }
    }
}

/** Four corners of a line box in screen order: top-left, top-right, bottom-right, bottom-left. */
private fun cornersOf(line: OcrLine): List<NormalizedPoint> {
    line.quad?.let { return it.points() }
    val box = line.box
    return listOf(
        NormalizedPoint(box.left, box.top),
        NormalizedPoint(box.right, box.top),
        NormalizedPoint(box.right, box.bottom),
        NormalizedPoint(box.left, box.bottom),
    )
}

/** Picks the smallest box under the touch, or the nearest one within [marginPx]. */
private fun pickLine(
    lines: List<OcrLine>,
    px: Float,
    py: Float,
    width: Float,
    height: Float,
    marginPx: Float,
): OcrLine? {
    var exact: OcrLine? = null
    var exactArea = Float.MAX_VALUE
    var nearest: OcrLine? = null
    var nearestDistance = Float.MAX_VALUE
    for (line in lines) {
        val pts = cornersOf(line)
        val area = abs(polygonAreaPx(pts, width, height))
        if (area <= 0.5f) continue
        if (polygonContainsPx(pts, px, py, width, height)) {
            if (area < exactArea) {
                exactArea = area
                exact = line
            }
            continue
        }
        val distance = distanceToPolygonPx(pts, px, py, width, height)
        if (distance <= marginPx && distance < nearestDistance) {
            nearestDistance = distance
            nearest = line
        }
    }
    return exact ?: nearest
}

private fun polygonContainsPx(pts: List<NormalizedPoint>, px: Float, py: Float, width: Float, height: Float): Boolean {
    var sign = 0
    for (index in pts.indices) {
        val a = pts[index]
        val b = pts[(index + 1) % pts.size]
        val ax = a.x * width
        val ay = a.y * height
        val bx = b.x * width
        val by = b.y * height
        val cross = (bx - ax) * (py - ay) - (by - ay) * (px - ax)
        if (abs(cross) < 0.0001f) continue
        val current = if (cross > 0f) 1 else -1
        if (sign == 0) sign = current else if (sign != current) return false
    }
    return sign != 0
}

private fun polygonAreaPx(pts: List<NormalizedPoint>, width: Float, height: Float): Float {
    var sum = 0f
    for (index in pts.indices) {
        val a = pts[index]
        val b = pts[(index + 1) % pts.size]
        sum += (a.x * width) * (b.y * height) - (b.x * width) * (a.y * height)
    }
    return sum / 2f
}

private fun distanceToPolygonPx(pts: List<NormalizedPoint>, px: Float, py: Float, width: Float, height: Float): Float {
    var best = Float.MAX_VALUE
    for (index in pts.indices) {
        val a = pts[index]
        val b = pts[(index + 1) % pts.size]
        val distance = distanceToSegmentPx(
            px = px,
            py = py,
            ax = a.x * width,
            ay = a.y * height,
            bx = b.x * width,
            by = b.y * height,
        )
        if (distance < best) best = distance
    }
    return best
}

private fun distanceToSegmentPx(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared <= 0.0001f) return hypot(px - ax, py - ay)
    val t = (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

private fun nearBottomRightCorner(
    pts: List<NormalizedPoint>,
    px: Float,
    py: Float,
    width: Float,
    height: Float,
    radius: Float,
): Boolean {
    val corner = pts[2]
    val dx = px - corner.x * width
    val dy = py - corner.y * height
    return dx * dx + dy * dy <= radius * radius
}
