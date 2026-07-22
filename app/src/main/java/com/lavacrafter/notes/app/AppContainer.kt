package com.lavacrafter.notes.app

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.ink.pdf.PdfOverviewDiskCache
import com.lavacrafter.notes.workspace.WorkspaceRepository
import kotlinx.coroutines.CancellationException

/** Application-scoped dependencies assembled without a DI framework. */
class AppContainer(context: Context) {
    private val applicationContext = context.applicationContext
    private val database = AppDatabase.getDatabase(applicationContext)
    val noteDao = database.noteDao()
    private val workspaceRepository = WorkspaceRepository(database.workspaceDao())
    private val contentFileStore = NoteContentFileStore(applicationContext)
    val appPreferences = AppPreferences(applicationContext)
    private val backupService = NoteLibraryBackupService(
        context = applicationContext,
        database = database,
        fileStore = contentFileStore,
    )
    private val libraryRepository = LibraryRepository(
        noteDao = noteDao,
        contentFileStore = contentFileStore,
        appPreferences = appPreferences,
        clearPdfOverviewCache = PdfOverviewDiskCache.shared(applicationContext)::clearNote,
    )

    val strokeManager = StrokeManager()
    val noteContentRepository = NoteContentRepository(applicationContext, strokeManager)
    val viewModelFactory = AppViewModelFactory(
        libraryRepository = libraryRepository,
        noteDao = noteDao,
        appPreferences = appPreferences,
        backupService = backupService,
        workspaceRepository = workspaceRepository,
    )

    suspend fun updatePreviewPath(noteId: Long, previewPath: String?) {
        try {
            val note = noteDao.getNoteById(noteId)
            if (note != null && note.previewPath != previewPath) {
                noteDao.updateNote(note.copy(previewPath = previewPath))
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            Log.e("LavaNote", "Failed to update preview path for noteId=$noteId", error)
        }
    }
}
