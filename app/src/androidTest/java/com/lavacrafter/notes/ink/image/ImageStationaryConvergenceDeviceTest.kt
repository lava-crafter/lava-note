// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.ImageObjectRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

@LargeTest
@RunWith(AndroidJUnit4::class)
class ImageStationaryConvergenceDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun naturalFlingAndPinchConvergeWithoutFurtherInput() {
        val fixture = DeviceTestFixture()
        val testId = "IMAGE-STATIONARY-CONVERGENCE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Image stationary convergence", 8)
        fixture.seedCheckerboardImages(noteId, (0 until 8).toList())

        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]
        surface.assertIsDisplayed()
        awaitComplete(noteId)

        val beforeFling = requireNotNull(DebugTestDiagnostics.latestImageRenderSnapshot(noteId))
        surface.performTouchInput {
            down(center.copy(y = center.y + 300f))
            moveBy(Offset(0f, -300f), delayMillis = 40L)
        }
        // Palm-safe navigation needs sustained MOVE evidence. The first intent
        // sample is held, the next establishes a fresh baseline (no replay),
        // and only a subsequent MOVE applies a viewport delta. One 140 ms MOVE
        // followed by UP did neither that nor the <=120 ms completed-flick path.
        surface.performTouchInput { moveBy(Offset(0f, -300f), delayMillis = 40L) }
        surface.performTouchInput { moveBy(Offset(0f, -200f), delayMillis = 40L) }
        // Let Android's actual Choreographer draw while the pointer is held.
        val heldDrag = try { awaitMotion(noteId, beforeFling.observedUptimeMs) }
            finally { surface.performTouchInput { up() } }
        val afterFling = awaitComplete(noteId, demandAfter = beforeFling.demandRevision)
        val flingMotion = DebugTestDiagnostics.imageRenderSnapshots(noteId)
            .filter { it.observedUptimeMs >= beforeFling.observedUptimeMs && it.motionState != "Settled" && it.visibleImageCount > 0 }
        assertEquals("Settled", afterFling.motionState)

        val beforePinch = afterFling
        surface.performTouchInput {
            val anchor = center
            down(0, anchor + Offset(-80f, 0f))
            down(1, anchor + Offset(80f, 0f))
            advanceEventTime(80L)
            moveTo(0, anchor + Offset(-140f, 0f))
            advanceEventTime(80L)
            moveTo(1, anchor + Offset(140f, 0f))
        }
        // Activation establishes a new span; this next pair changes the real zoom.
        surface.performTouchInput {
            val anchor = center
            moveTo(0, anchor + Offset(-220f, 0f), delayMillis = 40L)
            moveTo(1, anchor + Offset(220f, 0f), delayMillis = 40L)
        }
        val heldPinch = try { awaitMotion(noteId, beforePinch.observedUptimeMs) }
            finally { surface.performTouchInput { up(1); up(0) } }
        val afterPinch = awaitComplete(noteId, demandAfter = beforePinch.demandRevision)
        assertTrue((afterPinch.maximumTargetDimensionPx ?: 0) > (beforePinch.maximumTargetDimensionPx ?: 0))

        val observedMotion = (listOf(heldDrag, heldPinch) + flingMotion + DebugTestDiagnostics.imageRenderSnapshots(noteId))
            .filter { it.observedUptimeMs >= beforeFling.observedUptimeMs }
            .filter { it.motionState != "Settled" && it.visibleImageCount > 0 }
            .distinct()
        assertTrue("Expected image frames during navigation", observedMotion.isNotEmpty())
        assertTrue(
            "Visible image disappeared while entering the viewport: $observedMotion",
            observedMotion.all { it.missingVisibleImageCount == 0 },
        )
        assertTrue(
            "Presented image fell below the 0.85 quality floor: $observedMotion",
            observedMotion.all { it.belowQualityFloorVisibleCount == 0 },
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "image-stationary-convergence")
    }

    @Test
    fun fourPixelCheckerboardIsVisibleInDeviceScreenshotWithoutPatternLoss() {
        lateinit var checkerView: CheckerboardView
        composeRule.runOnUiThread {
            checkerView = CheckerboardView(composeRule.activity)
            val content = composeRule.activity.findViewById<ViewGroup>(android.R.id.content)
            content.addView(
                checkerView,
                FrameLayout.LayoutParams(64, 64).apply {
                    leftMargin = 40
                    topMargin = 100
                },
            )
        }
        try {
            composeRule.waitUntil(5_000L) { checkerView.wasDrawn.get() }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val location = IntArray(2)
            composeRule.runOnUiThread { checkerView.getLocationOnScreen(location) }
            val screenshot = requireNotNull(
                InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot(),
            )

            assertEquals(Color.BLACK, screenshot.getPixel(location[0] + 2, location[1] + 2))
            assertEquals(Color.WHITE, screenshot.getPixel(location[0] + 6, location[1] + 2))
            assertEquals(Color.WHITE, screenshot.getPixel(location[0] + 2, location[1] + 6))
            assertEquals(Color.BLACK, screenshot.getPixel(location[0] + 6, location[1] + 6))
            screenshot.recycle()
        } finally {
            composeRule.runOnUiThread {
                (checkerView.parent as? ViewGroup)?.removeView(checkerView)
                checkerView.recycle()
            }
        }
    }

    private class CheckerboardView(context: Context) : View(context) {
        private val size = 64
        private val source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until size) for (x in 0 until size) {
                setPixel(x, y, if (((x / 4) + (y / 4)) % 2 == 0) Color.BLACK else Color.WHITE)
            }
        }
        private val snapshot = ImageBitmapSnapshot(
            ImageRasterKey(ImageSourceKey.of(7L, "images/checker.png"), ImageRasterBucket(size)),
            source,
            size,
            size,
            isFullSource = true,
        )
        private val renderer = ImageObjectRenderer(Long.MAX_VALUE) { _, _ ->
            ImageBitmapLease.unmanaged(snapshot)
        }
        private val image = ImageObjectData(
            1L,
            0,
            sourcePath = "images/checker.png",
            xOnPage = 0f,
            yOnPage = 0f,
            width = size.toFloat(),
            height = size.toFloat(),
        )
        val wasDrawn = AtomicBoolean(false)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            renderer.renderImage(canvas, image, noteId = 7L, pageTopPx = 0f, scale = 1f)
            wasDrawn.set(true)
        }

        fun recycle() {
            if (!source.isRecycled) source.recycle()
        }
    }

    private fun awaitComplete(noteId: Long, demandAfter: Long = Long.MIN_VALUE): ImageRenderDebugSnapshot {
        var result: ImageRenderDebugSnapshot? = null
        composeRule.waitUntil(15_000L) {
            result = DebugTestDiagnostics.latestImageRenderSnapshot(noteId)?.takeIf {
                it.motionState == "Settled" &&
                    it.demandRevision > demandAfter &&
                    it.visibleImageCount > 0 &&
                    it.missingVisibleImageCount == 0 &&
                    it.belowQualityFloorVisibleCount == 0 &&
                    it.queuedCount == 0 &&
                    !it.renderingKeyPresent
            }
            result != null
        }
        return requireNotNull(result)
    }

    private fun awaitMotion(noteId: Long, observedAfter: Long): ImageRenderDebugSnapshot {
        var moving: ImageRenderDebugSnapshot? = null
        try {
            composeRule.waitUntil(5_000L) {
                moving = DebugTestDiagnostics.latestImageRenderSnapshot(noteId)?.takeIf {
                    it.observedUptimeMs > observedAfter && it.motionState != "Settled" && it.visibleImageCount > 0
                }
                moving != null
            }
        } finally {
            if (moving == null) InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("stream", "IMAGE_MOVING_FRAME_MISSING snapshots=${DebugTestDiagnostics.imageRenderSnapshots(noteId).takeLast(5)}\n")
            })
        }
        return requireNotNull(moving)
    }
}
