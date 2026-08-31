package com.lavacrafter.notes.workspace.ui

import android.view.MotionEvent
import android.util.Log
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import kotlin.math.roundToInt
import com.lavacrafter.notes.R
import com.lavacrafter.notes.canvas.input.StylusInputPolicy
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitOrientation
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode
import com.lavacrafter.notes.workspace.WorkspaceLayoutPath
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

@Composable
internal fun WorkspaceLayoutHost(
    node: WorkspaceLayoutNode,
    path: WorkspaceLayoutPath,
    state: WorkspaceState,
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    noteDao: NoteDao,
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onPreviewPathUpdated: (Long, String?) -> Unit,
    onPaneBounds: (PaneId, Rect) -> Unit,
    onDragStart: (Long, String, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    workspaceSidebarState: CanvasSidebarHostState,
    workspaceToolbarBounds: Rect?,
    onWorkspaceToolbarBoundsChanged: (Rect?) -> Unit,
    onWorkspaceChromeContent: (PaneId, CanvasHostedChromeContent?) -> Unit,
    onWorkspaceSidebarContent: (PaneId, CanvasSidebarContent?) -> Unit,
    readingTabId: TabId? = null,
    onReadingModeChanged: (TabId, Boolean) -> Unit = { _, _ -> },
) {
    when (node) {
        is WorkspaceLayoutNode.Pane -> WorkspacePaneHost(
            node.paneId, state, workspaceViewModel, strokeManager, contentRepository, appPreferences,
            noteDao, folders, notes, selectedFolderId, onFolderSelected, onPreviewPathUpdated,
            onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
            workspaceSidebarState, workspaceToolbarBounds, onWorkspaceToolbarBoundsChanged,
            onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged,
        )
        is WorkspaceLayoutNode.Split -> {
            val first: @Composable BoxScope.() -> Unit = {
                WorkspaceLayoutHost(
                    node.first, WorkspaceLayoutPath(path.childIndices + 0), state, workspaceViewModel,
                    strokeManager, contentRepository, appPreferences, noteDao, folders, notes, selectedFolderId,
                    onFolderSelected, onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                    workspaceSidebarState, workspaceToolbarBounds, onWorkspaceToolbarBoundsChanged,
                    onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged,
                )
            }
            val second: @Composable BoxScope.() -> Unit = {
                WorkspaceLayoutHost(
                    node.second, WorkspaceLayoutPath(path.childIndices + 1), state, workspaceViewModel,
                    strokeManager, contentRepository, appPreferences, noteDao, folders, notes, selectedFolderId,
                    onFolderSelected, onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                    workspaceSidebarState, workspaceToolbarBounds, onWorkspaceToolbarBoundsChanged,
                    onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged,
                )
            }
            WorkspaceSplitContainer(
                orientation = node.orientation,
                ratio = node.ratio,
                onDeltaPx = { deltaPx, extentPx ->
                    workspaceViewModel.updateSplitRatio(
                        path,
                        node.ratio + deltaPx / extentPx.coerceAtLeast(1f),
                    )
                },
                first = first,
                second = second,
            )
        }
    }
}

@Composable
internal fun WorkspaceSplitContainer(
    orientation: SplitOrientation,
    ratio: Float,
    onDeltaPx: (deltaPx: Float, extentPx: Float) -> Unit,
    first: @Composable BoxScope.() -> Unit,
    second: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val extentPx = with(density) {
            if (orientation == SplitOrientation.Horizontal) maxWidth.toPx() else maxHeight.toPx()
        }
        val geometry = resolveWorkspaceSplitGeometry(extentPx, ratio)
        val handleOffsetPx = (geometry.boundaryPx - with(density) { 24.dp.toPx() }).roundToInt()
        val horizontal = orientation == SplitOrientation.Horizontal
        val currentBoundaryPx by androidx.compose.runtime.rememberUpdatedState(geometry.boundaryPx)
        val currentOnDelta by androidx.compose.runtime.rememberUpdatedState(onDeltaPx)
        val currentExtentPx by rememberUpdatedState(extentPx)
        val resizeHitHalfExtentPx = with(density) { 24.dp.toPx() }
        val rawPointersByPointerId = remember { mutableMapOf<Long, WorkspaceSplitRawPointer>() }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInteropFilter { event ->
                    recordWorkspaceSplitRawPointers(event, rawPointersByPointerId)
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(event)) {
                        Log.d(
                            LONG_NOTE_INK_EXPERIMENT_TAG,
                            "workspaceInput: stage=splitRaw orientation=$orientation ratio=$ratio " +
                                "boundary=${geometry.boundaryPx} extent=$extentPx consume=false " +
                                WorkspaceInputTrace.eventSummary(event),
                        )
                    }
                    false
                }
                .pointerInput(orientation) {
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val rawPointer = rawPointersByPointerId[down.id.value]
                        val resizeCandidate = isWorkspaceSplitResizeStart(
                                pointerType = down.type,
                                position = down.position,
                                horizontal = horizontal,
                                boundaryPx = currentBoundaryPx,
                                hitHalfExtentPx = resizeHitHalfExtentPx,
                                rawToolType = rawPointer?.toolType ?: MotionEvent.TOOL_TYPE_UNKNOWN,
                            )
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                            Log.d(
                                LONG_NOTE_INK_EXPERIMENT_TAG,
                                "workspaceInput: stage=splitDecision stream=${rawPointer?.streamId ?: "untracked"} " +
                                    "pointerId=${down.id.value} pointerType=${down.type} rawTool=${rawPointer?.toolType} " +
                                    "position=${down.position} boundary=$currentBoundaryPx hitHalf=$resizeHitHalfExtentPx " +
                                    "resizeCandidate=$resizeCandidate consume=$resizeCandidate",
                            )
                        }
                        if (!resizeCandidate) {
                            rawPointersByPointerId.remove(down.id.value)
                            return@awaitEachGesture
                        }

                        try {
                            down.consume()
                            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                                Log.d(
                                    LONG_NOTE_INK_EXPERIMENT_TAG,
                                    "workspaceInput: stage=splitResize phase=start stream=${rawPointer?.streamId ?: "untracked"} " +
                                        "pointerId=${down.id.value} orientation=$orientation",
                                )
                            }
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: break
                                if (change.changedToUpIgnoreConsumed()) break
                                val delta = change.positionChange()
                                if (delta != Offset.Zero) {
                                    change.consume()
                                    currentOnDelta(
                                        if (horizontal) delta.x else delta.y,
                                        currentExtentPx,
                                    )
                                }
                            }
                        } finally {
                            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                                Log.d(
                                    LONG_NOTE_INK_EXPERIMENT_TAG,
                                    "workspaceInput: stage=splitResize phase=end stream=${rawPointer?.streamId ?: "untracked"} " +
                                        "pointerId=${down.id.value}",
                                )
                            }
                            rawPointersByPointerId.remove(down.id.value)
                        }
                    }
                },
        ) {
            if (horizontal) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(ratio).fillMaxHeight(), content = first)
                    Box(Modifier.weight(1f - ratio).fillMaxHeight(), content = second)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(ratio).fillMaxWidth(), content = first)
                    Box(Modifier.weight(1f - ratio).fillMaxWidth(), content = second)
                }
            }

            WorkspaceSplitDivider(
                horizontal = horizontal,
                keyboardStepPx = geometry.keyboardStepPx,
                onDelta = { deltaPx -> onDeltaPx(deltaPx, extentPx) },
                modifier = Modifier.offset {
                    if (orientation == SplitOrientation.Horizontal) {
                        IntOffset(handleOffsetPx, 0)
                    } else {
                        IntOffset(0, handleOffsetPx)
                    }
                },
            )
        }
    }
}

internal fun isWorkspaceSplitResizeStart(
    pointerType: PointerType,
    position: Offset,
    horizontal: Boolean,
    boundaryPx: Float,
    hitHalfExtentPx: Float,
    rawToolType: Int? = null,
): Boolean {
    if (StylusInputPolicy.isStylusLike(pointerType)) return false
    if (pointerType != PointerType.Touch && pointerType != PointerType.Mouse) return false
    if (rawToolType != null && !isWorkspaceSplitResizeRawToolAllowed(rawToolType)) return false
    val axisPosition = if (horizontal) position.x else position.y
    return kotlin.math.abs(axisPosition - boundaryPx) <= hitHalfExtentPx
}

internal fun isWorkspaceSplitResizeRawToolAllowed(rawToolType: Int): Boolean {
    if (StylusInputPolicy.isStylusLike(rawToolType)) return false
    return rawToolType == MotionEvent.TOOL_TYPE_FINGER || rawToolType == MotionEvent.TOOL_TYPE_MOUSE
}

private data class WorkspaceSplitRawPointer(
    val toolType: Int,
    val streamId: String,
)

private fun recordWorkspaceSplitRawPointers(
    event: MotionEvent,
    pointersByPointerId: MutableMap<Long, WorkspaceSplitRawPointer>,
) {
    when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> pointersByPointerId.clear()
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
            pointersByPointerId.clear()
            return
        }
    }

    for (pointerIndex in 0 until event.pointerCount) {
        pointersByPointerId[event.getPointerId(pointerIndex).toLong()] = WorkspaceSplitRawPointer(
            toolType = event.getToolType(pointerIndex),
            streamId = WorkspaceInputTrace.streamId(event),
        )
    }

    if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
        val actionIndex = event.actionIndex
        if (actionIndex in 0 until event.pointerCount) {
            pointersByPointerId.remove(event.getPointerId(actionIndex).toLong())
        }
    }
}

@Composable
private fun WorkspaceSplitDivider(
    horizontal: Boolean,
    keyboardStepPx: Float,
    onDelta: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    val resizeDescription = stringResource(R.string.workspace_resize_split)
    Box(
        Modifier
            .then(
                if (horizontal) {
                    Modifier.fillMaxHeight().width(48.dp)
                } else {
                    Modifier.fillMaxWidth().height(48.dp)
                },
            )
            .then(modifier)
            .drawBehind {
                if (horizontal) {
                    drawRect(
                        color = dividerColor,
                        topLeft = Offset(size.width / 2f - 0.5f, 0f),
                        size = androidx.compose.ui.geometry.Size(1f, size.height),
                    )
                } else {
                    drawRect(
                        color = dividerColor,
                        topLeft = Offset(0f, size.height / 2f - 0.5f),
                        size = androidx.compose.ui.geometry.Size(size.width, 1f),
                    )
                }
            }
            .focusable()
            .lavaFocusIndicator()
            .semantics {
                contentDescription = resizeDescription
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    false
                } else {
                    val delta = when {
                        horizontal && event.key == Key.DirectionLeft -> -keyboardStepPx
                        horizontal && event.key == Key.DirectionRight -> keyboardStepPx
                        !horizontal && event.key == Key.DirectionUp -> -keyboardStepPx
                        !horizontal && event.key == Key.DirectionDown -> keyboardStepPx
                        else -> null
                    }
                    delta?.let {
                        onDelta(it)
                        true
                    } ?: false
                }
            }
    )
}
