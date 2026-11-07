package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.SyncFailedException
import java.util.LinkedHashMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class StrokeBranchStore(
    private val fileStore: NoteContentFileStore,
    private val strokeManager: StrokeManager,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "StrokeBranchStore"

        // 2 MB upper bound to avoid OOM/crash when operation log is partially written after process kill.
        const val MAX_OPERATION_PAYLOAD_SIZE = 2 * 1024 * 1024
    }
    private val snapshots = RecoverableCompressedSnapshotStore(proto)

    private data class StrokeBranchFiles(
        val snapshotFile: File,
        val operationFile: File,
    )

    fun readOperations(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): List<NoteOperation> {
        val operationFile = branchFiles(noteId, branchId).operationFile
        if (!operationFile.exists()) {
            throw IOException("Missing stroke operation log noteId=$noteId branchId=$branchId")
        }
        val operations = mutableListOf<NoteOperation>()
        var breakReason = "eof"
        val inputStream = DataInputStream(BufferedInputStream(FileInputStream(operationFile)))
        inputStream.use { input ->
            while (true) {
                val size = try {
                    input.readInt()
                } catch (_: EOFException) {
                    breakReason = "eof"
                    break
                }
                if (size <= 0) {
                    throw IOException("Invalid operation payload size=$size noteId=$noteId branchId=$branchId")
                }
                if (size > MAX_OPERATION_PAYLOAD_SIZE) {
                    throw IOException("Oversize operation payload size=$size noteId=$noteId branchId=$branchId")
                }
                val payload = ByteArray(size)
                try {
                    input.readFully(payload)
                } catch (_: EOFException) {
                    breakReason = "truncated:$size"
                    Log.w(TAG, "readOperations truncated payload noteId=$noteId branchId=$branchId size=$size")
                    break
                }
                try {
                    operations += proto.decodeFromByteArray(NoteOperation.serializer(), payload)
                } catch (exception: Exception) {
                    throw IOException("Invalid operation record noteId=$noteId branchId=$branchId", exception)
                }
            }
        }
        Log.d(
            TAG,
            "readOperations noteId=$noteId branchId=$branchId fileBytes=${operationFile.length()} ops=${operations.size} (${operationSummary(operations)}) stop=$breakReason"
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
        val payloads = operations.map { proto.encodeToByteArray(NoteOperation.serializer(), it) }
        val payloadBytes = payloads.sumOf { it.size }
        StorageWriteProbe.bracket(
            StorageWriteKind.APPEND, operationFile,
            bytes = payloadBytes + payloads.size.toLong() * Int.SIZE_BYTES,
        ) {
            DataOutputStream(BufferedOutputStream(FileOutputStream(operationFile, true))).use { output ->
                payloads.forEach { payload ->
                    output.writeInt(payload.size)
                    output.write(payload)
                }
            }
        }
        Log.d(
            TAG,
            "appendOperations noteId=$noteId branchId=$branchId count=${operations.size} payloadBytes=$payloadBytes opsBytesAfter=${operationFile.length()}"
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
            SnapshotReadResult.Missing -> throw IOException("Missing stroke snapshot noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.UnsupportedVersion -> throw IOException("Unsupported stroke snapshot version=${result.version} noteId=$noteId branchId=$branchId")
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable stroke snapshot noteId=$noteId branchId=$branchId", result.cause)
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
        // Snapshot install precedes log truncation. A CLEAR in the old log is not idempotent
        // over the new snapshot; the caller's recovery marker must outlive a durable truncation.
        StorageWriteProbe.bracket(StorageWriteKind.TRUNCATE, operationFile, fsyncs = 1) {
            FileOutputStream(operationFile, false).use { output ->
                try { output.fd.sync() } catch (_: SyncFailedException) { /* Robolectric FD */ }
            }
        }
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
