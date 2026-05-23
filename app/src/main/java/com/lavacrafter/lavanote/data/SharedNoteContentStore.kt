package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.model.PageLayout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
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
class SharedNoteContentStore(
    private val context: Context,
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "SharedNoteContentStore"
    }

    fun loadPageContents(noteId: Long): List<PageContentData> {
        return refreshPdfPageDimensionsIfNeeded(noteId, readPageContents(noteId))
    }

    fun savePageContents(noteId: Long, pageContents: List<PageContentData>) {
        fileStore.ensureNoteDir(noteId)
        val normalized = PageLayout.canonicalPageContents(
            pageContents = pageContents,
            minimumPageCount = pageContents.maxOfOrNull { it.pageIndex + 1 } ?: 0,
        )
        writePageContentSnapshotAtomically(
            pageContentFile = fileStore.pageContentFile(noteId),
            snapshot = PageContentSnapshot(entries = normalized),
        )
        android.util.Log.d(TAG, "savePageContents noteId=$noteId entries=${normalized.size}")
    }

    fun readPageContents(noteId: Long): List<PageContentData> {
        val pageContentFile = fileStore.pageContentFile(noteId)
        if (!pageContentFile.exists()) {
            return emptyList()
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(pageContentFile))).use { input ->
                val bytes = input.readBytes()
                val snapshot = proto.decodeFromByteArray(PageContentSnapshot.serializer(), bytes)
                snapshot.entries.sortedBy { it.pageIndex }
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readPageContents failed noteId=$noteId", t)
            emptyList()
        }
    }

    fun refreshPdfPageDimensionsIfNeeded(
        noteId: Long,
        pageContents: List<PageContentData>,
    ): List<PageContentData> {
        if (pageContents.none { it.type == PageContentType.PDF && !it.sourcePath.isNullOrBlank() }) {
            return pageContents
        }

        val backend = PdfiumBackend(context)
        val handlesByPath = LinkedHashMap<String, PdfiumDocumentHandle>()
        var changed = false
        val refreshed = pageContents.map { entry ->
            if (entry.type != PageContentType.PDF || entry.sourcePath.isNullOrBlank()) {
                return@map entry
            }

            val sourceFile = resolvePdfSourceFile(noteId, entry.sourcePath) ?: return@map entry
            val handle = handlesByPath.getOrPut(sourceFile.absolutePath) {
                backend.openDocument(sourceFile) ?: return@map entry
            }
            val dimensions = backend.getPageDimensions(handle, entry.sourcePageIndex) ?: return@map entry
            val width = dimensions.width.toFloat()
            val height = dimensions.height.toFloat()
            if (width <= 0f || height <= 0f) {
                return@map entry
            }
            if (kotlin.math.abs(entry.sourcePageWidth - width) < 0.5f && kotlin.math.abs(entry.sourcePageHeight - height) < 0.5f) {
                entry
            } else {
                changed = true
                entry.copy(sourcePageWidth = width, sourcePageHeight = height)
            }
        }

        handlesByPath.values.forEach { handle ->
            try {
                handle.close()
            } catch (_: Throwable) {
                // Ignore close failures.
            }
        }

        if (changed) {
            writePageContentSnapshotAtomically(
                pageContentFile = fileStore.pageContentFile(noteId),
                snapshot = PageContentSnapshot(entries = refreshed),
            )
            android.util.Log.d(TAG, "refreshPdfPageDimensions noteId=$noteId updated=${refreshed.size}")
        }
        return refreshed
    }

    fun resolvePdfSourceFile(noteId: Long, sourcePath: String): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
        if (noteRelative.exists()) {
            return noteRelative
        }

        val pdfRelativePath = normalizedPath.removePrefix("pdf/")
        val pdfAsset = File(fileStore.pdfAssetsDir(noteId), pdfRelativePath)
        if (pdfAsset.exists()) {
            return pdfAsset
        }

        return if (normalizedPath.startsWith("/")) {
            File(normalizedPath).takeIf { it.exists() }
        } else {
            null
        }
    }

    fun replaceMathWidgetsOnPage(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): List<MathWidget> {
        val existingWidgets = readMathWidgets(noteId)
        val mergedWidgets = existingWidgets.filterNot { it.pageIndex == pageIndex } + widgets.map { it.copy(pageIndex = pageIndex) }
        writeMathWidgets(noteId, mergedWidgets)
        return mergedWidgets
    }

    fun writeMathWidgets(noteId: Long, widgets: List<MathWidget>) {
        fileStore.ensureNoteDir(noteId)
        writeMathSnapshotAtomically(
            fileStore.mathSnapshotFile(noteId),
            MathSnapshot(widgets = widgets.map { it.toSnapshot() }),
        )
    }

    fun readMathWidgets(noteId: Long): List<MathWidget> {
        val loadedWidgets = readMathSnapshot(noteId)?.widgets?.map { it.toMathWidget() } ?: emptyList()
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

    fun writeImageObjects(noteId: Long, imageObjects: List<ImageObjectData>) {
        fileStore.ensureNoteDir(noteId)
        writeImageObjectSnapshotAtomically(
            imageObjectFile = fileStore.imageObjectFile(noteId),
            snapshot = ImageObjectSnapshot(objects = imageObjects.normalizedImageObjects()),
        )
        android.util.Log.d(TAG, "writeImageObjects noteId=$noteId images=${imageObjects.size}")
    }

    fun readImageObjects(noteId: Long): List<ImageObjectData> {
        val imageObjectFile = fileStore.imageObjectFile(noteId)
        if (!imageObjectFile.exists()) {
            return emptyList()
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(imageObjectFile))).use { input ->
                val bytes = input.readBytes()
                val snapshot = proto.decodeFromByteArray(ImageObjectSnapshot.serializer(), bytes)
                snapshot.objects.normalizedImageObjects()
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readImageObjects failed noteId=$noteId", t)
            emptyList()
        }
    }

    fun shiftSharedPagesForPdfInsert(
        noteId: Long,
        insertedPageStart: Int,
        insertedPageCount: Int,
    ) {
        val mathWidgets = readMathWidgets(noteId)
        val imageObjects = readImageObjects(noteId)

        writeMathSnapshotAtomically(
            fileStore.mathSnapshotFile(noteId),
            MathSnapshot(
                widgets = mathWidgets.map { widget ->
                    if (widget.pageIndex >= insertedPageStart) {
                        widget.copy(pageIndex = widget.pageIndex + insertedPageCount)
                    } else {
                        widget
                    }.toSnapshot()
                },
            ),
        )
        writeImageObjectSnapshotAtomically(
            fileStore.imageObjectFile(noteId),
            ImageObjectSnapshot(
                objects = imageObjects.map { imageObject ->
                    if (imageObject.pageIndex >= insertedPageStart) {
                        imageObject.copy(pageIndex = imageObject.pageIndex + insertedPageCount)
                    } else {
                        imageObject
                    }
                }.normalizedImageObjects(),
            ),
        )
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

    private fun writePageContentSnapshotAtomically(pageContentFile: File, snapshot: PageContentSnapshot) {
        val parentFile = pageContentFile.parentFile ?: throw IOException("page content file missing parent directory")
        val tempFile = File(parentFile, "page_content.bin.tmp")
        val backupFile = File(parentFile, "page_content.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale page content backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(PageContentSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (pageContentFile.exists() && !pageContentFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing page content snapshot")
            }
            if (!tempFile.renameTo(pageContentFile)) {
                throw IOException("Unable to replace page content snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                pageContentFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(pageContentFile)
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

    private fun writeImageObjectSnapshotAtomically(imageObjectFile: File, snapshot: ImageObjectSnapshot) {
        val parentFile = imageObjectFile.parentFile ?: throw IOException("image object file missing parent directory")
        val tempFile = File(parentFile, "image_objects.bin.tmp")
        val backupFile = File(parentFile, "image_objects.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale image object backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(ImageObjectSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (imageObjectFile.exists() && !imageObjectFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing image object snapshot")
            }
            if (!tempFile.renameTo(imageObjectFile)) {
                throw IOException("Unable to replace image object snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                imageObjectFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(imageObjectFile)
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
