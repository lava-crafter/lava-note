// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.util.LinkedHashMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class StrokeBranchStore internal constructor(
    private val fileStore: NoteContentFileStore,
    private val strokeManager: StrokeManager,
    private val proto: ProtoBuf,
    /** Receives log tails an append drops; null keeps them beside the log. */
    private val quarantine: NoteQuarantine? = null,
) {
    private companion object {
        const val TAG = "StrokeBranchStore"
    }
    private val snapshots = RecoverableCompressedSnapshotStore(proto)
    private val operationLog = OperationLog(
        name = "legacy stroke op",
        encode = { operation: NoteOperation -> proto.encodeToByteArray(NoteOperation.serializer(), operation) },
        decode = { bytes -> proto.decodeFromByteArray(NoteOperation.serializer(), bytes) },
    )

    private data class StrokeBranchFiles(
        val snapshotFile: File,
        val operationFile: File,
    )

    fun readOperations(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): List<NoteOperation> {
        val operationFile = branchFiles(noteId, branchId).operationFile
        if (!operationFile.exists()) {
            throw StorageCorruptionException(operationFile, "Missing stroke operation log noteId=$noteId branchId=$branchId")
        }
        val contents = operationLog.read(operationFile)
        val operations = contents.records
        if (contents.tornBytes > 0L) {
            Log.w(TAG, "readOperations torn tail noteId=$noteId branchId=$branchId bytes=${contents.tornBytes}")
        }
        Log.d(
            TAG,
            "readOperations noteId=$noteId branchId=$branchId fileBytes=${contents.length} ops=${operations.size} (${operationSummary(operations)}) tornBytes=${contents.tornBytes}"
        )
        return operations
    }

    fun readMergedStrokeData(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): LinkedHashMap<Int, StrokeData> {
        val snapshot = readSnapshot(noteId, branchId)
        val operations = readOperations(noteId, branchId)
        val strokeMap = LinkedHashMap<Int, StrokeData>()

        snapshot?.strokes?.forEach { strokeMap[it.id] = it }
        operations.forEach { operation ->
            applyOperation(strokeMap, operation)
        }

        Log.d(
            TAG,
            "readMergedStrokeData noteId=$noteId branchId=$branchId snapshotStrokes=${snapshot?.strokes?.size ?: 0} ops=${operations.size} (${operationSummary(operations)}) merged=${strokeMap.size} pages=${strokeDataPageSummary(strokeMap.values)}"
        )
        return strokeMap
    }

    fun readMergedStrokes(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): List<Stroke> {
        return rebuildStrokes(noteId, branchId, readMergedStrokeData(noteId, branchId).values)
    }

    /** Builds native ink for data read earlier; reads nothing, so it needs no lock. */
    fun buildStrokes(noteId: Long, branchId: String, strokeData: Collection<StrokeData>): List<Stroke> =
        rebuildStrokes(noteId, branchId, strokeData)

    fun appendAdd(noteId: Long, branchId: String, stroke: Stroke): Boolean {
        val strokeData = strokeManager.toStrokeData(stroke)
        if (strokeData.points.isEmpty()) {
            Log.w(TAG, "appendAdd skipped empty points noteId=$noteId branchId=$branchId strokeId=${stroke.id}")
            return false
        }
        appendOperations(noteId, branchId, listOf(NoteOperation(type = OpType.ADD, stroke = strokeData)))
        Log.d(TAG, "appendAdd noteId=$noteId branchId=$branchId strokeId=${stroke.id} points=${strokeData.points.size} pageIndex=${strokeData.pageIndex}")
        return true
    }

    fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) {
        if (targetIds.isEmpty()) {
            return
        }
        appendOperations(noteId, branchId, listOf(NoteOperation(type = OpType.REMOVE_MANY, targetIds = targetIds)))
        Log.d(TAG, "appendRemoveMany noteId=$noteId branchId=$branchId ids=${targetIds.size}")
    }

    fun appendClear(noteId: Long, branchId: String) {
        appendOperations(noteId, branchId, listOf(NoteOperation(type = OpType.CLEAR)))
        Log.d(TAG, "appendClear noteId=$noteId branchId=$branchId")
    }

    fun appendOperations(noteId: Long, branchId: String, operations: List<NoteOperation>) {
        if (operations.isEmpty()) {
            return
        }
        ensureBranchParent(noteId, branchId)
        val operationFile = branchFiles(noteId, branchId).operationFile
        // Durable before the page store publishes the batch and the sync marker is cleared.
        // A corrupt log refuses the batch.
        val quarantine = quarantine
        val bytes = operationLog.append(
            operationFile,
            operations,
            droppedTailDirectory = quarantine?.let { { it.newEntry(noteId, "dropped-tail", "legacy log ${operationFile.path}") } },
        ).bytes
        Log.d(
            TAG,
            "appendOperations noteId=$noteId branchId=$branchId count=${operations.size} bytes=$bytes opsBytesAfter=${operationFile.length()}"
        )
    }

    fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): List<Stroke> {
        ensureBranchParent(noteId, branchId)
        val mergedStrokeMap = readMergedStrokeData(noteId, branchId)
        strokes
            .map { strokeManager.toStrokeData(it) }
            .filter { it.points.isNotEmpty() }
            .forEach { strokeData ->
                mergedStrokeMap[strokeData.id] = strokeData
            }

        val mergedStrokes = mergedStrokeMap.values.toList()
        writeSnapshot(noteId, branchId, mergedStrokes)
        Log.d(
            TAG,
            "compact noteId=$noteId branchId=$branchId snapshotStrokes=${mergedStrokes.size} pages=${strokeDataPageSummary(mergedStrokes)}"
        )
        return rebuildStrokes(noteId, branchId, mergedStrokes)
    }

    /** The page store owns the live strokes; fold the mirrored legacy log without UI materialization. */
    fun compactPersistedOperations(noteId: Long, branchId: String) {
        val merged = readMergedStrokeData(noteId, branchId).values.toList()
        writeSnapshot(noteId, branchId, merged)
    }

    fun writeSnapshot(noteId: Long, branchId: String, strokes: List<StrokeData>) {
        val operationFile = branchFiles(noteId, branchId).operationFile
        val quarantine = quarantine
        operationLog.keepDroppedTail(
            operationFile,
            quarantine?.let { { it.newEntry(noteId, "dropped-tail", "legacy log ${operationFile.path}") } },
        )
        restoreSnapshot(noteId, branchId, strokes)
    }

    /**
     * As [writeSnapshot], for [strokes] read from the page store, which has every acknowledged one:
     * nothing in the old log is needed, so it is not read and need not be readable.
     */
    fun restoreSnapshot(noteId: Long, branchId: String, strokes: List<StrokeData>) {
        ensureBranchParent(noteId, branchId)
        val files = branchFiles(noteId, branchId)
        writeSnapshotAtomically(
            snapshotFile = files.snapshotFile,
            operationFile = files.operationFile,
            snapshot = NoteSnapshot(version = 5, strokes = strokes),
        )
    }

    fun initializeEmptyBranch(noteId: Long, branchId: String) {
        writeSnapshot(noteId, branchId, emptyList())
        Log.d(TAG, "initializeEmptyBranch noteId=$noteId branchId=$branchId")
    }

    fun deletePageElements(noteId: Long, branchId: String, pageId: Long) {
        val kept = readMergedStrokeData(noteId, branchId).values.filterNot { it.pageId == pageId }
        writeSnapshot(noteId, branchId, kept)
    }

    fun copyPageElements(
        noteId: Long,
        branchId: String,
        sourcePageId: Long,
        targetPageId: Long,
        targetPageIndex: Int,
        nextStrokeId: () -> Int,
    ) {
        val existing = readMergedStrokeData(noteId, branchId).values.toList()
        val copied = existing.filter { it.pageId == sourcePageId }.map { stroke ->
            stroke.copy(
                id = nextStrokeId(),
                pageId = targetPageId,
                pageIndex = targetPageIndex,
            )
        }
        writeSnapshot(noteId, branchId, existing + copied)
    }

    fun maxPersistedStrokeId(noteId: Long, branchIds: List<String>): Int {
        return branchIds
            .asSequence()
            .mapNotNull { branchId -> readMergedStrokeData(noteId, branchId).keys.maxOrNull() }
            .maxOrNull() ?: 0
    }

    private fun readSnapshot(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): NoteSnapshot? {
        val snapshotFile = branchFiles(noteId, branchId).snapshotFile
        return when (val result = snapshots.read(snapshotFile, NoteSnapshot.serializer(), NoteSnapshot::version, setOf(5))) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> throw StorageCorruptionException(snapshotFile, "Missing stroke snapshot noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> throw StorageCorruptionException(snapshotFile, "Unsupported stroke snapshot version=${result.version} noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.Unreadable -> throw StorageCorruptionException(snapshotFile, "Unreadable stroke snapshot noteId=$noteId branchId=$branchId", result.cause)
        }
    }

    private fun rebuildStrokes(noteId: Long, branchId: String, strokeDataList: Collection<StrokeData>): List<Stroke> {
        val rebuilt = ArrayList<Stroke>(strokeDataList.size)
        var droppedCount = 0
        strokeManager.rebuildStrokeBatch { rebuild -> strokeDataList.forEach { strokeData ->
            val rebuiltStroke = rebuild(strokeData)
            if (rebuiltStroke != null) {
                rebuilt += rebuiltStroke
            } else {
                droppedCount += 1
                if (droppedCount <= 3) {
                    Log.w(
                        TAG,
                        "rebuildStrokes dropped noteId=$noteId branchId=$branchId strokeId=${strokeData.id} points=${strokeData.points.size} width=${strokeData.width} pageIndex=${strokeData.pageIndex}"
                    )
                }
            }
        } }
        if (droppedCount > 3) {
            Log.w(TAG, "rebuildStrokes noteId=$noteId branchId=$branchId droppedAdditional=${droppedCount - 3}")
        }
        Log.d(
            TAG,
            "rebuildStrokes noteId=$noteId branchId=$branchId mergedData=${strokeDataList.size} rebuilt=${rebuilt.size} dropped=$droppedCount pages=${strokePageSummary(rebuilt)}"
        )
        if (rebuilt.isEmpty() && strokeDataList.isNotEmpty()) {
            Log.w(TAG, "rebuildStrokes rebuilt empty noteId=$noteId branchId=$branchId while mergedData=${strokeDataList.size}")
        }
        return rebuilt
    }

    private fun applyOperation(strokeMap: LinkedHashMap<Int, StrokeData>, operation: NoteOperation) {
        when (operation.type) {
            OpType.ADD -> {
                val stroke = operation.stroke ?: return
                strokeMap[stroke.id] = stroke
            }
            OpType.REMOVE_MANY -> {
                operation.targetIds.forEach { targetId ->
                    strokeMap.remove(targetId)
                }
            }
            OpType.CLEAR -> {
                strokeMap.clear()
            }
        }
    }

    private fun branchFiles(noteId: Long, branchId: String): StrokeBranchFiles {
        return StrokeBranchFiles(
            snapshotFile = fileStore.branchSnapshotFile(noteId, branchId),
            operationFile = fileStore.branchOperationFile(noteId, branchId),
        )
    }

    private fun ensureBranchParent(noteId: Long, branchId: String) {
        fileStore.ensureNoteDir(noteId)
        fileStore.ensureBranchDir(noteId, branchId)
    }

    private fun writeSnapshotAtomically(snapshotFile: File, operationFile: File, snapshot: NoteSnapshot) {
        snapshots.write(snapshotFile, NoteSnapshot.serializer(), snapshot)
        // Without this a power cut could bring the old snapshot back beside an emptied log.
        if (operationFile.length() > 0L) syncInstalledSnapshots(requireNotNull(snapshotFile.parentFile))
        // Snapshot install precedes log truncation. A CLEAR in the old log is not idempotent
        // over the new snapshot; the caller's recovery marker must outlive a durable truncation.
        operationLog.reset(operationFile, sync = true)
    }

    private fun operationSummary(operations: List<NoteOperation>): String {
        var addCount = 0
        var removeManyCount = 0
        var clearCount = 0
        var removedIdCount = 0
        operations.forEach { operation ->
            when (operation.type) {
                OpType.ADD -> addCount += 1
                OpType.REMOVE_MANY -> {
                    removeManyCount += 1
                    removedIdCount += operation.targetIds.size
                }
                OpType.CLEAR -> clearCount += 1
            }
        }
        return "add=$addCount removeMany=$removeManyCount clear=$clearCount removeIds=$removedIdCount"
    }

    private fun strokeDataPageSummary(strokes: Collection<StrokeData>): String {
        if (strokes.isEmpty()) {
            return "[]"
        }
        return strokes
            .groupingBy { it.pageIndex }
            .eachCount()
            .toSortedMap()
            .entries
            .joinToString(prefix = "[", postfix = "]") { entry -> "p${entry.key}:${entry.value}" }
    }

    private fun strokePageSummary(strokes: List<Stroke>): String {
        if (strokes.isEmpty()) {
            return "[]"
        }
        return strokes
            .groupingBy { it.pageIndex }
            .eachCount()
            .toSortedMap()
            .entries
            .joinToString(prefix = "[", postfix = "]") { entry -> "p${entry.key}:${entry.value}" }
    }
}
