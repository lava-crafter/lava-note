package com.lavacrafter.notes.ink.history

import android.content.Intent
import android.os.SystemClock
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
        for (count in listOf(1000, 5000)) for (blocked in listOf(true, false)) {
            for (instrumented in listOf(false, true)) {
                val intent = Intent(context, HistoryEditCostActivity::class.java)
                    .putExtra("count", count).putExtra("blocked", blocked).putExtra("instrumented", instrumented)
                ActivityScenario.launch<HistoryEditCostActivity>(intent).use { scenario ->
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
                        repeat(30) { draw(false) } // one invalidation per actual vsync, no UI loop
                        // Listener delivery is asynchronous. Retain raw matches; never fabricate
                        // submissions from this wait or associate a nearby-but-different frame.
                        val metricsDeadline = SystemClock.uptimeMillis() + 2_000
                        var matched = false
                        while (!matched && SystemClock.uptimeMillis() < metricsDeadline) {
                            scenario.onActivity { a ->
                                val frames = a.frameRecords()
                                matched = a.records().all { d -> d.timelineId >= 0 &&
                                    frames.filter { it.vsync == d.vsync && it.timelineId == d.timelineId }
                                        .distinct().size == 1 }
                            }
                            if (!matched) SystemClock.sleep(20)
                        }
                        var report = ""
                        scenario.onActivity { report = it.report().toString() }
                        // Persist evidence before assertions so failed groups remain inspectable.
                        output.appendText(report + "\n")
                        scenario.onActivity { a ->
                            assertEquals(31, a.records().size)
                            assertFalse(a.gateTimedOut)
                            assertEquals(0, a.probe.overflowCount)
                            assertEquals(0, a.frameOverflow)
                            if (blocked && instrumented) assertTrue("blocked dense repair lost vector work",
                                a.records().all { (it.sample?.drawnStrokeCount ?: 0) >= count + 1 })
                        }
                        assertTrue("FrameMetrics could not be uniquely associated; report is diagnostic only", matched)
                    } finally {
                        scenario.onActivity { it.releaseGate() }
                    }
                }
            }
        }
    }
}
