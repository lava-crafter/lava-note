// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.tasks

import androidx.room.withTransaction
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetLifecycle
import java.time.Clock

/** Current relation-store adapter. Neither the library nor shared reference contracts depend on TaskEntity. */
class TaskTargetLifecycle(private val database: AppDatabase, private val clock: Clock = Clock.systemUTC()) : TargetLifecycle {
    override suspend fun invalidate(target: ObjectIdentity) = database.withTransaction {
        database.taskDao().touchReferencingTasks(ObjectKinds.TASK, target.kind, target.id, clock.millis())
        database.taskDao().invalidateTarget(target.kind, target.id)
    }
}
