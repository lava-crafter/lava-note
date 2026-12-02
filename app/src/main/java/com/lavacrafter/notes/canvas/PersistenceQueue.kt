// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class PersistenceQueue(
    private val scope: CoroutineScope,
) {
    private val lock = Any()
    private var tail: Job = Job().apply { complete() }

    fun enqueue(block: suspend () -> Unit): Job {
        synchronized(lock) {
            val previous = tail
            val job = scope.launch {
                previous.join()
                block()
            }
            tail = job
            return job
        }
    }

    fun flush(): Job {
        return enqueue { }
    }

    fun isIdle(): Boolean = synchronized(lock) { tail.isCompleted }
}
