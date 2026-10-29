package com.lavacrafter.notes.app

import android.util.Log
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.editor.TaskDraftStore
import com.lavacrafter.notes.tasks.editor.TaskEditorViewModel
import kotlinx.coroutines.CancellationException

/** Trash items and task drafts older than this are deleted permanently; it is intentionally not configurable. */
const val TRASH_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000

/** One sweep of the fixed retention policy; a failing step is logged and never blocks the others. */
class RetentionCleanup(
    private val library: LibraryRepository,
    private val tasks: TaskRepository,
    private val drafts: TaskDraftStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val liveDraftSessions: () -> Set<String> = TaskEditorViewModel.Companion::liveSessionIds,
) {
    suspend fun run() {
        val cutoff = now() - TRASH_RETENTION_MILLIS
        step("note and folder Trash") { library.purgeExpiredTrash(cutoff) }
        step("task Trash") { tasks.purgeTrashedBefore(cutoff) }
        step("task drafts") { drafts.purgeOlderThan(cutoff, liveDraftSessions) }
    }

    private suspend fun step(name: String, block: suspend () -> Int) {
        try {
            val removed = block()
            if (removed > 0) Log.i("LavaNote", "Retention cleanup removed $removed expired $name item(s)")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e("LavaNote", "Retention cleanup failed for $name", failure)
        }
    }
}
