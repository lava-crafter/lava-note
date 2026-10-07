package com.lavacrafter.notes.tasks.domain

/** Atomic boundary; implementations must roll back both data and ordering on any exception. */
interface TaskStore {
    suspend fun snapshot(): TaskSnapshot
    suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T
}
