// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Only version 5 is written and restored: an older archive can hold storage formats this version no longer reads. */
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
        listOf(sourceRoot, targetRoot).forEach { it.deleteRecursively() }
    }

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

    private suspend fun import(bytes: ByteArray) {
        NoteLibraryBackupService(context, target, NoteContentFileStore(context, targetRoot)).importFrom(ByteArrayInputStream(bytes))
    }

    @Test fun everyExportIsVersionFive() = runBlocking {
        assertEquals(5, manifest(export()).version)
    }

    @Test fun aVersionFiveArchiveIsRestored() = runBlocking {
        import(export())
        assertEquals(1, target.noteDao().getAllNotesSnapshot().size)
    }

    @Test fun anOlderArchiveIsRefusedAndNothingOfItIsRestored() = runBlocking {
        val archive = export()
        // Version 3 is the oldest with a task library, which this export has.
        for (version in listOf(4, 3)) {
            val failure = assertThrows(IllegalArgumentException::class.java) { runBlocking { import(withVersion(archive, version)) } }
            assertTrue(failure.message!!.contains("older version (format $version)"))
        }
        assertEquals(0, target.noteDao().getAllNotesSnapshot().size)
        assertEquals(emptyList<String>(), targetRoot.list().orEmpty().toList())
    }
}
