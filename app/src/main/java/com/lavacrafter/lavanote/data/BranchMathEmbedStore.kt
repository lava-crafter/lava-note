package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.isWorkspaceWidgetForMathPage
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class BranchMathEmbedStore(
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "BranchMathEmbedStore"
    }

    fun readWidgets(noteId: Long, branchId: String): List<MathWidget> {
        val file = fileStore.branchMathEmbedFile(noteId, branchId)
        if (!file.exists()) return emptyList()
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                val widgets = proto.decodeFromByteArray(MathSnapshot.serializer(), input.readBytes())
                    .widgets
                    .map { it.toMathWidget() }
                    .filterNot { it.isWorkspaceWidgetForMathPage() }
                ensureNextMathWidgetIdAtLeast((widgets.maxOfOrNull { it.id } ?: 0L) + 1L)
                ensureNextMathDependencyGroupIdAtLeast(
                    (widgets.mapNotNull { it.dependency?.groupId }.maxOrNull() ?: 0L) + 1L
                )
                widgets
            }
        } catch (t: Throwable) {
            Log.w(TAG, "readWidgets failed noteId=$noteId branchId=$branchId", t)
            emptyList()
        }
    }

    fun writeWidgets(noteId: Long, branchId: String, widgets: List<MathWidget>) {
        fileStore.ensureBranchDir(noteId, branchId)
        writeSnapshotAtomically(
            fileStore.branchMathEmbedFile(noteId, branchId),
            MathSnapshot(widgets = widgets.filterNot { it.isWorkspaceWidgetForMathPage() }.map { it.toSnapshot() }),
        )
    }

    fun initializeEmptyBranch(noteId: Long, branchId: String) {
        writeWidgets(noteId, branchId, emptyList())
    }

    fun deletePageElements(noteId: Long, branchId: String, pageId: Long) {
        writeWidgets(noteId, branchId, readWidgets(noteId, branchId).filterNot { it.notePageId == pageId })
    }

    fun referencesWorkspacePage(
        noteId: Long,
        branchId: String,
        workspaceId: Long,
        workspacePageId: Long? = null,
    ): List<MathWidget> {
        return readWidgets(noteId, branchId).filter { widget ->
            widget.workspaceId == workspaceId && (workspacePageId == null || widget.workspacePageId == workspacePageId)
        }
    }

    fun deleteWorkspaceReferences(
        noteId: Long,
        branchId: String,
        workspaceId: Long,
        workspacePageId: Long? = null,
    ) {
        writeWidgets(noteId, branchId, readWidgets(noteId, branchId).filterNot { widget ->
            widget.workspaceId == workspaceId && (workspacePageId == null || widget.workspacePageId == workspacePageId)
        })
    }

    fun copyPageElements(
        noteId: Long,
        branchId: String,
        sourcePageId: Long,
        targetPageId: Long,
        targetPageIndex: Int,
    ) {
        val existing = readWidgets(noteId, branchId)
        val copied = existing.filter { it.notePageId == sourcePageId }.map { widget ->
            widget.copy(
                id = nextMathWidgetId(),
                notePageId = targetPageId,
                pageIndex = notePageIndexToStoredMathPageIndex(targetPageIndex),
            )
        }
        writeWidgets(noteId, branchId, existing + copied)
    }

    fun remapForBranchCopy(
        widgets: List<MathWidget>,
        sourcePages: List<PageContentData>,
        pageIdMap: Map<Long, Long>,
    ): List<MathWidget> {
        val sourcePageIdByIndex = sourcePages.associate { it.pageIndex to it.pageId }
        val targetIndexById = sourcePages.mapNotNull { page ->
            pageIdMap[page.pageId]?.let { targetId -> targetId to page.pageIndex }
        }.toMap()
        return widgets.mapNotNull { widget ->
            val sourcePageId = widget.notePageId
                ?: widget.notePageIndexForCanvas()?.let(sourcePageIdByIndex::get)
                ?: return@mapNotNull null
            val targetPageId = pageIdMap[sourcePageId] ?: return@mapNotNull null
            val targetPageIndex = targetIndexById[targetPageId] ?: return@mapNotNull null
            widget.copy(
                notePageId = targetPageId,
                pageIndex = notePageIndexToStoredMathPageIndex(targetPageIndex),
            )
        }
    }

    private fun writeSnapshotAtomically(file: File, snapshot: MathSnapshot) {
        val parent = file.parentFile ?: throw IOException("math embed file missing parent directory")
        parent.mkdirs()
        val temp = File(parent, "${file.name}.tmp")
        val backup = File(parent, "${file.name}.bak")
        backup.delete()
        GZIPOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { output ->
            output.write(proto.encodeToByteArray(MathSnapshot.serializer(), snapshot))
        }
        var installed = false
        try {
            if (file.exists() && !file.renameTo(backup)) throw IOException("Unable to back up math embeds")
            if (!temp.renameTo(file)) throw IOException("Unable to replace math embeds")
            installed = true
        } finally {
            if (!installed && backup.exists()) {
                file.delete()
                backup.renameTo(file)
            }
            temp.delete()
            if (installed) backup.delete()
        }
    }
}
