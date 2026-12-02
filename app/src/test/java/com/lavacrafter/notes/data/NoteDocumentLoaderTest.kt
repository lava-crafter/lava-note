// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
class NoteDocumentLoaderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var notesRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var branchStore: NoteBranchStore
    private lateinit var strokeStore: StrokeBranchStore
    private lateinit var imageStore: ImageBranchStore
    private lateinit var sharedStore: SharedNoteContentStore
    private lateinit var pageStore: BranchPageContentStore
    private lateinit var mathStore: BranchMathEmbedStore
    private lateinit var loader: NoteDocumentLoader
    private val noteId = 301L

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("note-document-loader").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        val strokeManager = StrokeManager()
        val pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)
        branchStore = NoteBranchStore(fileStore, ProtoBuf)
        strokeStore = StrokeBranchStore(fileStore, strokeManager, ProtoBuf)
        imageStore = ImageBranchStore(fileStore, ProtoBuf)
        sharedStore = SharedNoteContentStore(context, fileStore, ProtoBuf)
        pageStore = BranchPageContentStore(context, fileStore, pageMetadataStore, ProtoBuf)
        mathStore = BranchMathEmbedStore(fileStore, ProtoBuf)
        loader = NoteDocumentLoader(
            branchContentMutationCoordinator = BranchContentMutationCoordinator(
                pages = pageStore,
                strokes = strokeStore,
                images = imageStore,
                math = mathStore,
            ),
            strokeBranchStore = strokeStore,
            branchMathEmbedStore = mathStore,
            sharedContentStore = sharedStore,
            strokeManager = strokeManager,
        )
        pageMetadataStore.initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
    }

    @Test
    fun loadReconcilesPageBoundContentAndReportsPendingOperations() = runBlocking {
        val page = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single()
        imageStore.writeImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 11L,
                    pageIndex = 99,
                    pageId = page.pageId,
                    sourcePath = "images/test.png",
                    xOnPage = 1f,
                    yOnPage = 2f,
                    width = 10f,
                    height = 20f,
                )
            ),
        )
        mathStore.writeWidgets(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                MathWidget(
                    id = 12L,
                    bounds = RectF(0f, 0f, 20f, 20f),
                    pageIndex = notePageIndexToStoredMathPageIndex(99),
                    notePageId = page.pageId,
                    storageRole = MathWidgetStorageRole.NOTE_PAGE,
                )
            ),
        )
        strokeStore.appendClear(noteId, DEFAULT_NOTE_BRANCH_ID)

        val result = loader.load(noteId, DEFAULT_NOTE_BRANCH_ID, branchStore.ensureBranches(noteId))

        assertEquals(DEFAULT_NOTE_BRANCH_ID, result.activeNoteBranchId)
        assertEquals(1, result.pendingOperationCount)
        assertEquals(0, result.imageObjects.single().pageIndex)
        assertEquals(page.pageId, result.mathWidgets.single().notePageId)
        assertEquals(notePageIndexToStoredMathPageIndex(0), result.mathWidgets.single().pageIndex)
        assertTrue(result.strokes.isEmpty())
    }

    @Test
    fun loadRejectsUnknownBranchBeforeReadingContent() = runBlocking {
        val branches = branchStore.ensureBranches(noteId)
        assertThrows(IllegalArgumentException::class.java) {
            loader.load(noteId, "missing", branches)
        }
        Unit
    }
}
