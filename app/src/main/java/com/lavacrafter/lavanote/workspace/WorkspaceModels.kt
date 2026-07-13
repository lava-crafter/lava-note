package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID

const val MAX_OPEN_DOCUMENTS = 5
const val MAX_VISIBLE_PANES = 3

@JvmInline
value class PaneId(val value: String)

val ROOT_PANE_ID = PaneId("root")

data class PaneDocumentKey(val paneId: PaneId, val noteId: Long)

data class WorkspaceTabRef(val paneId: PaneId, val noteId: Long)

data class PaneBranchHistoryKey(
    val paneId: PaneId,
    val noteId: Long,
    val branchId: String,
)

enum class SplitDirection { Left, Right, Top, Bottom }

enum class SplitOrientation { Horizontal, Vertical }

sealed interface WorkspaceLayoutNode {
    data class Pane(val paneId: PaneId) : WorkspaceLayoutNode
    data class Split(
        val orientation: SplitOrientation,
        val ratio: Float,
        val first: WorkspaceLayoutNode,
        val second: WorkspaceLayoutNode,
    ) : WorkspaceLayoutNode
}

sealed interface PaneDestination {
    data object Canvas : PaneDestination
    data class MathPage(
        val workspaceId: Long,
        val workspacePageId: Long,
        val returnTarget: MathEmbedReturnTarget?,
    ) : PaneDestination
}

data class PaneDocumentViewState(
    val destination: PaneDestination = PaneDestination.Canvas,
    val activeBranchId: String = DEFAULT_NOTE_BRANCH_ID,
    val branchInitialized: Boolean = false,
    val pendingMathEmbedInsert: MathEmbedInsertPayload? = null,
    val mathRefreshToken: Long = 0L,
    val retainedPaneIdentity: Any = WorkspaceRetainedPaneState(),
)

data class WorkspaceDocument(
    val noteId: Long,
    val title: String = "笔记 $noteId",
    // A stable identity retained while a tab is open or restorable. CanvasScreen is
    // retained by the pane host under this identity, preserving document history.
    val sessionIdentity: Any = WorkspaceRetainedDocumentState(),
)

data class WorkspacePaneState(
    val paneId: PaneId,
    val tabs: List<Long> = emptyList(),
    val activeNoteId: Long? = null,
    val colorSlot: Int = 0,
)

data class WorkspaceState(
    val documents: Map<Long, WorkspaceDocument> = emptyMap(),
    val panes: Map<PaneId, WorkspacePaneState> = mapOf(
        ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID),
    ),
    val viewStates: Map<PaneDocumentKey, PaneDocumentViewState> = emptyMap(),
    val layout: WorkspaceLayoutNode = WorkspaceLayoutNode.Pane(ROOT_PANE_ID),
    val focusedPaneId: PaneId = ROOT_PANE_ID,
    val isTabBarCollapsed: Boolean = false,
)

sealed interface OpenNoteResult {
    data object Opened : OpenNoteResult
    data object Activated : OpenNoteResult
    data object MaxDocuments : OpenNoteResult
}
