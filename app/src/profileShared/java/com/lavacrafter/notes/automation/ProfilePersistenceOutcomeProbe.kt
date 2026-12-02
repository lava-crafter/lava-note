// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong

/** Process-cumulative failure events, not a count of unique Jobs or proof of disk durability.
 * No Jobs, errors, business objects or stack strings are retained. Never reset at close.
 */
internal class ProfilePersistenceOutcomeProbe {
    private val failures = AtomicLong()
    private val cancellations = AtomicLong()
    fun failed() { failures.incrementAndGet() }
    fun completed(cause: Throwable?) {
        if (cause is CancellationException) cancellations.incrementAndGet()
        else if (cause != null) failed()
    }
    fun observe(job: kotlinx.coroutines.Job, onCompletion: () -> Unit) {
        job.invokeOnCompletion { cause ->
            completed(cause)
            onCompletion()
        }
    }
    fun snapshot(): Map<String, Long> = mapOf(
        "persistenceFailureEvents" to failures.get(),
        "persistenceCancellationEvents" to cancellations.get())
}
