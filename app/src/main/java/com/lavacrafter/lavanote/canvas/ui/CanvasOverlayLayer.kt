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
import android.graphics.RectF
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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.lavacrafter.notes.canvas.input.EraserRadius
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
    val viewportTransform: CanvasViewportTransform,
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
            viewportTransform: CanvasViewportTransform,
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
                viewportTransform = viewportTransform,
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
    val viewportTransform = state.viewportTransform
    val viewportScale = state.viewportScale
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
    var sidebarMode by remember { mutableStateOf(CanvasSidebarMode.Pages) }

    if (pageLayout != null && pageCount > 0 && fastScrollVisible) {
        val density = LocalDensity.current
        BoxWithConstraints(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .fillMaxSize()
        ) {
            val viewportWidthPx = with(density) { maxWidth.toPx() }
            val viewportHeightPx = with(density) { maxHeight.toPx() }
            val currentPageLabel = currentPageLabel(
                pageLayout = pageLayout,
                pageCount = pageCount,
                viewportTransform = viewportTransform,
                viewportScale = viewportScale,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
            )
            if (currentPageLabel != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 28.dp, bottom = 28.dp)
                        .background(ComposeColor(0xCC5F6368), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = currentPageLabel,
                        color = ComposeColor.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }

    if (isEraserActive && cursorPosition != null) {
        val screenCursorRadius = EraserRadius.screenRadiusPx(eraserSize = eraserSize)
        val screenCursorCenter = viewportTransform.documentToScreen(cursorPosition)
        ComposeCanvas(
            modifier = Modifier.fillMaxSize()
        ) {
            drawCircle(color = ComposeColor.White.copy(alpha = 0.5f), radius = screenCursorRadius, center = screenCursorCenter)
            drawCircle(color = ComposeColor.Black, radius = screenCursorRadius, center = screenCursorCenter, style = ComposeStroke(width = 1.dp.toPx()))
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
                offset = androidx.compose.ui.unit.DpOffset(0.dp, 0.dp),
                properties = PopupProperties(focusable = true)
            ) {
                val imageSelected = selectedImageObjectId != null
                DropdownMenuItem(text = { Text("剪切") }, onClick = onCutSelection, enabled = !imageSelected)
                DropdownMenuItem(text = { Text("复制") }, onClick = onCopySelection, enabled = !imageSelected)
                DropdownMenuItem(text = { Text("删除") }, onClick = onDeleteSelection)
            }
        }
    }

    RightFastScrollIndicator(
        visible = fastScrollVisible,
        progress = scrollProgress,
        onDragStateChange = onFastScrollDragStateChange,
        onProgressChange = onFastScrollProgressChange,
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .padding(end = 10.dp, top = 12.dp, bottom = 12.dp)
    )

    AnimatedVisibility(
        visible = sidebarVisible,
        enter = slideInHorizontally(initialOffsetX = { -it }),
        exit = slideOutHorizontally(targetOffsetX = { -it })
    ) {
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .width(280.dp),
            color = ComposeColor(0xFFF7F7F8)
        ) {
            CanvasSidebar(
                mode = sidebarMode,
                onModeChange = { sidebarMode = it },
                pagesContent = {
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
                },
                branchesContent = {
                    InkBranchSidebar(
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
            .background(ComposeColor(0xFFF7F7F8).copy(alpha = 0.6f), CircleShape)
    ) {
        Icon(Icons.Default.GridView, contentDescription = "Toggle Sidebar", tint = ComposeColor(0xFF202124))
    }
}

private fun currentPageLabel(
    pageLayout: PageLayout,
    pageCount: Int,
    viewportTransform: CanvasViewportTransform,
    viewportScale: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
): String? {
    val safeScale = viewportScale.coerceAtLeast(0.001f)
    val visibleDocumentRect = RectF(
        viewportTransform.screenOriginDocumentX.toFloat(),
        viewportTransform.screenOriginDocumentY.toFloat(),
        (viewportTransform.screenOriginDocumentX + viewportWidthPx / safeScale).toFloat(),
        (viewportTransform.screenOriginDocumentY + viewportHeightPx / safeScale).toFloat(),
    )
    val visiblePages = pageLayout.visiblePageSpecs(visibleDocumentRect)
    if (visiblePages.isEmpty()) {
        return null
    }
    val currentPage = visiblePages.maxByOrNull { spec ->
        val pageLeft = pageLayout.pageLeft(spec)
        val pageRight = pageLeft + spec.widthPx
        val overlapWidth = (pageRight.coerceAtMost(visibleDocumentRect.right) - pageLeft.coerceAtLeast(visibleDocumentRect.left)).coerceAtLeast(0f)
        val overlapHeight = (spec.bottomPx.coerceAtMost(visibleDocumentRect.bottom) - spec.topPx.coerceAtLeast(visibleDocumentRect.top)).coerceAtLeast(0f)
        overlapWidth * overlapHeight
    } ?: return null
    return "${currentPage.index + 1}/${pageCount.coerceAtLeast(1)}"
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
            val pageSpec = layout?.pageSpecs?.getOrNull(spec.index) ?: spec
            val pageLeft = layout?.pageLeft(pageSpec) ?: 0f
            val pageTop = pageSpec.topPx
            val pageWidth = pageSpec.widthPx.coerceAtLeast(1f)
            val pageHeight = pageSpec.heightPx.coerceAtLeast(1f)
            val pageRight = pageLeft + pageWidth
            val pageBottom = pageTop + pageHeight

            val thumbWidth = 120
            val thumbHeight = (thumbWidth * (pageHeight / pageWidth)).toInt().coerceAtLeast(1)

            val bitmap = Bitmap.createBitmap(thumbWidth, thumbHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(ComposeColor(0xFFF0F0F0).toArgb())

            val scale = thumbWidth / pageWidth
            val transform = CanvasViewportTransform(
                scale = scale,
                offsetX = -pageLeft * scale,
                offsetY = -pageTop * scale
            )

            renderer.render(
                canvas,
                InkHistoryRenderState(
                    drawingData = drawingData,
                    hiddenStrokeIds = emptySet(),
                    canvasConfig = canvasConfig,
                    canvasDimensions = android.util.Size(
                        (layout?.documentWidthPx ?: pageWidth).toInt(),
                        (layout?.documentHeightPx ?: pageHeight).toInt(),
                    ),
                    pageLayout = layout,
                    pageGapPx = canvasPageGapPx,
                    viewportTransform = transform,
                    viewportRect = android.graphics.RectF(pageLeft, pageTop, pageRight, pageBottom),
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
                            pageLeftPx = pageLeft,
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
