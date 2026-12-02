// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.automation.HistoryEditCostActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Listener shutdown must be safe both before capture and after an explicit stop. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 36)
class HistoryEditCostLifecycleDeviceTest {
    @Test fun closeBeforeCaptureStarts() = exercise(false)

    @Test fun closeAfterRepeatedCaptureStop() = exercise(true)

    private fun exercise(capture: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, HistoryEditCostActivity::class.java)
            .putExtra("count", 1000).putExtra("blocked", false)
        var host: HistoryEditCostActivity? = null
        try {
            ActivityScenario.launch<HistoryEditCostActivity>(intent).use { scenario ->
                scenario.onActivity { host = it }
                if (capture) {
                    var draw: CountDownLatch? = null
                    scenario.onActivity { draw = it.requestDraw(true) }
                    assertTrue("capture traversal missing", checkNotNull(draw).await(10, TimeUnit.SECONDS))
                }
                scenario.onActivity {
                    it.stopFrameCapture()
                    it.stopFrameCapture()
                }
            }
        } finally {
            host?.awaitMetricsClosed()
            instrumentation.runOnMainSync { HistoryEditCostActivity.clearFixtures() }
        }
    }
}
