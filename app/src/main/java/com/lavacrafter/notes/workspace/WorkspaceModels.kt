// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import java.util.UUID

const val MAX_OPEN_TABS = 5
const val MAX_VISIBLE_PANES = 3

@JvmInline
value class WorkspaceId(val value: String) {
    companion object {
        fun random(): WorkspaceId = WorkspaceId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class TabId(val value: String) {
    companion object {
        fun random(): TabId = TabId(UUID.randomUUID().toString())
    }
}

@JvmInline
value class PaneId(val value: String)

val ROOT_PANE_ID = PaneId("root")

data class PaneDocumentKey(val paneId: PaneId, val tabId: TabId, val noteId: Long)

data class WorkspaceTabRef(
    val workspaceId: WorkspaceId,
    val paneId: PaneId,
    val tabId: TabId,
    val noteId: Long,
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
    val readingViewports: Map<Long, ReadingPageViewportState> = emptyMap(),
    val canvasViewport: CanvasViewportSnapshot? = null,
    val mathNavigation: MathNavigationSnapshot = MathNavigationSnapshot(),
)

data class MathNavigationSnapshot(
    val lastPageId: Long? = null,
    val viewports: Map<Long, MathPageViewportSnapshot> = emptyMap(),
)

data class MathPageViewportSnapshot(
    val pageId: Long,
    val scale: Float,
    val centerX: Double,
    val centerY: Double,
    val width: Float,
    val height: Float,
) {
    fun isValid(): Boolean = pageId > 0 && scale.isFinite() && scale > 0 &&
        centerX.isFinite() && centerY.isFinite() && width.isFinite() && width > 0 &&
        height.isFinite() && height > 0
}

data class CanvasViewportSnapshot(
    val scale: Float,
    val originX: Double,
    val originY: Double,
)

data class ReadingPageViewportState(
    val pageId: Long,
    val scale: Float,
    val originX: Double,
    val originY: Double,
    val fitMode: Boolean,
)

data class WorkspaceDocument(
    val noteId: Long,
    val title: String = "",
)

data class WorkspacePaneState(
    val paneId: PaneId,
    val tabIds: List<TabId> = emptyList(),
    val activeTabId: TabId? = null,
    val colorSlot: Int = 0,
)

data class WorkspaceTabState(
    val tabId: TabId,
    val noteId: Long,
    /** Empty while it is not known; the tab bar then shows a name made from the note's id. */
    val title: String = "",
    val persistedViewState: PaneDocumentViewState = PaneDocumentViewState(),
    val tabOrderKey: Long = 0L,
    val availability: WorkspaceTabAvailability = WorkspaceTabAvailability.Available,
)

enum class WorkspaceTabAvailability { Available, InTrash }

data class WorkspaceMetadata(
    val name: String = "",
    val isPinned: Boolean = false,
    val createdAtUtcMillis: Long = System.currentTimeMillis(),
    val updatedAtUtcMillis: Long = createdAtUtcMillis,
    val lastActivatedAtUtcMillis: Long = createdAtUtcMillis,
)

data class WorkspaceState(
    val workspaceId: WorkspaceId = WorkspaceId.random(),
    val metadata: WorkspaceMetadata = WorkspaceMetadata(),
    val tabs: Map<TabId, WorkspaceTabState> = emptyMap(),
    val documents: Map<Long, WorkspaceDocument> = emptyMap(),
    val panes: Map<PaneId, WorkspacePaneState> = mapOf(
        ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID),
    ),
    val layout: WorkspaceLayoutNode = WorkspaceLayoutNode.Pane(ROOT_PANE_ID),
    val focusedPaneId: PaneId = ROOT_PANE_ID,
    val workspaceOrderKey: Long = 0L,
    /** Not used any more, as the bar is one for all workspaces ([com.lavacrafter.notes.data.AppPreferences.tabBarCollapsed]); still in the saved format. */
    val isTabBarCollapsed: Boolean = false,
)

data class WorkspaceManagerState(
    val activeWorkspaceId: WorkspaceId?,
    val workspaces: Map<WorkspaceId, WorkspaceState>,
    val globalTabCount: Int = workspaces.values.sumOf { it.tabs.size },
)

enum class OpenNoteMode {
    ActivateExisting,
    CreateNewTab,
}

sealed interface OpenNoteResult {
    data object Opened : OpenNoteResult
    data object Activated : OpenNoteResult
    data object MaxDocuments : OpenNoteResult
    data object Unavailable : OpenNoteResult
}
