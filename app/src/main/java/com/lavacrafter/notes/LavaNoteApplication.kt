// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.app.Application
import android.content.Context
import com.lavacrafter.notes.canvas.clipboard.ClipboardOriginal
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.workspace.WorkspaceSessionMemoryPressure

class LavaNoteApplication : Application() {
    val appContainer by lazy { com.lavacrafter.notes.app.AppContainer(this).also { it.startTaskShortcuts() } }
    private val retentionStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Runs the destructive Trash sweep once per process, and only for a process the user opened, never for a widget or tile. */
    fun startRetentionCleanupOnce() {
        if (retentionStarted.compareAndSet(false, true)) appContainer.startRetentionCleanup()
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Profile starts numeric observation before ContentProviders or any activity can open notes.
        com.lavacrafter.notes.automation.ProfileBaselineBootstrap.initialize(this)
    }

    override fun onCreate() {
        super.onCreate()
        ClipboardOriginal.deleteOrphansOnApplicationStart(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.lavacrafter.notes.performance.TrimMemoryObservation.observer?.invoke(level)
        com.lavacrafter.notes.performance.StartupStateObservation.observer?.event("interruption")
        RenderMemoryCoordinator.trimMemory(level)
        com.lavacrafter.notes.data.RetainedPageModelPool.dispatchTrimMemory(level)
        WorkspaceSessionMemoryPressure.dispatch(level)
    }
}
