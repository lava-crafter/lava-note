package com.lavacrafter.notes.ink.pdf

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class PdfSimpleCoordinatorDeviceIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var source: File

    @Before
    fun setUp() {
        PdfRendererModeSelector.setDebugMode(PdfRendererMode.SIMPLE)
        source = File(context.cacheDir, "pdf-simple-coordinator.pdf")
        createFixture(source)
    }

    @After
    fun tearDown() {
        PdfRendererModeSelector.setDebugMode(PdfRendererMode.SIMPLE)
        source.delete()
    }

    @Test
    fun realBitmapRendersCachesEvictsAndRecyclesSafely() {
        val revision = PdfSourceRevision.from(source)
        val identity = PdfPageIdentity(33L, source.absolutePath, 0)
        val baseRequest = PdfSimpleRasterRequest.base(
            key = PdfBaseKey(identity, revision),
            sourceFile = source,
            pageWidthPoints = 612f,
            pageHeightPoints = 792f,
        )
        val pageRect = PdfPageTileRect(0f, 0f, 612f, 792f)
        val firstHigh = PdfSimpleRasterRequest.highTile(
            key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0),
            sourceFile = source,
            pageRect = pageRect,
        )
        val secondHigh = PdfSimpleRasterRequest.highTile(
            key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 1, 0),
            sourceFile = source,
            pageRect = pageRect,
        )
        val rasterizer = PdfSimplePdfiumRasterizer(context)
        val coordinator = PdfSimpleTileCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 2L * 1024L * 1024L,
            highCacheBytes = 1_100_000L,
        )
        var coordinatorClosed = false
        try {
            coordinator.publishDemand(
                PdfSimpleTileDemand(1L, visibleBase = listOf(baseRequest), visibleHigh = listOf(firstHigh)),
            )
            assertTrue(eventually {
                coordinator.state(baseRequest.key) == PdfRasterState.CACHED &&
                    coordinator.state(firstHigh.key) == PdfRasterState.CACHED
            })
            val base = requireNotNull(coordinator.getBase(baseRequest.key as PdfBaseKey))
            val first = requireNotNull(coordinator.getHigh(firstHigh.key as PdfHighTileKey))
            assertFalse(base.bitmap.isRecycled)
            assertFalse(first.bitmap.isRecycled)
            assertTrue(Color.alpha(base.bitmap.getPixel(90, 90)) > 0)
            assertEquals(Color.BLUE, first.bitmap.getPixel(120, 120))

            val drawPass = coordinator.acquireDrawPass()
            coordinator.publishDemand(PdfSimpleTileDemand(2L, visibleHigh = listOf(secondHigh)))
            assertTrue(eventually { coordinator.state(secondHigh.key) == PdfRasterState.CACHED })
            assertNull(coordinator.getHigh(firstHigh.key))
            assertFalse("Evicted bitmap recycled during active draw", first.bitmap.isRecycled)
            drawPass.close()
            assertTrue(first.bitmap.isRecycled)

            val second = requireNotNull(coordinator.getHigh(secondHigh.key as PdfHighTileKey))
            coordinator.close()
            coordinatorClosed = true
            assertTrue(base.bitmap.isRecycled)
            assertTrue(second.bitmap.isRecycled)

            // Closing the source handle must allow a clean reopen and another native raster.
            val reopenRasterizer = PdfSimplePdfiumRasterizer(context)
            try {
                val opened = reopenRasterizer.rasterize(baseRequest) { false }
                assertTrue(opened is PdfBackendRenderResult.Success)
                (opened as PdfBackendRenderResult.Success).bitmap.recycle()
                reopenRasterizer.closeSource(revision)
                val reopened = reopenRasterizer.rasterize(baseRequest) { false }
                assertTrue(reopened is PdfBackendRenderResult.Success)
                (reopened as PdfBackendRenderResult.Success).bitmap.recycle()
            } finally {
                reopenRasterizer.close()
            }
        } finally {
            if (!coordinatorClosed) coordinator.close()
        }
    }

    private fun createFixture(destination: File) {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
            page.canvas.drawColor(Color.WHITE)
            page.canvas.drawRect(100f, 100f, 140f, 140f, Paint().apply { color = Color.BLUE })
            page.canvas.drawRect(550f, 100f, 590f, 140f, Paint().apply { color = Color.RED })
            document.finishPage(page)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private fun eventually(timeoutMs: Long = 10_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(20L)
        }
        return condition()
    }
}
