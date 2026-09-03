package com.lavacrafter.notes.ink.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.ImageObjectRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
            moveBy(Offset(0f, -800f), delayMillis = 140L)
            up()
        }
        val afterFling = awaitComplete(noteId, demandAfter = beforeFling.demandRevision)
        assertEquals("Settled", afterFling.motionState)

        val beforePinch = afterFling
        surface.performTouchInput {
            val anchor = center
            down(0, anchor + Offset(-80f, 0f))
            down(1, anchor + Offset(80f, 0f))
            advanceEventTime(80L)
            moveTo(0, anchor + Offset(-220f, 0f))
            advanceEventTime(80L)
            moveTo(1, anchor + Offset(220f, 0f))
            advanceEventTime(120L)
            up(1)
            up(0)
        }
        val afterPinch = awaitComplete(noteId, demandAfter = beforePinch.demandRevision)
        assertTrue((afterPinch.maximumTargetDimensionPx ?: 0) >= (beforePinch.maximumTargetDimensionPx ?: 0))

        val observedMotion = DebugTestDiagnostics.imageRenderSnapshots(noteId)
            .filter { it.observedUptimeMs >= beforeFling.observedUptimeMs }
            .filter { it.motionState != "Settled" && it.visibleImageCount > 0 }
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
    fun fourPixelCheckerboardIsDrawnWithoutPatternLoss() {
        val size = 64
        val source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (y in 0 until size) for (x in 0 until size) {
            source.setPixel(x, y, if (((x / 4) + (y / 4)) % 2 == 0) Color.BLACK else Color.WHITE)
        }
        val key = ImageRasterKey(ImageSourceKey.of(7L, "images/checker.png"), ImageRasterBucket(size))
        val snapshot = ImageBitmapSnapshot(key, source, size, size, isFullSource = true)
        val target = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val observation = ImageObjectRenderer(Long.MAX_VALUE) { _, _ -> snapshot }.renderImage(
            Canvas(target),
            ImageObjectData(1L, 0, sourcePath = "images/checker.png", xOnPage = 0f, yOnPage = 0f, width = size.toFloat(), height = size.toFloat()),
            noteId = 7L,
            pageTopPx = 0f,
            scale = 1f,
        )

        assertNotNull(observation)
        assertEquals(Color.BLACK, target.getPixel(2, 2))
        assertEquals(Color.WHITE, target.getPixel(6, 2))
        assertEquals(Color.WHITE, target.getPixel(2, 6))
        assertEquals(Color.BLACK, target.getPixel(6, 6))
        source.recycle()
        target.recycle()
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
}
