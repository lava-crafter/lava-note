// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.app.Application
import com.lavacrafter.notes.canvas.clipboard.ClipboardOriginal
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.workspace.WorkspaceSessionMemoryPressure

class LavaNoteApplication : Application() {
    val appContainer by lazy { com.lavacrafter.notes.app.AppContainer(this).also { it.startTaskShortcuts(); it.startTaskReminders() } }
    private val retentionStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val syncStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val retiredLegacyCleanupStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Deletes the legacy files older versions retired, once per process, for a process the user opened. */
    fun startRetiredLegacyCleanupOnce() {
        if (retiredLegacyCleanupStarted.compareAndSet(false, true)) appContainer.startRetiredLegacyCleanup()
    }

    /** Runs the destructive Trash sweep once per process, and only for a process the user opened, never for a widget or tile. */
    fun startRetentionCleanupOnce() {
        if (retentionStarted.compareAndSet(false, true)) appContainer.startRetentionCleanup()
    }

    /**
     * Lets the app open sync sessions while it is on screen, from the first time the user opens it.
     * A widget, tile or reminder does not start this; a stream from another device is served anyway.
     */
    fun startSyncOnce() {
        val coordinator = appContainer.syncCoordinator
        if (!coordinator.isEnabled || !syncStarted.compareAndSet(false, true)) return
        registerActivityLifecycleCallbacks(com.lavacrafter.notes.connect.AppVisibility(coordinator::setVisible))
    }

    override fun onCreate() {
        super.onCreate()
        ClipboardOriginal.deleteOrphansOnApplicationStart(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        RenderMemoryCoordinator.trimMemory(level)
        com.lavacrafter.notes.data.RetainedPageModelPool.dispatchTrimMemory(level)
        WorkspaceSessionMemoryPressure.dispatch(level)
        com.lavacrafter.notes.library.ui.NotePreviewCache.trimMemory(level)
        com.lavacrafter.notes.canvas.ui.PageThumbnailCache.shared.trimMemory(level)
    }
}
