package com.lavacrafter.lavanote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.ink.geometry.outlinesToPath
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.ToolType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.LinkedHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.round

@OptIn(ExperimentalSerializationApi::class)
class NoteContentRepository(
    private val context: Context,
    private val strokeManager: StrokeManager
) {
    private val proto = ProtoBuf
    private val fileStore = NoteContentFileStore(context)
    private val appendMutexByNote = mutableMapOf<Long, Mutex>()

    suspend fun loadNote(noteId: Long): NoteLoadResult = withContext(Dispatchers.IO) {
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
        fileStore.ensureNoteDir(noteId)
        val snapshotFile = fileStore.snapshotFile(noteId)
        val tempFile = java.io.File(snapshotFile.parentFile, "snapshot.bin.tmp")
        val strokeData = strokes.map { strokeManager.toStrokeData(it) }
            .filter { it.points.isNotEmpty() }
        val snapshot = NoteSnapshot(strokes = strokeData)

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(NoteSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        if (snapshotFile.exists()) {
            snapshotFile.delete()
        }
        tempFile.renameTo(snapshotFile)
        fileStore.operationFile(noteId).writeBytes(ByteArray(0))
        android.util.Log.d("NoteContentRepository", "compact noteId=$noteId snapshotStrokes=${strokeData.size}")
        return@withContext generatePreview(noteId, strokes)
    }

    fun deleteNoteFiles(noteId: Long) {
        fileStore.deleteNoteFiles(noteId)
    }

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        fileStore.copyNoteFiles(sourceNoteId, targetNoteId)
    }

    private suspend fun appendOperation(noteId: Long, operation: NoteOperation) {
        val mutex = synchronized(appendMutexByNote) {
            appendMutexByNote.getOrPut(noteId) { Mutex() }
        }
        withContext(Dispatchers.IO) {
            mutex.withLock {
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
                val payload = ByteArray(size)
                input.readFully(payload)
                try {
                    val operation = proto.decodeFromByteArray(NoteOperation.serializer(), payload)
                    operations.add(operation)
                } catch (exception: Exception) {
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
            val strokeBounds = stroke.bounds ?: return@forEach
            if (!hasBounds) {
                bounds.set(strokeBounds)
                hasBounds = true
            } else {
                bounds.union(strokeBounds)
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
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            val shape = stroke.inkStroke.shape
            val renderGroupCount = shape.getRenderGroupCount()
            for (groupIndex in 0 until renderGroupCount) {
                val path = shape.outlinesToPath(groupIndex)
                if (!path.isEmpty) {
                    canvas.drawPath(path, paint)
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
    }

    val points = stroke.points.map { point ->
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
        toolType = typeCode
    )
}

private fun StrokeManager.buildStrokeFromData(strokeData: StrokeData): Stroke? {
    val toolType = when (strokeData.toolType) {
        0 -> ToolType.PEN
        1 -> ToolType.HIGHLIGHTER
        2 -> ToolType.ERASER
        else -> ToolType.PEN
    }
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
        size = strokeData.width
    )
    return buildStrokeFromPoints(strokeData.id, brush, points)
}
