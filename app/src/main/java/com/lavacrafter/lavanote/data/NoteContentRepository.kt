/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
package com.lavacrafter.lavanote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.PenMode
import com.lavacrafter.lavanote.model.ToolType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.File
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.round

@OptIn(ExperimentalSerializationApi::class)
class NoteContentRepository(
    private val context: Context,
    private val strokeManager: StrokeManager
) {
    // 2 MB upper bound to avoid OOM/crash when operation log is partially written after process kill.
    private val maxOperationPayloadSize = 2 * 1024 * 1024
    private val proto = ProtoBuf
    private val fileStore = NoteContentFileStore(context)
    private val appendMutexByNote = mutableMapOf<Long, Mutex>()

    private fun mutexFor(noteId: Long): Mutex = synchronized(appendMutexByNote) {
        appendMutexByNote.getOrPut(noteId) { Mutex() }
    }

    suspend fun loadNote(noteId: Long): NoteLoadResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val snapshot = readSnapshot(noteId)
            val operations = readOperations(noteId)
            val strokeMap = LinkedHashMap<Int, StrokeData>()

            snapshot?.strokes?.forEach { strokeMap[it.id] = it }
            operations.forEach { operation ->
                applyOperation(strokeMap, operation)
            }

            val rebuilt = strokeMap.values.mapNotNull { strokeData ->
                strokeManager.buildStrokeFromData(strokeData)
            }
            android.util.Log.d("NoteContentRepository", "loadNote noteId=$noteId snapshot=${snapshot?.strokes?.size ?: 0} ops=${operations.size} rebuilt=${rebuilt.size}")
            val maxStrokeId = rebuilt.maxOfOrNull { it.id } ?: 0
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            NoteLoadResult(strokes = rebuilt, pendingOperationCount = operations.size)
        }
    }

    suspend fun appendAdd(noteId: Long, stroke: Stroke) {
        val strokeData = strokeManager.toStrokeData(stroke)
        if (strokeData.points.isEmpty()) {
            android.util.Log.w("NoteContentRepository", "appendAdd skipped empty points noteId=$noteId strokeId=${stroke.id}")
            return
        }
        appendOperation(noteId, NoteOperation(type = OpType.ADD, stroke = strokeData))
        android.util.Log.d("NoteContentRepository", "appendAdd noteId=$noteId strokeId=${stroke.id} points=${strokeData.points.size}")
    }

    suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        if (targetIds.isEmpty()) {
            return
        }
        appendOperation(noteId, NoteOperation(type = OpType.REMOVE_MANY, targetIds = targetIds))
        android.util.Log.d("NoteContentRepository", "appendRemoveMany noteId=$noteId ids=${targetIds.size}")
    }

    suspend fun appendClear(noteId: Long) {
        appendOperation(noteId, NoteOperation(type = OpType.CLEAR))
        android.util.Log.d("NoteContentRepository", "appendClear noteId=$noteId")
    }

    suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            fileStore.ensureNoteDir(noteId)
            val snapshotFile = fileStore.snapshotFile(noteId)
            val operationFile = fileStore.operationFile(noteId)
            val persistedSnapshot = readSnapshot(noteId)
            val persistedOperations = readOperations(noteId)

            val mergedStrokeMap = LinkedHashMap<Int, StrokeData>()
            persistedSnapshot?.strokes?.forEach { mergedStrokeMap[it.id] = it }
            persistedOperations.forEach { operation ->
                applyOperation(mergedStrokeMap, operation)
            }
            strokes
                .map { strokeManager.toStrokeData(it) }
                .filter { it.points.isNotEmpty() }
                .forEach { strokeData ->
                    mergedStrokeMap[strokeData.id] = strokeData
                }

            val mergedStrokes = mergedStrokeMap.values.toList()
            val snapshot = NoteSnapshot(strokes = mergedStrokes)

            writeSnapshotAtomically(snapshotFile, operationFile, snapshot)
            android.util.Log.d("NoteContentRepository", "compact noteId=$noteId snapshotStrokes=${mergedStrokes.size}")
            return@withLock try {
                val previewStrokes = mergedStrokes.mapNotNull { strokeData ->
                    strokeManager.buildStrokeFromData(strokeData)
                }
                generatePreview(noteId, previewStrokes)
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.w("NoteContentRepository", "generatePreview failed noteId=$noteId", t)
                null
            }
        }
    }

    fun deleteNoteFiles(noteId: Long) {
        fileStore.deleteNoteFiles(noteId)
    }

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        fileStore.copyNoteFiles(sourceNoteId, targetNoteId)
    }

    private suspend fun appendOperation(noteId: Long, operation: NoteOperation) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                fileStore.ensureNoteDir(noteId)
                val operationFile = fileStore.operationFile(noteId)
                DataOutputStream(BufferedOutputStream(FileOutputStream(operationFile, true))).use { output ->
                    val payload = proto.encodeToByteArray(NoteOperation.serializer(), operation)
                    output.writeInt(payload.size)
                    output.write(payload)
                }
            }
        }
    }

    private fun readSnapshot(noteId: Long): NoteSnapshot? {
        val snapshotFile = fileStore.snapshotFile(noteId)
        if (!snapshotFile.exists()) {
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(snapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                proto.decodeFromByteArray(NoteSnapshot.serializer(), bytes)
            }
        } catch (exception: Exception) {
            android.util.Log.w("NoteContentRepository", "readSnapshot failed noteId=$noteId", exception)
            null
        }
    }

    private fun readOperations(noteId: Long): List<NoteOperation> {
        val operationFile = fileStore.operationFile(noteId)
        if (!operationFile.exists()) {
            return emptyList()
        }
        val operations = mutableListOf<NoteOperation>()
        val inputStream = DataInputStream(BufferedInputStream(FileInputStream(operationFile)))
        inputStream.use { input ->
            while (true) {
                val size = try {
                    input.readInt()
                } catch (endOfFile: EOFException) {
                    break
                }
                if (size <= 0) {
                    break
                }
                if (size > maxOperationPayloadSize) {
                    android.util.Log.w("NoteContentRepository", "readOperations invalid payload size=$size noteId=$noteId")
                    break
                }
                val payload = ByteArray(size)
                try {
                    input.readFully(payload)
                } catch (endOfFile: EOFException) {
                    android.util.Log.w("NoteContentRepository", "readOperations truncated payload noteId=$noteId size=$size")
                    break
                }
                try {
                    val operation = proto.decodeFromByteArray(NoteOperation.serializer(), payload)
                    operations.add(operation)
                } catch (exception: Exception) {
                    android.util.Log.w("NoteContentRepository", "readOperations decode failure noteId=$noteId", exception)
                    break
                }
            }
        }
        return operations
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
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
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

    private fun generatePreview(noteId: Long, strokes: List<Stroke>): String? {
        if (strokes.isEmpty()) {
            return null
        }

        val previewSize = 512
        val bitmap = Bitmap.createBitmap(previewSize, previewSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val bounds = android.graphics.RectF()
        var hasBounds = false
        strokes.forEach { stroke ->
            if (stroke.points.isNotEmpty()) {
                stroke.points.forEach { point ->
                    if (!hasBounds) {
                        bounds.set(point.x, point.y, point.x, point.y)
                        hasBounds = true
                    } else {
                        if (point.x < bounds.left) bounds.left = point.x
                        if (point.x > bounds.right) bounds.right = point.x
                        if (point.y < bounds.top) bounds.top = point.y
                        if (point.y > bounds.bottom) bounds.bottom = point.y
                    }
                }
            } else {
                val strokeBounds = stroke.bounds ?: return@forEach
                if (!hasBounds) {
                    bounds.set(strokeBounds)
                    hasBounds = true
                } else {
                    bounds.union(strokeBounds)
                }
            }
        }

        if (!hasBounds || bounds.width() <= 0f || bounds.height() <= 0f) {
            return null
        }

        val scaleX = (previewSize - 32f) / bounds.width()
        val scaleY = (previewSize - 32f) / bounds.height()
        val scale = minOf(scaleX, scaleY)
        val offsetX = (previewSize - bounds.width() * scale) * 0.5f - bounds.left * scale
        val offsetY = (previewSize - bounds.height() * scale) * 0.5f - bounds.top * scale

        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(scale, scale)

        strokes.forEach { stroke ->
            val paint = Paint().apply {
                color = stroke.brush.color
                style = Paint.Style.STROKE
                isAntiAlias = true
                strokeWidth = stroke.brush.size
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            if (stroke.points.isNotEmpty()) {
                val path = Path()
                val first = stroke.points[0]
                path.moveTo(first.x, first.y)
                for (index in 1 until stroke.points.size) {
                    val point = stroke.points[index]
                    path.lineTo(point.x, point.y)
                }
                canvas.drawPath(path, paint)
            } else {
                val strokeBounds = stroke.bounds
                if (strokeBounds != null) {
                    canvas.drawRect(strokeBounds, paint)
                }
            }
        }

        canvas.restore()

        val previewFile = fileStore.previewFile(noteId)
        previewFile.parentFile?.mkdirs()
        FileOutputStream(previewFile).use { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        }
        bitmap.recycle()
        return previewFile.absolutePath
    }
}

private fun StrokeManager.toStrokeData(stroke: Stroke): StrokeData {
    val typeCode = when (stroke.brush.type) {
        ToolType.PEN -> 0
        ToolType.HIGHLIGHTER -> 1
        ToolType.ERASER -> 2
            ToolType.LASSO -> 0
    }

    val normalizedPoints = if (stroke.points.isNotEmpty()) {
        stroke.points
    } else {
        val fallbackPoint = stroke.bounds?.let { bounds ->
            com.lavacrafter.lavanote.manager.StrokePoint(
                x = (bounds.left + bounds.right) * 0.5f,
                y = (bounds.top + bounds.bottom) * 0.5f,
                pressure = 1f,
                elapsedTimeMillis = 0L
            )
        }
        if (fallbackPoint != null) listOf(fallbackPoint) else emptyList()
    }

    val points = normalizedPoints.map { point ->
        PointData(
            x = round(point.x * 100f) / 100f,
            y = round(point.y * 100f) / 100f,
            p = round(point.pressure * 100f) / 100f,
            t = point.elapsedTimeMillis
        )
    }

    return StrokeData(
        id = stroke.id,
        points = points,
        color = stroke.brush.color,
        width = stroke.brush.size,
        toolType = typeCode,
        penMode = stroke.brush.penMode.name,
        epsilon = stroke.brush.epsilon
    )
}

private fun StrokeData.isRebuildable(): Boolean {
    if (id <= 0 || width <= 0f || !width.isFinite()) {
        return false
    }
    if (epsilon <= 0f || !epsilon.isFinite()) {
        return false
    }
    if (points.isEmpty()) {
        return false
    }
    return points.all { point ->
        point.x.isFinite() && point.y.isFinite() && point.p.isFinite() && point.t >= 0L
    }
}

private fun StrokeManager.buildStrokeFromData(strokeData: StrokeData): Stroke? {
    if (!strokeData.isRebuildable()) {
        android.util.Log.w("NoteContentRepository", "Skipping invalid strokeData id=${strokeData.id}")
        return null
    }
    val toolType = when (strokeData.toolType) {
        0 -> ToolType.PEN
        1 -> ToolType.HIGHLIGHTER
        2 -> ToolType.ERASER
        3 -> ToolType.LASSO
        else -> ToolType.PEN
    }
    val penMode = runCatching { PenMode.valueOf(strokeData.penMode) }.getOrDefault(PenMode.FIXED)
    val points = strokeData.points.map { point ->
        com.lavacrafter.lavanote.manager.StrokePoint(
            x = point.x,
            y = point.y,
            pressure = point.p,
            elapsedTimeMillis = point.t
        )
    }
    val brush = Brush(
        type = toolType,
        color = strokeData.color,
        size = strokeData.width,
        penMode = penMode,
        epsilon = strokeData.epsilon
    )
    return try {
        buildStrokeFromPoints(strokeData.id, brush, points)
    } catch (t: Throwable) {
        if (t is java.util.concurrent.CancellationException) {
            throw t
        }
        android.util.Log.w("NoteContentRepository", "buildStrokeFromData failed strokeId=${strokeData.id}", t)
        null
    }
}
