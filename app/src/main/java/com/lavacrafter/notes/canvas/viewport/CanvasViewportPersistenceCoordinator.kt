// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Coalesces settled viewport events without participating in high-frequency input updates. */
internal class CanvasViewportPersistenceCoordinator(
    private val scope: CoroutineScope,
    private val currentViewport: () -> CanvasViewportSnapshot?,
    private val persist: suspend (CanvasViewportSnapshot) -> Unit,
    private val idleDebounceMs: Long = 400L,
    private val isEnabled: () -> Boolean = { true },
) {
    private val persistMutex = Mutex()
    private var pendingJob: Job? = null
    private var lastPersisted: CanvasViewportSnapshot? = null

    fun onInteractionStarted() {
        pendingJob?.cancel()
        pendingJob = null
    }

    fun onSettled() {
        val snapshot = currentViewport() ?: return
        pendingJob?.cancel()
        pendingJob = scope.launch {
            delay(idleDebounceMs)
            persistIfChanged(snapshot)
        }
    }

    suspend fun flush() {
        pendingJob?.cancelAndJoin()
        pendingJob = null
        currentViewport()?.let { snapshot -> persistIfChanged(snapshot) }
    }

    private suspend fun persistIfChanged(snapshot: CanvasViewportSnapshot) {
        if (!isEnabled()) return
        persistMutex.withLock {
            if (!isEnabled()) return
            if (snapshot == lastPersisted) return
            persist(snapshot)
            lastPersisted = snapshot
        }
    }
}
