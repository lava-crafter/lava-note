package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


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
