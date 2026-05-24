package com.lavacrafter.notes.canvas.ui

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.input.stylusOnlyInteractionGate
import com.lavacrafter.notes.canvas.input.stylusOnlyPopupProperties
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.InkBranchMeta
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.ink.ImageObjectRenderer
import com.lavacrafter.notes.ink.InkBackendFactory
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.ui.toolbar.RightFastScrollIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class CanvasOverlayUiState(
    val pageLayout: PageLayout?,
    val pageCount: Int,
    val viewportScale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val isEraserActive: Boolean,
    val cursorPosition: Offset?,
    val eraserSize: Float,
    val selectionMenuVisible: Boolean,
    val selectionMenuAnchor: Offset?,
    val selectedImageObjectId: Long?,
    val fastScrollVisible: Boolean,
    val scrollProgress: Float,
    val sidebarVisible: Boolean,
    val drawingData: DrawingData,
    val canvasConfig: CanvasConfig,
    val canvasPageGapPx: Float,
    val noteId: Long,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val inkBranches: List<InkBranchMeta>,
    val activeInkBranchId: String,
    val branchActionInFlight: Boolean,
    val noteContentFileStore: NoteContentFileStore?,
) {
    companion object {
        fun from(
            pageLayout: PageLayout?,
            pageCount: Int,
            viewportScale: Float,
            offsetX: Float,
            offsetY: Float,
            inputRouteState: CanvasInputRouteState,
            eraserSize: Float,
            selectionMenuVisible: Boolean,
            selectionMenuAnchor: Offset?,
            selectedImageObjectId: Long?,
            fastScrollVisible: Boolean,
            scrollProgress: Float,
            sidebarVisible: Boolean,
            drawingData: DrawingData,
            canvasConfig: CanvasConfig,
            canvasPageGapPx: Float,
            noteId: Long,
            pageContents: List<PageContentData>,
            imageObjects: List<ImageObjectData>,
            inkBranches: List<InkBranchMeta>,
            activeInkBranchId: String,
            branchActionInFlight: Boolean,
            noteContentFileStore: NoteContentFileStore?,
        ): CanvasOverlayUiState {
            return CanvasOverlayUiState(
                pageLayout = pageLayout,
                pageCount = pageCount,
                viewportScale = viewportScale,
                offsetX = offsetX,
                offsetY = offsetY,
                isEraserActive = inputRouteState.isEraserActive,
                cursorPosition = inputRouteState.cursorPosition,
                eraserSize = eraserSize,
                selectionMenuVisible = selectionMenuVisible,
                selectionMenuAnchor = selectionMenuAnchor,
                selectedImageObjectId = selectedImageObjectId,
                fastScrollVisible = fastScrollVisible,
                scrollProgress = scrollProgress,
                sidebarVisible = sidebarVisible,
                drawingData = drawingData,
                canvasConfig = canvasConfig,
                canvasPageGapPx = canvasPageGapPx,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                inkBranches = inkBranches,
                activeInkBranchId = activeInkBranchId,
                branchActionInFlight = branchActionInFlight,
                noteContentFileStore = noteContentFileStore,
            )
        }
    }
}

@Composable
internal fun BoxScope.CanvasOverlayLayer(
    stylusOnlyInteractionEnabled: Boolean,
    state: CanvasOverlayUiState,
    onDismissSelectionMenu: () -> Unit,
    onCutSelection: () -> Unit,
    onCopySelection: () -> Unit,
    onDeleteSelection: () -> Unit,
    onFastScrollDragStateChange: (Boolean) -> Unit,
    onFastScrollProgressChange: (Float) -> Unit,
    onSidebarVisibleChange: (Boolean) -> Unit,
    onPageSelected: (Int) -> Unit,
    onSwitchInkBranch: (String) -> Unit,
    onRenameInkBranch: (branchId: String, name: String) -> Unit,
    onDuplicateInkBranch: (branchId: String, name: String) -> Unit,
    onDeleteInkBranch: (branchId: String) -> Unit,
    onCreateInkBranchFromCurrent: (String) -> Unit,
    onCreateEmptyInkBranch: (String) -> Unit,
) {
    val pageLayout = state.pageLayout
    val pageCount = state.pageCount
    val viewportScale = state.viewportScale
    val offsetX = state.offsetX
    val offsetY = state.offsetY
    val isEraserActive = state.isEraserActive
    val cursorPosition = state.cursorPosition
    val eraserSize = state.eraserSize
    val selectionMenuVisible = state.selectionMenuVisible
    val selectionMenuAnchor = state.selectionMenuAnchor
    val selectedImageObjectId = state.selectedImageObjectId
    val fastScrollVisible = state.fastScrollVisible
    val scrollProgress = state.scrollProgress
    val sidebarVisible = state.sidebarVisible
    val drawingData = state.drawingData
    val canvasConfig = state.canvasConfig
    val canvasPageGapPx = state.canvasPageGapPx
    val noteId = state.noteId
    val pageContents = state.pageContents
    val imageObjects = state.imageObjects
    val inkBranches = state.inkBranches
    val activeInkBranchId = state.activeInkBranchId
    val branchActionInFlight = state.branchActionInFlight
    val noteContentFileStore = state.noteContentFileStore
    val showPagedUi = !canvasConfig.isInfinite
    var sidebarMode by remember(showPagedUi) {
        mutableStateOf(if (showPagedUi) CanvasSidebarMode.Pages else CanvasSidebarMode.Branches)
    }

    LaunchedEffect(showPagedUi) {
        if (!showPagedUi && sidebarMode == CanvasSidebarMode.Pages) {
            sidebarMode = CanvasSidebarMode.Branches
        }
    }

    if (showPagedUi && pageLayout != null && pageCount > 0) {
        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = viewportScale,
                    scaleY = viewportScale,
                    translationX = offsetX,
                    translationY = offsetY,
                    transformOrigin = TransformOrigin(0f, 0f)
                )
        ) {
            val textPaint = android.graphics.Paint().apply {
                isAntiAlias = true
                color = android.graphics.Color.argb(210, 50, 50, 50)
                textAlign = android.graphics.Paint.Align.RIGHT
                textSize = (15f / viewportScale).coerceAtLeast(8f)
            }
            val totalPages = pageCount.coerceAtLeast(1)
            pageLayout.pageSpecs.forEach { spec ->
                val label = "${spec.index + 1}/$totalPages"
                val x = spec.widthPx - (14f / viewportScale)
                val y = spec.bottomPx - (12f / viewportScale)
                drawContext.canvas.nativeCanvas.drawText(label, x, y, textPaint)
            }
        }
    }

    if (isEraserActive && cursorPosition != null) {
        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = viewportScale,
                    scaleY = viewportScale,
                    translationX = offsetX,
                    translationY = offsetY,
                    transformOrigin = TransformOrigin(0f, 0f)
                )
        ) {
            drawCircle(color = ComposeColor.White.copy(alpha = 0.5f), radius = eraserSize / 2, center = cursorPosition)
            drawCircle(color = ComposeColor.Black, radius = eraserSize / 2, center = cursorPosition, style = ComposeStroke(width = 1.dp.toPx() / viewportScale))
        }
    }

    if (selectionMenuVisible && selectionMenuAnchor != null) {
        val menuAnchor = selectionMenuAnchor
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    androidx.compose.ui.unit.IntOffset(menuAnchor.x.toInt(), menuAnchor.y.toInt())
                }
        ) {
            DropdownMenu(
                expanded = true,
                onDismissRequest = onDismissSelectionMenu,
                modifier = Modifier.stylusOnlyInteractionGate(stylusOnlyInteractionEnabled),
                offset = androidx.compose.ui.unit.DpOffset(0.dp, 0.dp),
                properties = stylusOnlyPopupProperties(
                    focusable = true,
                    stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
                )
            ) {
                val imageSelected = selectedImageObjectId != null
                DropdownMenuItem(text = { Text("剪切") }, onClick = onCutSelection, enabled = !imageSelected)
                DropdownMenuItem(text = { Text("复制") }, onClick = onCopySelection, enabled = !imageSelected)
                DropdownMenuItem(text = { Text("删除") }, onClick = onDeleteSelection)
                DropdownMenuItem(text = { Text("关闭") }, onClick = onDismissSelectionMenu)
            }
        }
    }

    if (showPagedUi) {
        RightFastScrollIndicator(
            visible = fastScrollVisible,
            progress = scrollProgress,
            onDragStateChange = onFastScrollDragStateChange,
            onProgressChange = onFastScrollProgressChange,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .stylusOnlyInteractionGate(stylusOnlyInteractionEnabled)
                .padding(end = 10.dp, top = 12.dp, bottom = 12.dp)
        )
    }

    AnimatedVisibility(
        visible = sidebarVisible,
        enter = slideInHorizontally(initialOffsetX = { -it }),
        exit = slideOutHorizontally(targetOffsetX = { -it })
    ) {
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .width(280.dp)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Final)
                            event.changes.forEach { change ->
                                if (change.pressed) {
                                    change.consume()
                                }
                            }
                        }
                    }
                },
            color = ComposeColor(0xFF303030)
        ) {
            CanvasSidebar(
                mode = sidebarMode,
                onModeChange = { sidebarMode = it },
                showPagesTab = showPagedUi,
                pagesContent = {
                    if (showPagedUi) {
                        PageThumbnailList(
                            pageLayout = pageLayout,
                            drawingData = drawingData,
                            canvasConfig = canvasConfig,
                            canvasPageGapPx = canvasPageGapPx,
                            noteId = noteId,
                            pageContents = pageContents,
                            imageObjects = imageObjects,
                            activeInkBranchId = activeInkBranchId,
                            noteContentFileStore = noteContentFileStore,
                            onPageSelected = onPageSelected,
                        )
                    }
                },
                branchesContent = {
                    InkBranchSidebar(
                        stylusOnlyInteractionEnabled = stylusOnlyInteractionEnabled,
                        branches = inkBranches,
                        activeBranchId = activeInkBranchId,
                        branchActionInFlight = branchActionInFlight,
                        onSwitchBranch = onSwitchInkBranch,
                        onRenameBranch = onRenameInkBranch,
                        onDuplicateBranch = onDuplicateInkBranch,
                        onDeleteBranch = onDeleteInkBranch,
                        onCreateFromCurrent = onCreateInkBranchFromCurrent,
                        onCreateEmpty = onCreateEmptyInkBranch,
                    )
                },
            )
        }
    }

    IconButton(
        onClick = { onSidebarVisibleChange(!sidebarVisible) },
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(top = 12.dp, start = 12.dp)
            .background(ComposeColor(0xFF303030).copy(alpha = 0.6f), CircleShape)
    ) {
        Icon(Icons.Default.GridView, contentDescription = "Toggle Sidebar", tint = ComposeColor.White)
    }
}

@Composable
private fun PageThumbnailList(
    pageLayout: PageLayout?,
    drawingData: DrawingData,
    canvasConfig: CanvasConfig,
    canvasPageGapPx: Float,
    noteId: Long,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    activeInkBranchId: String,
    noteContentFileStore: NoteContentFileStore?,
    onPageSelected: (Int) -> Unit,
) {
    if (pageLayout == null) return

    val context = LocalContext.current
    val sharedRenderer = remember(context) { InkBackendFactory.createHistoryRenderer(context) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        items(pageLayout.pageSpecs) { spec ->
            PageThumbnailItem(
                spec = spec,
                pageLayout = pageLayout,
                drawingData = drawingData,
                canvasConfig = canvasConfig,
                canvasPageGapPx = canvasPageGapPx,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                activeInkBranchId = activeInkBranchId,
                noteContentFileStore = noteContentFileStore,
                renderer = sharedRenderer,
                onPageSelected = onPageSelected,
            )
        }
    }
}

@Composable
private fun PageThumbnailItem(
    spec: PageSpec,
    pageLayout: PageLayout?,
    drawingData: DrawingData,
    canvasConfig: CanvasConfig,
    canvasPageGapPx: Float,
    noteId: Long,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    activeInkBranchId: String,
    noteContentFileStore: NoteContentFileStore?,
    renderer: InkHistoryRenderer,
    onPageSelected: (Int) -> Unit,
) {
    val context = LocalContext.current
    val thumbnailImageRenderer = remember { ImageObjectRenderer() }
    val bitmapState = produceState<Bitmap?>(
        initialValue = null,
        spec,
        activeInkBranchId,
        drawingData.contentRevision,
        imageObjects.hashCode(),
    ) {
        delay(300)
        withContext(Dispatchers.Default) {
            val layout = pageLayout
            val pageWidth = layout?.documentWidthPx ?: 800f
            val pageSpec = layout?.pageSpecs?.getOrNull(spec.index)
            val pageHeight = pageSpec?.bottomPx ?: 1200f
            val pageTop = pageSpec?.topPx ?: 0f

            val thumbWidth = 120
            val thumbHeight = (120 * (pageHeight / pageWidth)).toInt().coerceAtLeast(1)

            val bitmap = Bitmap.createBitmap(thumbWidth, thumbHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(ComposeColor(0xFFF0F0F0).toArgb())

            val scale = thumbWidth / pageWidth
            val transform = CanvasViewportTransform(
                scale = scale,
                offsetX = 0f,
                offsetY = -pageTop * scale
            )

            renderer.render(
                canvas,
                InkHistoryRenderState(
                    drawingData = drawingData,
                    hiddenStrokeIds = emptySet(),
                    canvasConfig = canvasConfig,
                    canvasDimensions = android.util.Size(pageWidth.toInt(), pageHeight.toInt()),
                    pageLayout = layout,
                    pageGapPx = canvasPageGapPx,
                    viewportTransform = transform,
                    viewportRect = android.graphics.RectF(0f, pageTop, pageWidth, pageHeight),
                    contentRevision = drawingData.contentRevision,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                    pageBackgroundRenderer = PageBackgroundRenderer(context),
                    preferLowQualityPdf = true,
                    renderImageObjects = false,
                )
            )
            canvas.save()
            try {
                canvas.concat(transform.documentToScreenMatrix())
                imageObjects
                    .filter { it.pageIndex == spec.index }
                    .forEach { imageObject ->
                        thumbnailImageRenderer.renderImage(
                            canvas = canvas,
                            imageObject = imageObject,
                            noteId = noteId,
                            fileStore = noteContentFileStore,
                            pageTopPx = pageTop,
                            scale = scale,
                        )
                    }
            } finally {
                canvas.restore()
            }
            value = bitmap
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPageSelected(spec.index) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(120.dp * (spec.heightPx / spec.widthPx))
                .background(ComposeColor(0xFFF0F0F0), RoundedCornerShape(4.dp))
                .border(1.dp, ComposeColor.Gray, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (bitmapState.value != null) {
                Image(
                    bitmap = bitmapState.value!!.asImageBitmap(),
                    contentDescription = "Page ${spec.index + 1} thumbnail",
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Default.Description,
                    contentDescription = null,
                    tint = ComposeColor.Gray,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
        Text(text = "Page ${spec.index + 1}", style = MaterialTheme.typography.labelSmall)
    }
}
