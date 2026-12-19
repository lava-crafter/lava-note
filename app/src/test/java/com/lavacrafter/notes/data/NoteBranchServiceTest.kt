// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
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
class NoteBranchServiceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var notesRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var branchStore: NoteBranchStore
    private lateinit var pageStore: TestPageList
    private lateinit var service: NoteBranchService
    private val noteId = 401L

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("note-branch-service").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        val strokeManager = StrokeManager()
        val pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)
        branchStore = NoteBranchStore(fileStore, ProtoBuf)
        pageStore = TestPageList(fileStore)
        service = NoteBranchService(
            fileStore = fileStore,
            branchStore = branchStore,
            pageMetadataStore = pageMetadataStore,
            branchPageStore = BranchPageStore(fileStore, strokeManager, ProtoBuf),
            markAssetGcPending = {},
        )
        initializeTestNote(fileStore, noteId)
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
    }

    @Test
    fun createEmptyInitializesCompleteIndependentBranch() = runBlocking {
        val sourcePageId = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single().pageId

        val created = service.createEmpty(noteId, " Empty ")

        assertEquals("Empty", created.displayName)
        assertTrue(created.isActive)
        // A page store from the start, with one page and no content.
        val manifest = BranchPageStore(fileStore, StrokeManager(), ProtoBuf).readManifest(noteId, created.branchId)
        assertEquals(1, manifest.pages.size)
        assertNotEquals(sourcePageId, manifest.pages.single().pageId)
        assertTrue(manifest.strokePageIndex.isEmpty())
    }

    @Test
    fun duplicateCopiesStateWithItsPageIdentityAndSourceMetadata() = runBlocking {
        val sourcePageId = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single().pageId

        val created = service.duplicate(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy")
        val copiedPageId = pageStore.loadPageContents(noteId, created.branchId).single().pageId

        assertEquals(DEFAULT_NOTE_BRANCH_ID, created.sourceBranchId)
        // The branch's files are copied as they are, page IDs included.
        assertEquals(sourcePageId, copiedPageId)
        assertEquals(created.branchId, service.list(noteId).first { it.isActive }.branchId)
    }

}
