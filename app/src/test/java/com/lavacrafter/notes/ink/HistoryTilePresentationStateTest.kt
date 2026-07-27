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
}
