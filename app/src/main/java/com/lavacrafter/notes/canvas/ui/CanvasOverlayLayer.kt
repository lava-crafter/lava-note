// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewSidebar
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import com.lavacrafter.notes.ui.toolbar.ToolbarColors
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.NotePdfPagePainter
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionMenuAnchor
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.constrainOverlayToViewport
import com.lavacrafter.notes.selectionMenuOffset
import com.lavacrafter.notes.canvas.input.EraserRadius
import com.lavacrafter.notes.canvas.clipboard.CanvasPasteMenuState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaCard
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.ui.toolbar.RightFastScrollIndicator
import com.lavacrafter.notes.workspace.ui.resolveWorkspaceSidebarWidth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class CanvasOverlayUiState(
    val pageLayout: PageLayout?,
    val pageCount: Int,
    val bottomEdgePageCreationProgress: Float,
    val viewportTransform: CanvasViewportTransform,
    val viewportScale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val isEraserActive: Boolean,
    val cursorPosition: Offset?,
    val eraserSize: Float,
    val selectionMenuVisible: Boolean,
    val selectionMenuAnchor: SelectionMenuAnchor?,
    val selectedImageObjectId: Long?,
    val fastScrollVisible: Boolean,
    val scrollProgress: Float,
    val fastScrollDocumentHeightPx: Float?,
    val fastScrollVisibleDocumentHeightPx: Float,
    val sidebarVisible: Boolean,
    val keepSidebarComposed: Boolean,
    val activeStylusStroke: Boolean,
    val drawingData: DrawingData,
    val canvasConfig: CanvasConfig,
    val canvasPageGapPx: Float,
    val noteId: Long,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val mathWidgets: List<MathWidget>,
    val mathRenderConfig: MathRenderConfig,
    val noteBranches: List<NoteBranchMeta>,
    val activeNoteBranchId: String,
    val branchActionInFlight: Boolean,
    val pageActionInFlight: Boolean,
    val pageDefaults: NotePageDefaults,
    val noteContentFileStore: NoteContentFileStore?,
) {
    companion object {
        fun from(
            pageLayout: PageLayout?,
            pageCount: Int,
            bottomEdgePageCreationProgress: Float,
            viewportTransform: CanvasViewportTransform,
            viewportScale: Float,
            offsetX: Float,
            offsetY: Float,
            inputRouteState: CanvasInputRouteState,
            eraserSize: Float,
            selectionMenuVisible: Boolean,
            selectionMenuAnchor: SelectionMenuAnchor?,
            selectedImageObjectId: Long?,
            fastScrollVisible: Boolean,
            scrollProgress: Float,
            fastScrollDocumentHeightPx: Float?,
            fastScrollVisibleDocumentHeightPx: Float,
            sidebarVisible: Boolean,
            keepSidebarComposed: Boolean,
            drawingData: DrawingData,
            canvasConfig: CanvasConfig,
            canvasPageGapPx: Float,
            noteId: Long,
            pageContents: List<PageContentData>,
            imageObjects: List<ImageObjectData>,
            mathWidgets: List<MathWidget>,
            mathRenderConfig: MathRenderConfig,
            noteBranches: List<NoteBranchMeta>,
            activeNoteBranchId: String,
            branchActionInFlight: Boolean,
            pageActionInFlight: Boolean,
            pageDefaults: NotePageDefaults,
            noteContentFileStore: NoteContentFileStore?,
        ): CanvasOverlayUiState {
            return CanvasOverlayUiState(
                pageLayout = pageLayout,
                pageCount = pageCount,
                bottomEdgePageCreationProgress = bottomEdgePageCreationProgress,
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
                fastScrollDocumentHeightPx = fastScrollDocumentHeightPx,
                fastScrollVisibleDocumentHeightPx = fastScrollVisibleDocumentHeightPx,
                sidebarVisible = sidebarVisible,
                keepSidebarComposed = keepSidebarComposed,
                activeStylusStroke = inputRouteState.activeStylusStroke,
                drawingData = drawingData,
                canvasConfig = canvasConfig,
                canvasPageGapPx = canvasPageGapPx,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                mathWidgets = mathWidgets,
                mathRenderConfig = mathRenderConfig,
                noteBranches = noteBranches,
                activeNoteBranchId = activeNoteBranchId,
                branchActionInFlight = branchActionInFlight,
                pageActionInFlight = pageActionInFlight,
                pageDefaults = pageDefaults,
                noteContentFileStore = noteContentFileStore,
            )
        }
    }
}

@Composable
internal fun BoxScope.CanvasOverlayLayer(
    state: CanvasOverlayUiState,
    pasteMenuState: CanvasPasteMenuState?,
    onPasteFromContextMenu: () -> Unit,
    onDismissPasteMenu: () -> Unit,
    onCutSelection: () -> Unit,
    onCopySelection: () -> Unit,
    onPasteSelection: () -> Unit,
    pasteEnabled: Boolean,
    onDeleteSelection: () -> Unit,
    onOpenSelectedMathEmbedSource: (() -> Unit)? = null,
    onSidebarVisibleChange: (Boolean) -> Unit,
    onPageSelected: (Int) -> Unit,
    onInsertPageAfter: (pageId: Long, pageIndex: Int) -> Unit,
    onDuplicatePage: (pageId: Long, pageIndex: Int) -> Unit,
    onDeletePage: (pageId: Long) -> Unit,
    onMovePageAfter: (sourcePageId: Long, sourcePageIndex: Int, targetPageId: Long, targetPageIndex: Int) -> Unit,
    onUpdatePageDefaults: (NotePageDefaults) -> Unit,
    onSwitchNoteBranch: (String) -> Unit,
    onRenameNoteBranch: (branchId: String, name: String) -> Unit,
    onDuplicateNoteBranch: (branchId: String, name: String) -> Unit,
    onDeleteNoteBranch: (branchId: String) -> Unit,
    onCreateNoteBranchFromCurrent: (String) -> Unit,
    onCreateEmptyNoteBranch: (String) -> Unit,
    notesContent: (@Composable () -> Unit)? = null,
    tasksContent: (@Composable () -> Unit)? = null,
    showSidebarToggle: Boolean = true,
    readingModeActive: Boolean = false,
    workspaceSidebarState: CanvasSidebarHostState? = null,
    onWorkspaceSidebarContent: (CanvasSidebarContent?) -> Unit = {},
    onSidebarToggleBoundsChanged: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
    imageCropActive: Boolean = false,
    onCropImage: (() -> Unit)? = null,
    onCompleteImageCrop: () -> Unit = {},
    onCancelImageCrop: () -> Unit = {},
) {
    val pageLayout = state.pageLayout
    val pageCount = state.pageCount
    val bottomEdgePageCreationProgress = state.bottomEdgePageCreationProgress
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
    val drawingData = state.drawingData
    val canvasConfig = state.canvasConfig
    val canvasPageGapPx = state.canvasPageGapPx
    val noteId = state.noteId
    val pageContents = state.pageContents
    val imageObjects = state.imageObjects
    val noteBranches = state.noteBranches
    val activeNoteBranchId = state.activeNoteBranchId
    val branchActionInFlight = state.branchActionInFlight
    val noteContentFileStore = state.noteContentFileStore
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    Box(Modifier.fillMaxSize().onSizeChanged { viewportSize = it })
    val currentPageId = pageLayout?.let {
        currentVisiblePage(it, viewportTransform, viewportScale, viewportSize.width.toFloat(), viewportSize.height.toFloat())?.pageId
    }
    var localSidebarMode by remember {
        mutableStateOf(if (notesContent != null) CanvasSidebarMode.Notes else CanvasSidebarMode.Pages)
    }

    val sidebarContent: CanvasSidebarContent = {
        CanvasSidebarLayer(
            state = state,
            currentPageId = currentPageId,
            sidebarVisible = workspaceSidebarState?.visible ?: state.sidebarVisible,
            keepSidebarComposed = workspaceSidebarState?.keepComposed ?: state.keepSidebarComposed,
            sidebarMode = workspaceSidebarState?.mode ?: localSidebarMode,
            onSidebarModeChange = { mode ->
                if (workspaceSidebarState != null) workspaceSidebarState.mode = mode else localSidebarMode = mode
            },
            notesContent = notesContent,
            tasksContent = tasksContent,
            onPageSelected = onPageSelected,
            onInsertPageAfter = onInsertPageAfter,
            onDuplicatePage = onDuplicatePage,
            onDeletePage = onDeletePage,
            onMovePageAfter = onMovePageAfter,
            onUpdatePageDefaults = onUpdatePageDefaults,
            onSwitchNoteBranch = onSwitchNoteBranch,
            onRenameNoteBranch = onRenameNoteBranch,
            onDuplicateNoteBranch = onDuplicateNoteBranch,
            onDeleteNoteBranch = onDeleteNoteBranch,
            onCreateNoteBranchFromCurrent = onCreateNoteBranchFromCurrent,
            onCreateEmptyNoteBranch = onCreateEmptyNoteBranch,
        )
    }
    if (workspaceSidebarState != null) {
        val latestSidebarContent by rememberUpdatedState(sidebarContent)
        val hostedSidebarContent: CanvasSidebarContent = remember { { latestSidebarContent() } }
        DisposableEffect(hostedSidebarContent) {
            onWorkspaceSidebarContent(hostedSidebarContent)
            onDispose { onWorkspaceSidebarContent(null) }
        }
    } else if (!readingModeActive) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sidebarWidth = resolveWorkspaceSidebarWidth(
                availableWidth = maxWidth,
                leftReservedWidth = 0.dp,
                rightReservedWidth = 0.dp,
            )
            if (state.sidebarVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = sidebarWidth)
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                        .clickable { onSidebarVisibleChange(false) },
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(sidebarWidth),
            ) {
                sidebarContent()
            }
        }
    }

    if (!readingModeActive && pageLayout != null && pageCount > 0 && fastScrollVisible) {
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
                        .background(ComposeColor(0xCC5F6368), MaterialTheme.shapes.large)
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

    BottomEdgePageCreationIndicator(
        progress = if (readingModeActive) 0f else bottomEdgePageCreationProgress,
    )

    if (!readingModeActive && isEraserActive && cursorPosition != null) {
        val screenCursorRadius = EraserRadius.screenRadiusPx(eraserSize = eraserSize)
        val screenCursorCenter = viewportTransform.documentToScreen(cursorPosition)
        ComposeCanvas(
            modifier = Modifier.fillMaxSize()
        ) {
            drawCircle(color = ComposeColor.White.copy(alpha = 0.5f), radius = screenCursorRadius, center = screenCursorCenter)
            drawCircle(color = ComposeColor.Black, radius = screenCursorRadius, center = screenCursorCenter, style = ComposeStroke(width = 1.dp.toPx()))
        }
    }

    if (!readingModeActive && (selectionMenuVisible || imageCropActive) && selectionMenuAnchor != null) {
        ConstrainedSelectionActionMenu(
            anchor = selectionMenuAnchor,
            onCutSelection = onCutSelection,
            onCopySelection = onCopySelection,
            onPasteSelection = onPasteSelection,
            pasteEnabled = pasteEnabled,
            onDeleteSelection = onDeleteSelection,
            onOpenSelectedMathEmbedSource = onOpenSelectedMathEmbedSource,
            onCropImage = onCropImage,
            imageCropActive = imageCropActive,
            onCompleteImageCrop = onCompleteImageCrop,
            onCancelImageCrop = onCancelImageCrop,
        )
    }

    if (!readingModeActive && !imageCropActive && pasteMenuState != null) {
        CanvasPasteContextMenu(
            state = pasteMenuState,
            pasteEnabled = pasteEnabled,
            onPaste = onPasteFromContextMenu,
            onDismiss = onDismissPasteMenu,
        )
    }

    if (!readingModeActive) {
        RightFastScrollIndicator(
            visible = fastScrollVisible,
            progress = scrollProgress,
            documentHeightPx = state.fastScrollDocumentHeightPx,
            visibleDocumentHeightPx = state.fastScrollVisibleDocumentHeightPx,
            modifier = Modifier
                .fillMaxSize()
        )
    }

    if (!readingModeActive && showSidebarToggle && workspaceSidebarState == null) {
        CanvasSidebarToggle(
            sidebarVisible = state.sidebarVisible,
            onSidebarVisibleChange = onSidebarVisibleChange,
            activeStylusStroke = state.activeStylusStroke,
            onBoundsChanged = onSidebarToggleBoundsChanged,
        )
    }
}

@Composable
private fun BoxScope.BottomEdgePageCreationIndicator(progress: Float) {
    val safeProgress = progress.coerceIn(0f, 1f)
    val ready = safeProgress >= 1f
    AnimatedVisibility(
        visible = safeProgress > 0f,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 28.dp),
        enter = fadeIn(animationSpec = LocalLavaMotion.current.fastEffects()),
        exit = fadeOut(animationSpec = LocalLavaMotion.current.fastEffects()),
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            shadowElevation = 4.dp,
        ) {
            Column(
                modifier = Modifier
                    .width(236.dp)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        if (ready) R.string.canvas_release_to_add_page else R.string.canvas_pull_to_add_page,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (ready) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                LinearProgressIndicator(
                    progress = { safeProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.CanvasPasteContextMenu(
    state: CanvasPasteMenuState,
    pasteEnabled: Boolean,
    onPaste: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(onDismiss) { detectTapGestures(onTap = { onDismiss() }) },
    ) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val marginPx = with(density) { 8.dp.toPx() }
        val gapPx = with(density) { 8.dp.toPx() }
        val preferredAnchor = Offset(
            x = state.anchorScreen.x - menuSize.width * 0.5f,
            y = state.anchorScreen.y - menuSize.height - gapPx,
        )
        val menuOffset = constrainOverlayToViewport(
            anchor = preferredAnchor,
            overlayWidth = menuSize.width.toFloat(),
            overlayHeight = menuSize.height.toFloat(),
            viewportWidth = viewportWidthPx,
            viewportHeight = viewportHeightPx,
            margin = marginPx,
        )
        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset { androidx.compose.ui.unit.IntOffset(menuOffset.x.toInt(), menuOffset.y.toInt()) }
                .alpha(if (menuSize == IntSize.Zero) 0f else 1f)
                .onSizeChanged { menuSize = it },
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
        ) {
            Row(modifier = Modifier.padding(horizontal = 4.dp)) {
                TextButton(
                    enabled = pasteEnabled,
                    onClick = onPaste,
                ) { Text(stringResource(R.string.canvas_paste)) }
            }
        }
    }
}

@Composable
internal fun BoxScope.ConstrainedSelectionActionMenu(
    anchor: SelectionMenuAnchor,
    onCutSelection: () -> Unit,
    onCopySelection: () -> Unit,
    onPasteSelection: () -> Unit,
    pasteEnabled: Boolean,
    onDeleteSelection: () -> Unit,
    onOpenSelectedMathEmbedSource: (() -> Unit)? = null,
    onCropImage: (() -> Unit)? = null,
    imageCropActive: Boolean = false,
    onCompleteImageCrop: () -> Unit = {},
    onCancelImageCrop: () -> Unit = {},
) {
    val density = LocalDensity.current
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val marginPx = with(density) { 8.dp.toPx() }
        val gapPx = with(density) { 12.dp.toPx() }
        val menuMaxWidth = (maxWidth - 16.dp).coerceAtLeast(0.dp)
        val menuOffset = selectionMenuOffset(
            anchor = anchor,
            overlayWidth = menuSize.width.toFloat(),
            overlayHeight = menuSize.height.toFloat(),
            viewportWidth = viewportWidthPx,
            viewportHeight = viewportHeightPx,
            margin = marginPx,
            gap = gapPx,
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    androidx.compose.ui.unit.IntOffset(menuOffset.x.toInt(), menuOffset.y.toInt())
                }
                .testTag("selection-action-menu")
                .alpha(if (menuSize == IntSize.Zero) 0f else 1f)
                .onSizeChanged { menuSize = it },
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
            ) {
                FlowRow(modifier = Modifier.widthIn(max = menuMaxWidth).padding(horizontal = 4.dp)) {
                    if (imageCropActive) {
                        TextButton(onClick = onCompleteImageCrop, modifier = Modifier.testTag("image-crop-done")) {
                            Text(stringResource(R.string.canvas_crop_done))
                        }
                        TextButton(onClick = onCancelImageCrop, modifier = Modifier.testTag("image-crop-cancel")) {
                            Text(stringResource(R.string.canvas_crop_cancel))
                        }
                    } else {
                        TextButton(onClick = onCutSelection) { Text(stringResource(R.string.canvas_cut)) }
                        TextButton(onClick = onCopySelection) { Text(stringResource(R.string.canvas_copy)) }
                        TextButton(enabled = pasteEnabled, onClick = onPasteSelection) { Text(stringResource(R.string.canvas_paste)) }
                        onOpenSelectedMathEmbedSource?.let { onOpenSource ->
                            TextButton(onClick = onOpenSource) { Text(stringResource(R.string.canvas_open_source_workspace)) }
                        }
                        Row {
                            onCropImage?.let { onCrop ->
                                TextButton(onClick = onCrop, modifier = Modifier.testTag("image-crop")) {
                                    Text(stringResource(R.string.canvas_crop_picture))
                                }
                            }
                            TextButton(onClick = onDeleteSelection) { Text(stringResource(R.string.canvas_delete)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.CanvasSidebarLayer(
    state: CanvasOverlayUiState,
    currentPageId: Long?,
    sidebarVisible: Boolean,
    keepSidebarComposed: Boolean,
    sidebarMode: CanvasSidebarMode,
    onSidebarModeChange: (CanvasSidebarMode) -> Unit,
    notesContent: (@Composable () -> Unit)?,
    tasksContent: (@Composable () -> Unit)?,
    onPageSelected: (Int) -> Unit,
    onInsertPageAfter: (pageId: Long, pageIndex: Int) -> Unit,
    onDuplicatePage: (pageId: Long, pageIndex: Int) -> Unit,
    onDeletePage: (pageId: Long) -> Unit,
    onMovePageAfter: (sourcePageId: Long, sourcePageIndex: Int, targetPageId: Long, targetPageIndex: Int) -> Unit,
    onUpdatePageDefaults: (NotePageDefaults) -> Unit,
    onSwitchNoteBranch: (String) -> Unit,
    onRenameNoteBranch: (branchId: String, name: String) -> Unit,
    onDuplicateNoteBranch: (branchId: String, name: String) -> Unit,
    onDeleteNoteBranch: (branchId: String) -> Unit,
    onCreateNoteBranchFromCurrent: (String) -> Unit,
    onCreateEmptyNoteBranch: (String) -> Unit,
) {
    val motion = LocalLavaMotion.current
    AnimatedVisibility(
        visible = sidebarVisible || keepSidebarComposed,
        enter = slideInHorizontally(
            animationSpec = motion.defaultCalmSpatial(),
            initialOffsetX = { -it },
        ),
        exit = slideOutHorizontally(
            animationSpec = motion.fastCalmSpatial(),
            targetOffsetX = { -it },
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth()
                // During a drag the host keeps this content composed but hidden.
                // A normal close must remain opaque so AnimatedVisibility can show its exit motion.
                .alpha(if (keepSidebarComposed && !sidebarVisible) 0f else 1f),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (sidebarVisible) {
                    // Keep blank panel space out of the Android canvas hit path without
                    // putting a click target in front of the sidebar controls.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) { detectTapGestures(onTap = {}) },
                    )
                }
                CanvasSidebar(
                    mode = sidebarMode,
                    onModeChange = onSidebarModeChange,
                    notesContent = notesContent ?: {},
                    tasksContent = tasksContent ?: {},
                    pagesContent = {
                        if (sidebarVisible && sidebarMode == CanvasSidebarMode.Pages) {
                            PageThumbnailList(
                                pageLayout = state.pageLayout,
                                currentPageId = currentPageId,
                                drawingData = state.drawingData,
                                canvasConfig = state.canvasConfig,
                                noteId = state.noteId,
                                pageContents = state.pageContents,
                                imageObjects = state.imageObjects,
                                mathWidgets = state.mathWidgets,
                                mathRenderConfig = state.mathRenderConfig,
                                activeNoteBranchId = state.activeNoteBranchId,
                                noteContentFileStore = state.noteContentFileStore,
                                onPageSelected = onPageSelected,
                                pageDefaults = state.pageDefaults,
                                pageActionInFlight = state.pageActionInFlight,
                                onInsertPageAfter = onInsertPageAfter,
                                onDuplicatePage = onDuplicatePage,
                                onDeletePage = onDeletePage,
                                onMovePageAfter = onMovePageAfter,
                                onUpdatePageDefaults = onUpdatePageDefaults,
                            )
                        }
                    },
                branchesContent = {
                    NoteBranchSidebar(
                        branches = state.noteBranches,
                        activeBranchId = state.activeNoteBranchId,
                        branchActionInFlight = state.branchActionInFlight,
                        onSwitchBranch = onSwitchNoteBranch,
                        onRenameBranch = onRenameNoteBranch,
                        onDuplicateBranch = onDuplicateNoteBranch,
                        onDeleteBranch = onDeleteNoteBranch,
                        onCreateFromCurrent = onCreateNoteBranchFromCurrent,
                        onCreateEmpty = onCreateEmptyNoteBranch,
                    )
                    },
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.CanvasSidebarToggle(
    sidebarVisible: Boolean,
    onSidebarVisibleChange: (Boolean) -> Unit,
    activeStylusStroke: Boolean = false,
    onBoundsChanged: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
    buttonSize: androidx.compose.ui.unit.Dp = 48.dp,
) {
    val description = stringResource(R.string.canvas_toggle_sidebar)
    val motion = LocalLavaMotion.current
    val latestOnBoundsChanged = rememberUpdatedState(onBoundsChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnBoundsChanged.value(null) }
    }
    if (sidebarVisible) {
        androidx.compose.runtime.SideEffect { latestOnBoundsChanged.value(null) }
    }
    AnimatedVisibility(
        visible = !sidebarVisible,
        enter = fadeIn(animationSpec = motion.defaultEffects()),
        exit = fadeOut(animationSpec = motion.defaultEffects()),
        modifier = modifier
            .then(
                if (embedded) {
                    Modifier
                } else {
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(top = 12.dp, start = 12.dp)
                },
            )
            .then(if (sidebarVisible) Modifier.clearAndSetSemantics {} else Modifier),
    ) {
        LavaTooltip(text = description) {
            LavaIconButton(
                onClick = {
                    if (!activeStylusStroke) onSidebarVisibleChange(!sidebarVisible)
                },
                contentDescription = description,
                containerColor = if (embedded) ComposeColor.Transparent else ToolbarColors.container,
                minimumSize = buttonSize,
                modifier = Modifier
                    // Docked, the button sits on the band, without a background or an edge of its own.
                    .then(if (embedded) Modifier else Modifier.border(1.dp, ToolbarColors.outline, MaterialTheme.shapes.small))
                    .gateCanvasFingerInteraction(activeStylusStroke)
                    .onGloballyPositioned { latestOnBoundsChanged.value(it.boundsInRoot()) }
                    .automationTag(AutomationTags.canvasActionToggleSidebar),
            ) {
                Icon(Icons.AutoMirrored.Filled.ViewSidebar, contentDescription = null)
            }
        }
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
    val currentPage = currentVisiblePage(pageLayout, viewportTransform, viewportScale, viewportWidthPx, viewportHeightPx) ?: return null
    return "${currentPage.index + 1}/${pageCount.coerceAtLeast(1)}"
}

internal fun currentVisiblePage(
    pageLayout: PageLayout,
    viewportTransform: CanvasViewportTransform,
    viewportScale: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
): PageSpec? {
    if (viewportWidthPx <= 0 || viewportHeightPx <= 0) return null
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
    return visiblePages.maxByOrNull { spec ->
        val pageLeft = pageLayout.pageLeft(spec)
        val pageRight = pageLeft + spec.widthPx
        val overlapWidth = (pageRight.coerceAtMost(visibleDocumentRect.right) - pageLeft.coerceAtLeast(visibleDocumentRect.left)).coerceAtLeast(0f)
        val overlapHeight = (spec.bottomPx.coerceAtMost(visibleDocumentRect.bottom) - spec.topPx.coerceAtLeast(visibleDocumentRect.top)).coerceAtLeast(0f)
        overlapWidth * overlapHeight
    }
}

@Composable
internal fun PageThumbnailList(
    pageLayout: PageLayout?,
    currentPageId: Long?,
    drawingData: DrawingData,
    canvasConfig: CanvasConfig,
    noteId: Long,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    mathWidgets: List<MathWidget>,
    mathRenderConfig: MathRenderConfig,
    activeNoteBranchId: String,
    noteContentFileStore: NoteContentFileStore?,
    onPageSelected: (Int) -> Unit,
    pageDefaults: NotePageDefaults,
    pageActionInFlight: Boolean,
    onInsertPageAfter: (pageId: Long, pageIndex: Int) -> Unit,
    onDuplicatePage: (pageId: Long, pageIndex: Int) -> Unit,
    onDeletePage: (pageId: Long) -> Unit,
    onMovePageAfter: (sourcePageId: Long, sourcePageIndex: Int, targetPageId: Long, targetPageIndex: Int) -> Unit,
    onUpdatePageDefaults: (NotePageDefaults) -> Unit,
) {
    if (pageLayout == null) return

    val pageContentById = pageContents.associateBy { it.pageId }
    var deleteTargetId by remember { mutableStateOf<Long?>(null) }
    var editDefaults by remember { mutableStateOf(false) }
    var draggedPageId by remember { mutableStateOf<Long?>(null) }
    var dropTargetPageId by remember { mutableStateOf<Long?>(null) }
    val thumbnailBounds = remember { mutableStateMapOf<Long, androidx.compose.ui.geometry.Rect>() }

    val deleteTarget = deleteTargetId?.let(pageContentById::get)

    if (deleteTarget != null) {
        LavaDialog(
            onDismissRequest = { if (!pageActionInFlight) deleteTargetId = null },
            title = stringResource(R.string.canvas_delete_page_title),
            text = stringResource(
                if (pageLayout.pageCount == 1) {
                    R.string.canvas_delete_only_page_message
                } else {
                    R.string.canvas_delete_page_message
                },
            ),
            confirmLabel = stringResource(R.string.canvas_delete),
            confirmEnabled = !pageActionInFlight,
            dismissLabel = stringResource(R.string.canvas_cancel),
            destructive = true,
            onConfirm = {
                onDeletePage(deleteTarget.pageId)
                deleteTargetId = null
            },
        )
    }

    PageDefaultsDialog(
        visible = editDefaults,
        defaults = pageDefaults,
        enabled = !pageActionInFlight,
        onConfirm = {
            onUpdatePageDefaults(it)
            editDefaults = false
        },
        onDismiss = { editDefaults = false },
    )

    val specsById = pageLayout.pageSpecs.associateBy { it.pageId }
    androidx.compose.runtime.key(noteId, activeNoteBranchId) {
        PageThumbnailColumn(
            pageIds = pageLayout.pageSpecs.map { it.pageId }, currentPageId = currentPageId,
            header = {
                LavaCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { editDefaults = true },
                    enabled = !pageActionInFlight,
                    contentDescription = stringResource(R.string.canvas_new_page_defaults),
                ) {
                    Text(
                        text = stringResource(R.string.canvas_new_page_defaults),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        ) { pageId ->
                val spec = specsById.getValue(pageId)
                PageThumbnailItem(
                    spec = spec,
                    pageLayout = pageLayout,
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    mathWidgets = mathWidgets,
                    mathRenderConfig = mathRenderConfig,
                    activeNoteBranchId = activeNoteBranchId,
                    noteContentFileStore = noteContentFileStore,
                    onPageSelected = onPageSelected,
                    pageContent = pageContentById[spec.pageId],
                    pageActionInFlight = pageActionInFlight,
                    isDragged = draggedPageId == spec.pageId,
                    isCurrent = currentPageId == spec.pageId,
                    isDropTarget = dropTargetPageId == spec.pageId && draggedPageId != spec.pageId,
                    onBoundsChanged = { thumbnailBounds[spec.pageId] = it },
                    onDragStart = { startY ->
                        draggedPageId = spec.pageId
                        dropTargetPageId = spec.pageId
                        thumbnailBounds[spec.pageId]?.let { bounds ->
                            dropTargetPageId = nearestPageIdForY(thumbnailBounds, bounds.top + startY)
                        }
                    },
                    onDrag = { startY, dragY ->
                        thumbnailBounds[spec.pageId]?.let { bounds ->
                            dropTargetPageId = nearestPageIdForY(thumbnailBounds, bounds.top + startY + dragY)
                        }
                    },
                    onDragEnd = {
                        val sourceId = draggedPageId
                        val targetId = dropTargetPageId
                        val targetSpec = pageLayout.pageSpecById(targetId ?: -1L)
                        if (sourceId != null && targetId != null && sourceId != targetId && targetSpec != null) {
                            onMovePageAfter(sourceId, spec.index, targetId, targetSpec.index)
                        }
                        draggedPageId = null
                        dropTargetPageId = null
                    },
                    onDragCancel = {
                        draggedPageId = null
                        dropTargetPageId = null
                    },
                    onInsertAfter = { onInsertPageAfter(spec.pageId, spec.index) },
                    onDuplicate = { onDuplicatePage(spec.pageId, spec.index) },
                    onDelete = { deleteTargetId = spec.pageId },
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
    noteId: Long,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    mathWidgets: List<MathWidget>,
    mathRenderConfig: MathRenderConfig,
    activeNoteBranchId: String,
    noteContentFileStore: NoteContentFileStore?,
    onPageSelected: (Int) -> Unit,
    pageContent: PageContentData?,
    pageActionInFlight: Boolean,
    isDragged: Boolean,
    isCurrent: Boolean,
    isDropTarget: Boolean,
    onBoundsChanged: (androidx.compose.ui.geometry.Rect) -> Unit,
    onDragStart: (Float) -> Unit,
    onDrag: (startY: Float, dragY: Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onInsertAfter: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val thumbnailWidthPx = with(LocalDensity.current) { 120.dp.roundToPx() }
    val bitmapState = produceState<Bitmap?>(
        initialValue = null,
        spec,
        activeNoteBranchId,
        drawingData.contentRevision,
        imageObjects.hashCode(),
        mathWidgets.hashCode(),
        mathRenderConfig,
        thumbnailWidthPx,
    ) {
        delay(300)
        withContext(Dispatchers.Default) {
            val layout = pageLayout ?: return@withContext
            val pageSpec = layout.pageSpec(spec.index) ?: return@withContext
            val thumbnailSize = resolvePageThumbnailSize(
                thumbnailWidthPx = thumbnailWidthPx,
                pageWidthPx = pageSpec.widthPx,
                pageHeightPx = pageSpec.heightPx,
            )
            val bitmap = Bitmap.createBitmap(
                thumbnailSize.width,
                thumbnailSize.height,
                Bitmap.Config.ARGB_8888,
            )
            val canvas = Canvas(bitmap)
            try {
                val handlesByPath = linkedMapOf<String, PdfiumDocumentHandle>()
                try {
                    NotePdfPagePainter(context.applicationContext).drawPage(
                        canvas = canvas,
                        noteId = noteId,
                        drawingData = drawingData,
                        mathWidgets = mathWidgets,
                        pageLayout = layout,
                        pageSpec = pageSpec,
                        canvasConfig = canvasConfig,
                        pageContents = pageContents,
                        imageObjects = imageObjects,
                        noteContentFileStore = noteContentFileStore,
                        handlesByPath = handlesByPath,
                        outputScale = thumbnailSize.width.toFloat() / pageSpec.widthPx.coerceAtLeast(1f),
                        mathRenderConfig = mathRenderConfig,
                    )
                } finally {
                    handlesByPath.values.forEach { handle -> runCatching(handle::close) }
                }
                value = bitmap
            } catch (error: Throwable) {
                bitmap.recycle()
                if (error is CancellationException) throw error
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("page-thumbnail:${spec.pageId}")
            .semantics { selected = isCurrent }
            .onGloballyPositioned { onBoundsChanged(it.boundsInParent()) }
            .pointerInput(spec.pageId, pageActionInFlight) {
                var startY = 0f
                var accumulatedDragY = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        if (!pageActionInFlight) {
                            startY = offset.y
                            accumulatedDragY = 0f
                            onDragStart(startY)
                        }
                    },
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragCancel,
                    onDrag = { change, dragAmount ->
                        change.consume()
                        accumulatedDragY += dragAmount.y
                        onDrag(startY, accumulatedDragY)
                    },
                )
            }
            .clickable(enabled = !pageActionInFlight && !isDragged) { onPageSelected(spec.index) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(120.dp * (spec.heightPx / spec.widthPx))
                .background(ComposeColor(0xFFF0F0F0), MaterialTheme.shapes.extraSmall)
                .border(
                    if (isDropTarget || isCurrent) 3.dp else 1.dp,
                    if (isDropTarget || isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    MaterialTheme.shapes.extraSmall,
                ),
            contentAlignment = Alignment.Center
        ) {
            if (bitmapState.value != null) {
                Image(
                    bitmap = bitmapState.value!!.asImageBitmap(),
                    contentDescription = stringResource(R.string.canvas_page_thumbnail_description, spec.index + 1),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Default.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
            }
            Box(modifier = Modifier.align(Alignment.BottomEnd)) {
                var menuExpanded by remember(spec.pageId) { mutableStateOf(false) }
                LavaIconButton(
                    onClick = { menuExpanded = true },
                    enabled = !pageActionInFlight && !isDragged,
                    modifier = Modifier.automationTag("page-thumbnail-actions:${spec.pageId}"),
                    contentDescription = stringResource(R.string.canvas_page_actions),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = null)
                }
                LavaMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    actions = listOf(
                        LavaContextAction("insert-after", stringResource(R.string.canvas_insert_page_after), onInsertAfter),
                        LavaContextAction("duplicate", stringResource(R.string.canvas_duplicate), onDuplicate),
                        LavaContextAction(
                            id = "delete",
                            label = stringResource(R.string.canvas_delete),
                            onClick = onDelete,
                            destructive = true,
                            confirmation = null,
                        ),
                    ),
                )
            }
        }
        Text(
            text = stringResource(R.string.canvas_page_label, spec.index + 1),
            style = MaterialTheme.typography.labelSmall,
        )
        if (com.lavacrafter.notes.BuildConfig.DEBUG) {
            Text(
                text = buildString {
                    append("id=${spec.pageId} · ${pageContent?.pageKind} · ")
                    append("${pageContent?.pageSize?.width?.toInt()}×${pageContent?.pageSize?.height?.toInt()} · ")
                    append(pageContent?.background?.kind ?: PageBackgroundKind.BLANK)
                    pageContent?.background?.pdfSourcePageIndex?.let { append(" · pdfSource=$it") }
                },
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (isDropTarget) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

private fun nearestPageIdForY(
    bounds: Map<Long, androidx.compose.ui.geometry.Rect>,
    y: Float,
): Long? {
    return bounds.minByOrNull { (_, rect) -> kotlin.math.abs(rect.center.y - y) }?.key
}

internal fun resolvePageThumbnailSize(
    thumbnailWidthPx: Int,
    pageWidthPx: Float,
    pageHeightPx: Float,
): IntSize {
    val width = thumbnailWidthPx.coerceAtLeast(1)
    val safePageWidth = pageWidthPx.coerceAtLeast(1f)
    val safePageHeight = pageHeightPx.coerceAtLeast(1f)
    return IntSize(
        width = width,
        height = (width * safePageHeight / safePageWidth).toInt().coerceAtLeast(1),
    )
}

@Composable
internal fun PageDefaultsDialog(
    visible: Boolean,
    defaults: NotePageDefaults,
    enabled: Boolean,
    onConfirm: (NotePageDefaults) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    var widthText by remember(defaults) { mutableStateOf(defaults.defaultPageSize.width.toString()) }
    var heightText by remember(defaults) { mutableStateOf(defaults.defaultPageSize.height.toString()) }
    var selectedSizePreset by remember(defaults) {
        mutableStateOf(
            PageSizePresets.firstOrNull {
                it.width == defaults.defaultPageSize.width && it.height == defaults.defaultPageSize.height
            },
        )
    }
    var selectedKind by remember(defaults) { mutableStateOf(defaults.defaultBackground.kind) }
    val width = widthText.toFloatOrNull()
    val height = heightText.toFloatOrNull()
    val valid = width != null && height != null && width.isFinite() && height.isFinite() && width > 0f && height > 0f
    val customLabel = stringResource(R.string.canvas_custom)
    AlertDialog(
        onDismissRequest = { if (enabled) onDismiss() },
        title = { Text(stringResource(R.string.canvas_new_page_defaults)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.canvas_new_page_defaults_description))
                Text(stringResource(R.string.canvas_size), style = MaterialTheme.typography.labelLarge)
                PageSizePresets.forEach { preset ->
                    val label = stringResource(preset.labelResId)
                    TextButton(
                        onClick = {
                            selectedSizePreset = preset
                            widthText = preset.width.toString()
                            heightText = preset.height.toString()
                        },
                        enabled = enabled,
                    ) {
                        Text(
                            if (preset == selectedSizePreset) {
                                stringResource(R.string.canvas_selected_option, label)
                            } else {
                                label
                            },
                        )
                    }
                }
                TextButton(
                    onClick = { selectedSizePreset = null },
                    enabled = enabled,
                ) {
                    Text(
                        if (selectedSizePreset == null) {
                            stringResource(R.string.canvas_selected_option, customLabel)
                        } else {
                            customLabel
                        },
                    )
                }
                if (selectedSizePreset == null) {
                    OutlinedTextField(
                        value = widthText,
                        onValueChange = { widthText = it },
                        label = { Text(stringResource(R.string.canvas_default_width)) },
                        singleLine = true,
                        enabled = enabled,
                    )
                    OutlinedTextField(
                        value = heightText,
                        onValueChange = { heightText = it },
                        label = { Text(stringResource(R.string.canvas_default_height)) },
                        singleLine = true,
                        enabled = enabled,
                    )
                }
                PageTemplatePicker(selectedKind = selectedKind, enabled = enabled, onSelected = { selectedKind = it })
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.automationTag(AutomationTags.canvasActionApplyPageDefaults),
                onClick = {
                    onConfirm(
                        NotePageDefaults(
                            defaultPageSize = PageSizeData(width = requireNotNull(width), height = requireNotNull(height)),
                            defaultBackground = defaults.defaultBackground.copy(kind = selectedKind),
                        ),
                    )
                },
                enabled = enabled && valid,
            ) { Text(stringResource(R.string.canvas_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = enabled) {
                Text(stringResource(R.string.canvas_cancel))
            }
        },
    )
}

@Composable
private fun PageTemplatePicker(
    selectedKind: PageBackgroundKind,
    enabled: Boolean,
    onSelected: (PageBackgroundKind) -> Unit,
) {
    Column(modifier = Modifier.selectableGroup()) {
        Text(stringResource(R.string.canvas_template), style = MaterialTheme.typography.labelLarge)
        listOf(
            PageBackgroundKind.BLANK to R.string.canvas_template_blank,
            PageBackgroundKind.LINED to R.string.canvas_template_lined,
            PageBackgroundKind.GRID to R.string.canvas_template_graph,
            PageBackgroundKind.DOT to R.string.canvas_template_dots,
        ).forEach { (kind, labelResId) ->
            val label = stringResource(labelResId)
            TextButton(
                onClick = { onSelected(kind) },
                enabled = enabled,
                // Spoken as a radio button named by the label alone: the "✓" prefix only shows
                // the selection on screen.
                modifier = Modifier
                    .automationTag(AutomationTags.canvasPageDefaultsTemplate(kind.name.lowercase()))
                    .clearAndSetSemantics {
                        contentDescription = label
                        role = Role.RadioButton
                        selected = kind == selectedKind
                        onClick(label = label) {
                            onSelected(kind)
                            true
                        }
                        if (!enabled) disabled()
                    },
            ) {
                Text(
                    if (kind == selectedKind) {
                        stringResource(R.string.canvas_selected_option, label)
                    } else {
                        label
                    },
                )
            }
        }
    }
}

private data class PageSizePreset(
    val labelResId: Int,
    val width: Float,
    val height: Float,
)

private val PageSizePresets = listOf(
    PageSizePreset(R.string.canvas_size_a4_portrait, 794f, 1123f),
    PageSizePreset(R.string.canvas_size_a4_landscape, 1123f, 794f),
    PageSizePreset(R.string.canvas_size_us_letter_portrait, 816f, 1056f),
    PageSizePreset(R.string.canvas_size_us_letter_landscape, 1056f, 816f),
    PageSizePreset(R.string.canvas_size_us_legal_portrait, 816f, 1344f),
    PageSizePreset(R.string.canvas_size_us_legal_landscape, 1344f, 816f),
)
