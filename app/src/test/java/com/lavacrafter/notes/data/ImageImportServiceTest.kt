// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class ImageImportServiceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var notesRoot: File
    private lateinit var sourceRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var imageStore: ImageBranchStore
    private lateinit var pageStore: BranchPageContentStore
    private lateinit var service: ImageImportService
    private val noteId = 501L

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("image-import-notes").toFile()
        sourceRoot = Files.createTempDirectory("image-import-source").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        val pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)
        val branchStore = NoteBranchStore(fileStore, ProtoBuf)
        imageStore = ImageBranchStore(fileStore, ProtoBuf)
        pageStore = BranchPageContentStore(context, fileStore, pageMetadataStore, ProtoBuf)
        service = ImageImportService(
            context = context,
            fileStore = fileStore,
            sharedContentStore = SharedNoteContentStore(context, fileStore, ProtoBuf),
            branchStore = branchStore,
            imageBranchStore = imageStore,
            branchPageContentStore = pageStore,
            allocateImageObjectId = { note, floor ->
                pageMetadataStore.allocateImageObjectIds(note, 1, floor) {
                    (imageStore.readImageObjects(note, DEFAULT_NOTE_BRANCH_ID).maxOfOrNull { it.id } ?: 0L) + 1L
                }.single()
            },
        )
        pageMetadataStore.initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
        sourceRoot.deleteRecursively()
    }

    @Test
    fun importCopiesAssetAndCreatesCenteredBranchPlacement() = runBlocking {
        val source = File(sourceRoot, "source.png")
        createPng(source, width = 200, height = 100)
        val page = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single()

        val result = service.import(
            noteId = noteId,
            branchId = DEFAULT_NOTE_BRANCH_ID,
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            pageWidthPx = 100f,
            pageHeightPx = 100f,
            pageId = null,
        )

        assertNotNull(result)
        val image = requireNotNull(result).imageObject
        assertEquals(page.pageId, image.pageId)
        assertEquals(200, image.intrinsicWidth)
        assertEquals(100, image.intrinsicHeight)
        assertEquals(70f, image.width, 0.001f)
        assertEquals(35f, image.height, 0.001f)
        assertEquals(15f, image.xOnPage, 0.001f)
        assertEquals(32.5f, image.yOnPage, 0.001f)
        assertTrue(File(fileStore.noteDir(noteId), image.sourcePath).isFile)
        val persisted = imageStore.readImageObjects(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(image, persisted.single())
    }

    @Test
    fun clipboardOriginalIsImportedWithCropAndPlacementAndSurvivesSnapshotRemoval() = runBlocking {
        val source = File(sourceRoot, "clipboard-original.png")
        createPng(source, width = 200, height = 100)
        val placement = ImageObjectData(91L, 3, 999L, source.path, 0f, 0f, 60f, 30f, 200, 100,
            rotationDegrees = 37f, crop = ImageCropRect(0.25f, 0.1f, 0.75f, 0.9f))
        val page = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single()
        val result = requireNotNull(service.import(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source),
            0, 100f, 100f, page.pageId, centerXOnPage = 95f, centerYOnPage = 10f, placement = placement))
        assertTrue(source.delete())
        val image = result.imageObject
        assertEquals(placement.crop, image.crop)
        assertEquals(placement.rotationDegrees, image.rotationDegrees)
        assertEquals(60f, image.width)
        assertEquals(30f, image.height)
        assertEquals(40f, image.xOnPage)
        assertEquals(0f, image.yOnPage)
        assertEquals(page.pageId, image.pageId)
        assertEquals(0, image.pageIndex)
        assertEquals(200, image.intrinsicWidth)
        assertEquals(100, image.intrinsicHeight)
        assertTrue(File(fileStore.noteDir(noteId), image.sourcePath).isFile)
        assertEquals(image, imageStore.readImageObjects(noteId, DEFAULT_NOTE_BRANCH_ID).single())
    }

    @Test
    fun invalidPageSizeDoesNotCopySource() = runBlocking {
        val source = File(sourceRoot, "source.png")
        createPng(source, width = 20, height = 20)

        val result = service.import(
            noteId = noteId,
            branchId = DEFAULT_NOTE_BRANCH_ID,
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            pageWidthPx = 0f,
            pageHeightPx = 100f,
            pageId = null,
        )

        assertEquals(null, result)
        assertFalse(fileStore.imageAssetsDir(noteId).exists())
    }

    @Test
    fun clipboardImportWritesWebpAndCentersAtRequestedPointWithPageClamping() = runBlocking {
        val source = File(sourceRoot, "clipboard.png")
        createPng(source, width = 200, height = 100)
        val page = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).single()

        val result = requireNotNull(service.import(
            noteId = noteId,
            branchId = DEFAULT_NOTE_BRANCH_ID,
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            pageWidthPx = 100f,
            pageHeightPx = 100f,
            pageId = page.pageId,
            centerXOnPage = 95f,
            centerYOnPage = 10f,
            assetPolicy = ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP,
        ))

        assertTrue(result.sourcePath.endsWith(".webp"))
        assertEquals(30f, result.imageObject.xOnPage, 0.001f)
        assertEquals(0f, result.imageObject.yOnPage, 0.001f)
        assertEquals(200, result.imageObject.intrinsicWidth)
        assertEquals(100, result.imageObject.intrinsicHeight)
        val stored = File(fileStore.noteDir(noteId), result.sourcePath)
        assertTrue(stored.isFile)
        val decoded = requireNotNull(BitmapFactory.decodeFile(stored.absolutePath))
        try {
            assertEquals(Color.BLUE, decoded.getPixel(0, 0))
        } finally {
            decoded.recycle()
        }
        assertFalse(fileStore.imageAssetsDir(noteId).listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    private fun createPng(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            FileOutputStream(file).use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
