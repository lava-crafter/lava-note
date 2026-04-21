package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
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
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.round

@OptIn(ExperimentalSerializationApi::class)
class NoteContentRepository(
    private val context: Context,
    private val strokeManager: StrokeManager
) : DocumentSource {
    // 2 MB upper bound to avoid OOM/crash when operation log is partially written after process kill.
    private val maxOperationPayloadSize = 2 * 1024 * 1024
    private val proto = ProtoBuf
    private val fileStore = NoteContentFileStore(context)
    private val noteDao by lazy { AppDatabase.getDatabase(context.applicationContext).noteDao() }
    private val versionDao by lazy { AppDatabase.getDatabase(context.applicationContext).versionDao() }
    private val appendMutexByNote = mutableMapOf<Long, Mutex>()
    private val mathWidgetRenderer = MathWidgetRenderer()

    private fun mutexFor(noteId: Long): Mutex = synchronized(appendMutexByNote) {
        appendMutexByNote.getOrPut(noteId) { Mutex() }
    }

    override suspend fun loadNote(noteId: Long): NoteLoadResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val rebuilt = readMergedStrokes(noteId)
            val operations = readOperations(noteId)
            val mathWidgets = readMathWidgets(noteId)
            val contentRevision = calculateContentRevision(rebuilt.map { strokeManager.toStrokeData(it) }, mathWidgets)
            android.util.Log.d("NoteContentRepository", "loadNote noteId=$noteId strokes=${rebuilt.size} math=${mathWidgets.size} ops=${operations.size}")
            val maxStrokeId = rebuilt.maxOfOrNull { it.id } ?: 0
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            NoteLoadResult(
                strokes = rebuilt,
                mathWidgets = mathWidgets,
                pendingOperationCount = operations.size,
                contentRevision = contentRevision
            )
        }
    }

    override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot = withContext(Dispatchers.IO) {
        val result = loadNote(noteId)
        DocumentPageSnapshot(
            pageIndex = pageIndex,
            strokes = result.strokes.filter { it.pageIndex == pageIndex },
            mathWidgets = result.mathWidgets.filter { it.pageIndex == pageIndex }
        )
    }

    override suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): String? {
        var previewPath: String? = null
        widgets.groupBy { it.pageIndex }.forEach { (pageIndex, pageWidgets) ->
            previewPath = saveMathWidgets(noteId, pageIndex, pageWidgets)
        }
        return previewPath
    }

    override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            fileStore.ensureNoteDir(noteId)
            val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
            val existingWidgets = readMathWidgets(noteId)
            val mergedWidgets = existingWidgets.filterNot { it.pageIndex == pageIndex } + widgets.map { it.copy(pageIndex = pageIndex) }
            val snapshot = MathSnapshot(widgets = mergedWidgets.map { it.toSnapshot() })
            writeMathSnapshotAtomically(mathSnapshotFile, snapshot)
            val strokes = readMergedStrokes(noteId)
            return@withLock try {
                generatePreview(noteId, strokes, mergedWidgets)
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.w("NoteContentRepository", "generatePreview for math failed noteId=$noteId", t)
                null
            }
        }
    }

    override suspend fun appendAdd(noteId: Long, stroke: Stroke) {
        val strokeData = strokeManager.toStrokeData(stroke)
        if (strokeData.points.isEmpty()) {
            android.util.Log.w("NoteContentRepository", "appendAdd skipped empty points noteId=$noteId strokeId=${stroke.id}")
            return
        }
        appendOperation(noteId, NoteOperation(type = OpType.ADD, stroke = strokeData))
        android.util.Log.d("NoteContentRepository", "appendAdd noteId=$noteId strokeId=${stroke.id} points=${strokeData.points.size}")
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        if (targetIds.isEmpty()) {
            return
        }
        appendOperation(noteId, NoteOperation(type = OpType.REMOVE_MANY, targetIds = targetIds))
        android.util.Log.d("NoteContentRepository", "appendRemoveMany noteId=$noteId ids=${targetIds.size}")
    }

    override suspend fun appendClear(noteId: Long) {
        appendOperation(noteId, NoteOperation(type = OpType.CLEAR))
        android.util.Log.d("NoteContentRepository", "appendClear noteId=$noteId")
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            fileStore.ensureNoteDir(noteId)
            val snapshotFile = fileStore.snapshotFile(noteId)
            val operationFile = fileStore.operationFile(noteId)
            val mergedStrokeMap = readMergedStrokeData(noteId)
            strokes
                .map { strokeManager.toStrokeData(it) }
                .filter { it.points.isNotEmpty() }
                .forEach { strokeData ->
                    mergedStrokeMap[strokeData.id] = strokeData
                }

            val mergedStrokes = mergedStrokeMap.values.toList()
            val snapshot = NoteSnapshot(version = 4, strokes = mergedStrokes)

            writeSnapshotAtomically(snapshotFile, operationFile, snapshot)
            android.util.Log.d("NoteContentRepository", "compact noteId=$noteId snapshotStrokes=${mergedStrokes.size}")
            return@withLock try {
                val previewStrokes = mergedStrokes.mapNotNull { strokeData ->
                    strokeManager.buildStrokeFromData(strokeData)
                }
                generatePreview(noteId, previewStrokes, readMathWidgets(noteId))
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.w("NoteContentRepository", "generatePreview failed noteId=$noteId", t)
                null
            }
        }
    }

    override suspend fun createVersionSnapshot(noteId: Long, triggerType: VersionTriggerType, message: String?): VersionEntity? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            fileStore.ensureNoteDir(noteId)
            val mergedStrokeData = readMergedStrokeData(noteId)
            val mathWidgets = readMathWidgets(noteId)
            if (mergedStrokeData.isEmpty() && mathWidgets.isEmpty()) {
                return@withLock null
            }

            val sourceRevision = calculateContentRevision(mergedStrokeData.values.toList(), mathWidgets)
            val latestVersion = versionDao.getLatestVersion(noteId)
            if (latestVersion?.sourceRevision == sourceRevision) {
                return@withLock latestVersion
            }

            val compactedStrokes = mergedStrokeData.values.mapNotNull { strokeManager.buildStrokeFromData(it) }
            val compactedSnapshot = NoteSnapshot(version = 4, strokes = mergedStrokeData.values.toList())
            writeSnapshotAtomically(fileStore.snapshotFile(noteId), fileStore.operationFile(noteId), compactedSnapshot)
            try {
                generatePreview(noteId, compactedStrokes, mathWidgets)
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.w("NoteContentRepository", "generatePreview failed for version snapshot noteId=$noteId", t)
            }

            val versionId = versionDao.insertVersion(
                VersionEntity(
                    noteId = noteId,
                    createdAt = System.currentTimeMillis(),
                    triggerType = triggerType,
                    message = message,
                    snapshotDir = "",
                    sourceRevision = sourceRevision
                )
            )

            try {
                val versionDirectory = fileStore.copyCurrentNoteToVersion(noteId, versionId)
                val savedVersion = VersionEntity(
                    id = versionId,
                    noteId = noteId,
                    createdAt = System.currentTimeMillis(),
                    triggerType = triggerType,
                    message = message,
                    snapshotDir = versionDirectory.absolutePath,
                    sourceRevision = sourceRevision
                )
                versionDao.updateVersion(savedVersion)
                pruneOldVersions(noteId)
                return@withLock savedVersion
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                versionDao.getVersion(noteId, versionId)?.let { versionDao.deleteVersion(it) }
                fileStore.versionDir(noteId, versionId).deleteRecursively()
                throw t
            }
        }
    }

    override suspend fun listVersions(noteId: Long): List<VersionEntity> = withContext(Dispatchers.IO) {
        versionDao.getVersionsForNote(noteId)
    }

    override suspend fun restoreVersionToCurrent(noteId: Long, versionId: Long): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            versionDao.getVersion(noteId, versionId) ?: return@withLock null
            fileStore.restoreVersionToNote(noteId, versionId)
            fileStore.previewFile(noteId).takeIf { it.exists() }?.absolutePath
        }
    }

    override suspend fun restoreVersionToNewNote(noteId: Long, versionId: Long): Long? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val sourceNote = noteDao.getNoteById(noteId) ?: return@withLock null
            versionDao.getVersion(noteId, versionId) ?: return@withLock null
            val newNoteId = noteDao.insertNote(
                sourceNote.copy(
                    id = 0,
                    title = "${sourceNote.title} (Copy)",
                    createdAt = System.currentTimeMillis(),
                    deletedAt = null,
                    previewPath = null
                )
            )

            try {
                fileStore.copyVersionToNewNote(noteId, versionId, newNoteId)
                val previewPath = fileStore.previewFile(newNoteId).takeIf { it.exists() }?.absolutePath
                noteDao.getNoteById(newNoteId)?.let { insertedNote ->
                    noteDao.updateNote(insertedNote.copy(previewPath = previewPath))
                }
                return@withLock newNoteId
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                noteDao.getNoteById(newNoteId)?.let { noteDao.deleteNote(it) }
                fileStore.deleteNoteFiles(newNoteId)
                throw t
            }
        }
    }

    override suspend fun deleteVersion(noteId: Long, versionId: Long) = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            versionDao.getVersion(noteId, versionId)?.let { versionDao.deleteVersion(it) }
            fileStore.versionDir(noteId, versionId).deleteRecursively()
            Unit
        }
    }

    override fun deleteNoteFiles(noteId: Long) {
        fileStore.deleteNoteFiles(noteId)
    }

    override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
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

    private fun readMathSnapshot(noteId: Long): MathSnapshot? {
        val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
        if (!mathSnapshotFile.exists()) {
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(mathSnapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                proto.decodeFromByteArray(MathSnapshot.serializer(), bytes)
            }
        } catch (exception: Exception) {
            android.util.Log.w("NoteContentRepository", "readMathSnapshot failed noteId=$noteId", exception)
            null
        }
    }

    private fun readMathWidgets(noteId: Long): List<MathWidget> {
        val loadedWidgets = readMathSnapshot(noteId)?.widgets?.map { it.toMathWidget() } ?: emptyList()
        if (loadedWidgets.isEmpty()) {
            return emptyList()
        }

        val maxPersistedId = loadedWidgets.maxOfOrNull { widget -> widget.id.coerceAtLeast(0L) } ?: 0L
        ensureNextMathWidgetIdAtLeast(maxPersistedId + 1L)

        // Repair legacy/corrupted snapshots where widget ids are duplicated or non-positive.
        val seenIds = mutableSetOf<Long>()
        val normalizedWidgets = loadedWidgets.map { widget ->
            val persistedId = widget.id
            if (persistedId > 0L && seenIds.add(persistedId)) {
                widget
            } else {
                widget.copy(id = nextMathWidgetId())
            }
        }

        val maxNormalizedId = normalizedWidgets.maxOfOrNull { widget -> widget.id.coerceAtLeast(0L) } ?: 0L
        ensureNextMathWidgetIdAtLeast(maxNormalizedId + 1L)

        val maxDependencyGroupId = normalizedWidgets.mapNotNull { widget -> widget.dependency?.groupId }.maxOrNull() ?: 0L
        ensureNextMathDependencyGroupIdAtLeast(maxDependencyGroupId + 1L)

        return normalizedWidgets
    }

    private fun readMergedStrokeData(noteId: Long): LinkedHashMap<Int, StrokeData> {
        val snapshot = readSnapshot(noteId)
        val operations = readOperations(noteId)
        val strokeMap = LinkedHashMap<Int, StrokeData>()

        snapshot?.strokes?.forEach { strokeMap[it.id] = it }
        operations.forEach { operation ->
            applyOperation(strokeMap, operation)
        }
        return strokeMap
    }

    private fun readMergedStrokes(noteId: Long): List<Stroke> {
        val strokeMap = readMergedStrokeData(noteId)
        return strokeMap.values.mapNotNull { strokeData ->
            strokeManager.buildStrokeFromData(strokeData)
        }
    }

    private fun calculateContentRevision(strokes: List<StrokeData>, mathWidgets: List<MathWidget>): Long {
        val digest = MessageDigest.getInstance("SHA-256")
        val noteSnapshot = NoteSnapshot(version = 4, strokes = strokes.sortedBy { it.id })
        val mathSnapshot = MathSnapshot(widgets = mathWidgets.sortedBy { it.id }.map { it.toSnapshot() })
        digest.update(proto.encodeToByteArray(NoteSnapshot.serializer(), noteSnapshot))
        digest.update(proto.encodeToByteArray(MathSnapshot.serializer(), mathSnapshot))
        return digest.digest().toLongPrefix()
    }

    private fun ByteArray.toLongPrefix(): Long {
        val normalized = if (size >= Long.SIZE_BYTES) this else copyOf(Long.SIZE_BYTES)
        return ByteBuffer.wrap(normalized, 0, Long.SIZE_BYTES).long
    }

    private suspend fun pruneOldVersions(noteId: Long) {
        val versions = versionDao.getVersionsForNote(noteId)
        if (versions.size <= 50) {
            return
        }
        versions
            .sortedWith(compareBy<VersionEntity> { it.createdAt }.thenBy { it.id })
            .take(versions.size - 50)
            .forEach { version ->
                versionDao.deleteVersion(version)
                fileStore.versionDir(noteId, version.id).deleteRecursively()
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

    private fun writeMathSnapshotAtomically(mathSnapshotFile: File, snapshot: MathSnapshot) {
        val parentFile = mathSnapshotFile.parentFile ?: throw IOException("math snapshot file missing parent directory")
        val tempFile = File(parentFile, "math.bin.tmp")
        val backupFile = File(parentFile, "math.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale math snapshot backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(MathSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (mathSnapshotFile.exists() && !mathSnapshotFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing math snapshot")
            }
            if (!tempFile.renameTo(mathSnapshotFile)) {
                throw IOException("Unable to replace math snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                mathSnapshotFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(mathSnapshotFile)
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

    private fun generatePreview(noteId: Long, strokes: List<Stroke>, mathWidgets: List<MathWidget> = emptyList()): String? {
        if (strokes.isEmpty() && mathWidgets.isEmpty()) {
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

        mathWidgets.forEach { widget ->
            val widgetBounds = widget.bounds
            if (widgetBounds.width() > 0f && widgetBounds.height() > 0f) {
                if (!hasBounds) {
                    bounds.set(widgetBounds)
                    hasBounds = true
                } else {
                    bounds.union(widgetBounds)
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
            StrokePreviewRenderer.drawStroke(canvas, stroke)
        }

        if (mathWidgets.isNotEmpty()) {
            val previewViewport = android.graphics.RectF(bounds)
            val mathRenderer = mathWidgetRenderer
            mathWidgets.forEach { widget ->
                canvas.drawMathWidget(widget, previewViewport, zoom = 1f, renderer = mathRenderer)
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

private fun StrokeData.isRebuildable(): Boolean {
    if (id <= 0 || width <= 0f || !width.isFinite()) {
        return false
    }
    if (points.isEmpty()) {
        return false
    }
    return points.all { point ->
        point.x.isFinite() && point.y.isFinite() && point.p.isFinite() && point.t >= 0L
    }
}

