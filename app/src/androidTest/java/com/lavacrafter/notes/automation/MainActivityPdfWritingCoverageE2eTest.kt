// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfImportService
import com.lavacrafter.notes.data.importBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Writing starts as soon as a PDF note opens. Writing plans no new visible HIGH, so if the
 * first PDF tiles were not ready the page could stay paper-coloured until pen-up, so visible tiles
 * nothing covers are still rastered while writing. On the test device the tiles were ready before the first screenshot
 * with and without that, even with a dense page, so this test does not reproduce the problem; it stays as regression cover. PDF pixels (coloured; the ink is black) are counted
 * mid-stroke and after the view settles.
 */
@LargeTest
@OptIn(ExperimentalSerializationApi::class)
class MainActivityPdfWritingCoverageE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    private var originalStylusOnly: Boolean? = null

    @After
    fun restoreStylusOnlyPreference() {
        originalStylusOnly?.let { original -> runBlocking { AppPreferences(composeRule.activity).setStylusOnly(original) } }
    }

    @Test
    fun pdfContentAppearsWhileWritingRightAfterOpening() {
        val fixture = DeviceTestFixture()
        val testId = "P10-W3-PDF-WRITE-ON-OPEN"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        originalStylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF writing coverage")
        val source = File(fixture.context.cacheDir, "generated-pdf-writing-coverage.pdf")
        generatePdf(source)
        val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
        val pageStore = com.lavacrafter.notes.data.TestPageList(fixture.fileStore)
        requireNotNull(
            PdfImportService(
                context = fixture.context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageStore = com.lavacrafter.notes.data.BranchPageStore(fixture.fileStore, com.lavacrafter.notes.manager.StrokeManager(), ProtoBuf),
                readPageList = { _, _ -> null },
            ).importBlocking(
                noteId = noteId, branchId = DEFAULT_NOTE_BRANCH_ID, sourceUri = Uri.fromFile(source), insertAtPageIndex = 0,
            )
        )
        val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "p10-w3")
            .apply { mkdirs() }

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty()
        }
        // No settle: the pen goes down as soon as the canvas exists.
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot
        val origin = IntArray(2).also { composeRule.activity.window.decorView.getLocationOnScreen(it) }
        val center = Offset(origin[0] + surface.center.x, origin[1] + surface.center.y)
        val region = android.graphics.Rect(
            (origin[0] + surface.left).toInt() + 20, (origin[1] + surface.top).toInt() + 200,
            (origin[0] + surface.right).toInt() - 300, (origin[1] + surface.bottom).toInt() - 40,
        )

        val stylus = Stylus()
        val start = center - Offset(200f, 0f)
        stylus.send(MotionEvent.ACTION_DOWN, start)
        val began = SystemClock.uptimeMillis()
        val midCounts = mutableListOf<Int>()
        var step = 0
        // Hold the pen for two seconds, moving slowly, with screenshots at ~0.6, 1.2 and 1.8 s.
        val marks = mutableListOf(600L, 1_200L, 1_800L)
        while (SystemClock.uptimeMillis() - began < 2_000L) {
            step++
            stylus.send(MotionEvent.ACTION_MOVE, start + Offset((step % 50) * 8f, (step / 50) * 12f))
            if (marks.isNotEmpty() && SystemClock.uptimeMillis() - began >= marks.first()) {
                val shot = screenshot()
                midCounts += coloured(shot, region)
                save(shot, File(outDir, "mid-${marks.first()}.png"))
                marks.removeAt(0)
            }
        }
        stylus.send(MotionEvent.ACTION_UP, start + Offset((step % 50) * 8f, (step / 50) * 12f))
        SystemClock.sleep(2_500L)
        composeRule.waitForIdle()
        val settled = screenshot()
        val settledCount = coloured(settled, region)
        save(settled, File(outDir, "settled.png"))
        val summary = "mid=$midCounts settled=$settledCount region=$region"
        Log.i(TAG, summary)
        assertTrue("PDF content visible once settled: $summary", settledCount > 2_000)
        assertTrue("PDF content shown while writing: $summary", midCounts.last() * 10 >= settledCount * 8)
    }

    /** PDF pixels: saturated colour. Ink is black and paper is white or grey. */
    private fun coloured(bitmap: Bitmap, rect: android.graphics.Rect): Int {
        var n = 0
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                val c = bitmap.getPixel(x, y)
                val max = maxOf(Color.red(c), Color.green(c), Color.blue(c))
                val min = minOf(Color.red(c), Color.green(c), Color.blue(c))
                if (max - min > 60) n++
                x += 3
            }
            y += 3
        }
        return n
    }

    private fun generatePdf(destination: File) {
        val document = PdfDocument()
        try {
            repeat(2) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                // A dense grid of small coloured cells over the whole page: any area shows PDF content, and the page is
                // slow enough to raster that writing can start before its first tiles are ready.
                for (row in 0 until 190) for (col in 0 until 145) {
                    paint.color = if ((row + col) % 2 == 0) Color.rgb(200, 60, 60) else Color.rgb(50, 130, 210)
                    page.canvas.drawRect(16f + col * 4f, 16f + row * 4f, 16f + col * 4f + 3f, 16f + row * 4f + 3f, paint)
                }
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private fun screenshot(): Bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    private fun save(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private class Stylus {
        private val downTime = SystemClock.uptimeMillis()

        fun send(action: Int, point: Offset) {
            SystemClock.sleep(16L)
            val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = point.x; y = point.y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f; size = 0.1f
            })
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_STYLUS, 0)
            try {
                assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private companion object {
        const val TAG = "P10PdfWritingE2E"
    }
}
