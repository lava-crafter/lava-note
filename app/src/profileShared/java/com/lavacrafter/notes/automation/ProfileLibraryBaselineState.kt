// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import com.lavacrafter.notes.performance.StartupStateObservation

/** Process-lifetime counters; never cleared when an activity or document closes. */
internal class ProfileLibraryBaselineState : StartupStateObservation.Observer {
    companion object {
        val eventFields = mapOf(
            "session-open" to "sessionOpenEvents", "pdf-lease-acquire" to "pdfLeaseAcquireEvents",
            "canvas-attach" to "canvasAttachEvents", "persistence-job" to "persistenceJobEvents",
            "pdf-import" to "pdfImportEvents", "output-allocation" to "outputAllocationEvents",
            "input" to "inputEvents", "interruption" to "interruptionEvents", "new-intent" to "newIntentEvents",
        )
        const val METHOD = "b1-library-method-v3"
        const val READINESS_TIMEOUT = 10_000_000_000L
        const val SETTLE = 2_000_000_000L
        const val WINDOW = 5_000_000_000L
    }

    private var generation = 0L
    private var activities = 0L
    private val events = eventFields.values.associateWith { 0L }.toMutableMap()
    private val readyParts = mutableSetOf<String>()
    private var loadedSelection: String? = null
    private var selection: String? = null
    private var route = "unknown"
    private var homeReady = false
    private var openTabs = 0
    private var importing = 0
    private var loadedNotesRevision: String? = null
    private var loadedFoldersRevision: String? = null
    private var notesRevision: String? = null
    private var foldersRevision: String? = null
    @Volatile var armed = false
        private set
    @Volatile var onLibraryDraw: (() -> Unit)? = null
    override val observeLibraryFrames get() = armed
    private val redrawTick = androidx.compose.runtime.mutableLongStateOf(0L)
    override val libraryRedrawTick: androidx.compose.runtime.State<Long> get() = redrawTick

    /**
     * Main thread. The readiness wait needs a library draw after the state is final; when the final
     * generations change nothing visible, Compose never re-records the draw on its own (Phase 6 §110).
     */
    fun requestLibraryRedraw() { redrawTick.longValue++ }

    @Synchronized fun claim() {
        check(!armed && activities == 1L) { "B1 requires the first activity of a fresh process" }
        armed = true
    }

    @Synchronized fun activityCreated() { activities++; generation++ }
    @Synchronized override fun routeChanged(value: String) {
        if (route != value) {
            if (route == "home" && value != "home") {
                events["interruptionEvents"] = events.getValue("interruptionEvents") + 1L
            }
            route = value
            generation++
        }
    }

    @Synchronized override fun event(name: String) {
        val field = requireNotNull(eventFields[name]) { "Unknown startup event: $name" }
        events[field] = events.getValue(field) + 1L
        generation++
    }

    @Synchronized override fun ready(part: String) {
        if (readyParts.add(part)) generation++
    }

    @Synchronized override fun foldersLoaded(revision: String) {
        if (loadedFoldersRevision != revision) { loadedFoldersRevision = revision; generation++ }
    }

    @Synchronized override fun notesLoaded(selection: String, revision: String) {
        if (loadedSelection != selection || loadedNotesRevision != revision) {
            loadedSelection = selection; loadedNotesRevision = revision; generation++
        }
    }

    @Synchronized override fun libraryState(selection: String, ready: Boolean, openTabs: Int, importing: Int,
                                           notesRevision: String, foldersRevision: String) {
        if (this.selection != selection || homeReady != ready || this.openTabs != openTabs || this.importing != importing ||
            this.notesRevision != notesRevision || this.foldersRevision != foldersRevision) {
            this.selection = selection
            homeReady = ready
            this.openTabs = openTabs
            this.importing = importing
            this.notesRevision = notesRevision
            this.foldersRevision = foldersRevision
            generation++
        }
    }

    override fun libraryDrawn() { if (armed) onLibraryDraw?.invoke() }

    @Synchronized fun snapshot(): Map<String, Any> = mapOf(
        "generation" to generation, "activityCount" to activities, "route" to route,
        "libraryReady" to (homeReady && loadedFoldersRevision != null && loadedNotesRevision != null &&
            loadedFoldersRevision == foldersRevision && loadedNotesRevision == notesRevision && loadedSelection == selection && selection != null),
        "workspaceReady" to ("workspace-catalog" in readyParts && "workspace-recovery" in readyParts),
        "openTabCount" to openTabs, "importingCount" to importing,
    ) + events

    fun pristine(snapshot: Map<String, Any?>): Boolean =
        snapshot["activityCount"] == 1L && snapshot["route"] == "home" &&
            snapshot["libraryReady"] == true && snapshot["workspaceReady"] == true &&
            snapshot["openTabCount"] == 0 && snapshot["importingCount"] == 0 &&
            eventFields.values.all { snapshot[it] == 0L }
}
