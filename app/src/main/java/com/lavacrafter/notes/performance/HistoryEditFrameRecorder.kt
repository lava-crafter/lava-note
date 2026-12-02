// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

/** Opt-in Profile evidence. Draw time is CPU recording, not GPU time or presentation. */
internal class HistoryEditFrameRecorder(private val capacity: Int = 4096) {
    init { require(capacity in 1..8192) }

    data class Draw(val noteId: Long, val branchId: String?, val revision: Long,
        val frameToken: Long?, val callbackFrameTimeNanos: Long, val preferredTimelineId: Long,
        val startedNanos: Long, val endedNanos: Long, val prepareNanos: Long,
        val renderNanos: Long, val hardware: Boolean, val targetStrokeId: Int?, val targetPresent: Boolean?,
        val fullCaptureCount: Long = 0, val deltaCaptureCount: Long = 0, val hiddenStrokeIdCount: Int = 0)

    data class Edit(val noteId: Long, val branchId: String?, val beforeRevision: Long,
        val afterRevision: Long, val startedNanos: Long, val endedNanos: Long,
        val targetRemoved: Boolean, val targetStrokeId: Int?)

    private val draws = ArrayList<Draw>()
    private val edits = ArrayList<Edit>()
    var overflowCount = 0; private set
    // Supplied only by the Profile activity's public Choreographer callback, on UI.
    // These can be resynced after a missed deadline, unlike native intended-vsync identity.
    var callbackFrameTimeNanos = -1L
    var preferredTimelineId = -1L
    var targetNoteId: Long? = null
    var targetStrokeId: Int? = null

    @Synchronized fun draw(draw: Draw) {
        if (draws.size >= capacity) overflowCount++ else draws += draw
    }

    @Synchronized fun edit(edit: Edit) {
        if (edits.size >= capacity) overflowCount++ else edits += edit
    }

    @Synchronized fun snapshot(): Pair<List<Draw>, List<Edit>> = draws.toList() to edits.toList()
}
