package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class NoteAssetPhase5Test {
    private lateinit var context: Context
    private lateinit var notesRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var pageStore: BranchPageContentStore
    private lateinit var imageStore: ImageBranchStore
    private lateinit var collector: NoteAssetGarbageCollector

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        notesRoot = Files.createTempDirectory("phase5-note-assets").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        val metadataStore = PageMetadataStore(fileStore, ProtoBuf)
        pageStore = BranchPageContentStore(context, fileStore, metadataStore, ProtoBuf)
        imageStore = ImageBranchStore(fileStore, ProtoBuf)
        collector = NoteAssetGarbageCollector(
            fileStore = fileStore,
            scanner = NoteAssetReferenceScanner(pageStore, imageStore),
        )
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
    }

    @Test
    fun immutableAssetCopyUsesHardLinkThenFallsBackToIndependentCopy() {
        val directory = Files.createTempDirectory("immutable-copy").toFile()
        try {
            val source = File(directory, "source.bin").apply { writeText("first") }
            val linkedTarget = File(directory, "linked.bin")
            val linkedMode = linkOrCopyImmutableAsset(source, linkedTarget) { sourcePath, targetPath ->
                Files.createLink(File(targetPath).toPath(), File(sourcePath).toPath())
            }

            assertEquals(AssetCopyMode.HARD_LINK, linkedMode)
            source.writeText("linked-change")
            assertEquals("linked-change", linkedTarget.readText())

            val copiedTarget = File(directory, "copied.bin")
            val copiedMode = linkOrCopyImmutableAsset(source, copiedTarget) { _, _ ->
                throw IOException("hard links unavailable")
            }

            assertEquals(AssetCopyMode.COPY, copiedMode)
            source.writeText("source-only-change")
            assertEquals("linked-change", copiedTarget.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun immutableAssetCopyRefusesToOverwriteExistingTarget() {
        val directory = Files.createTempDirectory("immutable-overwrite").toFile()
        try {
            val source = File(directory, "source.bin").apply { writeText("source") }
            val target = File(directory, "target.bin").apply { writeText("existing") }

            assertThrows(IOException::class.java) {
                linkOrCopyImmutableAsset(source, target)
            }
            assertEquals("existing", target.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun noteCopyRoutesOnlyPdfAndImageAssetsThroughImmutableCopier() {
        val copiedAssets = mutableListOf<String>()
        val copyingStore = NoteContentFileStore(
            context = context,
            notesRootOverride = notesRoot,
            immutableAssetCopier = { source, target ->
                copiedAssets += source.relativeTo(notesRoot).invariantSeparatorsPath
                target.parentFile?.mkdirs()
                source.copyTo(target, overwrite = false)
                AssetCopyMode.COPY
            },
        )
        val sourceNoteId = 10L
        val targetNoteId = 20L
        File(copyingStore.ensurePdfAssetsDir(sourceNoteId), "document.pdf").writeText("pdf")
        File(copyingStore.pdfAssetsDir(sourceNoteId), "document.pdf.tmp").writeText("temporary")
        File(copyingStore.ensureImageAssetsDir(sourceNoteId), "image.png").writeText("image")
        File(copyingStore.ensureBranchDir(sourceNoteId, DEFAULT_NOTE_BRANCH_ID), "snapshot.bin").writeText("state")
        copyingStore.previewFile(sourceNoteId).apply {
            parentFile?.mkdirs()
            writeText("preview")
        }

        copyingStore.copyNoteFiles(sourceNoteId, targetNoteId)

        assertEquals(
            setOf("10/pdf/document.pdf", "10/images/image.png"),
            copiedAssets.toSet(),
        )
        assertEquals("pdf", File(copyingStore.pdfAssetsDir(targetNoteId), "document.pdf").readText())
        assertEquals("temporary", File(copyingStore.pdfAssetsDir(targetNoteId), "document.pdf.tmp").readText())
        assertEquals("image", File(copyingStore.imageAssetsDir(targetNoteId), "image.png").readText())
        assertEquals(
            "state",
            File(copyingStore.branchDir(targetNoteId, DEFAULT_NOTE_BRANCH_ID), "snapshot.bin").readText(),
        )
        assertEquals("preview", copyingStore.previewFile(targetNoteId).readText())
    }

    @Test
    fun garbageCollectionKeepsCrossBranchReferencesAndDeletesOnlyAfterLastReference() {
        val noteId = 30L
        val mainBranch = DEFAULT_NOTE_BRANCH_ID
        val copyBranch = "copy"
        val pdfAsset = File(fileStore.ensurePdfAssetsDir(noteId), "shared.pdf").apply { writeText("pdf") }
        val imageAsset = File(fileStore.ensureImageAssetsDir(noteId), "shared.png").apply { writeText("image") }
        val orphanPdf = File(fileStore.pdfAssetsDir(noteId), "orphan.pdf").apply { writeText("orphan") }
        val orphanImage = File(fileStore.imageAssetsDir(noteId), "orphan.png").apply { writeText("orphan") }
        val mutableTemp = File(fileStore.pdfAssetsDir(noteId), "in-progress.pdf.tmp").apply { writeText("temporary") }

        val mainPage = pageStore.initializeEmptyBranch(noteId, mainBranch).single()
        val copyPage = pageStore.initializeEmptyBranch(noteId, copyBranch).single()
        pageStore.savePageContents(noteId, mainBranch, listOf(mainPage.asPdfPage("pdf/shared.pdf")))
        pageStore.savePageContents(noteId, copyBranch, listOf(copyPage.asPdfPage("pdf/shared.pdf")))
        imageStore.writeImageObjects(noteId, mainBranch, listOf(imageObject(1L, mainPage, "images/shared.png")))
        imageStore.writeImageObjects(noteId, copyBranch, listOf(imageObject(2L, copyPage, "images/shared.png")))

        val firstGc = collector.collect(noteId, listOf(mainBranch, copyBranch))
        assertTrue(firstGc.skippedReason == null)
        assertTrue(pdfAsset.exists())
        assertTrue(imageAsset.exists())
        assertFalse(orphanPdf.exists())
        assertFalse(orphanImage.exists())
        assertTrue(mutableTemp.exists())

        pageStore.savePageContents(noteId, mainBranch, listOf(mainPage.asBlankPage()))
        imageStore.writeImageObjects(noteId, mainBranch, emptyList())
        collector.collect(noteId, listOf(mainBranch, copyBranch))
        assertTrue(pdfAsset.exists())
        assertTrue(imageAsset.exists())

        pageStore.savePageContents(noteId, copyBranch, listOf(copyPage.asBlankPage()))
        imageStore.writeImageObjects(noteId, copyBranch, emptyList())
        collector.collect(noteId, listOf(mainBranch, copyBranch))
        assertFalse(pdfAsset.exists())
        assertFalse(imageAsset.exists())
    }

    @Test
    fun repositoryDeletesAssetsOnlyAfterTheLastBranchReferenceIsRemoved() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val repositoryFileStore = NoteContentFileStore(context)
        val noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            val mainPage = repository.loadPageContents(noteId).single()
            val pdfAsset = File(repositoryFileStore.ensurePdfAssetsDir(noteId), "shared.pdf").apply { writeText("pdf") }
            repository.updatePageBackground(
                noteId,
                mainPage.pageId,
                PageBackgroundData(
                    kind = PageBackgroundKind.PDF_PAGE,
                    assetPath = "pdf/shared.pdf",
                    pdfSourcePageIndex = 0,
                ),
            )
            val imageAsset = File(repositoryFileStore.ensureImageAssetsDir(noteId), "shared.png").apply { writeText("image") }
            repository.saveImageObjects(
                noteId,
                DEFAULT_NOTE_BRANCH_ID,
                listOf(imageObject(1L, mainPage, "images/shared.png")),
            )

            val copiedBranch = repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy")
            val copiedPage = repository.loadPageContents(noteId).single()
            repository.deletePage(noteId, copiedPage.pageId)
            assertTrue(pdfAsset.exists())
            assertTrue(imageAsset.exists())

            repository.setActiveNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID)
            repository.deletePage(noteId, mainPage.pageId)
            assertFalse(pdfAsset.exists())
            assertFalse(imageAsset.exists())
            assertTrue(repository.loadNoteBranches(noteId).any { it.branchId == copiedBranch.branchId })
        } finally {
            repositoryFileStore.deleteNoteFiles(noteId)
        }
    }

    @Test
    fun deletingBranchCollectsAssetsReferencedOnlyByThatBranch() = runBlocking {
        val repository = NoteContentRepository(context, StrokeManager())
        val repositoryFileStore = NoteContentFileStore(context)
        val noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        try {
            repository.loadPageContents(noteId)
            val copiedBranch = repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "Copy")
            val copiedPage = repository.loadPageContents(noteId).single()
            val pdfAsset = File(repositoryFileStore.ensurePdfAssetsDir(noteId), "branch-only.pdf").apply {
                writeText("pdf")
            }
            repository.updatePageBackground(
                noteId,
                copiedPage.pageId,
                PageBackgroundData(
                    kind = PageBackgroundKind.PDF_PAGE,
                    assetPath = "pdf/branch-only.pdf",
                    pdfSourcePageIndex = 0,
                ),
            )

            repository.setActiveNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID)
            repository.deleteNoteBranch(noteId, copiedBranch.branchId)

            assertFalse(pdfAsset.exists())
        } finally {
            repositoryFileStore.deleteNoteFiles(noteId)
        }
    }

    @Test
    fun garbageCollectionSkipsDeletionWhenBranchStateCannotBeRead() {
        val noteId = 40L
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val asset = File(fileStore.ensurePdfAssetsDir(noteId), "protected.pdf").apply { writeText("pdf") }
        pageStore.initializeEmptyBranch(noteId, branchId)
        imageStore.initializeEmptyBranchImages(noteId, branchId)
        fileStore.branchImageObjectFile(noteId, branchId).writeText("corrupt")

        val result = collector.collect(noteId, listOf(branchId))

        assertNotNull(result.skippedReason)
        assertTrue(asset.exists())
    }

    private fun PageContentData.asPdfPage(assetPath: String): PageContentData {
        return copy(
            pageKind = NotePageKind.PDF,
            background = PageBackgroundData(
                kind = PageBackgroundKind.PDF_PAGE,
                assetPath = assetPath,
                pdfSourcePageIndex = 0,
            ),
        )
    }

    private fun PageContentData.asBlankPage(): PageContentData {
        return copy(
            pageKind = NotePageKind.STANDARD,
            background = PageBackgroundData(PageBackgroundKind.BLANK),
        )
    }

    private fun imageObject(id: Long, page: PageContentData, sourcePath: String): ImageObjectData {
        return ImageObjectData(
            id = id,
            pageIndex = page.pageIndex,
            pageId = page.pageId,
            sourcePath = sourcePath,
            xOnPage = 0f,
            yOnPage = 0f,
            width = 10f,
            height = 10f,
        )
    }
}
