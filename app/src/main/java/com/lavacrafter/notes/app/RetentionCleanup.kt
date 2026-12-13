// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.util.Log
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.editor.TaskDraftStore
import com.lavacrafter.notes.tasks.editor.TaskEditorViewModel
import kotlinx.coroutines.CancellationException

/** Trash items and task drafts older than this are deleted permanently; it is intentionally not configurable. */
const val TRASH_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000

/**
 * The most the sweep's clock may move past the previous sweep. A wall clock that jumped forward (bad sync, manual change)
 * would otherwise expire everything at once; with this bound it can only expire what was already about to expire.
 * A longer absence is simply caught up over the next launches.
 */
const val MAX_CLOCK_ADVANCE_MILLIS = 24L * 60 * 60 * 1000

/**
 * One sweep of the fixed retention policy; a failing step is logged and never blocks the others.
 * [lastSweepAt] and [saveSweepAt] persist the wall clock seen by the previous sweep so a clock jump cannot be mistaken for age.
 */
class RetentionCleanup(
    private val library: LibraryRepository,
    private val tasks: TaskRepository,
    private val drafts: TaskDraftStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val lastSweepAt: () -> Long? = { null },
    private val saveSweepAt: (Long) -> Unit = {},
    private val liveDraftSessions: () -> Set<String> = TaskEditorViewModel.Companion::liveSessionIds,
) {
    suspend fun run() {
        // Not about age, so not held back by the clock check below.
        step("unfinished note copy") { library.removeUnfinishedNoteDirs() }
        val wall = now()
        val last = lastSweepAt()
        if (last != null && wall < last) {
            // The clock went backwards, so ages cannot be trusted; start over from the new reading and sweep next time.
            Log.w("LavaNote", "Retention cleanup skipped: clock moved back from $last to $wall")
            saveSweepAt(wall)
            return
        }
        val cutoff = (if (last == null) wall else minOf(wall, last + MAX_CLOCK_ADVANCE_MILLIS)) - TRASH_RETENTION_MILLIS
        step("note and folder Trash") { library.purgeExpiredTrash(cutoff) }
        step("task Trash") { tasks.purgeTrashedBefore(cutoff) }
        step("task drafts") { drafts.purgeOlderThan(cutoff, liveDraftSessions) }
        saveSweepAt(wall)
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
