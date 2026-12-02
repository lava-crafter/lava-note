// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class NoteBranchIsolationTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var strokeStore: StrokeBranchStore
    private lateinit var pageStore: BranchPageContentStore
    private lateinit var imageStore: ImageBranchStore
    private lateinit var mathEmbedStore: BranchMathEmbedStore
    private var noteId: Long = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        val strokeManager = StrokeManager()
        repository = NoteContentRepository(context, strokeManager)
        fileStore = NoteContentFileStore(context)
        strokeStore = StrokeBranchStore(fileStore, strokeManager, ProtoBuf)
        pageStore = BranchPageContentStore(context, fileStore, PageMetadataStore(fileStore, ProtoBuf), ProtoBuf)
        imageStore = ImageBranchStore(fileStore, ProtoBuf)
        mathEmbedStore = BranchMathEmbedStore(fileStore, ProtoBuf)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        PageMetadataStore(fileStore, ProtoBuf).initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun duplicateRemapsAllPageBoundStateAndBranchesDiverge() = runBlocking {
        val sourceFirstPage = repository.loadPageContents(noteId).single()
        repository.updatePageDefaults(noteId, NotePageDefaults(PageSizeData(420f, 640f), PageBackgroundData(PageBackgroundKind.GRID, params = mapOf("spacing" to "24"))))
        val sourceSecondPage = requireNotNull(repository.addStandardPage(noteId)).pageContents.last()

        repository.saveImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 51L,
                    pageIndex = 1,
                    pageId = sourceSecondPage.pageId,
                    sourcePath = "images/shared.png",
                    xOnPage = 5f,
                    yOnPage = 6f,
                    width = 80f,
                    height = 60f,
                )
            ),
        )
        val workspace = MathWidget(id = 61L, pageIndex = 0, storageRole = MathWidgetStorageRole.WORKSPACE)
        val embed = MathWidget(
            id = 62L,
            bounds = RectF(10f, 10f, 100f, 100f),
            pageIndex = notePageIndexToStoredMathPageIndex(1),
            notePageId = sourceSecondPage.pageId,
            storageRole = MathWidgetStorageRole.EMBED,
            embedSourceWorkspacePageIndex = 0,
        )
        repository.saveMathWidgets(noteId, listOf(workspace, embed))
        strokeStore.writeSnapshot(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                StrokeData(
                    id = 41,
                    points = listOf(PointData(10f, 20f, 1f, 1L), PointData(30f, 40f, 1f, 2L)),
                    color = 0xFF000000.toInt(),
                    width = 4f,
                    toolType = 0,
                    pageIndex = 1,
                    pageId = sourceSecondPage.pageId,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                )
            ),
        )

        val duplicated = repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy")
        val sourcePages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val copiedPages = pageStore.loadPageContents(noteId, duplicated.branchId)
        val pageIdMap = sourcePages.zip(copiedPages).associate { (source, copy) ->
            source.pageId to copy.pageId
        }

        assertEquals(DEFAULT_NOTE_BRANCH_ID, duplicated.sourceBranchId)
        assertEquals(sourcePages.size, copiedPages.size)
        assertTrue(pageIdMap.all { (sourceId, copiedId) -> sourceId != copiedId })
        assertEquals(sourcePages.map { it.pageSize }, copiedPages.map { it.pageSize })
        assertEquals(sourcePages.map { it.background }, copiedPages.map { it.background })

        val copiedStroke = strokeStore.readMergedStrokeData(noteId, duplicated.branchId).getValue(41)
        assertEquals(pageIdMap.getValue(sourceSecondPage.pageId), copiedStroke.pageId)
        assertEquals(1, copiedStroke.pageIndex)
        assertEquals(pageIdMap.getValue(sourceSecondPage.pageId), imageStore.readImageObjects(noteId, duplicated.branchId).single().pageId)
        assertEquals(
            pageIdMap.getValue(sourceSecondPage.pageId),
            mathEmbedStore.readWidgets(noteId, duplicated.branchId).single().notePageId,
        )
        assertEquals(1, repository.loadMathWidgets(noteId).count { it.storageRole == MathWidgetStorageRole.WORKSPACE })

        repository.addStandardPage(noteId)
        val unchangedSource = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val changedCopy = pageStore.loadPageContents(noteId, duplicated.branchId)
        assertEquals(PageBackgroundKind.BLANK, unchangedSource.first().background.kind)
        assertEquals(PageBackgroundKind.BLANK, changedCopy.first().background.kind)
        assertEquals(2, unchangedSource.size)
        assertEquals(3, changedCopy.size)

        assertTrue(fileStore.branchPageContentFile(noteId, duplicated.branchId).isFile)
        assertTrue(fileStore.branchSnapshotFile(noteId, duplicated.branchId).isFile)
        assertTrue(fileStore.branchOperationFile(noteId, duplicated.branchId).isFile)
        assertTrue(fileStore.branchImageObjectFile(noteId, duplicated.branchId).isFile)
        assertTrue(fileStore.branchMathEmbedFile(noteId, duplicated.branchId).isFile)
        assertTrue(fileStore.mathSnapshotFile(noteId).isFile)
        assertFalse(File(fileStore.noteDir(noteId), "page_content.bin").exists())
        assertFalse(File(fileStore.noteDir(noteId), "math_snapshot.bin").exists())
    }

    @Test
    fun emptyBranchStartsWithFreshBlankPageAndDoesNotChangeSource() = runBlocking {
        val sourcePage = repository.loadPageContents(noteId).single()
        val empty = repository.createEmptyNoteBranch(noteId, "Empty")
        val emptyContent = repository.loadNoteBranchContent(noteId, empty.branchId)
        val sourceContent = repository.loadNoteBranchContent(noteId, DEFAULT_NOTE_BRANCH_ID)

        assertEquals(1, emptyContent.pageContents.size)
        assertNotEquals(sourcePage.pageId, emptyContent.pageContents.single().pageId)
        assertEquals(PageBackgroundKind.BLANK, emptyContent.pageContents.single().background.kind)
        assertTrue(emptyContent.strokes.isEmpty())
        assertTrue(emptyContent.imageObjects.isEmpty())
        assertTrue(emptyContent.mathWidgets.none { it.storageRole != MathWidgetStorageRole.WORKSPACE })
        assertEquals(PageBackgroundKind.BLANK, sourceContent.pageContents.single().background.kind)
    }

    @Test
    fun refreshPreviewLoadsPersistedEmptyBranchAndClearsStalePreview() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        fileStore.previewFile(noteId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }

        val result = repository.refreshPreview(noteId, DEFAULT_NOTE_BRANCH_ID)

        assertEquals(NotePreviewGenerationResult.Empty, result)
        assertFalse(fileStore.previewFile(noteId).exists())
    }

    @Test
    fun deletingBranchRemovesOrphanedAssetsAndKeepsMathWorkspace() = runBlocking {
        repository.loadPageContents(noteId)
        repository.saveMathWidgets(
            noteId,
            listOf(MathWidget(id = 81L, pageIndex = 0, storageRole = MathWidgetStorageRole.WORKSPACE)),
        )
        val pdfAsset = File(fileStore.ensurePdfAssetsDir(noteId), "shared.pdf").apply { writeBytes(byteArrayOf(1)) }
        val imageAsset = File(fileStore.ensureImageAssetsDir(noteId), "shared.png").apply { writeBytes(byteArrayOf(2)) }
        repository.createEmptyNoteBranch(noteId, "Keep")

        val remaining = repository.deleteNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID)

        assertEquals(1, remaining.size)
        assertFalse(fileStore.branchDir(noteId, DEFAULT_NOTE_BRANCH_ID).exists())
        // #141 PR6: the assets go when the note unloads.
        assertTrue(pdfAsset.isFile)
        repository.runPendingAssetGc(noteId)
        assertFalse(pdfAsset.isFile)
        assertFalse(imageAsset.isFile)
        assertTrue(fileStore.mathSnapshotFile(noteId).isFile)
        assertEquals(1, repository.loadMathWidgets(noteId).count { it.storageRole == MathWidgetStorageRole.WORKSPACE })
    }
}
