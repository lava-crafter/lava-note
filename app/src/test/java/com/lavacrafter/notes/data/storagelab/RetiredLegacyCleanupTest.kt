// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The `legacy_retired/` directories older versions left are deleted, and nothing else is touched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RetiredLegacyCleanupTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** As an older version left it: the legacy files of [branchId], moved aside. */
    private fun retire(branchId: String): File =
        lab.fileStore.branchLegacyRetiredDir(lab.noteId, branchId).apply {
            mkdirs()
            listOf("snapshot.bin", "operation.bin", "page_content.bin").forEach { File(this, it).writeText(it) }
        }

    private fun branchFiles(): Map<String, List<Byte>> = lab.noteDir.walkTopDown()
        .filter { it.isFile && "legacy_retired" !in it.path }
        .associate { it.relativeTo(lab.noteDir).path to it.readBytes().toList() }

    @Test
    fun theRetiredFilesOfEveryBranchAreDeletedAndNothingElse() {
        val other = runBlocking { lab.newRepository().createEmptyNoteBranch(lab.noteId, "other") }.branchId
        val retired = listOf(retire(lab.branchId), retire(other))
        val before = branchFiles()

        val deleted = runBlocking { lab.newRepository().deleteRetiredLegacyFiles(lab.noteId) }

        assertEquals(2, deleted)
        retired.forEach { assertFalse("$it", it.exists()) }
        assertEquals(before, branchFiles())
        assertEquals(emptyList<String>(), lab.pageStoreDifferencesFromRepair())
        assertEquals("nothing left to delete", 0, runBlocking { lab.newRepository().deleteRetiredLegacyFiles(lab.noteId) })
    }

    @Test
    fun aDeletionThatFailsIsFinishedByTheNextOne() {
        val retired = retire(lab.branchId)
        val kept = File(retired, "page_content.bin").readBytes()
        retired.setWritable(false)
        try {
            assumeFalse("directory is still writable (running as root?)", File(retired, "probe").let { runCatching { it.createNewFile() }.getOrDefault(false) })
            assertThrows(IOException::class.java) { runBlocking { lab.newRepository().deleteRetiredLegacyFiles(lab.noteId) } }
        } finally {
            retired.setWritable(true)
        }
        assertArrayEquals("what could not be deleted is left", kept, File(retired, "page_content.bin").readBytes())

        assertEquals(1, runBlocking { lab.newRepository().deleteRetiredLegacyFiles(lab.noteId) })
        assertFalse(retired.exists())
        assertTrue(lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId).isFile)
    }
}
