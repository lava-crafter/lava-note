// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.TargetLifecycle

/** Current relation-store adapter. Neither the library nor shared reference contracts depend on TaskEntity. */
class TaskTargetLifecycle(private val database: AppDatabase) : TargetLifecycle {
    /** The tasks do not count as modified: their links are the same, and other devices may still have the target. */
    override suspend fun invalidate(target: ObjectIdentity) = database.taskDao().invalidateTarget(target.kind, target.id)
}
