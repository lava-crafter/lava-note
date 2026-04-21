package com.lavacrafter.notes

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.VersionEntity
import kotlinx.coroutines.flow.Flow

class VersionHistoryViewModel(application: Application) : AndroidViewModel(application) {
    private val versionDao = AppDatabase.getDatabase(application).versionDao()

    fun versions(noteId: Long): Flow<List<VersionEntity>> {
        return versionDao.observeVersionsForNote(noteId)
    }
}