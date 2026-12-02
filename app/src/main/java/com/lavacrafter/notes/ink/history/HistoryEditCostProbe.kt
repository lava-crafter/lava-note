// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

/** Explicitly injected diagnostics only. No clocks, retained samples or callbacks when absent. */
internal class HistoryEditCostProbe(private val capacity: Int = 256) {
    init { require(capacity in 1..4096) }

    data class Sample(
        val token: Long,
        val contentRevision: Long,
        val presentationGeneration: Long,
        val hardware: Boolean,
        val prepareNanos: Long,
        val renderNanos: Long,
        val vectorNanos: Long,
        val sampledSdkNanos: Long,
        val sdkTimedStrokeCount: Int,
        val confirmationNanos: Long,
        val diagnosticsNanos: Long,
        val candidateCount: Int,
        val drawnStrokeCount: Int,
        val confirmationCandidateCount: Int,
        val matrixBuildCount: Int,
        val dirtyRegionCount: Int,
        val remainingRepairArea: Double,
        val planRebuildCount: Int,
        val candidatePlanNanos: Long,
        val clipNanos: Long,
        val matrixNanos: Long,
        val sampledIterationNanos: Long,
        val sampledCandidateCount: Int,
        val sdkFailedStrokeCount: Int,
        val prepareCallCount: Int,
        val prepareFirstSequence: Long,
        val prepareLastSequence: Long,
        val prepareFirstRevision: Long,
        val prepareLastRevision: Long,
        val prepareRevisionChangeCount: Int,
        val confirmationPlanDrawMissCount: Int = 0,
    )

    private val samples = ArrayList<Sample>(capacity)
    var overflowCount = 0; private set
    private var sequence = 0L
    private var started = 0L
    private var revision = 0L
    private var generation = 0L
    private var hardware = false
    private var pendingPrepareNanos = 0L
    private var prepareNanos = 0L
    var vectorNanos = 0L
    var sampledSdkNanos = 0L
    var sdkTimedStrokeCount = 0
    var confirmationNanos = 0L
    var diagnosticsNanos = 0L
    var candidateCount = 0
    var drawnStrokeCount = 0
    var confirmationCandidateCount = 0
    var matrixBuildCount = 0
    var dirtyRegionCount = 0
    var remainingRepairArea = 0.0
    var planRebuildCount = 0
    var candidatePlanNanos = 0L
    private var pendingCandidatePlanNanos = 0L
    var clipNanos = 0L
    var matrixNanos = 0L
    var sampledIterationNanos = 0L
    var sampledCandidateCount = 0
    var sdkFailedStrokeCount = 0
    /** Confirmation plans rebuilt while drawing instead of during prepare (PR-8B review R2). */
    var confirmationPlanDrawMissCount = 0
    private var pendingPrepareCallCount = 0
    private var prepareCallCount = 0
    private var prepareSequence = 0L
    private var pendingPrepareFirstSequence = 0L
    private var pendingPrepareFirstRevision = -1L
    private var pendingPrepareLastRevision = -1L
    private var pendingPrepareRevisionChangeCount = 0
    private var prepareFirstSequence = 0L
    private var prepareLastSequence = 0L
    private var prepareFirstRevision = -1L
    private var prepareLastRevision = -1L
    private var prepareRevisionChangeCount = 0
    val sampleOffset: Int get() = (sequence % 64).toInt()

    fun prepared(nanos: Long, contentRevision: Long) {
        val sequence = ++prepareSequence
        if (pendingPrepareCallCount == 0) {
            pendingPrepareFirstSequence = sequence
            pendingPrepareFirstRevision = contentRevision
        } else if (pendingPrepareLastRevision != contentRevision) pendingPrepareRevisionChangeCount++
        pendingPrepareLastRevision = contentRevision
        pendingPrepareNanos += nanos
        pendingPrepareCallCount++
    }
    fun planned(nanos: Long) { pendingCandidatePlanNanos += nanos }

    fun begin(contentRevision: Long, presentationGeneration: Long, isHardware: Boolean) {
        started = System.nanoTime()
        revision = contentRevision; generation = presentationGeneration; hardware = isHardware
        prepareNanos = pendingPrepareNanos; pendingPrepareNanos = 0
        prepareCallCount = pendingPrepareCallCount; pendingPrepareCallCount = 0
        prepareFirstSequence = if (prepareCallCount > 0) pendingPrepareFirstSequence else 0
        prepareLastSequence = if (prepareCallCount > 0) prepareSequence else 0
        prepareFirstRevision = if (prepareCallCount > 0) pendingPrepareFirstRevision else -1
        prepareLastRevision = if (prepareCallCount > 0) pendingPrepareLastRevision else -1
        prepareRevisionChangeCount = pendingPrepareRevisionChangeCount
        pendingPrepareRevisionChangeCount = 0
        candidatePlanNanos = pendingCandidatePlanNanos; pendingCandidatePlanNanos = 0
        clipNanos = 0; matrixNanos = 0
        vectorNanos = 0; sampledSdkNanos = 0; sdkTimedStrokeCount = 0
        sampledIterationNanos = 0; sampledCandidateCount = 0; sdkFailedStrokeCount = 0
        confirmationNanos = 0; diagnosticsNanos = 0
        candidateCount = 0; drawnStrokeCount = 0; confirmationCandidateCount = 0
        matrixBuildCount = 0; dirtyRegionCount = 0; remainingRepairArea = 0.0
        planRebuildCount = 0
        confirmationPlanDrawMissCount = 0
    }

    fun end() {
        val elapsed = System.nanoTime() - started
        val token = ++sequence
        if (samples.size == capacity) { overflowCount++; return }
        samples += Sample(token, revision, generation, hardware, prepareNanos, elapsed,
            vectorNanos, sampledSdkNanos, sdkTimedStrokeCount, confirmationNanos, diagnosticsNanos,
            candidateCount, drawnStrokeCount, confirmationCandidateCount, matrixBuildCount,
            dirtyRegionCount, remainingRepairArea, planRebuildCount, candidatePlanNanos, clipNanos, matrixNanos,
            sampledIterationNanos, sampledCandidateCount, sdkFailedStrokeCount, prepareCallCount,
            prepareFirstSequence, prepareLastSequence, prepareFirstRevision, prepareLastRevision, prepareRevisionChangeCount,
            confirmationPlanDrawMissCount)
    }

    fun snapshot(): List<Sample> = samples.toList()
    fun latest(): Sample? = samples.lastOrNull()
    fun clear() {
        samples.clear(); overflowCount = 0; pendingPrepareNanos = 0; pendingCandidatePlanNanos = 0
        pendingPrepareCallCount = 0
        pendingPrepareRevisionChangeCount = 0
    }
}
