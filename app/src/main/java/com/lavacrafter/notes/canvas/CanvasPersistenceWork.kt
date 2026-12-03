// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Launches one persistence operation as a single Job, covering any suspension before a journal Job exists.
 * [observeJob] is a test seam: it sees the Job before it starts; the app passes nothing.
 */
internal fun CoroutineScope.launchCanvasPersistenceWork(
    observeJob: (Job) -> Unit = {},
    block: suspend CoroutineScope.() -> Unit,
): Job {
    // Register before dispatch, even with an immediate/unconfined scope. The observer must
    // neither retain the Job nor change its cancellation/lifetime.
    val job = launch(start = CoroutineStart.LAZY, block = block)
    observeJob(job)
    job.start()
    return job
}
