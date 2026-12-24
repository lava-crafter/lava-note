// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.border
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
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color as ComposeColor
import com.lavacrafter.notes.ui.toolbar.ToolbarColors
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
import com.lavacrafter.notes.data.NoteDocumentReader
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.ui.toolbar.RightFastScrollIndicator
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton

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
    /** Pages whose content [drawingData], [imageObjects] and [mathWidgets] hold. */
    val loadedPageIds: Set<Long>,
    /** Asked when needed, where [loadedPageIds] is from the last composition. */
    val isPageLoaded: (Long) -> Boolean,
    /** Reads the pages that are not loaded, for their thumbnails. */
    val pageReader: NoteDocumentReader?,
    val mathRefreshToken: Long,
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
            loadedPageIds: Set<Long>,
            isPageLoaded: (Long) -> Boolean,
            pageReader: NoteDocumentReader?,
            mathRefreshToken: Long,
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
                loadedPageIds = loadedPageIds,
                isPageLoaded = isPageLoaded,
                pageReader = pageReader,
                mathRefreshToken = mathRefreshToken,
            )
        }
    }
}

@Composable
internal fun BoxScope.CanvasOverlayLayer(
    state: CanvasOverlayUiState,
    /** The workspace's tab bar over the canvas, which the menus stay clear of. */
    tabsBoundsPx: Rect? = null,
    fastScrollTopPx: Float = 0f,
    pasteMenuState: CanvasPasteMenuState?,
    onPasteFromContextMenu: () -> Unit,
    onDismissPasteMenu: () -> Unit,
    onCutSelection: () -> Unit,
    onCopySelection: () -> Unit,
    onPasteSelection: () -> Unit,
    pasteEnabled: Boolean,
    onDeleteSelection: () -> Unit,
    onOpenSelectedMathEmbedSource: (() -> Unit)? = null,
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
    sidebarNote: CanvasSidebarNote? = null,
    noteActions: CanvasNoteActions = CanvasNoteActions(),
    readingModeActive: Boolean = false,
    workspaceSidebarState: CanvasSidebarHostState? = null,
    onWorkspaceSidebarContent: (CanvasSidebarContent?) -> Unit = {},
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
    val currentPage = pageLayout?.let {
        currentVisiblePage(it, viewportTransform, viewportScale, viewportSize.width.toFloat(), viewportSize.height.toFloat())
    }
    // The workspace hosts the sidebar: each pane registers its content and the focused pane's is shown.
    if (workspaceSidebarState != null) {
        val sidebarContent: CanvasSidebarContent = {
            CanvasSidebarLayer(
                state = state,
                currentPage = currentPage,
                note = sidebarNote,
                noteActions = noteActions,
                onCloseSidebar = { workspaceSidebarState.close(SidebarCloseReason.OtherPanel) },
                holdsToggle = workspaceSidebarState.holdsToggle,
                onToggleClose = { workspaceSidebarState.close(SidebarCloseReason.Toggle) },
                sidebarVisible = workspaceSidebarState.visible,
                sidebarMode = workspaceSidebarState.mode,
                onSidebarModeChange = { mode -> workspaceSidebarState.mode = mode },
                showingBranches = workspaceSidebarState.showingBranches,
                onShowingBranchesChange = { workspaceSidebarState.showingBranches = it },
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
        val hostedSidebarContent = rememberHostedSidebarContent(sidebarContent)
        DisposableEffect(hostedSidebarContent) {
            onWorkspaceSidebarContent(hostedSidebarContent)
            onDispose { onWorkspaceSidebarContent(null) }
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
            covered = tabsBoundsPx,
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
            covered = tabsBoundsPx,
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
            topPx = fastScrollTopPx,
            modifier = Modifier
                .fillMaxSize()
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
    covered: Rect? = null,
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
            covered = covered,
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
    covered: Rect? = null,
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
            covered = covered,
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

/**
 * The content a pane hands to the workspace's frame: one instance for the pane's lifetime, which
 * shows [content] as of the pane's latest recomposition. [content] is the same lambda instance on
 * every recomposition (the compiler swaps its body), and relying on that swap alone left the open
 * sidebar's page list as it was when it opened. So every recomposition of the pane reaches the
 * frame through a state that never compares equal.
 */
@Composable
internal fun rememberHostedSidebarContent(content: CanvasSidebarContent): CanvasSidebarContent {
    val latest = remember { mutableStateOf(content, neverEqualPolicy()) }
    latest.value = content
    return remember { { latest.value(this) } }
}

/** The sidebar's content for one pane; the workspace's frame draws the surface around it and animates it. */
@Composable
internal fun CanvasSidebarLayer(
    state: CanvasOverlayUiState,
    currentPage: PageSpec?,
    note: CanvasSidebarNote?,
    noteActions: CanvasNoteActions,
    onCloseSidebar: () -> Unit,
    holdsToggle: Boolean,
    onToggleClose: () -> Unit,
    sidebarVisible: Boolean,
    sidebarMode: CanvasSidebarMode,
    onSidebarModeChange: (CanvasSidebarMode) -> Unit,
    showingBranches: Boolean,
    onShowingBranchesChange: (Boolean) -> Unit,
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
    val pageNumber = currentPage?.let { it.index + 1 }
    val branchName = state.noteBranches.firstOrNull { it.branchId == state.activeNoteBranchId }?.displayName
    val showBranches = {
        onSidebarModeChange(CanvasSidebarMode.Pages)
        onShowingBranchesChange(true)
    }
    CanvasSidebar(
        mode = sidebarMode,
        onModeChange = onSidebarModeChange,
        header = { compact ->
            if (note != null) {
                CanvasSidebarHeader(
                    note = note,
                    currentPageNumber = pageNumber,
                    pageCount = state.pageCount,
                    branchName = branchName,
                    onShowBranches = showBranches,
                    actions = noteActions,
                    onCloseSidebar = onCloseSidebar,
                    compact = compact,
                    besideToggle = holdsToggle,
                )
            }
        },
        pageRow = { if (note != null) CanvasSidebarPageRow(pageNumber, state.pageCount, branchName, showBranches) },
        toggle = if (holdsToggle) {
            {
                CanvasSidebarToggle(
                    sidebarVisible = sidebarVisible,
                    onSidebarVisibleChange = { onToggleClose() },
                    embedded = true,
                    inCard = true,
                    // Closing, the card still slides out with its button while the floating one is back.
                    inUse = sidebarVisible,
                )
            }
        } else {
            null
        },
        showingBranches = showingBranches,
        onShowingBranchesChange = onShowingBranchesChange,
        notesContent = notesContent ?: {},
        tasksContent = tasksContent ?: {},
        pagesContent = {
            if (sidebarVisible && sidebarMode == CanvasSidebarMode.Pages) {
                PageThumbnailList(
                    source = state.pageLayout?.let { pageLayout ->
                        PageThumbnailSource(
                            noteId = state.noteId,
                            branchId = state.activeNoteBranchId,
                            pageLayout = pageLayout,
                            pageContents = state.pageContents,
                            loadedPageIds = state.loadedPageIds,
                            isStillLoaded = state.isPageLoaded,
                            drawingData = state.drawingData,
                            imageObjects = state.imageObjects,
                            mathWidgets = state.mathWidgets,
                            mathRenderConfig = state.mathRenderConfig,
                            canvasConfig = state.canvasConfig,
                            noteContentFileStore = state.noteContentFileStore,
                            reader = state.pageReader,
                            storageRefreshKey = state.mathRefreshToken,
                        )
                    },
                    currentPageId = currentPage?.pageId,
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

/** Where the sidebar button sits when it floats over the page, and its size. */
internal object CanvasSidebarToggleDefaults {
    val inset = 12.dp
    val size = 48.dp
}

/**
 * Opens and closes the sidebar; it stays in place, selected, while the sidebar is open. Not [inUse],
 * the button of the sidebar's card lies over it, or it slides out with that card: it is not there for
 * accessibility and focus, and one that floats is not drawn, or it would show around the card's corner.
 * [inCard], it has no selected background, which the card's corner would cut.
 */
@Composable
internal fun BoxScope.CanvasSidebarToggle(
    sidebarVisible: Boolean,
    onSidebarVisibleChange: (Boolean) -> Unit,
    activeStylusStroke: Boolean = false,
    onBoundsChanged: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
    buttonSize: androidx.compose.ui.unit.Dp = CanvasSidebarToggleDefaults.size,
    inUse: Boolean = true,
    inCard: Boolean = false,
) {
    val description = stringResource(R.string.canvas_toggle_sidebar)
    val latestOnBoundsChanged = rememberUpdatedState(onBoundsChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnBoundsChanged.value(null) }
    }
    Box(
        modifier = modifier.then(
            if (embedded) {
                Modifier
            } else {
                Modifier
                    .align(Alignment.TopStart)
                    .padding(top = CanvasSidebarToggleDefaults.inset, start = CanvasSidebarToggleDefaults.inset)
            },
        ).then(if (inUse) Modifier else Modifier.alpha(if (inCard) 1f else 0f).focusProperties { canFocus = false }.clearAndSetSemantics {}),
    ) {
        LavaTooltip(text = description) {
            LavaSelectableIconButton(
                selected = sidebarVisible,
                onClick = {
                    if (!activeStylusStroke) onSidebarVisibleChange(!sidebarVisible)
                },
                contentDescription = description,
                containerColor = if (embedded) ComposeColor.Transparent else ToolbarColors.container,
                contentColor = ToolbarColors.content,
                minimumSize = buttonSize,
                // Neutral like the toolbar's selected tool.
                selectedContainerColor = if (inCard) ComposeColor.Transparent else ToolbarColors.selectedContainer,
                selectedBorderColor = ComposeColor.Transparent,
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
