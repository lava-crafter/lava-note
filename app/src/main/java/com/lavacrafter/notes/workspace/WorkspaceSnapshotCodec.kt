// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf

private const val WORKSPACE_SNAPSHOT_VERSION = 3

@Serializable
internal data class WorkspaceSnapshotDto(
    val schemaVersion: Int = WORKSPACE_SNAPSHOT_VERSION,
    val workspaceId: String,
    val name: String,
    val isPinned: Boolean,
    val createdAtUtcMillis: Long,
    val updatedAtUtcMillis: Long,
    val lastActivatedAtUtcMillis: Long,
    val workspaceOrderKey: Long,
    val focusedPaneId: String,
    val layout: WorkspaceLayoutDto,
    val panes: List<WorkspacePaneDto>,
    val tabs: List<WorkspaceTabDto>,
)

@Serializable
internal sealed interface WorkspaceLayoutDto {
    @Serializable
    @SerialName("pane")
    data class Pane(val paneId: String) : WorkspaceLayoutDto

    @Serializable
    @SerialName("split")
    data class Split(
        val orientation: String,
        val ratio: Float,
        val first: WorkspaceLayoutDto,
        val second: WorkspaceLayoutDto,
    ) : WorkspaceLayoutDto
}

@Serializable
internal data class WorkspacePaneDto(
    val paneId: String,
    val tabIds: List<String>,
    val activeTabId: String?,
    val colorSlot: Int,
)

@Serializable
internal data class WorkspaceTabDto(
    val tabId: String,
    val noteId: Long,
    val title: String,
    val tabOrderKey: Long,
    val viewState: WorkspaceTabViewStateDto,
    val availability: String = WorkspaceTabAvailability.Available.name,
)

@Serializable
internal data class WorkspaceTabViewStateDto(
    val activeBranchId: String = DEFAULT_NOTE_BRANCH_ID,
    val branchInitialized: Boolean = false,
    val destination: String = "canvas",
    val mathWorkspaceId: Long? = null,
    val mathWorkspacePageId: Long? = null,
    val readingViewports: List<ReadingPageViewportDto> = emptyList(),
    val canvasViewport: CanvasViewportDto? = null,
    val lastMathPageId: Long? = null,
    val mathViewports: List<MathPageViewportDto> = emptyList(),
)

@Serializable
internal data class MathPageViewportDto(
    val pageId: Long,
    val scale: Float,
    val centerX: Double,
    val centerY: Double,
    val width: Float,
    val height: Float,
)

@Serializable
internal data class ReadingPageViewportDto(
    val pageId: Long,
    val scale: Float,
    val originX: Double,
    val originY: Double,
    val fitMode: Boolean,
)

@Serializable
internal data class CanvasViewportDto(
    val scale: Float,
    val originX: Double,
    val originY: Double,
)

internal object WorkspaceSnapshotCodec {
    @OptIn(ExperimentalSerializationApi::class)
    private val proto = ProtoBuf { encodeDefaults = false }

    @OptIn(ExperimentalSerializationApi::class)
    fun encode(state: WorkspaceState): ByteArray = proto.encodeToByteArray(
        WorkspaceSnapshotDto.serializer(),
        state.toDto(),
    )

    @OptIn(ExperimentalSerializationApi::class)
    fun decode(bytes: ByteArray): WorkspaceState? = runCatching {
        val dto = proto.decodeFromByteArray(WorkspaceSnapshotDto.serializer(), bytes)
        if (dto.schemaVersion > WORKSPACE_SNAPSHOT_VERSION) return null
        dto.toState()
    }.getOrNull()

    @OptIn(ExperimentalSerializationApi::class)
    fun encodeTabViewState(state: PaneDocumentViewState): ByteArray =
        proto.encodeToByteArray(WorkspaceTabViewStateDto.serializer(), state.toDto())

    @OptIn(ExperimentalSerializationApi::class)
    fun decodeTabViewState(bytes: ByteArray): PaneDocumentViewState? {
        return runCatching {
            proto.decodeFromByteArray(WorkspaceTabViewStateDto.serializer(), bytes).toState()
        }.getOrNull()
    }

    private fun WorkspaceState.toDto() = WorkspaceSnapshotDto(
        workspaceId = workspaceId.value,
        name = metadata.name,
        isPinned = metadata.isPinned,
        createdAtUtcMillis = metadata.createdAtUtcMillis,
        updatedAtUtcMillis = metadata.updatedAtUtcMillis,
        lastActivatedAtUtcMillis = metadata.lastActivatedAtUtcMillis,
        workspaceOrderKey = workspaceOrderKey,
        focusedPaneId = focusedPaneId.value,
        layout = layout.toDto(),
        panes = panes.values.map { pane ->
            WorkspacePaneDto(pane.paneId.value, pane.tabIds.map { it.value }, pane.activeTabId?.value, pane.colorSlot)
        },
        tabs = tabs.values.map { tab ->
            WorkspaceTabDto(
                tab.tabId.value,
                tab.noteId,
                tab.title,
                tab.tabOrderKey,
                tab.persistedViewState.toDto(),
                tab.availability.name,
            )
        },
    )

    private fun WorkspaceSnapshotDto.toState(): WorkspaceState {
        val restoredTabs = tabs.associate { dto ->
            val id = TabId(dto.tabId)
            id to WorkspaceTabState(
                id,
                dto.noteId,
                dto.title,
                dto.viewState.toState(),
                dto.tabOrderKey,
                runCatching { WorkspaceTabAvailability.valueOf(dto.availability) }
                    .getOrDefault(WorkspaceTabAvailability.Available),
            )
        }
        val restoredPanes = panes.mapNotNull { dto ->
            val paneId = PaneId(dto.paneId)
            val validTabs = dto.tabIds.map(::TabId).filter(restoredTabs::containsKey)
            paneId to WorkspacePaneState(
                paneId = paneId,
                tabIds = validTabs,
                activeTabId = dto.activeTabId?.let(::TabId)?.takeIf(validTabs::contains),
                colorSlot = dto.colorSlot,
            )
        }.toMap().ifEmpty { mapOf(ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID)) }
        val restoredLayout = layout.toState().takeIf { node ->
            node.leafPaneIdsInVisualOrder().toSet() == restoredPanes.keys
        } ?: WorkspaceLayoutNode.Pane(restoredPanes.keys.first())
        val documents = restoredTabs.values.groupBy { it.noteId }.mapValues { (noteId, values) ->
            WorkspaceDocument(noteId, values.first().title)
        }
        return WorkspaceState(
            workspaceId = WorkspaceId(workspaceId),
            metadata = WorkspaceMetadata(name, isPinned, createdAtUtcMillis, updatedAtUtcMillis, lastActivatedAtUtcMillis),
            tabs = restoredTabs,
            documents = documents,
            panes = restoredPanes,
            layout = restoredLayout,
            focusedPaneId = PaneId(focusedPaneId).takeIf(restoredPanes::containsKey) ?: restoredPanes.keys.first(),
            workspaceOrderKey = workspaceOrderKey,
        )
    }

    private fun WorkspaceLayoutNode.toDto(): WorkspaceLayoutDto = when (this) {
        is WorkspaceLayoutNode.Pane -> WorkspaceLayoutDto.Pane(paneId.value)
        is WorkspaceLayoutNode.Split -> WorkspaceLayoutDto.Split(
            orientation.name,
            ratio,
            first.toDto(),
            second.toDto(),
        )
    }

    private fun WorkspaceLayoutDto.toState(): WorkspaceLayoutNode = when (this) {
        is WorkspaceLayoutDto.Pane -> WorkspaceLayoutNode.Pane(PaneId(paneId))
        is WorkspaceLayoutDto.Split -> WorkspaceLayoutNode.Split(
            orientation = runCatching { SplitOrientation.valueOf(orientation) }.getOrDefault(SplitOrientation.Horizontal),
            ratio = ratio.coerceIn(0.1f, 0.9f),
            first = first.toState(),
            second = second.toState(),
        )
    }

    private fun PaneDocumentViewState.toDto(): WorkspaceTabViewStateDto = when (val target = destination) {
        PaneDestination.Canvas -> WorkspaceTabViewStateDto(activeBranchId, branchInitialized)
        is PaneDestination.MathPage -> WorkspaceTabViewStateDto(
            activeBranchId,
            branchInitialized,
            destination = "math",
            mathWorkspaceId = target.workspaceId,
            mathWorkspacePageId = target.workspacePageId,
        )
    }.let { dto -> dto.copy(
            readingViewports = readingViewports.values.map { ReadingPageViewportDto(it.pageId, it.scale, it.originX, it.originY, it.fitMode) },
            canvasViewport = canvasViewport?.toDto(),
            lastMathPageId = mathNavigation.lastPageId,
            mathViewports = mathNavigation.viewports.values.map {
                MathPageViewportDto(it.pageId, it.scale, it.centerX, it.centerY, it.width, it.height)
            },
        ) }

    private fun WorkspaceTabViewStateDto.toState(): PaneDocumentViewState = PaneDocumentViewState(
        destination = if (destination == "math" && mathWorkspaceId != null && mathWorkspacePageId != null) {
            PaneDestination.MathPage(mathWorkspaceId, mathWorkspacePageId, null)
        } else PaneDestination.Canvas,
        activeBranchId = activeBranchId,
        branchInitialized = branchInitialized,
        readingViewports = readingViewports.associate { dto ->
            dto.pageId to ReadingPageViewportState(dto.pageId, dto.scale, dto.originX, dto.originY, dto.fitMode)
        },
        canvasViewport = canvasViewport?.toSnapshotOrNull(),
        mathNavigation = MathNavigationSnapshot(
            lastPageId = lastMathPageId?.takeIf { it > 0 },
            viewports = mathViewports.mapNotNull {
                MathPageViewportSnapshot(it.pageId, it.scale, it.centerX, it.centerY, it.width, it.height)
                    .takeIf(MathPageViewportSnapshot::isValid)
            }.associateBy(MathPageViewportSnapshot::pageId),
        ),
    )

    private fun CanvasViewportSnapshot.toDto() = CanvasViewportDto(scale, originX, originY)

    private fun CanvasViewportDto.toSnapshotOrNull(): CanvasViewportSnapshot? {
        if (!scale.isFinite() || scale <= 0f || !originX.isFinite() || !originY.isFinite()) return null
        return CanvasViewportSnapshot(scale, originX, originY)
    }
}
