// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibrarySettingsEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.SyncMark
import com.lavacrafter.notes.data.rootMark
import com.lavacrafter.notes.data.tasks.TaskSchema
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Sync marks and modification times in a backup, and what a restore takes over from them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteLibraryBackupSyncMarkTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var source: AppDatabase
    private lateinit var root: File
    private val opened = mutableListOf<AppDatabase>()

    private fun database() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build().also { opened += it }

    @Before fun setUp() {
        root = Files.createTempDirectory("sync-mark-backup").toFile()
        source = database()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        root.deleteRecursively()
    }

    private fun service(db: AppDatabase) = NoteLibraryBackupService(context, db,
        NoteContentFileStore(context, File(root, "library-${opened.indexOf(db)}")), clock = { NOW })

    private suspend fun export(db: AppDatabase = source) = ByteArrayOutputStream().also { service(db).exportTo(it) }.toByteArray()
    private suspend fun import(bytes: ByteArray, db: AppDatabase) = service(db).importFrom(ByteArrayInputStream(bytes))

    private fun manifestBytes(archive: ByteArray): ByteArray = ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY }
        zip.readBytes()
    }

    private fun manifest(archive: ByteArray) =
        ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), manifestBytes(archive))

    /** An archive without note files, which a restore accepts. */
    private fun archive(manifest: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY))
            zip.write(manifest)
            zip.closeEntry()
        }
    }.toByteArray()

    private fun archive(manifest: NoteLibraryBackupManifest) =
        archive(ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(), manifest))

    /** A folder of each mark with a note in the first, and a root mark, all with times. */
    private suspend fun fixture() {
        val dao = source.noteDao()
        val parent = dao.insertFolder(FolderEntity(name = "SYNC", syncMark = SyncMark.SYNC, syncMarkChangedAt = 11, modifiedAt = 12))
        dao.insertFolder(FolderEntity(name = "FOLLOW", syncMarkChangedAt = 13))
        dao.insertFolder(FolderEntity(name = "DO_NOT_SYNC", parentId = parent, syncMark = SyncMark.DO_NOT_SYNC, syncMarkChangedAt = 14))
        dao.insertNote(NoteEntity(title = "Note", folderId = parent, createdAt = 1, modifiedAt = 15))
        dao.insertNote(NoteEntity(title = "Unchanged", folderId = null, createdAt = 1))
        dao.insertLibrarySettings(LibrarySettingsEntity(rootSyncMark = SyncMark.SYNC, rootSyncMarkChangedAt = 16))
    }

    private suspend fun folders(db: AppDatabase) = db.noteDao().getAllFoldersSnapshot().associateBy { it.name }

    @Test fun anEmptyLibraryTakesOverMarksAndTimes() = runBlocking {
        fixture()
        val target = database()
        import(export(), target)
        assertEquals(source.noteDao().getAllFoldersSnapshot(), target.noteDao().getAllFoldersSnapshot())
        assertEquals(source.noteDao().getAllNotesSnapshot(), target.noteDao().getAllNotesSnapshot())
        assertEquals(source.noteDao().getLibrarySettings(), target.noteDao().getLibrarySettings())
    }

    @Test fun aLibraryInUseKeepsItsRootMarkAndTakesOverNoSyncMark() = runBlocking {
        fixture()
        val bytes = export()
        // Setting the root mark alone counts as use.
        val target = database()
        val local = LibrarySettingsEntity(rootSyncMark = SyncMark.DO_NOT_SYNC, rootSyncMarkChangedAt = 3)
        target.noteDao().insertLibrarySettings(local)
        import(bytes, target)
        assertEquals(local, target.noteDao().getLibrarySettings())
        val restored = folders(target)
        fun mark(name: String) = restored.getValue(name).let { it.syncMark to it.syncMarkChangedAt }
        assertEquals(SyncMark.FOLLOW to null, mark("SYNC"))
        assertEquals(SyncMark.FOLLOW to 13L, mark("FOLLOW"))
        assertEquals(SyncMark.DO_NOT_SYNC to 14L, mark("DO_NOT_SYNC"))
        assertEquals("Modification times are restored either way", 12L, restored.getValue("SYNC").modifiedAt)
        assertEquals(setOf(15L, null), target.noteDao().getAllNotesSnapshot().map { it.modifiedAt }.toSet())

        // So does a note, and the root then stays unset.
        val withNote = database()
        withNote.noteDao().insertNote(NoteEntity(title = "Local", folderId = null))
        import(bytes, withNote)
        assertNull(withNote.noteDao().getLibrarySettings())
        assertEquals(SyncMark.FOLLOW, folders(withNote).getValue("SYNC").syncMark)
    }

    /** Whether the folder with [marks], outermost first, syncs in a library whose root has [root]. */
    private fun syncs(root: SyncMark, marks: List<SyncMark>) = marks.lastOrNull { it != SyncMark.FOLLOW }.let { it ?: root } == SyncMark.SYNC

    @Test fun nothingThatDidNotSyncStartsToSyncByARestore() = runBlocking {
        val template = manifest(export())
        val roots = listOf(null, SyncMark.SYNC, SyncMark.DO_NOT_SYNC)
        for (archivedRoot in roots) {
            // Every combination of a top-level folder's mark and that of a folder in it.
            val trees = SyncMark.entries.flatMap { top -> SyncMark.entries.map { listOf(top, it) } }
            val bytes = archive(template.copy(
                folders = trees.flatMapIndexed { index, (top, child) ->
                    val id = index * 2 + 1L
                    listOf(ArchivedFolder(id, "top $index", syncMark = top.stored, syncMarkChangedAt = 5),
                        ArchivedFolder(id + 1, "child $index", parentId = id, syncMark = child.stored, syncMarkChangedAt = 5))
                },
                librarySettings = archivedRoot?.let { ArchivedLibrarySettings(it.stored, 5) },
            ))
            for (localRoot in roots) {
                val target = database()
                val dao = target.noteDao()
                SyncMark.entries.forEach { dao.insertFolder(FolderEntity(name = "local $it", syncMark = it, syncMarkChangedAt = 3)) }
                localRoot?.let { dao.insertLibrarySettings(LibrarySettingsEntity(rootSyncMark = it, rootSyncMarkChangedAt = 3)) }
                val localFolders = dao.getAllFoldersSnapshot()
                val localSettings = dao.getLibrarySettings()
                import(bytes, target)
                assertEquals(localSettings, dao.getLibrarySettings())
                assertEquals(localFolders, dao.getAllFoldersSnapshot().take(localFolders.size))
                val restored = folders(target)
                trees.forEachIndexed { index, archived ->
                    val case = "backup root $archivedRoot $archived, local root $localRoot"
                    val marks = listOf("top", "child").map { restored.getValue("$it $index").syncMark }
                    for (depth in 1..2) {
                        val didSync = syncs(archivedRoot ?: SyncMark.DO_NOT_SYNC, archived.take(depth))
                        val syncsNow = syncs(dao.getLibrarySettings().rootMark, marks.take(depth))
                        if (!didSync) assertFalse("$case: depth $depth started to sync", syncsNow)
                        if (archived[depth - 1] == SyncMark.DO_NOT_SYNC) assertEquals(case, SyncMark.DO_NOT_SYNC, marks[depth - 1])
                    }
                    assertTrue(case, SyncMark.SYNC !in marks)
                }
            }
        }
    }

    @Test fun aBackupWithoutTheFieldsRestoresUnmarked() = runBlocking {
        fixture()
        // Decoding with the older messages and encoding again is what an older app would have written.
        val older = ProtoBuf.decodeFromByteArray(OlderManifest.serializer(), manifestBytes(export()))
        assertEquals(NOTE_LIBRARY_BACKUP_VERSION, older.version)
        assertEquals(listOf("SYNC", "FOLLOW", "DO_NOT_SYNC"), older.folders.map { it.name })
        assertEquals(listOf("Note", "Unchanged"), older.notes.map { it.title })
        val target = database()
        import(archive(ProtoBuf.encodeToByteArray(OlderManifest.serializer(), older)), target)
        val folders = target.noteDao().getAllFoldersSnapshot()
        assertEquals(3, folders.size)
        assertTrue(folders.all { it.syncMark == SyncMark.FOLLOW && it.syncMarkChangedAt == null && it.modifiedAt == null })
        assertTrue(target.noteDao().getAllNotesSnapshot().all { it.modifiedAt == null })
        assertNull(target.noteDao().getLibrarySettings())
    }

    @Test fun unknownMarksDoNotSyncAndImpossibleTimesAreCorrected() = runBlocking {
        fixture()
        val exported = manifest(export())
        val target = database()
        import(archive(exported.copy(
            folders = exported.folders.map { it.copy(syncMark = 9, syncMarkChangedAt = NOW + 1, modifiedAt = Long.MAX_VALUE) },
            notes = exported.notes.map { it.copy(modifiedAt = if (it.title == "Note") NOW + 1 else -1) },
            librarySettings = ArchivedLibrarySettings(rootSyncMark = 9, rootSyncMarkChangedAt = 0),
        )), target)
        val folders = target.noteDao().getAllFoldersSnapshot()
        assertTrue(folders.all { it.syncMark == SyncMark.DO_NOT_SYNC && it.syncMarkChangedAt == NOW && it.modifiedAt == NOW })
        assertEquals(mapOf("Note" to NOW, "Unchanged" to null), target.noteDao().getAllNotesSnapshot().associate { it.title to it.modifiedAt })
        assertEquals(LibrarySettingsEntity(rootSyncMark = SyncMark.DO_NOT_SYNC), target.noteDao().getLibrarySettings())

        // A root that claims to follow has nothing to follow.
        val following = database()
        import(archive(exported.copy(librarySettings = ArchivedLibrarySettings(rootSyncMark = 0))), following)
        assertEquals(LibrarySettingsEntity(rootSyncMark = SyncMark.DO_NOT_SYNC), following.noteDao().getLibrarySettings())
    }

    /** The version 5 messages before sync marks and modification times were added. */
    @Serializable
    private data class OlderManifest(
        @ProtoNumber(1) val version: Int = 2,
        @ProtoNumber(2) val exportedAt: Long,
        @ProtoNumber(3) val folders: List<OlderFolder>,
        @ProtoNumber(4) val notes: List<OlderNote>,
        @ProtoNumber(7) val taskLibrary: ArchivedTaskLibrary? = null,
    )

    @Serializable
    private data class OlderFolder(
        @ProtoNumber(1) val id: Long,
        @ProtoNumber(2) val name: String,
        @ProtoNumber(3) val parentId: Long? = null,
        @ProtoNumber(8) val uuid: String? = null,
    )

    @Serializable
    private data class OlderNote(
        @ProtoNumber(1) val id: Long,
        @ProtoNumber(2) val title: String,
        @ProtoNumber(3) val folderId: Long? = null,
        @ProtoNumber(4) val createdAt: Long,
        @ProtoNumber(11) val uuid: String? = null,
    )

    private companion object {
        const val NOW = 1_000L
    }
}
