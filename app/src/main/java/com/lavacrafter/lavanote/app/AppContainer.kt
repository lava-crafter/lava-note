package com.lavacrafter.notes.app

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import kotlinx.coroutines.CancellationException

/** Application-scoped dependencies assembled without a DI framework. */
class AppContainer(context: Context) {
    private val applicationContext = context.applicationContext
    private val noteDao = AppDatabase.getDatabase(applicationContext).noteDao()

    val strokeManager = StrokeManager()
    val noteContentRepository = NoteContentRepository(applicationContext, strokeManager)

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
