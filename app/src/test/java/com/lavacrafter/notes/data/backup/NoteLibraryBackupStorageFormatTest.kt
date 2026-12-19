// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NoteStorageFormat
import com.lavacrafter.notes.data.tasks.TaskSchema
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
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

/** Version 5: written only by a device whose notes are all in the final storage format; older ones bring the upgrade back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteLibraryBackupStorageFormatTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var source: AppDatabase
    private lateinit var target: AppDatabase
    private lateinit var sourceRoot: File
    private lateinit var targetRoot: File

    private fun database() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()

    @Before fun setUp() {
        source = database(); target = database()
        sourceRoot = Files.createTempDirectory("format-backup-source").toFile()
        targetRoot = Files.createTempDirectory("format-backup-target").toFile()
    }

    @After fun tearDown() {
        source.close(); target.close()
        listOf(sourceRoot, targetRoot).forEach { root ->
            root.deleteRecursively()
            NoteContentFileStore(context, root).storageFormatFile().delete()
        }
    }

    private fun format(root: File) = NoteStorageFormat(NoteContentFileStore(context, root))

    private suspend fun export(): ByteArray {
        source.noteDao().insertNote(NoteEntity(title = "Note", folderId = null))
        return ByteArrayOutputStream().also { NoteLibraryBackupService(context, source, NoteContentFileStore(context, sourceRoot)).exportTo(it) }.toByteArray()
    }

    private fun manifest(bytes: ByteArray): NoteLibraryBackupManifest = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY }
        ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), zip.readBytes())
    }

    private fun withVersion(bytes: ByteArray, version: Int): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
                generateSequence { input.nextEntry }.forEach { entry ->
                    zip.putNextEntry(ZipEntry(entry.name))
                    val content = input.readBytes()
                    zip.write(if (entry.name != NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY) content else
                        ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(),
                            ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), content).copy(version = version)))
                    zip.closeEntry()
                }
            }
        }
    }.toByteArray()

    /** Imports [bytes]; returns how many notes the target had each time the upgrade was asked to run. */
    private suspend fun import(bytes: ByteArray): List<Int> {
        val upgradeRuns = mutableListOf<Int>()
        NoteLibraryBackupService(
            context, target, NoteContentFileStore(context, targetRoot),
            afterOlderFormatImport = { upgradeRuns += target.noteDao().getAllNotesSnapshot().size },
        ).importFrom(ByteArrayInputStream(bytes))
        return upgradeRuns
    }

    @Test fun aDeviceWithTheMarkerWritesVersionFiveAndOneWithoutItVersionFour() = runBlocking {
        assertEquals(4, manifest(export()).version)
        format(sourceRoot).markFinal()
        assertEquals(5, manifest(export()).version)
    }

    @Test fun anOlderArchiveRemovesTheMarkerAndRunsTheUpgradeOnceItsNotesAreIn() = runBlocking {
        val older = export()
        assertEquals(4, manifest(older).version)
        format(targetRoot).markFinal()

        assertEquals(listOf(1), import(older))

        assertFalse(format(targetRoot).isFinal())
    }

    @Test fun aVersionFiveArchiveKeepsTheMarkerAndNeedsNoUpgrade() = runBlocking {
        format(sourceRoot).markFinal()
        val final = export()
        format(targetRoot).markFinal()

        assertEquals(emptyList<Int>(), import(final))

        assertTrue(format(targetRoot).isFinal())
        assertEquals(1, target.noteDao().getAllNotesSnapshot().size)
    }

    @Test fun aVersionThreeArchiveRunsTheUpgradeToo() = runBlocking {
        val archive = export()
        // Version 3 and later carry the task library, which this export has.
        assertEquals(listOf(1), import(withVersion(archive, 3)))
    }
}
