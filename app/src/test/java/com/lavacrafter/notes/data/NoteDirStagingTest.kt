// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteDirStagingTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var root: File
    private lateinit var fileStore: NoteContentFileStore

    @Before
    fun setUp() {
        root = Files.createTempDirectory("note-dir-staging").toFile()
        fileStore = NoteContentFileStore(context, File(root, "notes"))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun staged(vararg files: String): StagedNoteDir = NoteDirStaging.newDir(fileStore).also { dir ->
        files.forEach { dir.writeFile(it, ByteArrayInputStream(it.toByteArray())) }
        dir.seal()
    }

    @Test
    fun anAdoptedDirectoryIsInPlaceWithoutItsMarkerAfterFinish() {
        val dir = staged("branches.bin", "pdf/doc.pdf")
        val adoption = NoteDirAdoption(fileStore)
        adoption.adopt(dir, 5L)
        adoption.syncNotesRoot()
        assertTrue(File(fileStore.noteDir(5L), NoteDirStaging.MARKER_NAME).exists())
        adoption.finish()
        dir.close()
        assertEquals("pdf/doc.pdf", File(fileStore.pdfAssetsDir(5L), "doc.pdf").readText())
        assertFalse(File(fileStore.noteDir(5L), NoteDirStaging.MARKER_NAME).exists())
        assertTrue(fileStore.noteStagingRoot().listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aRollbackRemovesTheAdoptedDirectory() {
        val dir = staged("branches.bin")
        val adoption = NoteDirAdoption(fileStore)
        adoption.adopt(dir, 5L)
        assertEquals(null, adoption.rollback())
        dir.close()
        assertFalse(fileStore.noteDir(5L).exists())
    }

    @Test
    fun aDirectoryThatIsNotAdoptedIsDeletedOnClose() {
        val dir = staged("branches.bin")
        dir.close()
        assertFalse(dir.dir.exists())
    }

    @Test
    fun theSweepSortsOutWhatDeadOperationsLeft() = runBlocking {
        val live = staged("live.bin")
        val dead = File(fileStore.noteStagingRoot(), "dead").apply { mkdirs() }
        fun noteDir(id: Long, marked: Boolean) = fileStore.ensureNoteDir(id).also {
            File(it, "branches.bin").writeText("note $id")
            if (marked) File(it, NoteDirStaging.MARKER_NAME).createNewFile()
        }
        val withRow = noteDir(1L, marked = true)
        val withoutRow = noteDir(2L, marked = true)
        val unmarked = noteDir(3L, marked = false)
        val rows = setOf(1L)

        val removed = NoteDirStaging.removeLeftovers(fileStore) { it in rows }

        assertEquals(2, removed)
        assertTrue("a live staging directory was taken", File(live.dir, "live.bin").exists())
        assertFalse(dead.exists())
        assertFalse(File(withRow, NoteDirStaging.MARKER_NAME).exists())
        assertEquals("note 1", File(withRow, "branches.bin").readText())
        assertFalse(withoutRow.exists())
        // Without the marker it is not this sweep's: the retention sweep handles old unowned directories.
        assertTrue(unmarked.exists())
        live.close()
    }

    /** A directory an operation of this process is putting in place is never swept, marker or not. */
    @Test
    fun theSweepLeavesADirectoryBeingAdopted() = runBlocking {
        val adoption = NoteDirAdoption(fileStore)
        adoption.adopt(staged("branches.bin"), 9L)
        assertEquals(0, NoteDirStaging.removeLeftovers(fileStore) { false })
        assertTrue(File(fileStore.noteDir(9L), "branches.bin").exists())
        adoption.finish()
    }

    /**
     * The sweep asks about the row before it takes the lock. A copy can reuse that ID meanwhile, put
     * its directory in place, commit and let go of the directory with its marker still there (here:
     * the check after a failed commit gave up). The sweep's answer is then stale and must not delete it.
     */
    @Test
    fun theSweepLeavesADirectoryAdoptedWhileItAskedAboutTheRow() = runBlocking {
        val leftover = fileStore.ensureNoteDir(7L)
        File(leftover, "left.bin").writeText("left")
        File(leftover, NoteDirStaging.MARKER_NAME).createNewFile()

        val removed = NoteDirStaging.removeLeftovers(fileStore) { noteId ->
            if (noteId == 7L) {
                val adoption = NoteDirAdoption(fileStore)
                adoption.adopt(staged("branches.bin"), 7L)
                adoption.syncNotesRoot()
                adoption.abandon()
            }
            false
        }

        assertEquals(0, removed)
        assertTrue("the adopted copy was deleted", File(fileStore.noteDir(7L), "branches.bin").exists())
    }

    /** On a fresh install the notes root is created by the first adoption; its entry in the parent must be durable too. */
    @Test
    fun syncingAFreshNotesRootAlsoSyncsItsParentOnce() {
        val first = staged("branches.bin")
        val second = staged("branches.bin")
        val synced = mutableListOf<File>()
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.DIRECTORY_SYNC && event.phase == StorageWritePhase.AFTER) {
                synchronized(synced) { synced += event.file.absoluteFile }
            }
        }
        try {
            val notesRoot = fileStore.notesRootDir().absoluteFile
            assertFalse(notesRoot.exists())
            NoteDirAdoption(fileStore).apply {
                adopt(first, 1L)
                syncNotesRoot()
                finish()
            }
            assertEquals(listOf(notesRoot, notesRoot.parentFile), synced)

            synced.clear()
            NoteDirAdoption(fileStore).apply {
                adopt(second, 2L)
                syncNotesRoot()
                finish()
            }
            assertEquals(listOf(notesRoot), synced)
        } finally {
            StorageWriteProbe.observer = null
        }
    }

    /** A rolled-back ID can be given to another note: both operations then name the same `notes/<id>`. */
    @Test
    fun aDirectoryOwnedByTwoOperationsStaysLiveUntilBothLetGo() {
        val dir = fileStore.noteDir(12L).absoluteFile
        NoteDirStaging.register(dir)
        NoteDirStaging.register(dir)
        NoteDirStaging.unregister(dir)
        assertTrue(NoteDirStaging.isLive(dir))
        NoteDirStaging.unregister(dir)
        assertFalse(NoteDirStaging.isLive(dir))
    }

    @Test
    fun claimMovesAnExistingDirectoryAside() {
        File(fileStore.ensureNoteDir(4L), "left.bin").writeText("left")
        NoteDirAdoption(fileStore).claim(4L)
        assertFalse(fileStore.noteDir(4L).exists())
        val moved = fileStore.noteOrphansRoot().listFiles().orEmpty().single()
        assertTrue(moved.name.startsWith("4-"))
        assertEquals("left", File(moved, "left.bin").readText())
        NoteDirAdoption(fileStore).claim(4L)
        assertEquals(1, fileStore.noteOrphansRoot().listFiles().orEmpty().size)
    }

    /** The marker is never content: neither a copy nor a backup capture takes it. */
    @Test
    fun copiesAndCapturesSkipTheMarker() = runBlocking {
        val source = fileStore.ensureNoteDir(1L)
        File(source, "branches.bin").writeText("branches")
        File(source, NoteDirStaging.MARKER_NAME).createNewFile()
        val target = NoteDirStaging.newDir(fileStore)
        fileStore.copyNoteFilesTo(1L, target.dir)
        assertTrue(File(target.dir, "branches.bin").exists())
        assertFalse(File(target.dir, NoteDirStaging.MARKER_NAME).exists())
        target.close()
        val captured = NoteFileSnapshots.unguarded(fileStore).readFrozenNoteFiles(1L) { frozen -> frozen.entries.map { it.path } }
        assertEquals(listOf("branches.bin"), captured)
    }
}
