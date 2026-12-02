// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.automation.ProfileCanvasAutomationBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Observe the entire production operation, including suspension before a journal Job exists. */
internal fun CoroutineScope.launchCanvasPersistenceWork(
    observeJob: (Job) -> Unit = { job ->
        if (ProfileCanvasAutomationBridge.enabled) {
            ProfileCanvasAutomationBridge.observePersistenceJob(job)
        }
    },
    block: suspend CoroutineScope.() -> Unit,
): Job {
    // Register before dispatch, even with an immediate/unconfined scope. The observer only
    // counts actual Jobs; it neither retains them nor changes their cancellation/lifetime.
    val job = launch(start = CoroutineStart.LAZY, block = block)
    observeJob(job)
    job.start()
    return job
}
