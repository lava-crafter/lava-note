// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import com.lavacrafter.notes.data.ImageImportResult
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.PdfImportResult
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Imported assets are named by their SHA-256 and shared by everything in the note that uses them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContentNamedAssetTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var repository: NoteContentRepository

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        repository = lab.newRepository()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun bytes(uri: Uri) = File(requireNotNull(uri.path)).readBytes()

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun files(directory: String) = File(lab.noteDir, directory).listFiles().orEmpty().map { it.name }.sorted()

    private fun importPdf(branchId: String = lab.branchId): PdfImportResult? =
        runBlocking { repository.importPdf(lab.noteId, branchId, lab.pdfSource(1), null) }

    /** The failure paths look for references in the branch they import into, so only another branch's are at risk. */
    private fun emptyBranch(): String = runBlocking { repository.createEmptyNoteBranch(lab.noteId, "Other").branchId }

    private fun importImage(
        policy: ImageImportAssetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE,
        branchId: String = lab.branchId,
    ): ImageImportResult? =
        runBlocking(Dispatchers.IO) {
            repository.importImage(lab.noteId, branchId, lab.imageSource(), 0, 200f, 300f, null, null, null, policy, null)
        }

    private fun collectGarbage() = runBlocking { repository.collectPendingAssetGarbage(lab.noteId) }

    /** The first write of [fileName] fails while [block] runs. */
    private fun <T> failingToWrite(fileName: String, block: () -> T): T {
        var fired = false
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (!fired && event.kind == StorageWriteKind.SNAPSHOT && event.phase == StorageWritePhase.BEFORE && event.file.name == fileName) {
                fired = true
                throw IOException("injected")
            }
        }
        try {
            return block()
        } finally {
            StorageWriteProbe.observer = null
            assertTrue("$fileName was never written", fired)
        }
    }

    @Test
    fun aPdfImportedTwiceIsStoredOnceUntilBothPagesAreGone() {
        val name = "${sha256(bytes(lab.pdfSource(1)))}.pdf"
        val first = requireNotNull(importPdf())
        val second = requireNotNull(importPdf())
        assertEquals("pdf/$name", first.sourcePath)
        assertEquals(first.sourcePath, second.sourcePath)
        assertEquals(listOf(name), files("pdf"))
        lab.assertPageStoreConsistent()

        val pdfPages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.filter { it.background.assetPath != null }
        assertEquals(2, pdfPages.size)
        runBlocking { repository.deletePage(lab.noteId, lab.branchId, pdfPages[0].pageId) }
        collectGarbage()
        assertEquals(listOf(name), files("pdf"))
        runBlocking { repository.deletePage(lab.noteId, lab.branchId, pdfPages[1].pageId) }
        collectGarbage()
        assertEquals(emptyList<String>(), files("pdf"))
    }

    @Test
    fun anImageImportedOntoTheFirstPageMakesThePreviewStale() = runBlocking {
        repository.refreshPreview(lab.noteId, lab.branchId)
        assertEquals(false, repository.isPreviewStale(lab.noteId))
        requireNotNull(importImage())
        assertTrue(repository.isPreviewStale(lab.noteId))
    }

    @Test
    fun anImageImportedTwiceIsStoredOnceUntilBothPlacementsAreGone() {
        val name = "${sha256(bytes(lab.imageSource()))}.png"
        val first = requireNotNull(importImage()).imageObject
        val second = requireNotNull(importImage()).imageObject
        assertEquals(listOf("images/$name", "images/$name"), listOf(first.sourcePath, second.sourcePath))
        assertEquals(listOf(name), files("images"))
        lab.assertPageStoreConsistent()

        runBlocking { repository.saveImageObjects(lab.noteId, lab.branchId, listOf(second)) }
        collectGarbage()
        assertEquals(listOf(name), files("images"))
        runBlocking { repository.saveImageObjects(lab.noteId, lab.branchId, emptyList()) }
        collectGarbage()
        assertEquals(emptyList<String>(), files("images"))
    }

    /** The name is the hash of what was stored, not of the source it was encoded from. */
    @Test
    fun aClipboardImageIsNamedByItsEncodedBytes() {
        val result = requireNotNull(importImage(ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP))
        val stored = File(lab.noteDir, result.sourcePath)
        assertEquals("${sha256(stored.readBytes())}.webp", stored.name)
    }

    @Test
    fun anImportThatReusesItsAssetStillFsyncsTheDirectory() {
        importPdf()
        val (_, stats) = lab.recording { importPdf() }
        val publish = stats.events.single { it.kind == StorageWriteKind.ASSET_PUBLISH && it.phase == StorageWritePhase.AFTER }
        assertEquals(1, publish.fsyncs)
    }

    @Test
    fun aFailedPdfImportKeepsTheAssetAnotherBranchUses() {
        val used = File(lab.noteDir, requireNotNull(importPdf()).sourcePath)
        val other = emptyBranch()
        assertNull(failingToWrite("manifest.bin") { importPdf(other) })
        assertArrayEquals(bytes(lab.pdfSource(1)), used.readBytes())
        assertEquals(1, files("pdf").size)
    }

    @Test
    fun aFailedImageImportKeepsTheAssetAnotherBranchUses() {
        val used = File(lab.noteDir, requireNotNull(importImage()).sourcePath)
        val other = emptyBranch()
        val failure = runCatching { failingToWrite("objects.bin") { importImage(branchId = other) } }.exceptionOrNull()
        assertTrue("$failure", failure is IOException)
        assertArrayEquals(bytes(lab.imageSource()), used.readBytes())
        assertEquals(1, files("images").size)
    }

    @Test
    fun aFailedFirstImportLeavesNoAsset() {
        assertNull(failingToWrite("manifest.bin") { importPdf() })
        assertTrue(runCatching { failingToWrite("objects.bin") { importImage() } }.isFailure)
        assertEquals(emptyList<String>(), files("pdf") + files("images"))
    }

    /** A damaged asset is kept in quarantine and replaced; a failing commit must not remove the replacement. */
    @Test
    fun aDamagedAssetIsSetAsideAndReplacedEvenWhenTheCommitFails() {
        val used = File(lab.noteDir, requireNotNull(importPdf()).sourcePath).apply { writeText("cut") }
        val other = emptyBranch()
        assertNull(failingToWrite("manifest.bin") { importPdf(other) })
        assertArrayEquals(bytes(lab.pdfSource(1)), used.readBytes())
        val entry = File(lab.noteDir, "quarantine").listFiles().orEmpty().single { it.name.endsWith("-asset") }
        assertEquals("cut", File(entry, used.name).readText())
        assertEquals(1, files("pdf").size)
    }

    @Test
    fun aDamagedAssetOfTheSameLengthIsReplacedToo() {
        val good = bytes(lab.pdfSource(1))
        val used = File(lab.noteDir, requireNotNull(importPdf()).sourcePath).apply { writeBytes(ByteArray(good.size)) }
        requireNotNull(importPdf())
        assertArrayEquals(good, used.readBytes())
        val entry = File(lab.noteDir, "quarantine").listFiles().orEmpty().single { it.name.endsWith("-asset") }
        assertArrayEquals(ByteArray(good.size), File(entry, used.name).readBytes())
    }

    @Test
    fun aDamagedAssetThatCannotBeSetAsideIsStillReplaced() {
        val used = File(lab.noteDir, requireNotNull(importPdf()).sourcePath).apply { writeText("cut") }
        // A file where the quarantine directory goes: no entry can be created.
        val quarantine = File(lab.noteDir, "quarantine").apply { writeText("in the way") }
        requireNotNull(importPdf())
        assertArrayEquals(bytes(lab.pdfSource(1)), used.readBytes())
        assertEquals("in the way", quarantine.readText())
    }

    @Test
    fun anotherNoteStoresItsOwnCopy() {
        val other = StorageLab(context, lab.noteId xor 0x5A5AL)
        try {
            other.initializeNote()
            val path = requireNotNull(importPdf()).sourcePath
            val otherPath = runBlocking { repository.importPdf(other.noteId, other.branchId, lab.pdfSource(1), null) }?.sourcePath
            assertEquals(path, otherPath)
            assertTrue(File(lab.noteDir, path).isFile && File(other.noteDir, path).isFile)
        } finally {
            other.close()
        }
    }
}
