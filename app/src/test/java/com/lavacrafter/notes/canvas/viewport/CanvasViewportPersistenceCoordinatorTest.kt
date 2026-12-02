// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import com.lavacrafter.notes.workspace.CanvasViewportSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasViewportPersistenceCoordinatorTest {
    @Test
    fun frameUpdatesAloneDoNotPersist() = runBlocking {
        var current = snapshot(1.0, 2.0)
        val persisted = mutableListOf<CanvasViewportSnapshot>()
        val coordinator = coordinator(current = { current }, persisted = persisted)

        repeat(1_000) { index ->
            current = snapshot(index.toDouble(), (index + 1).toDouble())
        }
        delay(10L)

        assertEquals(emptyList<CanvasViewportSnapshot>(), persisted)
    }

    @Test
    fun settledEventsDebounceAndPersistOnlyTheLatestViewport() = runBlocking {
        var current = snapshot(10.125, 20.875)
        val persisted = mutableListOf<CanvasViewportSnapshot>()
        val coordinator = coordinator(current = { current }, persisted = persisted)

        coordinator.onSettled()
        current = snapshot(11.125, 21.875)
        coordinator.onSettled()
        delay(20L)

        assertEquals(listOf(current), persisted)
    }

    @Test
    fun duplicateViewportAndFlushDoNotWriteTwice() = runBlocking {
        val current = snapshot(123.125, 456.875)
        val persisted = mutableListOf<CanvasViewportSnapshot>()
        val coordinator = coordinator(current = { current }, persisted = persisted)

        coordinator.flush()
        coordinator.onSettled()
        delay(20L)
        coordinator.flush()

        assertEquals(listOf(current), persisted)
    }

    @Test
    fun startingANewInteractionCancelsPendingSettledWrite() = runBlocking {
        var current = snapshot(1.0, 2.0)
        val persisted = mutableListOf<CanvasViewportSnapshot>()
        val coordinator = coordinator(current = { current }, persisted = persisted, debounceMs = 100L)

        coordinator.onSettled()
        coordinator.onInteractionStarted()
        current = snapshot(3.0, 4.0)
        coordinator.flush()

        assertEquals(listOf(current), persisted)
    }

    @Test
    fun disabledCoordinatorDoesNotPersistReadingViewport() = runBlocking {
        var enabled = false
        val persisted = mutableListOf<CanvasViewportSnapshot>()
        val coordinator = CanvasViewportPersistenceCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            currentViewport = { snapshot(7.0, 8.0) },
            persist = { persisted += it },
            idleDebounceMs = 1L,
            isEnabled = { enabled },
        )

        coordinator.onSettled()
        delay(20L)
        coordinator.flush()

        assertEquals(emptyList<CanvasViewportSnapshot>(), persisted)
    }

    private fun coordinator(
        current: () -> CanvasViewportSnapshot,
        persisted: MutableList<CanvasViewportSnapshot>,
        debounceMs: Long = 1L,
    ) = CanvasViewportPersistenceCoordinator(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        currentViewport = current,
        persist = { persisted += it },
        idleDebounceMs = debounceMs,
    )

    private fun snapshot(originX: Double, originY: Double) =
        CanvasViewportSnapshot(scale = 1.25f, originX = originX, originY = originY)
}
