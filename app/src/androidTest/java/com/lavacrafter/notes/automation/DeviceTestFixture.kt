package com.lavacrafter.notes.automation

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageMetadataStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Deterministic data and artifact API available only to instrumented debug tests. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class DeviceTestFixture(
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext,
) {
    val database: AppDatabase = AppDatabase.getDatabase(context)
    val fileStore = NoteContentFileStore(context)

    fun reset(runId: String, testId: String) = runBlocking {
        database.noteDao().getAllNotesSnapshot().forEach { fileStore.deleteNoteFiles(it.id) }
        database.clearAllTables()
        DebugTestDiagnostics.reset(context)
        DebugTestDiagnostics.record(context, runId, testId, "fixture", "reset")
    }

    fun seedNote(
        runId: String,
        testId: String,
        title: String,
        folderId: Long? = null,
        deletedAt: Long? = null,
    ): Long = runBlocking {
        val noteId = database.noteDao().insertNote(
            NoteEntity(
                title = title,
                folderId = folderId,
                createdAt = 1_700_000_000_000L,
                deletedAt = deletedAt,
            )
        )
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
        DebugTestDiagnostics.record(
            context,
            runId,
            testId,
            "fixture",
            "note-seeded",
            mapOf("noteId" to noteId, "title" to title, "folderId" to folderId),
        )
        noteId
    }

    fun seedFolderChain(runId: String, testId: String, depth: Int): List<Long> = runBlocking {
        require(depth >= 0)
        val ids = ArrayList<Long>(depth)
        var parentId: Long? = null
        repeat(depth) { index ->
            parentId = database.noteDao().insertFolder(
                FolderEntity(name = "Folder ${index + 1}", parentId = parentId)
            )
            ids += requireNotNull(parentId)
        }
        DebugTestDiagnostics.record(
            context,
            runId,
            testId,
            "fixture",
            "folder-chain-seeded",
            mapOf("depth" to depth, "leafFolderId" to ids.lastOrNull()),
        )
        ids
    }

    fun writeStateSnapshot(runId: String, testId: String, name: String): File = runBlocking {
        val notes = database.noteDao().getAllNotesSnapshot()
        val folders = database.noteDao().getAllFoldersSnapshot()
        val payload = JSONObject()
            .put("runId", runId)
            .put("testId", testId)
            .put("name", name)
            .put("notes", JSONArray(notes.map { note ->
                JSONObject()
                    .put("id", note.id)
                    .put("title", note.title)
                    .put("folderId", note.folderId)
                    .put("deletedAt", note.deletedAt)
            }))
            .put("folders", JSONArray(folders.map { folder ->
                JSONObject()
                    .put("id", folder.id)
                    .put("name", folder.name)
                    .put("parentId", folder.parentId)
            }))
        val directory = File(context.filesDir, "test-artifacts/state").apply { mkdirs() }
        File(directory, "$name.json").apply { writeText(payload.toString(2)) }
    }
}
