// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.content.Intent
import android.os.SystemClock
import android.os.PowerManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.automation.HistoryEditCostActivity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Minimal diagnostic, deliberately not the phase-2 production acceptance matrix. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 36)
class HistoryEditHardwareCostDeviceTest {
    @Test fun fixedDenseHardwareScenesAndProbeOffControl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(context.filesDir, "test-artifacts/history-edit-hardware.jsonl")
        output.parentFile!!.mkdirs()
        output.writeText("")
        val associationFailures = mutableListOf<String>()
        val power = context.getSystemService(PowerManager::class.java)
        try {
            collectEpisodes(context, output, power, associationFailures)
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { HistoryEditCostActivity.clearFixtures() }
        }
        assertTrue("FrameMetrics missing/conflicting/dropped; all raw episodes retained: $associationFailures",
            associationFailures.isEmpty())
    }

    private fun collectEpisodes(context: android.content.Context, output: File, power: PowerManager,
        associationFailures: MutableList<String>) {
        // Each episode has its own Activity, DrawingData revision and raster cache. Alternate
        // off/on order within pairs; neither mode always inherits the colder process/SDK state.
        for (count in listOf(1000, 5000)) for (blocked in listOf(true, false)) for (pair in 0 until 30) {
            val order = if (pair % 2 == 0) listOf(false, true) else listOf(true, false)
            for (instrumented in order) {
                // Do not turn thermal throttling into a baseline. Setup waits are not part of
                // an edit's completion time. Timeout aborts with retained previous episodes.
                val coolDeadline = SystemClock.uptimeMillis() + 120_000
                while (power.currentThermalStatus > PowerManager.THERMAL_STATUS_LIGHT &&
                    SystemClock.uptimeMillis() < coolDeadline) SystemClock.sleep(1_000)
                assertTrue("device did not cool for the next independent episode",
                    power.currentThermalStatus <= PowerManager.THERMAL_STATUS_LIGHT)
                val intent = Intent(context, HistoryEditCostActivity::class.java)
                    .putExtra("count", count).putExtra("blocked", blocked).putExtra("instrumented", instrumented)
                    .putExtra("episode", pair).putExtra("pair", pair)
                withDrainedActivity(intent) { scenario ->
                    var activity: HistoryEditCostActivity? = null
                    scenario.onActivity { activity = it }
                    val host = checkNotNull(activity)
                    // Wait off UI until the initial raster demand has settled. Polling is setup,
                    // never the edit/repair completion timestamp in the report.
                    val deadline = SystemClock.uptimeMillis() + 15_000
                    var ready = false
                    while (!ready && SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { ready = it.initialRendered && it.history.isLaidOut && !it.renderer.hasPendingPrefetchWork() }
                        if (!ready) SystemClock.sleep(20)
                    }
                    assertTrue("initial raster fixture did not settle", ready)
                    // Raster setup can heat an otherwise cool process. It is outside the edit
                    // episode; wait for a sustained eligible setup state, never retry an edit.
                    val setupCoolDeadline = SystemClock.uptimeMillis() + 120_000
                    var coolSince = SystemClock.uptimeMillis()
                    while (SystemClock.uptimeMillis() - coolSince < 2_000 &&
                        SystemClock.uptimeMillis() < setupCoolDeadline) {
                        if (power.currentThermalStatus > PowerManager.THERMAL_STATUS_LIGHT)
                            coolSince = SystemClock.uptimeMillis()
                        SystemClock.sleep(100)
                    }
                    assertTrue("fixture did not reach sustained eligible thermal state",
                        power.currentThermalStatus <= PowerManager.THERMAL_STATUS_LIGHT &&
                            SystemClock.uptimeMillis() - coolSince >= 2_000)
                    fun draw(erase: Boolean) {
                        var latch: CountDownLatch? = null
                        scenario.onActivity { latch = it.requestDraw(erase) }
                        assertTrue("hardware traversal missing", checkNotNull(latch).await(10, TimeUnit.SECONDS))
                    }
                    try {
                        draw(true) // first effective edit is never hidden behind BASE/HIGH readiness
                        if (blocked) {
                            assertTrue("HIGH gate not reached", host.highBlocked.await(10, TimeUnit.SECONDS))
                            assertTrue("BASE did not finish", host.currentBaseReady.await(10, TimeUnit.SECONDS))
                        }
                        draw(false) // one early repeated repair frame, distinct from first edit
                        if (!blocked) {
                            val supplyDeadline = SystemClock.uptimeMillis() + 15_000
                            var settled = false
                            while (!settled && SystemClock.uptimeMillis() < supplyDeadline) {
                                scenario.onActivity { settled = !it.renderer.hasPendingPrefetchWork() }
                                if (!settled) SystemClock.sleep(20)
                            }
                            assertTrue("normal HIGH supply failed to settle", settled)
                        }
                        draw(false) // settled HIGH or deliberately still blocked; one vsync request
                        // Listener delivery is asynchronous. Retain raw matches; never fabricate
                        // submissions from this wait or associate a nearby-but-different frame.
                        val metricsDeadline = SystemClock.uptimeMillis() + 2_000
                        var matched = false
                        while (!matched && SystemClock.uptimeMillis() < metricsDeadline) {
                            scenario.onActivity { a ->
                                val frames = a.frameRecords()
                                 matched = a.records().all { d -> d.timelineId >= 0 &&
                                    frames.filter { it.actualVsync == d.vsync }
                                         .distinct().size == 1 }
                            }
                            if (!matched) SystemClock.sleep(20)
                        }
                        scenario.onActivity { it.stopFrameCapture() }
                        host.awaitMetricsClosed() // export only after all queued callbacks drain
                        val drainedFrames = host.frameRecords()
                        matched = host.records().all { d ->
                            drainedFrames.filter { it.actualVsync == d.vsync }.distinct().size == 1
                        } && drainedFrames.groupBy { it.vsync to it.timelineId }.values.all { it.distinct().size == 1 }
                        var report = ""
                        scenario.onActivity { report = it.report().toString() }
                        // Persist evidence before assertions so failed groups remain inspectable.
                        output.appendText(report + "\n")
                        scenario.onActivity { a ->
                            assertEquals(3, a.records().size)
                            assertFalse(a.gateTimedOut)
                            assertTrue("thermal state changed during measured episode",
                                power.currentThermalStatus <= PowerManager.THERMAL_STATUS_LIGHT)
                            assertEquals(0, a.probe.overflowCount)
                            assertEquals(0, a.frameOverflow)
                            if (blocked && instrumented) assertTrue("blocked dense repair lost vector work",
                                a.records().all { (it.sample?.drawnStrokeCount ?: 0) >= count + 1 })
                        }
                        if (!matched || host.frameRecords().any { it.dropped != 0 }) {
                            associationFailures += "density=$count blocked=$blocked probe=$instrumented episode=$pair"
                        }
                    } finally {
                        scenario.onActivity { it.releaseGate() }
                    }
                }
            }
        }
    }

    private fun withDrainedActivity(intent: Intent, block: (ActivityScenario<HistoryEditCostActivity>) -> Unit) {
        var host: HistoryEditCostActivity? = null
        try {
            ActivityScenario.launch<HistoryEditCostActivity>(intent).use { scenario ->
                scenario.onActivity { host = it }
                block(scenario)
            }
        } finally {
            // Drain off UI even if thermal/association assertions abort the episode.
            host?.awaitMetricsClosed()
        }
    }
}
