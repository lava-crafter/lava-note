// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.NotePdfPagePainter
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #141 PR8 (8g): previews are drawn without the note lock, so two previews of the same note can
 * draw at once. Rendered concurrently, every preview must be byte-identical to one rendered alone.
 * The page is a dense grid with ink, so the paper paint is restyled many times per render.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class NotePreviewConcurrentRenderDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The production generator: a painter of its own per render. Must match every time. */
    @Test
    fun concurrentRendersMatchARenderAlone() = runBlocking {
        val mismatches = concurrentMismatches(shared = null)
        assertEquals("renders that differ from the one drawn alone", 0, mismatches)
    }

    /**
     * One painter shared by all renders, as before 8g. Reported, not asserted: a race need not
     * show up in any given run. A non-zero count shows why 8g was needed.
     */
    @Test
    fun sharedPainterMismatchesAreReported() = runBlocking {
        val mismatches = concurrentMismatches(shared = NotePdfPagePainter(context, retainInkCacheBetweenPages = false))
        Log.i(TAG, "PREVIEW_CONCURRENCY sharedPainterMismatches=$mismatches of ${WORKERS * ROUNDS}")
        Unit
    }

    private suspend fun concurrentMismatches(shared: NotePdfPagePainter?): Int {
        val root = File(context.cacheDir, "preview-concurrent-device-test").apply { deleteRecursively(); mkdirs() }
        try {
            val generator = NotePreviewGenerator(context, NoteContentFileStore(context, root), pagePainter = shared)
            val content = content()
            val alone = (generator.render(NOTE_ID, content) as NotePreviewRender.Pixels).png
            assertTrue(alone.isNotEmpty())
            val renders = kotlinx.coroutines.coroutineScope {
                (1..WORKERS).map {
                    async(Dispatchers.Default) {
                        (1..ROUNDS).map { (generator.render(NOTE_ID, content) as NotePreviewRender.Pixels).png }
                    }
                }.awaitAll().flatten()
            }
            val mismatches = renders.count { !it.contentEquals(alone) }
            Log.i(TAG, "PREVIEW_CONCURRENCY painter=${if (shared == null) "per-render" else "shared"} " +
                "renders=${renders.size} mismatches=$mismatches")
            return mismatches
        } finally {
            root.deleteRecursively()
        }
    }

    private fun content(): NotePreviewContent {
        val manager = StrokeManager()
        val strokes: List<Stroke> = (1..12).map { index ->
            requireNotNull(
                manager.buildStrokeFromPoints(
                    strokeId = index,
                    brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 6f),
                    points = (0..20).map { step ->
                        StrokePoint(40f + step * 25f, 60f + index * 60f + (step % 3) * 8f, 1f, step * 16L)
                    },
                    pageIndex = 0,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                ),
            ).copy(pageId = 1L)
        }
        val grid = PageBackgroundData(kind = PageBackgroundKind.GRID, params = mapOf("spacingPx" to "8"))
        return NotePreviewContent(strokes, listOf(PageContentData(pageId = 1L, pageIndex = 0, background = grid)))
    }

    private companion object {
        const val TAG = "PreviewConcurrency"
        const val NOTE_ID = 905L
        const val WORKERS = 6
        const val ROUNDS = 5
    }
}
