// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.data.math.MathValueKind
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.WorkspaceEntity
import com.lavacrafter.notes.workspace.PaneDocumentViewState
import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import com.lavacrafter.notes.workspace.ReadingPageViewportState
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceDocument
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspacePaneState
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
class NoteLibraryBackupServiceTest {
    private val context = RuntimeEnvironment.getApplication()

    private lateinit var sourceDatabase: AppDatabase
    private lateinit var targetDatabase: AppDatabase
    private lateinit var sourceNotesRoot: File
    private lateinit var targetNotesRoot: File

    @Before
    fun setUp() {
        sourceDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(taskBootstrap)
            .build()
        targetDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(taskBootstrap)
            .build()
        sourceNotesRoot = Files.createTempDirectory("backup-source-notes").toFile()
        targetNotesRoot = Files.createTempDirectory("backup-target-notes").toFile()
    }

    private val taskBootstrap = object : RoomDatabase.Callback() {
        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
    }

    @After
    fun tearDown() {
        sourceDatabase.close()
        targetDatabase.close()
        sourceNotesRoot.deleteRecursively()
        targetNotesRoot.deleteRecursively()
    }

    /** A curve source (v10) is restored and copied with its raw text, kind and typed range. */
    @Test
    fun curveSourceSurvivesLibraryBackupRestoreAndNoteCopy() = runBlocking {
        val sourceFiles = NoteContentFileStore(context, sourceNotesRoot)
        val targetFiles = NoteContentFileStore(context, targetNotesRoot)
        val note = sourceDatabase.noteDao().insertNote(NoteEntity(title = "Curves", folderId = null))
        val file = sourceFiles.mathSnapshotFile(note).apply { parentFile!!.mkdirs() }
        val curve = GeoObject.Curve("r=2\\cos(3\\theta)", com.lavacrafter.notes.math.MathCurveKind.POLAR,
            com.lavacrafter.notes.math.MathScalarInput("-\\pi", -Math.PI), com.lavacrafter.notes.math.MathScalarInput("\\pi", Math.PI))
        val store = MathSourceSnapshotStore(ProtoBuf)
        store.write(file, MathSnapshot(widgets = listOf(MathWidget(id = 71, storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = 1, workspacePageId = 1, geoObjects = listOf(curve)).toSnapshot())))
        val saved = store.read(file)!!
        assertEquals(10, saved.version)
        val archive = ByteArrayOutputStream()
        NoteLibraryBackupService(context, sourceDatabase, sourceFiles).exportTo(archive)
        NoteLibraryBackupService(context, targetDatabase, targetFiles).importFrom(ByteArrayInputStream(archive.toByteArray()))
        val restoredId = targetDatabase.noteDao().getAllNotesSnapshot().single().id
        val restored = store.read(targetFiles.mathSnapshotFile(restoredId))!!
        assertEquals(saved, restored)
        assertEquals(curve, (restored.widgets.single().toMathWidget().geoObjects.single() as GeoObject.Curve).copy(metadata = null))
        targetFiles.copyNoteFilesTo(restoredId, targetFiles.noteDir(restoredId + 1))
        assertEquals(saved.widgets, store.read(targetFiles.mathSnapshotFile(restoredId + 1))!!.widgets)
    }

    @Test
    fun aBackupReportsNotesWithUnsavedStrokes() = runBlocking {
        val files = NoteContentFileStore(context, sourceNotesRoot)
        val ids = List(2) { sourceDatabase.noteDao().insertNote(NoteEntity(title = "Note $it", folderId = null)) }
        val guarded = com.lavacrafter.notes.data.NoteFileSnapshots.unguarded(files)
        val noteFiles = object : com.lavacrafter.notes.data.NoteFileSnapshots by guarded {
            override suspend fun trySaveStrokes(noteId: Long) = noteId != ids.first()
        }
        val result = NoteLibraryBackupService(context, sourceDatabase, files, noteFiles = noteFiles).exportTo(ByteArrayOutputStream())
        assertEquals(2, result.noteCount)
        assertEquals(1, result.incompleteNoteCount)
    }

    /** A math source left only as its recovery copy (a process death mid-write) is still backed up. */
    @Test
    fun aMathSourceLeftOnlyAsItsRecoveryCopyIsBackedUp() = runBlocking {
        val sourceFiles = NoteContentFileStore(context, sourceNotesRoot)
        val targetFiles = NoteContentFileStore(context, targetNotesRoot)
        val note = sourceDatabase.noteDao().insertNote(NoteEntity(title = "Recovered math", folderId = null))
        val file = sourceFiles.mathSnapshotFile(note).apply { parentFile!!.mkdirs() }
        val store = MathSourceSnapshotStore(ProtoBuf)
        val widget = MathWidget(id = 71, storageRole = MathWidgetStorageRole.WORKSPACE, workspaceId = 1, workspacePageId = 1,
            geoObjects = listOf(GeoObject.FunctionGraph("x", rawInput = "x")))
        store.write(file, store.read(file).let { it ?: MathSnapshot(version = 9) }.copy(widgets = listOf(widget.toSnapshot())))
        val saved = store.read(file)!!
        // As AtomicFile on API 24–29 leaves it: the base renamed to .bak before a write that never finished.
        assertTrue(file.renameTo(File(file.path + ".bak")))
        val archive = ByteArrayOutputStream()
        NoteLibraryBackupService(context, sourceDatabase, sourceFiles).exportTo(archive)
        NoteLibraryBackupService(context, targetDatabase, targetFiles).importFrom(ByteArrayInputStream(archive.toByteArray()))
        val restoredId = targetDatabase.noteDao().getAllNotesSnapshot().single().id
        assertEquals(saved.widgets, store.read(targetFiles.mathSnapshotFile(restoredId))!!.widgets)
    }

    @Test
    fun exactMathSourceAndUntouchedV7OriginalSurviveLibraryBackupAndRestore() = runBlocking {
        val sourceFiles = NoteContentFileStore(context, sourceNotesRoot)
        val targetFiles = NoteContentFileStore(context, targetNotesRoot)
        val note = sourceDatabase.noteDao().insertNote(NoteEntity(title = "Exact math", folderId = null))
        val file = sourceFiles.mathSnapshotFile(note).apply { parentFile!!.mkdirs() }
        val widget = MathWidget(id = 70,
            storageRole = MathWidgetStorageRole.WORKSPACE,
            workspaceId = 1, workspacePageId = 1,
            geoObjects = listOf(GeoObject.FunctionGraph("1/3+1/6", rawInput = "1/3+1/6")))
        val legacy = MathSnapshot(version = 7,
            widgets = listOf(widget.toSnapshot()))
        val original = ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use {
            it.write(ProtoBuf.encodeToByteArray(MathSnapshot.serializer(), legacy))
        } }.toByteArray()
        file.writeBytes(original)
        val store = MathSourceSnapshotStore(ProtoBuf)
        val migrated = store.read(file)!!
        val calculation = MathCalculation(0,
            MathCalculation.hash("1/3+1/6"), "test-core",
            MathCalculationStatus.EXACT,
            MathValueNode(MathValueKind.RATIONAL, "1", "2"))
        val data = migrated.widgets.single()
        val runtime = data.toMathWidget()
        val graph = runtime.geoObjects.single() as GeoObject.FunctionGraph
        val withCache = runtime.copy(geoObjects = listOf(graph.copy(metadata = graph.metadata!!.copy(calculationJson = calculation.json().toString()))))
        store.write(file, migrated.copy(widgets = listOf(withCache.toSnapshot())))
        val v8Bytes = ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use {
            it.write(ProtoBuf.encodeToByteArray(MathSnapshot.serializer(), store.read(file)!!.copy(version = 8)))
        } }.toByteArray()
        file.writeBytes(v8Bytes)
        store.write(file, store.read(file)!!)
        File(file.path + ".v8-original.new").writeBytes(byteArrayOf(1, 2))
        File(file.path + ".v7-original.bak").writeBytes(byteArrayOf(3, 4))
        val saved = store.read(file)!!
        val archive = ByteArrayOutputStream()
        NoteLibraryBackupService(context, sourceDatabase, sourceFiles).exportTo(archive)
        NoteLibraryBackupService(context, targetDatabase, targetFiles).importFrom(ByteArrayInputStream(archive.toByteArray()))
        val restoredId = targetDatabase.noteDao().getAllNotesSnapshot().single().id
        val restoredFile = targetFiles.mathSnapshotFile(restoredId)
        assertEquals(saved, store.read(restoredFile))
        assertArrayEquals(original, File(restoredFile.path + ".v7-original").readBytes())
        assertArrayEquals(v8Bytes, File(restoredFile.path + ".v8-original").readBytes())
        // The capture is crash-consistent, so recovery leftovers are kept as they were.
        assertArrayEquals(byteArrayOf(1, 2), File(restoredFile.path + ".v8-original.new").readBytes())
        assertArrayEquals(byteArrayOf(3, 4), File(restoredFile.path + ".v7-original.bak").readBytes())
        assertEquals("1/2", store.read(restoredFile)!!.widgets.single().toMathWidget().geoObjects.single().metadata!!
            .calculationFor("1/3+1/6")!!.value!!.plainText())
    }

    @Test
    fun exportAndImportRoundTripPreservesMetadataAndRebasesPreviewPath() = runBlocking {
        val sourceDao = sourceDatabase.noteDao()
        val sourceFileStore = NoteContentFileStore(context, sourceNotesRoot)
        val sourceParentFolderId = sourceDao.insertFolder(
            FolderEntity(name = "Parent", iconName = "work", iconColor = "#D32F2F"),
        )
        val sourceChildFolderId = sourceDao.insertFolder(
            FolderEntity(
                name = "Child",
                parentId = sourceParentFolderId,
                iconName = "school",
                iconColor = "#00897B",
            )
        )
        val sourceNoteId = sourceDao.insertNote(
            NoteEntity(
                title = "Round Trip Note",
                folderId = sourceChildFolderId,
                createdAt = 111L,
                deletedAt = 222L,
                previewPath = "/old/device/path/preview.png",
                canvasWidth = 1200f,
                canvasHeight = 2400f,
                canvasPageHeight = 800f,
            )
        )
        val metadataOnlyNoteId = sourceDao.insertNote(
            NoteEntity(
                title = "Metadata Only",
                folderId = null,
                createdAt = 333L,
                deletedAt = null,
                previewPath = null,
                canvasWidth = null,
                canvasHeight = null,
                canvasPageHeight = null,
            )
        )

        writeFile(sourceFileStore.branchPageManifestFile(sourceNoteId, DEFAULT_NOTE_BRANCH_ID), byteArrayOf(1, 2, 3))
        writeFile(sourceFileStore.branchesFile(sourceNoteId), byteArrayOf(4, 5, 6))
        writeFile(File(sourceFileStore.ensureBranchDir(sourceNoteId, "main"), "snapshot.bin"), byteArrayOf(7, 8))
        writeFile(sourceFileStore.mathSnapshotFile(sourceNoteId), byteArrayOf(9, 10))
        writeFile(sourceFileStore.previewFile(sourceNoteId), byteArrayOf(11, 12, 13))
        writeFile(File(sourceFileStore.ensurePdfAssetsDir(sourceNoteId), "doc.bin"), byteArrayOf(14))
        writeFile(File(sourceFileStore.ensureImageAssetsDir(sourceNoteId), "image.bin"), byteArrayOf(15, 16))
        writeFile(File(sourceFileStore.noteDir(sourceNoteId), "extra.dat"), byteArrayOf(17, 18, 19))

        val sourceService = NoteLibraryBackupService(
            context = context,
            database = sourceDatabase,
            fileStore = sourceFileStore,
            clock = { 1_700_000_000_000L },
        )
        val backupBytes = ByteArrayOutputStream().also { output ->
            sourceService.exportTo(output)
        }.toByteArray()

        val targetDao = targetDatabase.noteDao()
        targetDao.insertFolder(FolderEntity(name = "Existing"))
        targetDao.insertNote(NoteEntity(title = "Existing Note", folderId = null, createdAt = 999L))
        val targetFileStore = NoteContentFileStore(context, targetNotesRoot)
        val targetService = NoteLibraryBackupService(
            context = context,
            database = targetDatabase,
            fileStore = targetFileStore,
        )

        val importResult = targetService.importFrom(ByteArrayInputStream(backupBytes))

        assertEquals(2, importResult.folderCount)
        assertEquals(2, importResult.noteCount)

        val importedFolders = targetDao.getAllFoldersSnapshot()
        assertEquals(3, importedFolders.size)
        val importedParent = importedFolders.first { it.name == "Parent" }
        val importedChild = importedFolders.first { it.name == "Child" }
        assertNotEquals(sourceParentFolderId, importedParent.id)
        assertNotEquals(sourceChildFolderId, importedChild.id)
        assertEquals(importedParent.id, importedChild.parentId)
        assertEquals("work", importedParent.iconName)
        assertEquals("school", importedChild.iconName)
        assertEquals("#D32F2F", importedParent.iconColor)
        assertEquals("#00897B", importedChild.iconColor)

        val importedNotes = targetDao.getAllNotesSnapshot()
        assertEquals(3, importedNotes.size)

        val importedRoundTripNote = importedNotes.first { it.title == "Round Trip Note" }
        assertNotEquals(sourceNoteId, importedRoundTripNote.id)
        assertEquals(importedChild.id, importedRoundTripNote.folderId)
        assertEquals(111L, importedRoundTripNote.createdAt)
        assertEquals(222L, importedRoundTripNote.deletedAt)
        assertEquals(1200f, importedRoundTripNote.canvasWidth)
        assertEquals(2400f, importedRoundTripNote.canvasHeight)
        assertEquals(800f, importedRoundTripNote.canvasPageHeight)
        assertEquals(
            targetFileStore.previewFile(importedRoundTripNote.id).absolutePath,
            importedRoundTripNote.previewPath,
        )

        assertArrayEquals(
            byteArrayOf(1, 2, 3),
            targetFileStore.branchPageManifestFile(importedRoundTripNote.id, DEFAULT_NOTE_BRANCH_ID).readBytes(),
        )
        assertArrayEquals(
            byteArrayOf(4, 5, 6),
            targetFileStore.branchesFile(importedRoundTripNote.id).readBytes(),
        )
        assertArrayEquals(
            byteArrayOf(7, 8),
            File(targetFileStore.branchDir(importedRoundTripNote.id, "main"), "snapshot.bin").readBytes(),
        )
        assertArrayEquals(
            byteArrayOf(11, 12, 13),
            targetFileStore.previewFile(importedRoundTripNote.id).readBytes(),
        )
        assertArrayEquals(
            byteArrayOf(14),
            File(targetFileStore.pdfAssetsDir(importedRoundTripNote.id), "doc.bin").readBytes(),
        )
        assertArrayEquals(
            byteArrayOf(15, 16),
            File(targetFileStore.imageAssetsDir(importedRoundTripNote.id), "image.bin").readBytes(),
        )
        assertArrayEquals(
            byteArrayOf(17, 18, 19),
            File(targetFileStore.noteDir(importedRoundTripNote.id), "extra.dat").readBytes(),
        )

        val importedMetadataOnlyNote = importedNotes.first { it.title == "Metadata Only" }
        assertNotEquals(metadataOnlyNoteId, importedMetadataOnlyNote.id)
        assertNull(importedMetadataOnlyNote.folderId)
        assertEquals(333L, importedMetadataOnlyNote.createdAt)
        assertNull(importedMetadataOnlyNote.deletedAt)
        assertNull(importedMetadataOnlyNote.previewPath)
        assertFalse(targetFileStore.noteDir(importedMetadataOnlyNote.id).exists())
    }

    @Test
    fun importFailsWhenNoteFolderReferenceCannotBeRemappedAndLeavesNoImportedFiles() = runBlocking {
        val targetDao = targetDatabase.noteDao()
        targetDao.insertFolder(FolderEntity(name = "Existing"))
        targetDao.insertNote(NoteEntity(title = "Existing Note", folderId = null, createdAt = 999L))

        val targetFileStore = NoteContentFileStore(context, targetNotesRoot)
        val targetService = NoteLibraryBackupService(
            context = context,
            database = targetDatabase,
            fileStore = targetFileStore,
        )

        val malformedBackupBytes = createBackupZip(
            manifest = NoteLibraryBackupManifest(
                version = NOTE_LIBRARY_BACKUP_VERSION,
                exportedAt = 123L,
                taskLibrary = com.lavacrafter.notes.tasks.domain.TaskDefaults.snapshot().toArchive(),
                folders = emptyList(),
                notes = listOf(
                    ArchivedNote(
                        id = 77L,
                        title = "Broken Note",
                        folderId = 999L,
                        createdAt = 456L,
                        previewFileName = NOTE_LIBRARY_BACKUP_PREVIEW_FILE_NAME,
                    )
                ),
            ),
            noteEntries = mapOf(
                "77/page_content.bin" to byteArrayOf(1, 2, 3),
                "77/preview.png" to byteArrayOf(4, 5, 6),
            ),
        )

        try {
            targetService.importFrom(ByteArrayInputStream(malformedBackupBytes))
            fail("Expected import to fail for missing folder reference")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("references missing folder 999"))
        }

        val notesAfterFailure = targetDao.getAllNotesSnapshot()
        val foldersAfterFailure = targetDao.getAllFoldersSnapshot()
        assertEquals(1, notesAfterFailure.size)
        assertEquals("Existing Note", notesAfterFailure.single().title)
        assertEquals(1, foldersAfterFailure.size)
        assertEquals("Existing", foldersAfterFailure.single().name)
        assertTrue(targetNotesRoot.listFiles().isNullOrEmpty())
    }

    @Test
    fun backupRoundTripRemapsPinnedWorkspaceTabsAndLastSession() = runBlocking {
        val sourceNoteId = sourceDatabase.noteDao().insertNote(
            NoteEntity(title = "Workspace note", folderId = null, createdAt = 10L)
        )
        val sourceWorkspaceId = WorkspaceId("source-workspace")
        val sourceTabId = TabId("source-tab")
        val viewState = PaneDocumentViewState(
            branchInitialized = true,
            destination = com.lavacrafter.notes.workspace.PaneDestination.MathPage(7L, 8L, null),
            readingViewports = mapOf(
                5L to ReadingPageViewportState(5L, 2.25f, 11.0, 22.0, fitMode = false)
            ),
            canvasViewport = CanvasViewportSnapshot(1.375f, 11.125, 22.875),
        )
        val workspace = WorkspaceState(
            workspaceId = sourceWorkspaceId,
            metadata = WorkspaceMetadata(
                name = "Pinned score",
                isPinned = true,
                createdAtUtcMillis = 1L,
                updatedAtUtcMillis = 2L,
                lastActivatedAtUtcMillis = 3L,
            ),
            tabs = mapOf(sourceTabId to WorkspaceTabState(sourceTabId, sourceNoteId, "Workspace note", viewState)),
            documents = mapOf(sourceNoteId to WorkspaceDocument(sourceNoteId, "Workspace note")),
            panes = mapOf(ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, listOf(sourceTabId), sourceTabId)),
        )
        sourceDatabase.workspaceDao().upsertWorkspace(
            WorkspaceEntity(
                workspaceId = sourceWorkspaceId.value,
                name = "Pinned score",
                isPinned = true,
                createdAtUtcMillis = 1L,
                updatedAtUtcMillis = 2L,
                lastActivatedAtUtcMillis = 3L,
                orderKey = 0L,
                snapshotBlob = WorkspaceSnapshotCodec.encode(workspace),
            )
        )
        sourceDatabase.workspaceDao().upsertNoteLastSession(
            NoteLastSessionEntity(sourceNoteId, 4L, WorkspaceSnapshotCodec.encodeTabViewState(viewState))
        )
        val sourceService = NoteLibraryBackupService(
            context = context,
            database = sourceDatabase,
            fileStore = NoteContentFileStore(context, sourceNotesRoot),
        )
        val bytes = ByteArrayOutputStream().also { sourceService.exportTo(it) }.toByteArray()
        val targetService = NoteLibraryBackupService(
            context = context,
            database = targetDatabase,
            fileStore = NoteContentFileStore(context, targetNotesRoot),
        )

        targetService.importFrom(ByteArrayInputStream(bytes))

        val importedNote = targetDatabase.noteDao().getAllNotesSnapshot().single()
        val importedEntity = targetDatabase.workspaceDao().getWorkspacesSnapshot().single()
        val importedWorkspace = requireNotNull(WorkspaceSnapshotCodec.decode(importedEntity.snapshotBlob))
        val importedTab = importedWorkspace.tabs.values.single()
        val importedSession = requireNotNull(targetDatabase.workspaceDao().getNoteLastSession(importedNote.id))
        assertNotEquals(sourceWorkspaceId.value, importedWorkspace.workspaceId.value)
        assertNotEquals(sourceTabId, importedTab.tabId)
        assertEquals(importedNote.id, importedTab.noteId)
        assertTrue(importedEntity.isPinned)
        assertEquals(viewState.readingViewports, importedTab.persistedViewState.readingViewports)
        assertEquals(viewState.canvasViewport, importedTab.persistedViewState.canvasViewport)
        assertEquals(viewState.destination, importedTab.persistedViewState.destination)
        assertEquals(viewState.activeBranchId, importedTab.persistedViewState.activeBranchId)
        assertEquals(viewState, WorkspaceSnapshotCodec.decodeTabViewState(importedSession.stateBlob))
    }

    private fun writeFile(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        assertTrue(file.exists())
        assertNotNull(file.parentFile)
    }

    private fun createBackupZip(
        manifest: NoteLibraryBackupManifest,
        noteEntries: Map<String, ByteArray>,
    ): ByteArray {
        return ByteArrayOutputStream().use { outputStream ->
            ZipOutputStream(outputStream).use { zipOutputStream ->
                zipOutputStream.putNextEntry(ZipEntry(NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY))
                zipOutputStream.write(
                    ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(), manifest)
                )
                zipOutputStream.closeEntry()

                noteEntries.forEach { (relativePath, bytes) ->
                    zipOutputStream.putNextEntry(
                        ZipEntry("$NOTE_LIBRARY_BACKUP_NOTES_ROOT/$relativePath")
                    )
                    zipOutputStream.write(bytes)
                    zipOutputStream.closeEntry()
                }
            }
            outputStream.toByteArray()
        }
    }
}
