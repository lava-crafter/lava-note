// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageStoreManifestSnapshot
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.SharedNoteContentStore
import com.lavacrafter.notes.data.initializeTestNote
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.WorkspaceEntity
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import android.graphics.RectF
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.ReadingPageViewportState
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceDocument
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspacePaneState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import java.io.File
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONArray
import org.json.JSONObject

/** Deterministic data and artifact API available only to instrumented debug tests. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class DeviceTestFixture(
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext,
) {
    val database: AppDatabase = AppDatabase.getDatabase(context)
    val fileStore = NoteContentFileStore(context)
    private val pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)
    private val pageStore get() = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)

    private class SeededContent(
        val pages: List<PageContentData>,
        val strokes: List<StrokeData>,
        val images: List<ImageObjectData>,
        val math: List<MathWidget>,
    )

    /**
     * Rewrites the default branch's page store with its content as [change] makes it: a seed
     * written before the app opens the note, not an edit.
     */
    private fun rewrite(noteId: Long, change: (SeededContent) -> SeededContent) {
        val store = pageStore
        val manifest = store.readManifest(noteId, DEFAULT_NOTE_BRANCH_ID)
        val current = SeededContent(
            pages = manifest.pages.sortedBy { it.pageIndex },
            // A page's strokes include the document-global ones: each counts once.
            strokes = manifest.pages.flatMap { store.readPageStrokeData(noteId, DEFAULT_NOTE_BRANCH_ID, manifest, it.pageId) }.distinctBy { it.id },
            images = manifest.pages.flatMap { store.readPageImages(noteId, DEFAULT_NOTE_BRANCH_ID, manifest, it.pageId) },
            math = manifest.pages.flatMap { store.readPageMathWidgets(noteId, DEFAULT_NOTE_BRANCH_ID, manifest, it.pageId) },
        )
        val next = change(current)
        store.replaceContent(noteId, DEFAULT_NOTE_BRANCH_ID, next.pages, next.strokes, next.images, next.math, pendingOperationCount = 0)
    }

    fun reset(runId: String, testId: String) = runBlocking {
        database.noteDao().getAllNotesSnapshot().forEach { fileStore.deleteNoteFiles(it.id) }
        clearDatabase(database)
        DebugTestDiagnostics.reset()
        DebugTestDiagnostics.record(context, runId, testId, "fixture", "reset")
    }

    fun seedNote(
        runId: String,
        testId: String,
        title: String,
        folderId: Long? = null,
        deletedAt: Long? = null,
    ): Long = runBlocking {
        val noteId = database.noteDao().insertNote(
            NoteEntity(
                title = title,
                folderId = folderId,
                createdAt = 1_700_000_000_000L,
                deletedAt = deletedAt,
            )
        )
        initializeTestNote(fileStore, noteId)
        DebugTestDiagnostics.record(
            context,
            runId,
            testId,
            "fixture",
            "note-seeded",
            mapOf("noteId" to noteId, "title" to title, "folderId" to folderId),
        )
        noteId
    }

    fun seedMultiPageNote(runId: String, testId: String, title: String, pageCount: Int): Long = runBlocking {
        require(pageCount >= 1)
        val noteId = seedNote(runId, testId, title)
        val first = pagesOf(noteId).single()
        val extraIds = pageMetadataStore.allocatePageIds(noteId, pageCount - 1)
        val pages = buildList {
            add(first)
            extraIds.forEachIndexed { index, pageId ->
                val now = 1_700_000_000_000L + index + 1L
                add(
                    first.copy(
                        pageId = pageId,
                        pageIndex = index + 1,
                        pageKind = NotePageKind.STANDARD,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
            }
        }
        val canonical = pageMetadataStore.canonicalPageContents(noteId, pages)
        rewrite(noteId) { SeededContent(canonical, it.strokes, it.images, it.math) }
        DebugTestDiagnostics.record(
            context,
            runId,
            testId,
            "fixture",
            "multi-page-note-seeded",
            mapOf("noteId" to noteId, "pageCount" to pageCount),
        )
        noteId
    }

    /** What a branch holds, from its page store. */
    private fun <T> stored(
        noteId: Long,
        branchId: String,
        fromPageStore: (BranchPageStore, PageStoreManifestSnapshot) -> T,
    ): T {
        val store = pageStore
        return fromPageStore(store, store.readManifest(noteId, branchId))
    }

    private fun pagesOf(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): List<PageContentData> =
        stored(noteId, branchId) { _, manifest -> manifest.pages }.sortedBy { it.pageIndex }

    fun pageCount(noteId: Long): Int = pagesOf(noteId).size

    /** The default branch's pages, in order. */
    fun pages(noteId: Long): List<PageContentData> = pagesOf(noteId)

    /** Replaces the default branch's page list, its content kept. */
    fun writePages(noteId: Long, pages: List<PageContentData>) {
        val canonical = pageMetadataStore.canonicalPageContents(noteId, pages)
        rewrite(noteId) { SeededContent(canonical, it.strokes, it.images, it.math) }
    }

    /** Replaces the default branch's strokes. */
    fun writeStrokes(noteId: Long, strokes: List<StrokeData>) {
        rewrite(noteId) { SeededContent(it.pages, strokes, it.images, it.math) }
    }

    /** Page ids in page order. */
    fun pageIds(noteId: Long): List<Long> = pagesOf(noteId).map { it.pageId }

    fun imageObjects(noteId: Long): List<ImageObjectData> = stored(noteId, DEFAULT_NOTE_BRANCH_ID) { store, manifest ->
        manifest.pages.flatMap { store.readPageImages(noteId, DEFAULT_NOTE_BRANCH_ID, manifest, it.pageId) }
    }

    /** Seeds lossless high-frequency images without checking a binary fixture into the repository. */
    fun seedCheckerboardImages(
        noteId: Long,
        pageIndices: List<Int>,
        imageSizePx: Int = 2_048,
        checkerSizePx: Int = 4,
        xOnPage: Float = 97f,
        yOnPage: Float = 210f,
        width: Float = 600f,
        height: Float = 600f,
    ): List<ImageObjectData> = runBlocking {
        require(imageSizePx > 0 && checkerSizePx > 0)
        val pages = pagesOf(noteId)
        require(pageIndices.all { it in pages.indices })
        val bitmap = Bitmap.createBitmap(imageSizePx, imageSizePx, Bitmap.Config.ARGB_8888)
        val row = IntArray(imageSizePx)
        for (y in 0 until imageSizePx) {
            for (x in 0 until imageSizePx) {
                row[x] = if (((x / checkerSizePx) + (y / checkerSizePx)) % 2 == 0) Color.BLACK else Color.WHITE
            }
            bitmap.setPixels(row, 0, imageSizePx, 0, y, imageSizePx, 1)
        }
        val encoded = ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        }
        bitmap.recycle()

        val assetsDir = fileStore.ensureImageAssetsDir(noteId)
        val objects = pageIndices.mapIndexed { index, pageIndex ->
            val name = "checker-4px-$pageIndex.png"
            File(assetsDir, name).writeBytes(encoded)
            ImageObjectData(
                id = 50_000L + index,
                pageIndex = pageIndex,
                pageId = pages[pageIndex].pageId,
                sourcePath = "images/$name",
                xOnPage = xOnPage,
                yOnPage = yOnPage,
                width = width,
                height = height,
                intrinsicWidth = imageSizePx,
                intrinsicHeight = imageSizePx,
            )
        }
        rewrite(noteId) { SeededContent(it.pages, it.strokes, it.images + objects, it.math) }
        objects
    }

    fun strokeCount(noteId: Long): Int = strokeData(noteId).size

    fun strokeData(noteId: Long, branchId: String = DEFAULT_NOTE_BRANCH_ID): List<StrokeData> = stored(noteId, branchId) { store, manifest ->
        // A page's strokes include the document-global ones: each counts once.
        manifest.pages.flatMap { store.readPageStrokeData(noteId, branchId, manifest, it.pageId) }.distinctBy { it.id }
    }

    fun seedStroke(noteId: Long, points: List<Offset>, id: Int = 7_001): StrokeData = runBlocking {
        require(points.size >= 2)
        val page = pagesOf(noteId).first()
        val stroke = StrokeData(
            id = id,
            points = points.mapIndexed { index, point ->
                PointData(point.x, point.y, 0.7f, index * 12L)
            },
            color = Color.BLACK,
            width = 8f,
            toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS,
            pageIndex = 0,
            pageId = page.pageId,
        )
        rewrite(noteId) { SeededContent(it.pages, it.strokes + stroke, it.images, it.math) }
        stroke
    }

    /** Writes all [strokes] (page-0 coordinates) in one snapshot; ids start at [firstId]. */
    fun seedStrokes(
        noteId: Long,
        strokes: List<List<Offset>>,
        firstId: Int = 7_101,
        width: Float = 6f,
        pageIndex: Int = 0,
    ): Int = runBlocking {
        val page = pagesOf(noteId).single { it.pageIndex == pageIndex }
        val seeded = strokes.mapIndexed { strokeIndex, points ->
            require(points.size >= 2)
            StrokeData(
                id = firstId + strokeIndex,
                points = points.mapIndexed { index, point -> PointData(point.x, point.y, 0.7f, index * 12L) },
                color = Color.BLACK,
                width = width,
                toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS,
                pageIndex = pageIndex,
                pageId = page.pageId,
            )
        }
        rewrite(noteId) { SeededContent(it.pages, it.strokes + seeded, it.images, it.math) }
        seeded.size
    }

    fun seedMathEmbed(noteId: Long, bounds: RectF, id: Long = 9_001L): MathWidget = runBlocking {
        val page = pagesOf(noteId).first()
        val workspaceWidget = MathWidget(
            id = id - 1L,
            pageIndex = 0,
            storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = 1L,
            workspacePageId = 1L,
            contentViewport = RectF(-4f, -4f, 4f, 4f),
            geoObjects = listOf(
                GeoObject.FunctionGraph("x * x - 2", domainStart = -3.0, domainEnd = 3.0),
                GeoObject.LineSegment(-3.0, 0.0, 3.0, 0.0),
                GeoObject.Point(kotlin.math.sqrt(2.0), 0.0),
            ),
        )
        val widget = MathWidget(
            id = id,
            bounds = RectF(bounds),
            pageIndex = 1,
            notePageId = page.pageId,
            storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED,
            contentViewport = RectF(-4f, -4f, 4f, 4f),
            workspaceId = 1L,
            workspacePageId = 1L,
            embedSourceWorkspacePageIndex = workspaceWidget.pageIndex,
            embedSourceWidgetIds = listOf(workspaceWidget.id),
        )
        // The source in the note's math workspace, the embed on the page.
        SharedNoteContentStore(context, fileStore, ProtoBuf).writeMathWorkspaceWidgets(noteId, listOf(workspaceWidget))
        rewrite(noteId) { SeededContent(it.pages, it.strokes, it.images, it.math + widget) }
        widget
    }

    fun mathWidgets(noteId: Long): List<MathWidget> = stored(noteId, DEFAULT_NOTE_BRANCH_ID) { store, manifest ->
        manifest.pages.flatMap { store.readPageMathWidgets(noteId, DEFAULT_NOTE_BRANCH_ID, manifest, it.pageId) }
    }.filter(MathWidget::isEmbedWidget)

    fun seedWorkspace(
        runId: String,
        testId: String,
        name: String,
        noteIds: List<Long>,
        pinned: Boolean = true,
        workspaceId: WorkspaceId = WorkspaceId("test-workspace-${name.lowercase().replace(' ', '-')}") ,
    ): WorkspaceState = runBlocking {
        require(noteIds.isNotEmpty())
        val tabIds = noteIds.mapIndexed { index, _ -> TabId("test-tab-$index-${workspaceId.value}") }
        val tabs = noteIds.indices.associate { index ->
            val noteId = noteIds[index]
            val tabId = tabIds[index]
            tabId to WorkspaceTabState(
                tabId = tabId,
                noteId = noteId,
                title = requireNotNull(database.noteDao().getNoteById(noteId)).title,
                persistedViewState = PaneDocumentViewState(
                    branchInitialized = true,
                    readingViewports = mapOf(
                        1L to ReadingPageViewportState(1L, 1f + index, 10.0 * index, 20.0 * index, fitMode = index == 0)
                    ),
                ),
                tabOrderKey = index.toLong(),
            )
        }
        val state = WorkspaceState(
            workspaceId = workspaceId,
            metadata = WorkspaceMetadata(
                name = name,
                isPinned = pinned,
                createdAtUtcMillis = 1_700_000_000_000L,
                updatedAtUtcMillis = 1_700_000_000_100L,
                lastActivatedAtUtcMillis = 1_700_000_000_200L,
            ),
            tabs = tabs,
            documents = noteIds.associateWith { noteId ->
                WorkspaceDocument(noteId, requireNotNull(database.noteDao().getNoteById(noteId)).title)
            },
            panes = mapOf(ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, tabIds, tabIds.first())),
        )
        database.workspaceDao().upsertWorkspace(
            WorkspaceEntity(
                workspaceId = state.workspaceId.value,
                name = state.metadata.name,
                isPinned = state.metadata.isPinned,
                createdAtUtcMillis = state.metadata.createdAtUtcMillis,
                updatedAtUtcMillis = state.metadata.updatedAtUtcMillis,
                lastActivatedAtUtcMillis = state.metadata.lastActivatedAtUtcMillis,
                orderKey = state.workspaceOrderKey,
                snapshotBlob = WorkspaceSnapshotCodec.encode(state),
                foregroundDirty = false,
            )
        )
        DebugTestDiagnostics.record(
            context,
            runId,
            testId,
            "fixture",
            "workspace-seeded",
            mapOf("workspaceId" to workspaceId.value, "tabCount" to tabIds.size, "pinned" to pinned),
        )
        state
    }

    fun seedFolderChain(runId: String, testId: String, depth: Int): List<Long> = runBlocking {
        require(depth >= 0)
        val ids = ArrayList<Long>(depth)
        var parentId: Long? = null
        repeat(depth) { index ->
            parentId = database.noteDao().insertFolder(
                FolderEntity(name = "Folder ${index + 1}", parentId = parentId)
            )
            ids += requireNotNull(parentId)
        }
        DebugTestDiagnostics.record(
            context,
            runId,
            testId,
            "fixture",
            "folder-chain-seeded",
            mapOf("depth" to depth, "leafFolderId" to ids.lastOrNull()),
        )
        ids
    }

    fun writeStateSnapshot(runId: String, testId: String, name: String): File = runBlocking {
        val notes = database.noteDao().getAllNotesSnapshot()
        val folders = database.noteDao().getAllFoldersSnapshot()
        val workspaces = database.workspaceDao().getWorkspacesSnapshot()
        val payload = JSONObject()
            .put("runId", runId)
            .put("testId", testId)
            .put("name", name)
            .put("notes", JSONArray(notes.map { note ->
                JSONObject()
                    .put("id", note.id)
                    .put("title", note.title)
                    .put("folderId", note.folderId)
                    .put("deletedAt", note.deletedAt)
            }))
            .put("folders", JSONArray(folders.map { folder ->
                JSONObject()
                    .put("id", folder.id)
                    .put("name", folder.name)
                    .put("parentId", folder.parentId)
            }))
            .put("workspaces", JSONArray(workspaces.map { workspace ->
                JSONObject()
                    .put("workspaceId", workspace.workspaceId)
                    .put("name", workspace.name)
                    .put("isPinned", workspace.isPinned)
                    .put("foregroundDirty", workspace.foregroundDirty)
            }))
        val directory = File(context.filesDir, "test-artifacts/state").apply { mkdirs() }
        File(directory, "$name.json").apply { writeText(payload.toString(2)) }
    }
}

/**
 * Leaves [database] as a new install has it. In one transaction, as the app may be running: it never fills
 * empty task tables by itself, and what observes them would end for good if it saw them empty.
 */
internal fun clearDatabase(database: AppDatabase) = database.runInTransaction {
    val db = database.openHelper.writableDatabase
    db.execSQL("PRAGMA defer_foreign_keys = TRUE")
    val tables = db.query(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')",
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    tables.forEach { db.execSQL("DELETE FROM `$it`") }
    TaskSchema.initialize(db)
}
