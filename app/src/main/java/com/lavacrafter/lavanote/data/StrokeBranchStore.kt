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
import java.util.LinkedHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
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

    private data class StrokeBranchFiles(
        val snapshotFile: File,
        val operationFile: File,
    )

    fun readOperations(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): List<NoteOperation> {
        val operationFile = branchFiles(noteId, branchId).operationFile
        if (!operationFile.exists()) {
            Log.d(TAG, "readOperations missing noteId=$noteId branchId=$branchId path=${operationFile.absolutePath}")
            return emptyList()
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
                    breakReason = "invalid-size:$size"
                    break
                }
                if (size > MAX_OPERATION_PAYLOAD_SIZE) {
                    breakReason = "oversize:$size"
                    Log.w(TAG, "readOperations invalid payload size=$size noteId=$noteId branchId=$branchId")
                    break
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
                    breakReason = "decode-failure:${exception::class.java.simpleName}"
                    Log.w(TAG, "readOperations decode failure noteId=$noteId branchId=$branchId", exception)
                    break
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
        var payloadBytes = 0
        DataOutputStream(BufferedOutputStream(FileOutputStream(operationFile, true))).use { output ->
            operations.forEach { operation ->
                val payload = proto.encodeToByteArray(NoteOperation.serializer(), operation)
                payloadBytes += payload.size
                output.writeInt(payload.size)
                output.write(payload)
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
        if (!snapshotFile.exists()) {
            Log.d(TAG, "readSnapshot missing noteId=$noteId branchId=$branchId path=${snapshotFile.absolutePath}")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(snapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                val snapshot = proto.decodeFromByteArray(NoteSnapshot.serializer(), bytes)
                Log.d(
                    TAG,
                    "readSnapshot ok noteId=$noteId branchId=$branchId fileBytes=${snapshotFile.length()} decodedBytes=${bytes.size} version=${snapshot.version} strokes=${snapshot.strokes.size} pages=${strokeDataPageSummary(snapshot.strokes)}"
                )
                snapshot
            }
        } catch (exception: Exception) {
            Log.w(
                TAG,
                "readSnapshot failed noteId=$noteId branchId=$branchId fileBytes=${snapshotFile.length()} error=${exception::class.java.simpleName}:${exception.message}",
                exception
            )
            null
        }
    }

    private fun rebuildStrokes(noteId: Long, branchId: String, strokeDataList: Collection<StrokeData>): List<Stroke> {
        val rebuilt = ArrayList<Stroke>(strokeDataList.size)
        var droppedCount = 0
        strokeDataList.forEach { strokeData ->
            val rebuiltStroke = strokeManager.buildStrokeFromData(strokeData)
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
        }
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
        val parentFile = snapshotFile.parentFile ?: throw IOException("snapshot file missing parent directory")
        val tempFile = File(parentFile, "snapshot.bin.tmp")
        val backupFile = File(parentFile, "snapshot.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale snapshot backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(NoteSnapshot.serializer(), snapshot))
            outputStream.flush()
        }
        Log.d(
            TAG,
            "writeSnapshotAtomically prepared path=${snapshotFile.absolutePath} tempBytes=${tempFile.length()} strokes=${snapshot.strokes.size}"
        )

        var replacedSnapshot = false
        try {
            if (snapshotFile.exists() && !snapshotFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing snapshot")
            }
            if (!tempFile.renameTo(snapshotFile)) {
                throw IOException("Unable to replace snapshot")
            }
            replacedSnapshot = true

            FileOutputStream(operationFile, false).use { }
            Log.d(
                TAG,
                "writeSnapshotAtomically success path=${snapshotFile.absolutePath} snapshotBytes=${snapshotFile.length()} opsBytes=${operationFile.length()} strokes=${snapshot.strokes.size}"
            )
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            Log.e(
                TAG,
                "writeSnapshotAtomically failed path=${snapshotFile.absolutePath} strokes=${snapshot.strokes.size}",
                exception
            )
            if (replacedSnapshot) {
                snapshotFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(snapshotFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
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
