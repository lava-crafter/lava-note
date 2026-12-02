// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentFileStore
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class LegacyNoteLibraryBackupServiceTest {
    private lateinit var database: AppDatabase
    private lateinit var notesRoot: File

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    com.lavacrafter.notes.data.tasks.TaskSchema.initialize(db)
                }
            })
            .allowMainThreadQueries().build()
        notesRoot = Files.createTempDirectory("legacy-backup-notes").toFile()
    }

    @After fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    @Test fun omittedVersionFixtureImportsAsLegacyV2() = runBlocking {
        // Frozen v2 manifest: fields 2-4, with version 1 intentionally absent (protobuf default is 2).
        val manifest = "10 07 1a 05 08 03 12 01 46 22 19 08 05 12 04 4e 6f 74 65 20 09 3d 00 00 c0 3f 45 00 00 10 40 4d 00 00 50 40".hex()
        val imported = importFixture(manifest)
        assertEquals(1, imported.first)
        val note = database.noteDao().getAllNotesSnapshot().single()
        assertEquals("Note", note.title)
        assertEquals(9L, note.createdAt)
        assertEquals(1.5f, note.canvasWidth)
        assertEquals(2.25f, note.canvasHeight)
        assertEquals(3.25f, note.canvasPageHeight)
        assertEquals("F", database.noteDao().getAllFoldersSnapshot().single().name)
    }

    @Test fun explicitVersionOneFixtureImportsOriginalFloatFields() = runBlocking {
        // Frozen v1 manifest, including explicit field 1 and original fixed32 float fields 7-9.
        val manifest = "08 01 10 01 22 19 08 06 12 04 76 31 2d 6e 20 2a 3d 00 00 80 3f 45 00 00 00 40 4d 00 00 40 40".hex()
        importFixture(manifest)
        val note = database.noteDao().getAllNotesSnapshot().single()
        assertEquals("v1-n", note.title)
        assertEquals(42L, note.createdAt)
        assertEquals(1f, note.canvasWidth)
        assertEquals(2f, note.canvasHeight)
        assertEquals(3f, note.canvasPageHeight)
    }

    @Test fun frozenV2FixtureCoversOriginalMetadataWorkspaceAndSessionFields() = runBlocking {
        // Independently declared frozen v2 wire DTO verifies old fields 5/6 and nested field types.
        val workspaceBytes = "57".hex()
        val sessionBytes = "53".hex()
        val manifest = "10 07 1a 05 08 02 12 01 50 1a 13 08 03 12 01 46 18 02 22 01 69 2a 07 23 61 62 63 64 65 66 22 20 08 05 12 04 4e 6f 74 65 18 03 20 09 28 0a 32 01 70 3d 00 00 c0 3f 45 00 00 10 40 4d 00 00 50 40 2a 03 0a 01 57 32 07 08 05 12 01 53 18 0b".hex()
        val decoded = ProtoBuf.decodeFromByteArray(FrozenV2Manifest.serializer(), manifest)
        assertEquals(2, decoded.folders.size)
        val decodedFolder = decoded.folders.single { it.name == "F" }
        assertEquals(2L, decodedFolder.parentId)
        assertEquals("i", decodedFolder.iconName)
        assertEquals("#abcdef", decodedFolder.iconColor)
        assertEquals(3L, decoded.notes.single().folderId)
        assertEquals(10L, decoded.notes.single().deletedAt)
        assertEquals("p", decoded.notes.single().previewFileName)
        assertArrayEquals(workspaceBytes, decoded.pinnedWorkspaces.single().snapshotBlob)
        assertArrayEquals(sessionBytes, decoded.noteLastSessions.single().stateBlob)
        assertEquals(11L, decoded.noteLastSessions.single().updatedAtUtcMillis)

        importFixture(manifest)
        val folder = database.noteDao().getAllFoldersSnapshot().single { it.name == "F" }
        val parentFolder = database.noteDao().getAllFoldersSnapshot().single { it.name == "P" }
        assertEquals("F", folder.name)
        assertEquals(parentFolder.id, folder.parentId)
        assertEquals("i", folder.iconName)
        assertEquals("#abcdef", folder.iconColor)
        assertEquals(null, folder.deletedAt) // v2 did not have directory-trash fields.
        val note = database.noteDao().getAllNotesSnapshot().single()
        assertEquals(folder.id, note.folderId)
        assertEquals(10L, note.deletedAt)
        assertEquals(1.5f, note.canvasWidth)
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty()) // invalid legacy workspace is skipped
        val session = database.workspaceDao().getNoteLastSession(note.id)!!
        assertEquals(11L, session.updatedAtUtcMillis)
        assertArrayEquals(sessionBytes, session.stateBlob)
    }

    private suspend fun importFixture(manifest: ByteArray): Pair<Int, Int> {
        val zip = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { out ->
                out.putNextEntry(ZipEntry("manifest.pb")); out.write(manifest); out.closeEntry()
            }
        }.toByteArray()
        val result = NoteLibraryBackupService(
            RuntimeEnvironment.getApplication(), database, NoteContentFileStore(RuntimeEnvironment.getApplication(), notesRoot),
        ).importFrom(ByteArrayInputStream(zip))
        return result.noteCount to result.folderCount
    }

    private fun String.hex(): ByteArray = trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    @Serializable private data class FrozenV2Manifest(
        @ProtoNumber(1) val version: Int = 2,
        @ProtoNumber(2) val exportedAt: Long,
        @ProtoNumber(3) val folders: List<FrozenFolder>,
        @ProtoNumber(4) val notes: List<FrozenNote>,
        @ProtoNumber(5) val pinnedWorkspaces: List<FrozenWorkspace> = emptyList(),
        @ProtoNumber(6) val noteLastSessions: List<FrozenSession> = emptyList(),
    )
    @Serializable private data class FrozenFolder(
        @ProtoNumber(1) val id: Long, @ProtoNumber(2) val name: String,
        @ProtoNumber(3) val parentId: Long? = null, @ProtoNumber(4) val iconName: String = "folder",
        @ProtoNumber(5) val iconColor: String = "#1976D2",
    )
    @Serializable private data class FrozenNote(
        @ProtoNumber(1) val id: Long, @ProtoNumber(2) val title: String,
        @ProtoNumber(3) val folderId: Long? = null, @ProtoNumber(4) val createdAt: Long,
        @ProtoNumber(5) val deletedAt: Long? = null, @ProtoNumber(6) val previewFileName: String? = null,
        @ProtoNumber(7) val canvasWidth: Float? = null, @ProtoNumber(8) val canvasHeight: Float? = null,
        @ProtoNumber(9) val canvasPageHeight: Float? = null,
    )
    @Serializable private data class FrozenWorkspace(@ProtoNumber(1) val snapshotBlob: ByteArray)
    @Serializable private data class FrozenSession(
        @ProtoNumber(1) val noteId: Long, @ProtoNumber(2) val stateBlob: ByteArray,
        @ProtoNumber(3) val updatedAtUtcMillis: Long,
    )
}
