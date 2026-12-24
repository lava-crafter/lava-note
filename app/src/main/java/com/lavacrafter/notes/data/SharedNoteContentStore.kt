// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import java.io.File
import java.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class SharedNoteContentStore(
    private val context: Context,
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
    /**
     * Told that the note's math source was set aside. That changes what the note reads,
     * and it can happen in any read, including ones under the note lock's read mode, so the
     * repository moves the note's write generation here.
     */
    private val onMathSourceSetAside: (noteId: Long) -> Unit = {},
) {
    companion object {
        private const val TAG = "SharedNoteContentStore"

        /** The [NoteQuarantine] reason of a math source that could not be read. */
        const val UNREADABLE_MATH_SOURCE = "unreadable-math-source"
    }

    private val pageMetadataStore = PageMetadataStore(fileStore, proto)
    private val quarantine = NoteQuarantine(fileStore)
    // An unreadable math source (e.g. written by an incompatible build) is quarantined and read as none:
    // the note opens without that math rather than not at all. The file is notes/<noteId>/math/math_snapshot.bin.
    private val mathSource = MathSourceSnapshotStore(proto) { files, detail ->
        val noteId = files.first().parentFile?.parentFile?.name?.toLongOrNull() ?: throw IOException(detail)
        val entry = quarantine.newEntry(noteId, UNREADABLE_MATH_SOURCE, detail)
        files.forEach { quarantine.copyFile(entry, it) }
        // Before the source is removed: a holder that fails to remove it still counts as a write.
        onMathSourceSetAside(noteId)
    }

    internal fun <T> mathTransaction(noteId: Long, action: () -> T): T =
        mathSource.transaction(fileStore.mathSnapshotFile(noteId), action)

    fun readPageDefaults(noteId: Long): NotePageDefaults = pageMetadataStore.readDefaults(noteId)

    fun writePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        pageMetadataStore.writeDefaults(noteId, defaults)
    }

    fun allocatePageIds(noteId: Long, count: Int): List<Long> = pageMetadataStore.allocatePageIds(noteId, count)

    fun writeMathWorkspaceWidgets(noteId: Long, widgets: List<MathWidget>) = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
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
                version = 9,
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

    /** Every existing math page by workspace page id, with its coordinate system (null: default). */
    fun readMathPageSettings(noteId: Long): Map<Long, com.lavacrafter.notes.math.MathCoordinateSettings?> =
        mathPageSettings(readMathSnapshot(noteId))

    private fun mathPageSettings(loaded: MathSnapshot?): Map<Long, com.lavacrafter.notes.math.MathCoordinateSettings?> =
        normalizedWorkspaceMetadata(loaded?.workspaces.orEmpty(), loaded?.workspacePages.orEmpty()).second
            .associate { page -> page.workspacePageId to page.coordinates }

    /**
     * [branchWidgets] with their embeds resolved against the math pages: the pages' widgets and coordinate
     * settings come from one read of the math source (each read decodes and canonicalizes all of it).
     */
    fun resolveMathEmbeds(noteId: Long, branchWidgets: List<MathWidget>): List<MathWidget> {
        val loaded = readMathSnapshot(noteId)
        return com.lavacrafter.notes.math.resolveMathEmbedWidgets(readMathWorkspaceWidgets(noteId, loaded) + branchWidgets, mathPageSettings(loaded))
    }

    /** Replaces one page's coordinate settings; widgets and other pages are unchanged. */
    fun writeMathPageCoordinates(noteId: Long, workspaceId: Long, workspacePageId: Long,
        coordinates: com.lavacrafter.notes.math.MathCoordinateSettings?): MathWorkspacePageData =
        mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
            val snapshot = normalizedSnapshot(noteId)
            val page = snapshot.workspacePages.firstOrNull { it.workspaceId == workspaceId && it.workspacePageId == workspacePageId }
                ?: throw IllegalArgumentException("Unknown math page $workspacePageId")
            val updated = page.copy(coordinates = coordinates?.takeIf { it != com.lavacrafter.notes.math.MathCoordinateSettings.Default },
                updatedAt = System.currentTimeMillis())
            writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
                workspacePages = snapshot.workspacePages.map { if (it === page) updated else it }))
            return@transaction updated
        }

    fun ensureDefaultMathWorkspace(noteId: Long): MathWorkspacePageData = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
        val snapshot = normalizedSnapshot(noteId)
        val existing = snapshot.workspacePages.firstOrNull { it.workspaceId == DEFAULT_MATH_WORKSPACE_ID }
        if (existing != null && fileStore.mathSnapshotFile(noteId).exists()) return@transaction existing
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot)
        return@transaction snapshot.workspacePages.first { it.workspaceId == DEFAULT_MATH_WORKSPACE_ID }
    }

    fun createMathWorkspace(noteId: Long, name: String): MathWorkspaceData = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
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
            nextWorkspaceId = workspace.workspaceId + 1L,
            nextWorkspacePageId = page.workspacePageId + 1L,
        ))
        return@transaction workspace
    }

    fun createMathWorkspacePage(noteId: Long, workspaceId: Long, name: String? = null): MathWorkspacePageData = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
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
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            workspacePages = snapshot.workspacePages + page,
            nextWorkspacePageId = page.workspacePageId + 1L,
        ))
        return@transaction page
    }

    /**
     * [beforeWrite] runs before the file is replaced and is told whether the stored widgets of this page
     * change; a viewport-only save rewrites the same widgets.
     */
    fun writeWorkspacePageWidgets(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
        beforeWrite: (widgetsChanged: Boolean) -> Unit = {},
    ) = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
        val snapshot = normalizedSnapshot(noteId)
        require(snapshot.workspacePages.any { it.workspaceId == workspaceId && it.workspacePageId == workspacePageId }) {
            "Unknown math workspace page $workspaceId/$workspacePageId"
        }
        val normalized = normalizeWorkspaceWidgets(widgets).map {
            it.copy(workspaceId = workspaceId, workspacePageId = workspacePageId)
        }
        val (replaced, retained) = snapshot.widgets.map { it.toMathWidget() }.partition {
            it.isWorkspaceWidgetForMathPage() && it.workspaceId == workspaceId && it.workspacePageId == workspacePageId
        }
        val written = normalized.map { it.toSnapshot() }
        beforeWrite(mathSource.userContent(snapshot.copy(widgets = replaced.map { it.toSnapshot() })) !=
            mathSource.userContent(snapshot.copy(widgets = written)))
        val now = System.currentTimeMillis()
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            widgets = retained.map { it.toSnapshot() } + written,
            workspaces = snapshot.workspaces.map { workspace ->
                if (workspace.workspaceId == workspaceId) workspace.copy(updatedAt = now, lastOpenedWorkspacePageId = workspacePageId) else workspace
            },
            workspacePages = snapshot.workspacePages.map { page ->
                if (page.workspacePageId == workspacePageId) page.copy(updatedAt = now) else page
            },
        ))
    }

    fun deleteMathWorkspaceSource(noteId: Long, workspaceId: Long) = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
        val snapshot = normalizedSnapshot(noteId)
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            workspaces = snapshot.workspaces.filterNot { it.workspaceId == workspaceId }.withWorkspaceOrder(),
            workspacePages = snapshot.workspacePages.filterNot { it.workspaceId == workspaceId },
            widgets = snapshot.widgets.filterNot { widget -> widget.workspaceId == workspaceId },
            // Recorded before the IDs leave the snapshot: a note older than the counters has zero here.
            nextWorkspaceId = nextWorkspaceId(snapshot),
            nextWorkspacePageId = nextWorkspacePageId(snapshot),
        ))
    }

    fun deleteMathWorkspacePageSource(noteId: Long, workspaceId: Long, workspacePageId: Long) = mathSource.transaction(fileStore.mathSnapshotFile(noteId)) {
        val snapshot = normalizedSnapshot(noteId)
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), snapshot.copy(
            workspacePages = snapshot.workspacePages.filterNot { it.workspaceId == workspaceId && it.workspacePageId == workspacePageId },
            widgets = snapshot.widgets.filterNot { widget -> widget.workspaceId == workspaceId && widget.workspacePageId == workspacePageId },
            nextWorkspacePageId = nextWorkspacePageId(snapshot),
        ))
    }

    fun readMathWorkspaceWidgets(noteId: Long, loaded: MathSnapshot? = readMathSnapshot(noteId)): List<MathWidget> {
        val loadedWidgets = loaded?.widgets?.map { it.toMathWidget() }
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
            version = 9,
            workspaces = metadata.first,
            workspacePages = metadata.second,
            widgets = normalizeWorkspaceWidgets(loaded.widgets.map { it.toMathWidget() }).map { it.toSnapshot() },
        )
    }

    /**
     * The source a note without one starts from. It is given its identity here, not on first write: a save
     * compares user content before writing ([MathSourceSnapshotStore.userContent]), which needs an identity,
     * and the first write keeps this one.
     */
    private fun defaultMathSnapshot(): MathSnapshot {
        val now = System.currentTimeMillis()
        return MathSnapshot(
            sourceId = java.util.UUID.randomUUID().toString(),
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

    /** Never reuses a deleted workspace's ID: undo, drafts and viewports still name it. */
    private fun nextWorkspaceId(snapshot: MathSnapshot): Long = maxOf(
        snapshot.nextWorkspaceId,
        (snapshot.workspaces.maxOfOrNull { it.workspaceId } ?: 0L) + 1L,
        DEFAULT_MATH_WORKSPACE_ID + 1L,
    )

    private fun nextWorkspacePageId(snapshot: MathSnapshot): Long = maxOf(
        snapshot.nextWorkspacePageId,
        (snapshot.workspacePages.maxOfOrNull { it.workspacePageId } ?: 0L) + 1L,
        DEFAULT_MATH_WORKSPACE_PAGE_ID + 1L,
    )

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

    private fun readMathSnapshot(noteId: Long): MathSnapshot? = mathSource.read(fileStore.mathSnapshotFile(noteId))

    private fun writeMathSnapshotAtomically(mathSnapshotFile: File, snapshot: MathSnapshot) {
        mathSource.write(mathSnapshotFile, snapshot)
    }

}
