package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.isWorkspaceWidgetForMathPage
import com.lavacrafter.notes.math.nextMathWidgetId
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
class SharedNoteContentStore(
    private val context: Context,
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "SharedNoteContentStore"
    }

    private val pageMetadataStore = PageMetadataStore(fileStore, proto)

    fun readPageDefaults(noteId: Long): NotePageDefaults = pageMetadataStore.readDefaults(noteId)

    fun writePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        pageMetadataStore.writeDefaults(noteId, defaults)
    }

    fun allocatePageIds(noteId: Long, count: Int): List<Long> = pageMetadataStore.allocatePageIds(noteId, count)

    fun writeMathWorkspaceWidgets(noteId: Long, widgets: List<MathWidget>) {
        fileStore.ensureNoteDir(noteId)
        writeMathSnapshotAtomically(
            fileStore.mathSnapshotFile(noteId),
            MathSnapshot(widgets = widgets.filter { it.isWorkspaceWidgetForMathPage() }.map { it.toSnapshot() }),
        )
    }

    fun readMathWorkspaceWidgets(noteId: Long): List<MathWidget> {
        val loadedWidgets = readMathSnapshot(noteId)?.widgets?.map { it.toMathWidget() }
            ?.filter { it.isWorkspaceWidgetForMathPage() }
            ?: emptyList()
        if (loadedWidgets.isEmpty()) {
            android.util.Log.d(TAG, "readMathWidgets noteId=$noteId empty")
            return emptyList()
        }

        val maxPersistedId = loadedWidgets.maxOfOrNull { widget -> widget.id.coerceAtLeast(0L) } ?: 0L
        ensureNextMathWidgetIdAtLeast(maxPersistedId + 1L)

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

        android.util.Log.d(
            TAG,
            "readMathWidgets noteId=$noteId loaded=${loadedWidgets.size} normalized=${normalizedWidgets.size} maxId=$maxNormalizedId maxDependencyGroupId=$maxDependencyGroupId",
        )

        return normalizedWidgets
    }

    fun resolveSupportedImageExtension(uri: Uri): String? {
        val sourceName = runCatching { resolveSourceFileName(uri) }.getOrNull().orEmpty()
        val nameExtension = sourceName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
            .takeIf { it.isNotBlank() }
        normalizedSupportedImageExtension(nameExtension)?.let { return it }

        val mimeType = context.contentResolver.getType(uri)?.lowercase().orEmpty()
        val mimeExtension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.lowercase()
        normalizedSupportedImageExtension(mimeExtension)?.let { return it }

        return when (mimeType) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            else -> null
        }
    }

    fun readBitmapDimensions(file: File): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width <= 0 || height <= 0) {
            return null
        }
        return width to height
    }

    fun fitImageSize(
        intrinsicWidth: Int,
        intrinsicHeight: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): Pair<Float, Float> {
        val safeWidth = intrinsicWidth.coerceAtLeast(1).toFloat()
        val safeHeight = intrinsicHeight.coerceAtLeast(1).toFloat()
        val maxWidth = pageWidthPx * 0.7f
        val maxHeight = pageHeightPx * 0.7f
        val scale = minOf(1f, maxWidth / safeWidth, maxHeight / safeHeight).coerceAtLeast(0.001f)
        return (safeWidth * scale).coerceAtLeast(1f) to (safeHeight * scale).coerceAtLeast(1f)
    }

    private fun readMathSnapshot(noteId: Long): MathSnapshot? {
        val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
        if (!mathSnapshotFile.exists()) {
            android.util.Log.d(TAG, "readMathSnapshot missing noteId=$noteId path=${mathSnapshotFile.absolutePath}")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(mathSnapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                val snapshot = proto.decodeFromByteArray(MathSnapshot.serializer(), bytes)
                android.util.Log.d(
                    TAG,
                    "readMathSnapshot ok noteId=$noteId fileBytes=${mathSnapshotFile.length()} decodedBytes=${bytes.size} widgets=${snapshot.widgets.size}",
                )
                snapshot
            }
        } catch (exception: Exception) {
            android.util.Log.w(
                TAG,
                "readMathSnapshot failed noteId=$noteId fileBytes=${mathSnapshotFile.length()} error=${exception::class.java.simpleName}:${exception.message}",
                exception,
            )
            null
        }
    }

    private fun writeMathSnapshotAtomically(mathSnapshotFile: File, snapshot: MathSnapshot) {
        val parentFile = mathSnapshotFile.parentFile ?: throw IOException("math snapshot file missing parent directory")
        parentFile.mkdirs()
        val tempFile = File(parentFile, "math_snapshot.bin.tmp")
        val backupFile = File(parentFile, "math_snapshot.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale math snapshot backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(MathSnapshot.serializer(), snapshot))
            outputStream.flush()
        }
        android.util.Log.d(
            TAG,
            "writeMathSnapshotAtomically prepared path=${mathSnapshotFile.absolutePath} tempBytes=${tempFile.length()} widgets=${snapshot.widgets.size}",
        )

        var replacedSnapshot = false
        try {
            if (mathSnapshotFile.exists() && !mathSnapshotFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing math snapshot")
            }
            if (!tempFile.renameTo(mathSnapshotFile)) {
                throw IOException("Unable to replace math snapshot")
            }
            replacedSnapshot = true
            android.util.Log.d(
                TAG,
                "writeMathSnapshotAtomically success path=${mathSnapshotFile.absolutePath} bytes=${mathSnapshotFile.length()} widgets=${snapshot.widgets.size}",
            )
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            android.util.Log.e(
                TAG,
                "writeMathSnapshotAtomically failed path=${mathSnapshotFile.absolutePath} widgets=${snapshot.widgets.size}",
                exception,
            )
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

}
