// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CanvasFastScrollDebugDiagnosticsTest {
    @After fun clear() = CanvasFastScrollDebugDiagnostics.clear()

    @Test fun geometryDoesNotFabricateDownAdmission() {
        CanvasFastScrollDebugDiagnostics.clear()
        CanvasFastScrollDebugDiagnostics.publish(CanvasFastScrollDebugSnapshot(1, 0f, 100f, 40f, 20f, 10f, 1L))
        assertFalse(CanvasFastScrollDebugDiagnostics.latestForNote(1)!!.interactive)
        assertNull(CanvasFastScrollDebugDiagnostics.latestDownForNote(1))
    }

    @Test fun latestActualDownPreservesHiddenThumbHitAndOwnerUntilExplicitClear() {
        CanvasFastScrollDebugDiagnostics.clear()
        val rejected = CanvasFastScrollDownDebugSnapshot(1, 40f, 20f, true, false, false, false, false, "Ink", 2L)
        CanvasFastScrollDebugDiagnostics.publishDown(rejected)
        CanvasFastScrollDebugDiagnostics.publish(CanvasFastScrollDebugSnapshot(1, 0f, 100f, 40f, 20f, 10f, 3L, true, true))
        assertEquals(rejected, CanvasFastScrollDebugDiagnostics.latestDownForNote(1))
        assertNull(CanvasFastScrollDebugDiagnostics.latestDownForNote(2))
        val accepted = rejected.copy(interactive = true, owner = "FastScroll", observedUptimeMs = 4L)
        CanvasFastScrollDebugDiagnostics.publishDown(accepted)
        assertEquals(accepted, CanvasFastScrollDebugDiagnostics.latestDownForNote(1))
        CanvasFastScrollDebugDiagnostics.clear()
        assertNull(CanvasFastScrollDebugDiagnostics.latestForNote(1))
        assertNull(CanvasFastScrollDebugDiagnostics.latestDownForNote(1))
    }
}
