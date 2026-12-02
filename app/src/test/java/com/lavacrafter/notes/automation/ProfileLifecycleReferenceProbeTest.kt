// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.lang.ref.WeakReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileLifecycleReferenceProbeTest {
    @Test(expected = IllegalArgumentException::class)
    fun unknownKindCannotCreateUnboundedCounterLabels() {
        ProfileLifecycleReferenceProbe().track("unknown", Any())
    }

    @Test fun boundsSamplesAndReportsWindowAndCounters() {
        val probe = ProfileLifecycleReferenceProbe(capacity = 2)
        val retained = listOf(Any(), Any(), Any())
        probe.setWindow(3, "attached")
        probe.track("canvas-view", retained[0])
        probe.track("canvas-session", retained[1])
        probe.setWindow(4, "detached")
        probe.track("canvas-view", retained[2])

        val snapshot = probe.snapshot()
        assertEquals(mapOf("cycle" to 4L, "stage" to "detached"), snapshot["currentWindow"])
        assertEquals(3L, snapshot["totalObserved"])
        assertEquals(1L, snapshot["evictedCount"])
        assertEquals(2, snapshot["capacity"])
        val kinds = snapshot["byKind"] as Map<*, *>
        val view = kinds["canvas-view"] as Map<*, *>
        assertEquals(2L, view["observedCount"])
        assertEquals(1, view["sampledLiveCount"])
        assertEquals(0, view["sampledDeadCount"])
        assertEquals(4L, view["oldestLiveCycle"])
        assertEquals(1L, (kinds["canvas-session"] as Map<*, *>)["observedCount"])
        assertFalse(snapshot.values.any { it is WeakReference<*> })
    }

    @Test fun snapshotDoesNotExposeTrackedValueAndWeakSampleCanBecomeDead() {
        val references = mutableListOf<WeakReference<Any>>()
        val probe = ProfileLifecycleReferenceProbe(makeWeak = { value ->
            WeakReference(value).also(references::add)
        })
        val value = Any()
        probe.track("ink-stroke", value)
        val snapshot = probe.snapshot()
        assertNotSame(value, snapshot)
        references.single().clear()
        val kind = ((probe.snapshot()["byKind"] as Map<*, *>)["ink-stroke"] as Map<*, *>)
        assertEquals(0, kind["sampledLiveCount"])
        assertEquals(1, kind["sampledDeadCount"])
        assertNull(kind["oldestLiveCycle"])
        assertTrue(snapshot["currentWindow"] is Map<*, *>)
    }

    @Test fun repeatedViewUpdatesDoNotConsumeReferenceCapacity() {
        val probe = ProfileLifecycleReferenceProbe(capacity = 2)
        val view = Any()
        probe.setWindow(2, "open")
        repeat(100) { probe.track("canvas-view", view) }
        probe.setWindow(2, "restored")
        probe.track("canvas-view", view)
        val snapshot = probe.snapshot()
        assertEquals(1L, snapshot["totalObserved"])
        assertEquals(0L, snapshot["evictedCount"])
        val kind = (snapshot["byKind"] as Map<*, *>)["canvas-view"] as Map<*, *>
        assertEquals(1, kind["sampledLiveCount"])
        assertEquals(2L, kind["oldestLiveCycle"])
    }
}
