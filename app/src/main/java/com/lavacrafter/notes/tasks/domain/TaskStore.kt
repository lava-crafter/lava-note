// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

/** Atomic boundary; implementations must roll back both data and ordering on any exception. */
interface TaskStore {
    suspend fun snapshot(): TaskSnapshot
    fun observe(): kotlinx.coroutines.flow.Flow<TaskSnapshot> = kotlinx.coroutines.flow.flow { emit(snapshot()) }
    suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T
}
