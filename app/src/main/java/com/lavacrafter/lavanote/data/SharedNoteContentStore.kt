package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_PAGE_ID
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
        val snapshot = readMathSnapshot(noteId) ?: defaultMathSnapshot()
        val normalized = normalizeWorkspaceWidgets(widgets.filter { it.isWorkspaceWidgetForMathPage() })
        val pages = normalized.mapNotNull { widget ->
            val workspaceId = widget.workspaceId ?: return@mapNotNull null
            val workspacePageId = widget.workspacePageId ?: return@mapNotNull null
            workspaceId to workspacePageId
        }.toSet()
        val retained = snapshot.widgets.map { it.toMathWidget() }
            .filter { existing ->
                !existing.isWorkspaceWidgetForMathPage() ||
                    (existing.workspaceId to existing.workspacePageId) !in pages
            }
        writeMathSnapshotAtomically(
            fileStore.mathSnapshotFile(noteId),
            snapshot.copy(
                version = 7,
                workspaces = normalizedWorkspaceMetadata(snapshot.workspaces, snapshot.workspacePages).first,
                workspacePages = normalizedWorkspaceMetadata(snapshot.workspaces, snapshot.workspacePages).second,
                widgets = (retained + normalized).filter { it.isWorkspaceWidgetForMathPage() }.map { it.toSnapshot() },
            ),
        )
    }

    fun readMathWorkspaces(noteId: Long): List<MathWorkspaceData> {
        return normalizedSnapshot(noteId).workspaces.sortedBy { it.orderIndex }
    }

    fun readMathWorkspacePages(noteId: Long, workspaceId: Long): List<MathWorkspacePageData> {
        return normalizedSnapshot(noteId).workspacePages
            .filter { it.workspaceId == workspaceId }
            .sortedBy { it.orderIndex }
    }

    fun ensureDefaultMathWorkspace(noteId: Long): MathWorkspacePageData {
        val snapshot = normalizedSnapshot(noteId)
        val existing = snapshot.workspacePages.firstOrNull { it.workspaceId == DEFAULT_MATH_WORKSPACE_ID }
        if (existing != null && fileStore.mathSnapshotFile(noteId).exists()) return existing
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot)
        return snapshot.workspacePages.first { it.workspaceId == DEFAULT_MATH_WORKSPACE_ID }
    }

    fun createMathWorkspace(noteId: Long, name: String): MathWorkspaceData {
        val snapshot = normalizedSnapshot(noteId)
        val now = System.currentTimeMillis()
        val workspace = MathWorkspaceData(
            workspaceId = nextWorkspaceId(snapshot),
            name = name.trim().ifBlank { "Workspace ${snapshot.workspaces.size + 1}" },
            createdAt = now,
            updatedAt = now,
            orderIndex = snapshot.workspaces.size,
        )
        val page = MathWorkspacePageData(
            workspacePageId = nextWorkspacePageId(snapshot),
            workspaceId = workspace.workspaceId,
            orderIndex = 0,
            createdAt = now,
            updatedAt = now,
        )
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            workspaces = snapshot.workspaces + workspace,
            workspacePages = snapshot.workspacePages + page,
        ))
        return workspace
    }

    fun createMathWorkspacePage(noteId: Long, workspaceId: Long, name: String? = null): MathWorkspacePageData {
        val snapshot = normalizedSnapshot(noteId)
        require(snapshot.workspaces.any { it.workspaceId == workspaceId }) { "Unknown math workspace $workspaceId" }
        val now = System.currentTimeMillis()
        val page = MathWorkspacePageData(
            workspacePageId = nextWorkspacePageId(snapshot),
            workspaceId = workspaceId,
            orderIndex = snapshot.workspacePages.count { it.workspaceId == workspaceId },
            name = name?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = now,
            updatedAt = now,
        )
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(workspacePages = snapshot.workspacePages + page))
        return page
    }

    fun writeWorkspacePageWidgets(noteId: Long, workspaceId: Long, workspacePageId: Long, widgets: List<MathWidget>) {
        val snapshot = normalizedSnapshot(noteId)
        require(snapshot.workspacePages.any { it.workspaceId == workspaceId && it.workspacePageId == workspacePageId }) {
            "Unknown math workspace page $workspaceId/$workspacePageId"
        }
        val normalized = normalizeWorkspaceWidgets(widgets).map {
            it.copy(workspaceId = workspaceId, workspacePageId = workspacePageId)
        }
        val retained = snapshot.widgets.map { it.toMathWidget() }.filterNot {
            it.isWorkspaceWidgetForMathPage() && it.workspaceId == workspaceId && it.workspacePageId == workspacePageId
        }
        val now = System.currentTimeMillis()
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            widgets = (retained + normalized).map { it.toSnapshot() },
            workspaces = snapshot.workspaces.map { workspace ->
                if (workspace.workspaceId == workspaceId) workspace.copy(updatedAt = now, lastOpenedWorkspacePageId = workspacePageId) else workspace
            },
            workspacePages = snapshot.workspacePages.map { page ->
                if (page.workspacePageId == workspacePageId) page.copy(updatedAt = now) else page
            },
        ))
    }

    fun deleteMathWorkspaceSource(noteId: Long, workspaceId: Long) {
        val snapshot = normalizedSnapshot(noteId)
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            workspaces = snapshot.workspaces.filterNot { it.workspaceId == workspaceId }.withWorkspaceOrder(),
            workspacePages = snapshot.workspacePages.filterNot { it.workspaceId == workspaceId },
            widgets = snapshot.widgets.filterNot { widget -> widget.workspaceId == workspaceId },
        ))
    }

    fun deleteMathWorkspacePageSource(noteId: Long, workspaceId: Long, workspacePageId: Long) {
        val snapshot = normalizedSnapshot(noteId)
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            workspacePages = snapshot.workspacePages.filterNot { it.workspaceId == workspaceId && it.workspacePageId == workspacePageId },
            widgets = snapshot.widgets.filterNot { widget -> widget.workspaceId == workspaceId && widget.workspacePageId == workspacePageId },
        ))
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
        val normalizedWidgets = normalizeWorkspaceWidgets(loadedWidgets).map { widget ->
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

    private fun normalizedSnapshot(noteId: Long): MathSnapshot {
        val loaded = readMathSnapshot(noteId) ?: defaultMathSnapshot()
        val metadata = normalizedWorkspaceMetadata(loaded.workspaces, loaded.workspacePages)
        return loaded.copy(
            version = 7,
            workspaces = metadata.first,
            workspacePages = metadata.second,
            widgets = normalizeWorkspaceWidgets(loaded.widgets.map { it.toMathWidget() }).map { it.toSnapshot() },
        )
    }

    private fun defaultMathSnapshot(): MathSnapshot {
        val now = System.currentTimeMillis()
        return MathSnapshot(
            workspaces = listOf(MathWorkspaceData(DEFAULT_MATH_WORKSPACE_ID, "Math", now, now, 0, lastOpenedWorkspacePageId = DEFAULT_MATH_WORKSPACE_PAGE_ID)),
            workspacePages = listOf(MathWorkspacePageData(DEFAULT_MATH_WORKSPACE_PAGE_ID, DEFAULT_MATH_WORKSPACE_ID, 0, createdAt = now, updatedAt = now)),
        )
    }

    private fun normalizeWorkspaceWidgets(widgets: List<MathWidget>): List<MathWidget> {
        return widgets.filter { it.isWorkspaceWidgetForMathPage() }.map { widget ->
            widget.copy(
                storageRole = com.lavacrafter.notes.math.MathWidgetStorageRole.WORKSPACE,
                workspaceId = widget.workspaceId ?: DEFAULT_MATH_WORKSPACE_ID,
                workspacePageId = widget.workspacePageId ?: DEFAULT_MATH_WORKSPACE_PAGE_ID,
            )
        }
    }

    private fun normalizedWorkspaceMetadata(
        workspaces: List<MathWorkspaceData>,
        pages: List<MathWorkspacePageData>,
    ): Pair<List<MathWorkspaceData>, List<MathWorkspacePageData>> {
        if (workspaces.isNotEmpty() && pages.isNotEmpty()) return workspaces.withWorkspaceOrder() to pages
        val defaults = defaultMathSnapshot()
        return (if (workspaces.isEmpty()) defaults.workspaces else workspaces.withWorkspaceOrder()) to
            (if (pages.isEmpty()) defaults.workspacePages else pages)
    }

    private fun List<MathWorkspaceData>.withWorkspaceOrder(): List<MathWorkspaceData> = mapIndexed { index, workspace ->
        workspace.copy(orderIndex = index)
    }

    private fun nextWorkspaceId(snapshot: MathSnapshot): Long = (snapshot.workspaces.maxOfOrNull { it.workspaceId } ?: 0L) + 1L

    private fun nextWorkspacePageId(snapshot: MathSnapshot): Long = (snapshot.workspacePages.maxOfOrNull { it.workspacePageId } ?: 0L) + 1L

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
