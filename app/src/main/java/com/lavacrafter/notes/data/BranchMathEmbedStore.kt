// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.isWorkspaceWidgetForMathPage
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.File
import java.io.IOException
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
    private val snapshots = RecoverableCompressedSnapshotStore(proto)
    private val quarantine = NoteQuarantine(fileStore)

    /**
     * Read under the math transaction its writes take: a file found unreadable is set aside (and replaced)
     * only while no write can have replaced it with readable math in between.
     */
    fun readWidgets(noteId: Long, branchId: String): List<MathWidget> = snapshots.transaction(fileStore.mathSnapshotFile(noteId)) {
        val file = fileStore.branchMathEmbedFile(noteId, branchId)
        val snapshot = when (val result = snapshots.read(file, MathSnapshot.serializer(), MathSnapshot::version, READABLE_MATH_SNAPSHOT_VERSIONS)) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> throw IOException("Missing math embeds noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> if (result.version > READABLE_MATH_SNAPSHOT_VERSIONS.max()) newerMathSnapshot(result.version, file)
                else return@transaction setAside(noteId, branchId, file, "Unsupported math embed version=${result.version}")
            is SnapshotReadResult.Unreadable -> return@transaction setAside(noteId, branchId, file, "Unreadable math embeds: ${result.cause}")
        }
        snapshot.reservedWidgets()
    }

    /**
     * Moves the process's math ID counters past [branchId]'s widgets, as [readWidgets] does, but
     * never writes: a file it cannot read is an [IOException] and stays where it is. For a caller
     * holding only the note's read lock, which must not replace files.
     */
    fun reserveWidgetIds(noteId: Long, branchId: String) {
        val file = fileStore.branchMathEmbedFile(noteId, branchId)
        val snapshot = when (val result = snapshots.read(file, MathSnapshot.serializer(), MathSnapshot::version, READABLE_MATH_SNAPSHOT_VERSIONS)) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> throw IOException("Missing math embeds noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> if (result.version > READABLE_MATH_SNAPSHOT_VERSIONS.max()) newerMathSnapshot(result.version, file)
                else throw IOException("Unsupported math embed version=${result.version} noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable math embeds noteId=$noteId branchId=$branchId", result.cause)
        }
        snapshot.reservedWidgets()
    }

    /** The snapshot's page widgets, with the math ID counters moved past them. */
    private fun MathSnapshot.reservedWidgets(): List<MathWidget> {
        val widgets = widgets.map { it.toMathWidget() }.filterNot { it.isWorkspaceWidgetForMathPage() }
        ensureNextMathWidgetIdAtLeast((widgets.maxOfOrNull { it.id } ?: 0L) + 1L)
        ensureNextMathDependencyGroupIdAtLeast((widgets.mapNotNull { it.dependency?.groupId }.maxOrNull() ?: 0L) + 1L)
        return widgets
    }

    /**
     * Branch math this app cannot decode (e.g. written by an incompatible build) is quarantined and replaced
     * by an empty list: the note opens without it rather than not at all. The page store's math, when it is
     * readable, is unaffected; when it is not, it is rebuilt from this (now empty) copy.
     * Math from a newer app is refused instead (see [newerMathSnapshot]).
     */
    private fun setAside(noteId: Long, branchId: String, file: File, detail: String): List<MathWidget> =
        snapshots.transaction(fileStore.mathSnapshotFile(noteId)) {
            val entry = quarantine.newEntry(noteId, "unreadable-branch-math", "branch=$branchId $detail")
            (listOf(file) + listOf(".new", ".bak", ".tmp").map { File(file.path + it) }.filter(File::isFile))
                .forEach { quarantine.copyFile(entry, it) }
            writeWidgets(noteId, branchId, emptyList())
            emptyList()
        }

    fun writeWidgets(noteId: Long, branchId: String, widgets: List<MathWidget>) = snapshots.transaction(fileStore.mathSnapshotFile(noteId)) {
        fileStore.ensureBranchDir(noteId, branchId)
        writeSnapshotAtomically(
            fileStore.branchMathEmbedFile(noteId, branchId),
            widgets.filterNot { it.isWorkspaceWidgetForMathPage() }.map { it.toSnapshot() }
                .let { data -> MathSnapshot(version = requiredMathWidgetFileVersion(data), widgets = data) },
        )
    }

    fun initializeEmptyBranch(noteId: Long, branchId: String) {
        writeWidgets(noteId, branchId, emptyList())
    }

    fun deletePageElements(noteId: Long, branchId: String, pageId: Long) {
        writeWidgets(noteId, branchId, readWidgets(noteId, branchId).filterNot { it.notePageId == pageId })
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
        snapshots.write(file, MathSnapshot.serializer(), snapshot)
    }
}
