// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_PAGE_ID
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.math.placedAt
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import androidx.ink.strokes.Stroke as InkStroke
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageOperationsTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var strokeManager: StrokeManager
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var pageStore: BranchPageContentStore
    private var noteId: Long = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        strokeManager = StrokeManager()
        repository = NoteContentRepository(context, strokeManager)
        fileStore = NoteContentFileStore(context)
        pageStore = BranchPageContentStore(context, fileStore, PageMetadataStore(fileStore), ProtoBuf)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun addMoveCopyAndPerPageMetadataUseStableIds() = runBlocking {
        val initial = repository.loadPageContents(noteId).single()
        repository.updatePageDefaults(
            noteId,
            NotePageDefaults(
                defaultPageSize = PageSizeData(500f, 700f),
                defaultBackground = PageBackgroundData(PageBackgroundKind.GRID),
            ),
        )
        val added = requireNotNull(repository.addStandardPage(noteId, insertAtPageIndex = 0)).pageContents.first()

        assertTrue(initial.pageId > 0L)
        assertNotEquals(initial.pageId, added.pageId)
        assertEquals(PageSizeData(500f, 700f), added.pageSize)
        assertEquals(PageBackgroundKind.GRID, added.background.kind)

        val moved = requireNotNull(repository.movePage(noteId, added.pageId, 1)).pageContents
        assertEquals(added.pageId, moved.last().pageId)
        assertEquals(listOf(0, 1), moved.map { it.pageIndex })

        val copiedId = requireNotNull(repository.copyPage(noteId, added.pageId)).affectedPageId
        val copied = repository.loadPageContents(noteId).first { it.pageId == copiedId }
        assertNotEquals(added.pageId, copied.pageId)
        assertEquals(PageSizeData(500f, 700f), copied.pageSize)
        assertEquals(PageBackgroundKind.GRID, copied.background.kind)
    }

    @Test
    fun pageMetadataSaveAfterMigrationIsVisibleOnReopen() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val original = repository.loadPage(noteId, branchId, 0).pageContent!!
        val updated = original.copy(
            background = PageBackgroundData(PageBackgroundKind.LINED),
            updatedAt = original.updatedAt + 1,
        )

        repository.savePageContents(noteId, branchId, listOf(updated))

        val reopened = NoteContentRepository(RuntimeEnvironment.getApplication(), StrokeManager())
        assertEquals(updated, reopened.loadNote(noteId, branchId).pageContents.single())
        assertEquals(updated, reopened.loadPage(noteId, branchId, 0).pageContent)
        assertFalse(fileStore.branchPageLegacySyncFile(noteId, branchId).exists())
    }

    @Test
    fun interruptedLegacyPageWriteIsReplayedBeforePageBackedRead() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val original = repository.loadPage(noteId, branchId, 0).pageContent!!
        val second = original.copy(
            pageId = PageMetadataStore(fileStore).allocatePageIds(noteId, 1).single(),
            pageIndex = 1,
            updatedAt = original.updatedAt + 1,
        )
        // Simulate process death after the legacy page snapshot, before its page-store mirror.
        fileStore.branchPageLegacySyncFile(noteId, branchId).writeText("1")
        pageStore.savePageContents(noteId, branchId, listOf(original, second))

        val reopened = NoteContentRepository(RuntimeEnvironment.getApplication(), StrokeManager())
        assertEquals(listOf(original.pageId, second.pageId), reopened.loadNote(noteId, branchId).pageContents.map { it.pageId })
        assertEquals(second.pageId, reopened.loadPage(noteId, branchId, 1).pageId)
        assertFalse(fileStore.branchPageLegacySyncFile(noteId, branchId).exists())
    }

    @Test
    fun pageSnapshotRecoversVerifiedLegacyBackupBeforeLoading() = runBlocking {
        val original = repository.loadPageContents(noteId)
        val target = fileStore.branchPageContentFile(noteId, DEFAULT_NOTE_BRANCH_ID)
        val backup = java.io.File("${target.path}.bak")
        target.copyTo(backup, overwrite = true)
        target.writeText("corrupt")

        val recovered = repository.loadPageContents(noteId)

        assertEquals(original, recovered)
        assertFalse(backup.exists())
    }

    @Test
    fun aNewPageTakesThePreviousPageSizeAndOnlyAFirstPageTheDefaultSize() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val initial = repository.loadPageContents(noteId, branchId).single()
        repository.savePageContents(noteId, branchId, listOf(initial.copy(pageSize = PageSizeData(595f, 842f))))
        repository.updatePageDefaults(
            noteId,
            NotePageDefaults(
                defaultPageSize = PageSizeData(1123f, 794f),
                defaultBackground = PageBackgroundData(PageBackgroundKind.GRID),
            ),
        )

        val appended = requireNotNull(repository.addStandardPage(noteId, branchId)).pageContents.last()
        assertEquals(PageSizeData(595f, 842f), appended.pageSize)
        assertEquals(PageBackgroundKind.GRID, appended.background.kind)

        val first = requireNotNull(repository.addStandardPage(noteId, branchId, 0)).pageContents.first()
        assertEquals(PageSizeData(1123f, 794f), first.pageSize)

        // Pages: first (1123x794), initial (595x842), appended (595x842).
        val afterFirst = requireNotNull(repository.addStandardPage(noteId, branchId, 1)).pageContents[1]
        assertEquals(PageSizeData(1123f, 794f), afterFirst.pageSize)
        val afterInitial = requireNotNull(repository.addStandardPage(noteId, branchId, 3)).pageContents[3]
        assertEquals(PageSizeData(595f, 842f), afterInitial.pageSize)
    }

    @Test
    fun deletingOnlyPageCreatesFreshBlankPage() = runBlocking {
        val original = repository.loadPageContents(noteId).single()
        repository.deletePage(noteId, original.pageId)
        val replacement = repository.loadPageContents(noteId).single()

        assertTrue(replacement.pageId > original.pageId)
        assertEquals(NotePageKind.STANDARD, replacement.pageKind)
        assertEquals(PageBackgroundKind.BLANK, replacement.background.kind)
    }

    /** A batch whose commit record would not fit is taken by a rebuild from the legacy files. */
    @Test
    fun aBatchTooLargeForOneCommitIsRebuiltFromLegacy() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val small = NoteContentRepository(RuntimeEnvironment.getApplication(), StrokeManager(), null, maxPageCommitBytes = 64)
        val page = small.loadPage(noteId, branchId, 0).pageContent!!
        val stored = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
        val generation = stored.readManifest(noteId, branchId).storageGeneration

        small.appendMutations(noteId, (1..40).map { id -> BranchNoteMutation(branchId, OpType.ADD, testStroke(id, page)) })

        assertEquals((1..40).toList(), stored.readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
        assertTrue("a new generation", stored.readManifest(noteId, branchId).storageGeneration > generation)
        assertFalse(fileStore.branchPageLegacySyncFile(noteId, branchId).exists())
        assertFalse("nothing was damaged", fileStore.quarantineDir(noteId).exists())
        small.appendMutations(noteId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = listOf(7))))
        assertEquals((1..40).filter { it != 7 }, stored.readPageStrokeData(noteId, branchId, page.pageId).map { it.id }.sorted())
    }

    @Test
    fun freshRepositoryCreatesDefaultBranchAndPage() = runBlocking {
        val freshNoteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            val pages = repository.loadPageContents(freshNoteId)

            assertEquals(1, pages.size)
            assertTrue(pages.single().pageId > 0L)
            assertTrue(fileStore.branchesFile(freshNoteId).isFile)
            assertTrue(fileStore.branchPageContentFile(freshNoteId, DEFAULT_NOTE_BRANCH_ID).isFile)
        } finally {
            fileStore.deleteNoteFiles(freshNoteId)
        }
    }

    @Test
    fun legacyStrokeHandoffRecoversBeforePageSessionReadAndNextMutation() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val page = repository.loadPage(noteId, branchId, 0)
        val marker = fileStore.branchPageLegacySyncFile(noteId, branchId)
        marker.writeText("1") // Process died after the legacy append, before page-store publication.
        StrokeBranchStore(fileStore, StrokeManager(), ProtoBuf).appendOperations(
            noteId,
            branchId,
            listOf(NoteOperation(OpType.ADD, stroke = StrokeData(
                id = 51,
                points = listOf(PointData(1f, 2f, 1f, 1L), PointData(3f, 4f, 1f, 2L)),
                color = 0xff000000.toInt(),
                width = 4f,
                toolType = 0,
                pageIndex = 0,
                pageId = page.pageId,
            ))),
        )

        // A new repository/session must not return the previously published (empty) page.
        val reopened = NoteContentRepository(RuntimeEnvironment.getApplication(), StrokeManager())
        val session = requireNotNull(reopened.openDocumentSession(noteId, branchId))
        try {
            assertEquals(page.pageId, session.manifest(refresh = true).pages.single().pageId)
            val stored = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
            assertEquals(listOf(51), stored.readPageStrokeData(noteId, branchId, page.pageId).map { it.id })
            assertFalse(marker.exists())
            reopened.appendRemoveMany(noteId, branchId, listOf(51))
            assertTrue(stored.readPageStrokeData(noteId, branchId, page.pageId).isEmpty())
            marker.writeText("1") // A second crash after both stores committed, before clearing the marker.
            assertEquals(2, session.manifest(refresh = true).pendingOperationCount)
            assertFalse(marker.exists())
            assertTrue(stored.readPageStrokeData(noteId, branchId, page.pageId).isEmpty())
        } finally {
            session.close()
        }
    }

    @Test
    fun pageSessionReservesStrokeIdsFromUnloadedPagesAndOtherBranches() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val first = repository.loadPageContents(noteId).single()
        repository.addStandardPage(noteId)
        val third = repository.addStandardPage(noteId).pageContents.last()
        val otherBranch = repository.createEmptyNoteBranch(noteId, "Other")
        val otherPage = repository.loadPageContents(noteId, otherBranch.branchId).single()
        val legacy = StrokeBranchStore(fileStore, strokeManager, ProtoBuf)
        // Empty input points keep this metadata/routing test independent of the device-only Ink JNI.
        legacy.writeSnapshot(noteId, branchId, listOf(
            strokeData(2, first).copy(points = emptyList()),
            strokeData(100, third).copy(points = emptyList()),
        ))
        legacy.writeSnapshot(noteId, otherBranch.branchId, listOf(strokeData(200, otherPage).copy(points = emptyList())))

        val reopenedManager = StrokeManager()
        val reopened = NoteContentRepository(RuntimeEnvironment.getApplication(), reopenedManager)
        val session = reopened.openDocumentSession(noteId, branchId)
        try {
            session.updateDemand(DocumentPageDemand("pane", setOf(first.pageId), motion = DocumentViewportMotion.PowerSaver))
            assertTrue(session.pageStates()[third.pageId] is DocumentPageState.Unloaded)
            val newId = reopenedManager.allocateStrokeId()
            assertTrue(newId > 200)
            reopened.appendAdd(noteId, branchId, testStroke(newId, first))
            val stored = BranchPageStore(fileStore, reopenedManager, ProtoBuf)
            assertEquals(listOf(100), stored.readPageStrokeData(noteId, branchId, third.pageId).map { it.id })
            assertEquals(setOf(2, newId), stored.readPageStrokeData(noteId, branchId, first.pageId).map { it.id }.toSet())
        } finally {
            session.close()
        }
    }

    @Test
    fun savingMaterializedMathPagesPreservesUnloadedPageWidgets() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val first = repository.loadPageContents(noteId).single()
        repository.addStandardPage(noteId)
        val third = repository.addStandardPage(noteId).pageContents.last()
        val firstWidget = MathWidget(
            id = 10L, notePageId = first.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(first.pageIndex),
            storageRole = MathWidgetStorageRole.NOTE_PAGE, label = "before",
        )
        val thirdWidget = MathWidget(
            id = 30L, notePageId = third.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(third.pageIndex),
            storageRole = MathWidgetStorageRole.NOTE_PAGE, label = "keep",
        )
        val workspaceWidget = MathWidget(
            id = 40L, storageRole = MathWidgetStorageRole.WORKSPACE, label = "source",
            workspaceId = DEFAULT_MATH_WORKSPACE_ID, workspacePageId = DEFAULT_MATH_WORKSPACE_PAGE_ID,
        )
        repository.saveMathWidgets(noteId, branchId, listOf(firstWidget, thirdWidget, workspaceWidget))
        val session = repository.openDocumentSession(noteId, branchId)
        try {
            val loaded = session.updateDemand(DocumentPageDemand(
                "pane", setOf(first.pageId), motion = DocumentViewportMotion.PowerSaver,
            ))
            assertEquals(setOf(first.pageId), loaded.readyPages.map { it.pageId }.toSet())
            repository.saveMathWidgetsForPages(
                noteId, branchId, setOf(first.pageId), listOf(firstWidget.copy(label = "after")),
            )
            assertEquals("after", repository.loadPage(noteId, branchId, 0).mathWidgets.single().label)
            assertEquals("keep", repository.loadPage(noteId, branchId, third.pageIndex).mathWidgets.single().label)
            repository.saveMathWidgetsForPages(noteId, branchId, setOf(first.pageId), emptyList())
            assertTrue(repository.loadPage(noteId, branchId, 0).mathWidgets.isEmpty())
            assertEquals(listOf(30L), repository.loadPage(noteId, branchId, third.pageIndex).mathWidgets.map { it.id })
            assertEquals(listOf(30L), BranchMathEmbedStore(fileStore, ProtoBuf)
                .readWidgets(noteId, branchId).map { it.id })
            assertEquals(listOf(40L), repository.loadMathWorkspaceWidgets(
                noteId, DEFAULT_MATH_WORKSPACE_ID, DEFAULT_MATH_WORKSPACE_PAGE_ID,
            ).map { it.id })
        } finally {
            session.close()
        }
    }

    @Test
    fun sessionKeepsItsManifestUntilTheRepositoryWritesTheNote() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val first = repository.loadPageContents(noteId).single()
        repository.loadPage(noteId, branchId, 0) // Migrate to page storage.
        val session = repository.openDocumentSession(noteId, branchId)
        try {
            val demand = DocumentPageDemand("pane", setOf(first.pageId), motion = DocumentViewportMotion.PowerSaver)
            val opened = session.updateDemand(demand)
            // Nothing wrote the note, so the next demand keeps the manifest it already read.
            assertSame(opened.manifest, session.updateDemand(demand).manifest)
            // Panes re-select the active branch on every interaction; that writes nothing.
            repository.setActiveNoteBranch(noteId, branchId)
            assertSame(opened.manifest, session.updateDemand(demand).manifest)
            assertTrue(session.servesFromMemory(setOf(first.pageId)))

            val added = repository.addStandardPage(noteId).pageContents.last()
            // Fast motion must wait for the read again: the write may retire what is in memory.
            assertFalse(session.servesFromMemory(setOf(first.pageId)))
            val afterAdd = session.updateDemand(demand.copy(visiblePageIds = setOf(added.pageId)))
            assertEquals(listOf(first.pageId, added.pageId), afterAdd.manifest.pages.map { it.pageId })
            assertEquals(listOf(added.pageId), afterAdd.readyPages.map { it.pageId })
        } finally {
            session.close()
        }
    }

    @Test
    fun previewAndCompactionReuseCurrentSessionPagesInsteadOfRebuilding() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val first = repository.loadPageContents(noteId).single()
        repository.loadPage(noteId, branchId, 0) // Migrate to page storage.
        val rebuilds = mutableListOf<Long>()
        com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer =
            object : com.lavacrafter.notes.performance.NativeConstructionDiagnosticSink {
                override fun pageStarted(noteId: Long, branchId: String, pageId: Long): Long {
                    rebuilds += pageId
                    return rebuilds.size.toLong()
                }
                override fun pageFinished(ticket: Long, rebuiltStrokes: Int, failed: Boolean, cancelled: Boolean) = Unit
            }
        val session = repository.openDocumentSession(noteId, branchId)
        try {
            val demand = DocumentPageDemand("pane", setOf(first.pageId), motion = DocumentViewportMotion.PowerSaver)
            session.updateDemand(demand)
            assertEquals(listOf(first.pageId), rebuilds)

            repository.refreshPreview(noteId, branchId)
            repository.appendClear(noteId, branchId)
            repository.refreshPreview(noteId, branchId) // Content changed: the session page is stale.
            assertEquals(listOf(first.pageId, first.pageId), rebuilds)

            session.updateDemand(demand)
            repository.compact(noteId, branchId, emptyList())
            session.updateDemand(demand) // Compaction alone keeps the session page.
            assertEquals(3, rebuilds.size)

            session.close()
            repository.refreshPreview(noteId, branchId)
            assertEquals(4, rebuilds.size)
        } finally {
            session.close()
            com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer = null
        }
    }

    @Test
    fun pageStoreCompactionAlsoBoundsLegacyLogAndCanRecoverInterruptedLegacyRewrite() = runBlocking {
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val first = repository.loadPageContents(noteId).single()
        val legacy = StrokeBranchStore(fileStore, strokeManager, ProtoBuf)
        legacy.appendOperations(noteId, branchId, listOf(
            NoteOperation(OpType.CLEAR),
            NoteOperation(OpType.ADD, stroke = strokeData(72, first).copy(points = emptyList())),
        ))
        repository.loadPage(noteId, branchId, 0) // Migrate to page storage.
        assertTrue(fileStore.branchOperationFile(noteId, branchId).length() > 0L)

        repository.compact(noteId, branchId, emptyList())

        assertEquals(0L, fileStore.branchOperationFile(noteId, branchId).length())
        assertEquals(listOf(72), legacy.readMergedStrokeData(noteId, branchId).keys.toList())
        assertEquals(listOf(72), BranchPageStore(fileStore, strokeManager, ProtoBuf)
            .readPageStrokeData(noteId, branchId, first.pageId).map { it.id })

        // Simulate a crash after a legacy snapshot write but before its log was safely reset.
        val marker = fileStore.branchLegacyCompactionFile(noteId, branchId)
        marker.writeText("1")
        legacy.writeSnapshot(noteId, branchId, emptyList())
        val reopened = NoteContentRepository(RuntimeEnvironment.getApplication(), StrokeManager())
        val copied = reopened.duplicateNoteBranch(noteId, branchId, "After crash")
        assertFalse(marker.exists())
        assertEquals(listOf(72), legacy.readMergedStrokeData(noteId, branchId).keys.toList())
        assertEquals(listOf(72), legacy.readMergedStrokeData(noteId, copied.branchId).keys.toList())
        assertEquals(listOf(72), BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
            .readPageStrokeData(noteId, branchId, first.pageId).map { it.id })
    }

    private fun strokeData(id: Int, page: PageContentData) = StrokeData(
        id = id,
        points = listOf(PointData(1f, 2f, 1f, 1L), PointData(3f, 4f, 1f, 2L)),
        color = 0xff000000.toInt(), width = 4f, toolType = 0,
        pageIndex = page.pageIndex, pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    private fun testStroke(id: Int, page: PageContentData): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = 0xff000000.toInt(), size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        points = listOf(StrokePoint(1f, 2f, 1f, 1L), StrokePoint(3f, 4f, 1f, 2L)),
        pageIndex = page.pageIndex,
        pageId = page.pageId,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    @Test
    fun stalePositivePageIdIsDroppedInsteadOfBeingReboundByIndex() = runBlocking {
        val deletedPage = repository.loadPageContents(noteId).single()
        val remainingPage = requireNotNull(repository.addStandardPage(noteId)).pageContents.last()
        repository.saveImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 1L,
                    pageIndex = 0,
                    pageId = deletedPage.pageId,
                    sourcePath = "images/stale.png",
                    xOnPage = 0f,
                    yOnPage = 0f,
                    width = 10f,
                    height = 10f,
                ),
            ),
        )
        pageStore.savePageContents(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(remainingPage.copy(pageIndex = 0)),
        )

        val loaded = repository.loadNote(noteId)

        assertTrue(loaded.imageObjects.isEmpty())
    }

    /** Math is saved relative to its page, so a copied page carries it to the same place on the copy. */
    @Test
    fun aCopiedPageKeepsItsMathAtTheSamePlaceOnThePage() = runBlocking {
        val source = repository.loadPageContents(noteId).single()
        val onPage = RectF(10f, 20f, 110f, 70f)
        val widget = MathWidget(
            id = 50L, bounds = RectF(onPage), storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = source.pageId, pageIndex = notePageIndexToStoredMathPageIndex(source.pageIndex),
            // Placed on a page centered 164.5 px into a wider document.
            pagePlacement = MathPagePlacement(0f, 0f, RectF(onPage)),
        ).placedAt(164.5f, 0f)
        repository.saveMathWidgets(noteId, DEFAULT_NOTE_BRANCH_ID, listOf(widget))

        val copiedPageId = requireNotNull(repository.copyPage(noteId, source.pageId)).affectedPageId
        val loaded = repository.loadNote(noteId).mathWidgets
        assertEquals(setOf(source.pageId, copiedPageId), loaded.map { it.notePageId }.toSet())
        loaded.forEach { stored ->
            assertEquals(onPage, stored.bounds)
            assertEquals(MathPagePlacement(0f, 0f, onPage), stored.pagePlacement)
        }
    }

    @Test
    fun copiedAndDeletedPageRemapImageOwnershipByPageId() = runBlocking {
        val source = repository.loadPageContents(noteId).single()
        repository.saveImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 1L,
                    pageIndex = 0,
                    pageId = source.pageId,
                    sourcePath = "images/shared.png",
                    xOnPage = 10f,
                    yOnPage = 20f,
                    width = 100f,
                    height = 80f,
                ),
            ),
        )

        val copiedPageId = requireNotNull(repository.copyPage(noteId, source.pageId)).affectedPageId
        val copiedImages = repository.loadNote(noteId).imageObjects
        assertEquals(2, copiedImages.size)
        assertEquals(setOf(source.pageId, copiedPageId), copiedImages.map { it.pageId }.toSet())
        assertEquals(2, copiedImages.map { it.id }.distinct().size)

        repository.movePage(noteId, copiedPageId, 0)
        val movedImages = repository.loadNote(noteId).imageObjects
        assertEquals(0, movedImages.single { it.pageId == copiedPageId }.pageIndex)
        assertEquals(1, movedImages.single { it.pageId == source.pageId }.pageIndex)

        repository.deletePage(noteId, copiedPageId)
        val remainingImages = repository.loadNote(noteId).imageObjects
        assertEquals(listOf(source.pageId), remainingImages.map { it.pageId })
    }

    @Test
    fun missingBranchOwnedStateFailsClosedWithoutCreatingAnEmptyReplacement() = runBlocking {
        val imageFile = fileStore.branchImageObjectFile(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertTrue(imageFile.delete())

        try {
            repository.loadNote(noteId)
            throw AssertionError("Expected strict branch load to fail")
        } catch (_: IOException) {
            assertFalse(imageFile.exists())
        }
    }

    @Test
    fun missingRegistryRebuildsOnlyAfterBranchPageSnapshotsVerify() = runBlocking {
        val registry = fileStore.branchesFile(noteId)
        assertTrue(registry.delete())

        val loaded = repository.loadNoteBranches(noteId)

        assertEquals(listOf(DEFAULT_NOTE_BRANCH_ID), loaded.map { it.branchId })
        assertTrue(registry.isFile)
    }
}
