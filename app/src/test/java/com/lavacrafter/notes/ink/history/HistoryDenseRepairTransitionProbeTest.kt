package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.Size
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 8B §15 investigation: why the dense fixture's removal-repair transition is never observed to finish
 * (device windows 2-3, 0/60). Reproduces the dense shape: one page covered by 12 HIGH tiles, a few of them
 * empty, an erase sweep made of several consecutive content revisions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryDenseRepairTransitionProbeTest {
    private var scale = 1f
    private var viewScale = 1f
    private var pageWidth = 1200
    private var pageHeight = 2000
    private var viewport: RectF? = null
    private var viewPx: Size? = null
    private var deviceFixture = false
    @Volatile private var rasterDelayMs = 0L
    private var useAllocator = false
    private var rasterTarget: Float? = null
    private val tileDoc get() = 512f / scale

    private val recorder = com.lavacrafter.notes.performance.CanvasMeasurementRecorder(
        { android.os.SystemClock.elapsedRealtimeNanos() })

    private class Harness(val renderer: BaseHighInkHistoryRenderer, val coordinator: HistoryRenderCoordinator,
                          val data: DrawingData, val background: PageBackgroundRenderer) {
        lateinit var current: InkHistoryRenderState
    }

    private fun stroke(id: Int, bounds: RectF): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        inkStroke = allocate(InkStroke::class.java),
        bounds = bounds,
        points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L), StrokePoint(bounds.right, bounds.bottom, 1f, 8L)),
        pageIndex = 0,
        coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocate(clazz: Class<T>): T {
        val f = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        f.isAccessible = true
        return (f.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private fun emptyAwareRasterizer() = HistoryRasterizer { request, canceled ->
        if (rasterDelayMs > 0) Thread.sleep(if (request.key is HistoryBaseKey) rasterDelayMs * 2 else rasterDelayMs)
        if (canceled()) HistoryRasterResult.StaleOrCanceled else {
            val any = request.page.strokeSequence().any { s ->
                val b = s.documentBounds
                b != null && b.intersects(request.renderDocumentRect)
            }
            val ids = request.page.strokesById.keys
            if (!any) HistoryRasterResult.Success(null, ids) else {
                val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.argb(128, 0, 0, 255))
                HistoryRasterResult.Success(bitmap, ids)
            }
        }
    }

    private fun state(data: DrawingData, background: PageBackgroundRenderer) = InkHistoryRenderState(
        drawingData = data,
        hiddenStrokeIds = emptySet(),
        canvasConfig = CanvasConfig(),
        canvasDimensions = Size(pageWidth, pageHeight),
        pageLayout = null,
        pageGapPx = 0f,
        viewportTransform = viewport?.let { CanvasViewportTransform(viewScale, -it.left * viewScale, -it.top * viewScale) }
            ?: CanvasViewportTransform(scale, 0f, 0f),
        renderScaleBucket = scale,
        historyRenderScaleBucket = scale,
        viewportRect = viewport ?: RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat()),
        viewportInteraction = HistoryViewportInteraction.Settled,
        stableRenderScale = viewScale,
        sceneGeneration = 1L,
        contentRevision = data.contentRevision,
        noteId = 1L,
        activeBranchId = "main",
        pageBackgroundRenderer = background,
        renderPageBackgrounds = false,
        historyCoverageReuseContextSignature = "test",
        rasterTargetScale = rasterTarget,
    )

    private fun eventually(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }

    /** ids 1..N; strokes live in the 4 top-left tiles (0,0)(1,0)(0,1)(1,1); the rest of the 12 tiles are empty. */
    private fun fixture(): List<Stroke> {
        if (deviceFixture) return (0 until 10_000).map { index ->
            // ProfileJointFixtureContent.shortPoints, kind "dense": page 0, 50 columns x 30 rows, 2 points.
            val x = pageWidth * (0.04f + (index % 50) * 0.017f)
            val y = pageHeight * (0.10f + ((index / 50) % 30) * 0.018f)
            stroke(index + 1, RectF(x, y, x + 4.5f, y + 2f))
        }
        val list = mutableListOf<Stroke>()
        var id = 1
        for (ty in 0..1) for (tx in 0..1) for (k in 0 until 6) {
            val l = tx * tileDoc + 20f + k * 30f
            val t = ty * tileDoc + 20f + k * 20f
            list += stroke(id++, RectF(l, t, l + 30f, t + 20f))
        }
        return list
    }

    private fun harness(): Harness {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData().apply { strokes.addAll(fixture()) }
        val allocator = if (useAllocator) com.lavacrafter.notes.ink.RenderMemoryAllocator(capBytes = 134_217_728L) else null
        val renderer = BaseHighInkHistoryRenderer(134_217_728L, 134_217_728L, rasterizer = emptyAwareRasterizer(),
            memoryAllocator = allocator, memoryOwnerId = "history-1", measurementRecorder = { recorder })
        val coordinator = renderer.javaClass.getDeclaredField("coordinator").run {
            isAccessible = true
            get(renderer) as HistoryRenderCoordinator
        }
        return Harness(renderer, coordinator, data, background).also { it.current = state(data, background) }
    }

    private fun Harness.frame() {
        val px = viewPx ?: Size((pageWidth * scale).toInt(), (pageHeight * scale).toInt())
        val bitmap = Bitmap.createBitmap(px.width, px.height, Bitmap.Config.ARGB_8888)
        try { renderer.render(Canvas(bitmap), current) {} } finally { bitmap.recycle() }
    }

    private fun Harness.edit(toRemove: List<Stroke>) {
        data.strokes.removeAll(toRemove.toSet())
        current = current.copy(contentRevision = data.contentRevision, sceneGeneration = current.sceneGeneration + 1,
            historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(toRemove))
        renderer.prepare(current)
    }

    private fun Harness.describe(label: String) {
        val snap = coordinator.snapshot()
        val pres = coordinator.highPresentation()
        fun tile(k: HistoryHighKey): String {
            val snapshot = coordinator.getHigh(k)
            return "c${k.pageIdentity.content.contentRevision}:${k.tileX},${k.tileY}" +
                (if (snapshot == null) "(gone)" else if (snapshot.bitmap == null) "(empty)" else "") +
                (snapshot?.coreDocumentRect?.let { "[${it.left},${it.top},${it.right},${it.bottom}]" } ?: "")
        }
        println("[$label] NOT-DISPLAYED=" + pres.currentKeys.filter { it !in coordinator.displayedHighKeys() }.map(::tile) +
            " FALLBACK=" + pres.fallbackKeys.map(::tile))
        println("[$label] kind=${coordinator.mutationTransitionKind()} fallback=${pres.fallbackKeys.size} " +
            "current=${pres.currentKeys.size} displayed=${coordinator.displayedHighKeys().size} " +
            "committed=${coordinator.committedHighKeys().size} snap=$snap")
    }

    /** Erase sweep: several consecutive revisions, one frame between each, repair raster finishing only afterwards. */
    @Test
    fun sweepWithFramesBetweenEditsThenSettles() {
        val h = harness()
        try {
            h.renderer.prepare(h.current)
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            h.renderer.prepare(h.current)
            h.frame()
            h.describe("opened")
            val targets = h.data.strokes.filter { it.id in 1..6 }
            targets.forEachIndexed { index, s ->
                h.edit(listOf(s))
                h.frame()
                h.describe("edit$index")
            }
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            repeat(5) { i -> h.renderer.prepare(h.current); h.frame(); h.describe("settle$i") }
            assertEquals(HistoryMutationKind.NONE, h.coordinator.mutationTransitionKind())
        } finally { h.renderer.close(); h.background.close() }
    }

    /** Same, but the whole sweep happens without waiting for any raster in between (UI thread runs faster than HIGH). */
    @Test
    fun sweepWithoutWaitingForRaster() {
        val h = harness()
        try {
            h.renderer.prepare(h.current)
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            h.renderer.prepare(h.current)
            h.frame()
            h.describe("opened")
            val targets = h.data.strokes.filter { it.id in 1..6 }
            targets.forEachIndexed { index, s ->
                h.edit(listOf(s))
                h.describe("edit$index")
            }
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            repeat(5) { i -> h.renderer.prepare(h.current); h.frame(); h.describe("settle$i") }
            assertEquals(HistoryMutationKind.NONE, h.coordinator.mutationTransitionKind())
        } finally { h.renderer.close(); h.background.close() }
    }

    /** Device-like geometry: page 595x842 at scale 1.952, so tile edges fall on fractional document units. */
    @Ignore("Phase 8B open defect (investigation 2026-11-07): when a removal leaves the dirty HIGH tile empty at a fractional scale, its fallback sources are never retired; remove @Ignore when fixed")
    @Test
    fun fractionalScaleSweepWithFramesBetweenEdits() {
        scale = 1.952f; viewScale = 1.952f; pageWidth = 595; pageHeight = 842
        sweepWithFramesBetweenEditsThenSettles()
    }

    @Ignore("Phase 8B open defect (investigation 2026-11-07): when a removal leaves the dirty HIGH tile empty at a fractional scale, its fallback sources are never retired; remove @Ignore when fixed")
    @Test
    fun fractionalScaleSweepWithoutWaitingForRaster() {
        scale = 1.952f; viewScale = 1.952f; pageWidth = 595; pageHeight = 842
        sweepWithoutWaitingForRaster()
    }

    private fun deviceConfig() {
        deviceFixture = true
        scale = 1.952f; viewScale = 1.8699524f; pageWidth = 595; pageHeight = 842
        viewport = RectF(-387.0094f, -13.636710f, 982.0094f, 842.0f)
        viewPx = Size(2560, 1600)
    }

    private fun Harness.strokesAtSpots(spots: IntRange, row: Int) = data.strokes.filter { s ->
        val index = s.id - 1
        index / 50 % 30 == row && index % 50 in spots
    }

    /** Dense fixture exactly as generated on device: 10000 short strokes on page 0, a three-spot erase sweep. */
    @Test
    fun deviceLikeDenseSweepTwoEditsWithFramesBetween() {
        deviceConfig()
        val h = harness()
        try {
            h.renderer.prepare(h.current)
            assertEquals(true, eventually(15_000) { !h.renderer.hasPendingPrefetchWork() })
            h.renderer.prepare(h.current)
            h.frame()
            h.describe("opened")
            val victims = h.strokesAtSpots(0..2, 1)
            println("victims=${victims.size}")
            val first = victims.take(victims.size * 2 / 3)
            val second = victims.drop(first.size)
            h.edit(first); repeat(3) { h.frame() }; h.describe("editA")
            h.edit(second); repeat(3) { h.frame() }; h.describe("editB")
            assertEquals(true, eventually(15_000) { !h.renderer.hasPendingPrefetchWork() })
            repeat(5) { i -> h.renderer.prepare(h.current); h.frame(); h.describe("settle$i") }
            assertEquals(HistoryMutationKind.NONE, h.coordinator.mutationTransitionKind())
        } finally { h.renderer.close(); h.background.close() }
    }

    /** UI-thread frame loop: prepare + draw every ~8 ms for [ms] milliseconds, like the device while rasters land. */
    private fun Harness.frames(ms: Long, label: String? = null) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            renderer.prepare(current); frame(); Thread.sleep(8)
        }
        if (label != null) describe(label)
    }

    @Test
    fun deviceLikeDenseSweepWithRasterLatencyAndContinuousFrames() {
        deviceConfig()
        val h = harness()
        try {
            h.renderer.prepare(h.current)
            assertEquals(true, eventually(15_000) { !h.renderer.hasPendingPrefetchWork() })
            h.renderer.prepare(h.current)
            h.frame()
            h.describe("opened")
            rasterDelayMs = 20
            val victims = h.strokesAtSpots(0..2, 1)
            val first = victims.take(victims.size * 2 / 3)
            val second = victims.drop(first.size)
            h.edit(first); h.frames(80, "editA+80ms")
            h.edit(second); h.frames(150, "editB+150ms")
            h.frames(400, "editB+550ms")
            h.frames(800, "editB+1350ms")
            assertEquals(HistoryMutationKind.NONE, h.coordinator.mutationTransitionKind())
        } finally { rasterDelayMs = 0; h.renderer.close(); h.background.close() }
    }

    @Test
    fun deviceLikeWithSharedRasterTargetAndAllocator() {
        deviceConfig(); useAllocator = true; rasterTarget = 1.952f
        deviceLikeDenseSweepWithRasterLatencyAndContinuousFrames()
    }

    private fun pendingRecords() = (recorder.snapshot()["tasks"] as List<*>).filterIsInstance<Map<*, *>>()
        .filter { it["stage"] == "transition-pending" }

    /** The §15 diagnostic must name why a stuck transition is stuck (stuck case = the ignored fractional repro). */
    @Test
    fun transitionPendingDiagnosticDescribesTheStuckFallbackSources() {
        scale = 1.952f; viewScale = 1.952f; pageWidth = 595; pageHeight = 842
        val h = harness()
        try {
            h.renderer.prepare(h.current)
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            h.renderer.prepare(h.current)
            h.frame()
            h.data.strokes.filter { it.id in 1..6 }.forEach { h.edit(listOf(it)) }
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            repeat(3) { h.renderer.prepare(h.current); h.frame() }
            val records = pendingRecords()
            records.forEach { println("PENDING " + it.filterKeys { k -> k !in setOf("layer", "ownerId", "taskId", "bytes", "workClass") }) }
            assertEquals(true, records.isNotEmpty())
            val last = records.last()
            assertEquals("REMOVE", last["mutationKind"])
            assertEquals(true, (last["fallbackHigh"] as Int) >= 1)
            assertEquals(1, last["continuityBase"])
            assertEquals(true, (last["fallbackStates"] as List<*>).isNotEmpty())
        } finally { h.renderer.close(); h.background.close() }
    }

    @Test
    fun finishedTransitionRecordsNoStuckStateAfterFinish() {
        val h = harness()
        try {
            h.renderer.prepare(h.current)
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            h.renderer.prepare(h.current)
            h.frame()
            h.edit(listOf(h.data.strokes.first { it.id == 1 }))
            assertEquals(true, eventually { !h.renderer.hasPendingPrefetchWork() })
            repeat(3) { h.renderer.prepare(h.current); h.frame() }
            assertEquals(HistoryMutationKind.NONE, h.coordinator.mutationTransitionKind())
            val tasks = (recorder.snapshot()["tasks"] as List<*>).filterIsInstance<Map<*, *>>()
            val finishedAt = tasks.last { it["stage"] == "transition-finished" }["timestampNanos"] as Long
            assertEquals(true, tasks.none { it["stage"] == "transition-pending" && (it["timestampNanos"] as Long) > finishedAt })
        } finally { h.renderer.close(); h.background.close() }
    }
}
