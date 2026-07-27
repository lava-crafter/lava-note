package com.lavacrafter.notes.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTilePresentationStateTest {
    private val key = HistoryTilePresentationState.Key(
        contentRevision = 4L,
        sceneGeneration = 7L,
        viewportGeneration = 11L,
        scaleBucketBits = 1f.toBits(),
    )

    @Test
    fun partialExactKeepsCompleteCoverageUntilSingleCommit() {
        val state = HistoryTilePresentationState<String, String>()
        val required = linkedSetOf("left", "right")
        val coverage = linkedMapOf("left" to "coverage-left", "right" to "coverage-right")

        val coverageSelection = state.select(key, required, coverage, emptyMap())
        assertEquals(1L, coverageSelection.generation)
        assertEquals(HistoryTilePresentationState.Mode.HoldCoverage, coverageSelection.mode)
        assertTrue(coverageSelection.barrierActive)

        val partialExact = state.select(
            key,
            required,
            coverage,
            mapOf("left" to "exact-left"),
        )
        assertEquals(1L, partialExact.generation)
        assertEquals(coverage, partialExact.snapshotsByTile)
        assertTrue(state.protectedSnapshots().contains("exact-left"))

        val exact = linkedMapOf("left" to "exact-left", "right" to "exact-right")
        val exactSelection = state.select(key, required, coverage, exact)
        assertEquals(2L, exactSelection.generation)
        assertEquals(exact, exactSelection.snapshotsByTile)
        assertFalse(exactSelection.barrierActive)
        assertEquals(HistoryTilePresentationState.Mode.Live, exactSelection.mode)
    }

    @Test
    fun changedGenerationRejectsOldPresentationInsteadOfDisplayingStaleContent() {
        val state = HistoryTilePresentationState<String, String>()
        val required = setOf("tile")
        state.select(key, required, mapOf("tile" to "coverage"), emptyMap())

        val changed = state.select(
            key.copy(contentRevision = key.contentRevision + 1),
            required,
            emptyMap(),
            emptyMap(),
        )

        assertTrue(changed.snapshotsByTile.isEmpty())
        assertEquals(HistoryTilePresentationState.Mode.AwaitExactCommit, changed.mode)
        assertTrue(state.protectedSnapshots().isEmpty())
    }

    @Test
    fun viewportChangeRetainsQualifiedPresentationUntilNewCoverageIsComplete() {
        val state = HistoryTilePresentationState<String, String>()
        val initialCoverage = linkedMapOf("left" to "left", "right" to "right")
        state.select(key, initialCoverage.keys, initialCoverage, initialCoverage)

        val changedViewport = key.copy(
            viewportGeneration = key.viewportGeneration + 1,
            viewportSignature = key.viewportSignature + 1,
        )
        val held = state.select(
            key = changedViewport,
            requiredTiles = setOf("left", "right", "entering"),
            coverageSnapshots = mapOf("left" to "left"),
            exactSnapshots = mapOf("left" to "left"),
            retainCurrentAcrossViewportChange = true,
        )

        assertEquals(initialCoverage, held.snapshotsByTile)
        assertEquals(HistoryTilePresentationState.Mode.HoldCoverage, held.mode)
        assertTrue(held.barrierActive)

        val replacement = linkedMapOf("left" to "new-left", "right" to "new-right", "entering" to "entering")
        val committed = state.select(
            key = changedViewport,
            requiredTiles = replacement.keys,
            coverageSnapshots = replacement,
            exactSnapshots = replacement,
            retainCurrentAcrossViewportChange = true,
        )

        assertEquals(replacement, committed.snapshotsByTile)
        assertEquals(2L, committed.generation)
        assertFalse(committed.barrierActive)
    }

    @Test
    fun expandedRequiredSetHoldsExactSubsetUntilWholeExactSetArrives() {
        val state = HistoryTilePresentationState<String, String>()
        state.select(key, setOf("a"), mapOf("a" to "a"), mapOf("a" to "a"))

        val partial = state.select(
            key = key,
            requiredTiles = setOf("a", "b"),
            coverageSnapshots = mapOf("a" to "a"),
            exactSnapshots = mapOf("a" to "a"),
        )

        assertEquals(1L, partial.generation)
        assertFalse(partial.currentCoverageComplete)
        assertEquals(HistoryTilePresentationState.Mode.HoldCoverage, partial.mode)
        assertTrue(state.protectedSnapshots().contains("a"))

        val complete = state.select(
            key = key,
            requiredTiles = setOf("a", "b"),
            coverageSnapshots = mapOf("a" to "a", "b" to "b"),
            exactSnapshots = mapOf("a" to "a", "b" to "b"),
        )
        assertEquals(2L, complete.generation)
        assertTrue(complete.currentCoverageComplete)
        assertEquals(mapOf("a" to "a", "b" to "b"), complete.snapshotsByTile)
    }

    @Test
    fun partialExactSnapshotsRemainProtectedBeforeCoverageCompletes() {
        val state = HistoryTilePresentationState<String, String>()

        state.select(
            key = key,
            requiredTiles = setOf("a", "b"),
            coverageSnapshots = emptyMap(),
            exactSnapshots = mapOf("a" to "exact-a"),
        )

        assertTrue(state.protectedSnapshots().contains("exact-a"))
    }

    @Test
    fun repeatedCompleteExactRequestDoesNotAdvanceGeneration() {
        val state = HistoryTilePresentationState<String, String>()
        val exact = mapOf("a" to "exact-a", "b" to "exact-b")

        val first = state.select(key, exact.keys, exact, exact)
        val repeated = state.select(key, exact.keys, exact, exact)

        assertEquals(1L, first.generation)
        assertEquals(first.generation, repeated.generation)
    }

    @Test
    fun reducedRequiredSetDoesNotInheritPriorCompleteness() {
        val state = HistoryTilePresentationState<String, String>()
        val initial = mapOf("a" to "exact-a", "b" to "exact-b")
        state.select(key, initial.keys, initial, initial)

        val partial = state.select(
            key = key,
            requiredTiles = setOf("a"),
            coverageSnapshots = emptyMap(),
            exactSnapshots = emptyMap(),
        )
        assertFalse(partial.currentCoverageComplete)
        assertEquals(HistoryTilePresentationState.Mode.HoldCoverage, partial.mode)

        val complete = state.select(
            key = key,
            requiredTiles = setOf("a"),
            coverageSnapshots = mapOf("a" to "exact-a"),
            exactSnapshots = mapOf("a" to "exact-a"),
        )
        assertEquals(2L, complete.generation)
    }
}
