// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Size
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
import androidx.ink.strokes.Stroke as InkStroke
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Random

/**
 * Phase 10 W1 (record §4.5, §4.11): seeded random zoom / pan / write sequences against the real
 * renderer. Invariant: once a stroke has been shown, every later frame that has it on screen
 * draws it, including frames rendered while the pen writes (deferCacheMisses). A stroke's first
 * frames are exempt: until history confirms it, the in-progress ink layer keeps showing it.
 *
 * As in the app, a stroke reaches history at pen-up; frames drawn while the pen is down before
 * that ("penDown") are realtime frames over unchanged content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RealtimeInkHistoryVisibilityFuzzTest {
    /** W1: frames drawn while writing and settled frames never lose a stroke already shown. */
    @Test
    fun everyOnScreenStrokeStaysVisibleAcrossRandomZoomPanAndWriting() {
        val failures = (1L..40L).mapNotNull { seed -> runSeed(seed, steps = 60, checkMotionFrames = false) }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * W1b (record §4.9): the first frame after a viewport jump that follows an unsettled burst can
     * lose a recent stroke. Present on 1c0b7c6e as well; not part of the W1 fix. The jump is drawn
     * as Settled with no raster ready, which the app does not do, so the harness may overstate it.
     */
    @Test
    fun motionFramesAfterAnUnsettledBurstKeepShownStrokes() {
        val failures = listOf(10L, 22L, 40L).mapNotNull { seed -> runSeed(seed, steps = 60, checkMotionFrames = true) }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * W1 (record §4.11), fails on the renderer before 17b86bb7: after a zoom-out the finer tile from before it stays
     * a fallback of the append transition. When the pen goes down, the current coarser tile also becomes a fallback,
     * and the older finer tile claimed its area first. The current tile still drew the rest of the viewport, so its
     * whole core was cut out of the append tail: strokes written after the old tile vanished inside it.
     */
    @Test
    fun aStrokeUnderAnOlderFinerTileStaysVisibleWhenThePenGoesDown() {
        // 1.0x tile (0,0) covers document x < 512; after the pan the viewport is x 150..577, so the 0.75x tile
        // also draws x >= 512. The stroke at x 250 lies in both.
        val failure = runScript(listOf("zoom:0.75", "frame", "writeAt:250,90", "settle", "pan:150,0", "settle", "penDown"))
        assertTrue(failure.orEmpty(), failure == null)
    }

    /**
     * W1 follow-up (record §4.11, T1): the finer tile from before a zoom-out is replaced once newer tiles at the
     * target scale cover it, so the append transition ends when the view settles. Before T1 it stayed a fallback and
     * every later stroke stayed in the append tail.
     */
    @Test
    fun theAppendTransitionEndsAfterAZoomOutOnceTheViewSettles() {
        val variants = listOf(
            listOf("zoom:0.75", "frame", "writeAt:250,90", "settle", "expectTransitionEnded"),
            listOf("zoom:0.75", "frame", "writeAt:250,90", "settle", "pan:150,0", "settle", "penDown", "writeRealtime", "settle",
                "expectTransitionEnded"),
        )
        val failures = variants.mapNotNull { script -> runScript(script)?.let { "$script -> $it" } }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * PR #162 review: W1 draws newer content first in removal transitions too, and T1 relaxed the replacement scale only
     * for append. An erase right after a zoom-out must still end its transition once the view settles.
     */
    @Test
    fun aRemovalTransitionEndsAfterAZoomOutOnceTheViewSettles() {
        val variants = listOf(
            listOf("zoom:0.75", "frame", "eraseAt:230,100", "settle", "expectTransitionEnded"),
            listOf("zoom:0.75", "frame", "eraseAt:230,100", "frame", "eraseAt:330,140", "settle", "expectTransitionEnded"),
            listOf("zoom:0.75", "frame", "writeAt:250,90", "frame", "eraseAt:230,100", "settle", "expectTransitionEnded"),
        )
        val failures = variants.mapNotNull { script -> runScript(script)?.let { "$script -> $it" } }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Seed 3, reduced: zoom out, write A, settle, one frame, write B while the pen is down. */
    @Test
    fun strokeWrittenAfterZoomOutStaysVisibleWhileTheNextStrokeIsWritten() {
        val failure = runScript(listOf("zoom:0.75", "frame", "writeRealtime", "settle", "frame", "writeRealtime"))
        assertTrue(failure.orEmpty(), failure == null)
    }

    /** Seed 40 under load (record §4.10): strokes not yet in any tile, then a pan, then the next stroke. */
    @Test
    fun strokesNotYetRasteredSurviveAPanAndTheNextStroke() {
        val variants = listOf(
            listOf("block", "writeRealtime", "writeRealtime", "frame", "pan:75,0", "frame", "writeRealtime"),
            listOf("block", "writeRealtime", "writeRealtime", "pan:75,0", "writeRealtime"),
            listOf("block", "write", "frame", "pan:0,60", "frame", "writeRealtime"),
        )
        val failures = variants.mapNotNull { script -> runScript(script)?.let { "$script -> $it" } }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * #164: lasso-selecting strokes and starting to move them hides them from history
     * (`hiddenStrokeIds`). The rest of the page was already on screen in HIGH tiles and must stay
     * there on the very next frame, while rasters are still busy; the hidden strokes must not be
     * drawn from those older tiles.
     */
    @Test
    fun startingToMoveALassoSelectionKeepsTheRestOfThePageHigh() {
        val variants = listOf(
            listOf("block", "hideAt:230,100", "expectNoDrop"),
            listOf("zoom:2", "settle", "block", "hideAt:130,60", "expectNoDrop"),
        )
        val failures = variants.mapNotNull { script -> runScript(script)?.let { "$script -> $it" } }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** #164, pen-up: the moved strokes are committed and shown again in the same step. */
    @Test
    fun committingALassoMoveKeepsTheRestOfThePageHigh() {
        val failure = runScript(listOf("hideAt:230,100", "settle", "block", "moveHidden:0,60", "expectNoDrop"))
        assertTrue(failure.orEmpty(), failure == null)
    }

    /**
     * #164: a hidden-set change is a bounded repair like an erase, so it must end once the view settles, and
     * strokes moved away must not stay visible at their old place from older tiles (the frame check covers
     * this through `gone`). The second script commits while the hide transition is still open.
     */
    @Test
    fun aLassoMoveTransitionEndsAndLeavesNothingAtTheOldPlace() {
        val variants = listOf(
            listOf("hideAt:230,100", "settle", "expectTransitionEnded"),
            listOf("block", "hideAt:230,100", "moveHidden:0,60", "frame", "unblock", "settle", "expectTransitionEnded"),
            listOf("hideAt:230,100", "settle", "block", "moveHidden:0,60", "frame", "unblock", "settle", "expectTransitionEnded"),
        )
        val failures = variants.mapNotNull { script -> runScript(script)?.let { "$script -> $it" } }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun controlNoZoomAndZoomInKeepTheEarlierStroke() {
        val noZoom = runScript(listOf("frame", "writeRealtime", "settle", "frame", "writeRealtime"))
        val zoomIn = runScript(listOf("zoom:1.25", "frame", "writeRealtime", "settle", "frame", "writeRealtime"))
        assertTrue("noZoom=$noZoom\nzoomIn=$zoomIn", noZoom == null && zoomIn == null)
    }

    /** Returns a failure description, or null when the invariant held for every frame. */
    private fun runSeed(seed: Long, steps: Int, checkMotionFrames: Boolean): String? =
        run(seed, steps, null, checkMotionFrames).also {
            // Native bitmap memory is freed only when the Java objects are collected; forty seeds in one process
            // otherwise reach several GB.
            System.gc()
        }

    private fun runScript(script: List<String>): String? = run(0L, 0, script, checkMotionFrames = true)

    @Volatile private var rasterBlocked = false

    private fun run(seed: Long, steps: Int, script: List<String>?, checkMotionFrames: Boolean): String? {
        rasterBlocked = false
        val random = Random(seed)
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val data = DrawingData()
        val rects = HashMap<InkStroke, RectF>()
        val black = Paint().apply { color = Color.BLACK }
        var nextId = 100
        fun addStroke(rect: RectF, id: Int = nextId++): Stroke {
            val stroke = Stroke(
                id = id,
                brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
                inkStroke = allocateWithoutConstructor(InkStroke::class.java),
                bounds = rect,
                points = listOf(StrokePoint(rect.left, rect.top, 1f, 0L), StrokePoint(rect.right, rect.bottom, 1f, 8L)),
                pageIndex = 0,
                coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            )
            rects[stroke.inkStroke] = rect
            data.strokes.add(stroke)
            return stroke
        }
        // Seeded history: a grid of short strokes over the document.
        for (row in 0 until 30) for (col in 0 until 8) {
            addStroke(RectF(20f + col * 100f, 20f + row * 40f, 70f + col * 100f, 32f + row * 40f))
        }
        val renderer = BaseHighInkHistoryRenderer(24L * 1024 * 1024, 24L * 1024 * 1024,
            rasterizer = HistoryRasterizer { request, isCanceled ->
                // "block" in a script holds rasters back, as a busy device does.
                while (rasterBlocked && !isCanceled()) Thread.sleep(2L)
                if (isCanceled()) HistoryRasterResult.StaleOrCanceled else {
                    val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                    Canvas(bitmap).apply {
                        scale(request.renderScale, request.renderScale)
                        translate(-request.renderDocumentRect.left, -request.renderDocumentRect.top)
                        request.page.strokes.forEach { it.stroke.bounds?.let { bounds -> drawRect(bounds, black) } }
                    }
                    HistoryRasterResult.Success(bitmap, request.page.strokes.mapTo(linkedSetOf()) { it.stroke.id })
                }
            })
        val frame = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
        var scale = 1f
        var docX = 0f
        var docY = 0f
        var generation = 1L
        var pendingScope: HistoryInvalidationScope? = null
        // Lasso selection being moved (#164): history must not draw these.
        var hidden = emptySet<Int>()
        // Where erased or moved strokes used to be: old tiles still contain them there.
        val gone = ArrayList<RectF>()
        val log = ArrayDeque<String>()
        val shown = HashSet<Int>()

        com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.startShortTraceForNote(1L, 20_000L)
        fun traceTail(): String = "\n" + com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.shortTraceForNote(1L)
            .takeLast(3).joinToString("\n") { event ->
                "  event demand=${event.demandRevision} motion=${event.motion} viewport=${event.actualViewport} planned=${event.plannedViewport}\n" +
                    event.tiles.joinToString("\n") { t -> "    tile x=${t.tileX} y=${t.tileY} bucket=${t.bucketPermille} " +
                        "rev=${t.contentIdentity.contentRevision} cache=${t.cachePresent} cur=${t.inCurrent} fb=${t.inFallback} " +
                        "drawn=${t.drawnSource} ink=${t.renderedInkStrokeCount}" }
            }

        fun state(realtime: Boolean): InkHistoryRenderState {
            val viewport = RectF(docX, docY, docX + SCREEN_W / scale, docY + SCREEN_H / scale)
            return InkHistoryRenderState(
                drawingData = data,
                hiddenStrokeIds = hidden,
                canvasConfig = CanvasConfig(),
                canvasDimensions = Size(DOC_W, DOC_H),
                pageLayout = null,
                pageGapPx = 0f,
                viewportTransform = CanvasViewportTransform(scale, -docX * scale, -docY * scale),
                renderScaleBucket = scale,
                historyRenderScaleBucket = scale,
                viewportRect = viewport,
                viewportInteraction = HistoryViewportInteraction.Settled,
                stableRenderScale = scale,
                rasterTargetScale = scale,
                sceneGeneration = generation,
                contentRevision = data.contentRevision,
                noteId = 1L,
                activeBranchId = "main",
                pageBackgroundRenderer = background,
                renderPageBackgrounds = false,
                historyCoverageReuseContextSignature = "fuzz",
                deferCacheMisses = realtime,
            ).let { base -> pendingScope?.let { base.copy(historyInvalidationScope = it) } ?: base }
        }

        fun drawAndCheck(label: String, realtime: Boolean): String? {
            val current = state(realtime)
            renderer.prepare(current)
            pendingScope = null
            frame.eraseColor(Color.WHITE)
            val canvas = Canvas(frame)
            // The renderer calls the drawer with the canvas already in document space (record §4.10: the first
            // version applied the viewport transform a second time, misplacing vector strokes after any pan or zoom).
            renderer.render(canvas, current) { ink -> rects[ink]?.let { r -> canvas.drawRect(r, black) } }
            var failure: String? = null
            data.strokes.toList().forEach { stroke ->
                val r = stroke.bounds ?: return@forEach
                // Sample along the whole stroke, not only its centre: on the device a stroke lost its part on one
                // side of a tile edge (record §4.5 run 3).
                val sy = ((r.centerY() - docY) * scale).toInt()
                if (sy !in 2 until SCREEN_H - 2) return@forEach
                val left = ((r.left - docX) * scale).toInt() + 2
                val right = ((r.right - docX) * scale).toInt() - 2
                val samples = (left..right step 3).filter { it in 2 until SCREEN_W - 2 }
                if (samples.isEmpty()) return@forEach
                // Paper, not merely "not black": a resampled tile edge may leave a grey pixel, which is no loss.
                val missing = samples.filter { Color.red(frame.getPixel(it, sy)) > 200 }
                if (stroke.id in hidden) {
                    // Old tiles still contain the selection; drawing it there would duplicate the moving overlay.
                    if (missing.size != samples.size && failure == null) {
                        failure = "seed=$seed $label: hidden stroke ${stroke.id} rect=$r drawn at screen y=$sy " +
                            "x=${samples - missing.toSet()} recent=$log" + traceTail()
                    }
                    return@forEach
                }
                if (missing.isEmpty()) shown += stroke.id
                else if (stroke.id in shown && failure == null && (checkMotionFrames || "unsettled" !in label)) {
                    failure = "seed=$seed $label: previously shown stroke ${stroke.id} rect=$r missing at screen " +
                        "x=$missing y=$sy scale=$scale doc=($docX,$docY) recent=$log" + traceTail()
                }
            }
            if (failure == null) gone.forEach { r ->
                // Only where no current stroke overlaps, so any dark pixel is stale content.
                if (data.strokes.any { s -> s.bounds?.let { RectF.intersects(it, RectF(r).apply { inset(-4f, -4f) }) } == true }) return@forEach
                val sy = ((r.centerY() - docY) * scale).toInt()
                if (sy !in 2 until SCREEN_H - 2) return@forEach
                val stale = (((r.left - docX) * scale).toInt() + 2..((r.right - docX) * scale).toInt() - 2 step 3)
                    .filter { it in 2 until SCREEN_W - 2 && Color.red(frame.getPixel(it, sy)) < 100 }
                if (stale.isNotEmpty()) {
                    failure = "seed=$seed $label: removed stroke at $r still drawn at screen y=$sy x=$stale recent=$log" + traceTail()
                }
            }
            return failure
        }

        fun settle(): String? {
            repeat(3) {
                renderer.prepare(state(false))
                val deadline = System.currentTimeMillis() + 2_000L
                while (renderer.hasPendingPrefetchWork() && System.currentTimeMillis() < deadline) Thread.sleep(5L)
                drawAndCheck("settle", realtime = false)?.let { return it }
            }
            return null
        }

        fun write(realtime: Boolean, at: RectF? = null): String? {
            val stroke = addStroke(at ?: run {
                val x = docX + random.nextFloat() * (SCREEN_W / scale - 60f)
                val y = docY + random.nextFloat() * (SCREEN_H / scale - 20f)
                RectF(x, y, x + 30f + random.nextInt(30), y + 10f)
            })
            generation++
            pendingScope = HistoryInvalidationScope.handoffStrokeAdded(stroke)
            return drawAndCheck("write#${stroke.id}${if (realtime) "(realtime)" else ""}", realtime)
        }

        try {
            settle()?.let { return it }
            if (script != null) {
                com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.startShortTraceForNote(1L, 20_000L)
                script.forEach { command ->
                    log.addLast(command)
                    val result = when {
                        command.startsWith("zoom:") -> { scale = command.substringAfter(':').toFloat(); generation++; null }
                        command == "frame" -> drawAndCheck("frame", realtime = false)
                        command == "penDown" -> drawAndCheck("penDown", realtime = true)
                        command == "expectTransitionEnded" -> renderer.mutationTransitionForTest().let { (kind, fallback) ->
                            if (kind == HistoryMutationKind.NONE && fallback.isEmpty()) null
                            else "transition $kind still open, fallback=" + fallback.joinToString {
                                "(${it.tileX},${it.tileY} b${it.scaleBucket.permille} r${it.pageIdentity.content.contentRevision})"
                            }
                        }
                        command.startsWith("writeAt:") -> {
                            val (x, y) = command.substringAfter(':').split(',').map { it.toFloat() }
                            write(realtime = false, at = RectF(x, y, x + 40f, y + 10f))
                        }
                        command.startsWith("eraseAt:") -> {
                            val (x, y) = command.substringAfter(':').split(',').map { it.toFloat() }
                            val area = RectF(x, y, x + 40f, y + 10f)
                            val removed = data.strokes.filter { stroke -> stroke.bounds?.let { RectF.intersects(it, area) } == true }
                            check(removed.isNotEmpty()) { "eraseAt hit nothing at $area" }
                            data.strokes.removeAllById(removed.mapTo(HashSet()) { it.id })
                            removed.mapNotNullTo(gone) { it.bounds?.let(::RectF) }
                            generation++
                            pendingScope = HistoryInvalidationScope.strokesRemoved(removed)
                            drawAndCheck("erase${removed.map { it.id }}", realtime = false)
                        }
                        command.startsWith("hideAt:") -> {
                            val (x, y) = command.substringAfter(':').split(',').map { it.toFloat() }
                            val area = RectF(x, y, x + 40f, y + 10f)
                            val before = hidden
                            hidden = data.strokes.filter { it.bounds?.let { b -> RectF.intersects(b, area) } == true }
                                .mapTo(linkedSetOf()) { it.id }
                            check(hidden.isNotEmpty()) { "hideAt hit nothing at $area" }
                            // As HistoryCanvasView.hiddenStrokeIds does: hiding changes no stroke, so the hidden-set
                            // change itself is declared.
                            pendingScope = HistoryInvalidationScope.hiddenStrokesChanged(before.sorted(), hidden.sorted())
                            drawAndCheck("hide$hidden", realtime = false)
                        }
                        command.startsWith("moveHidden:") -> {
                            // Pen-up of a lasso move: replace the hidden strokes by moved copies (same ids, as
                            // `commitStrokeTransform` does) and stop hiding them, in one step.
                            val (dx, dy) = command.substringAfter(':').split(',').map { it.toFloat() }
                            val removed = data.strokes.filter { it.id in hidden }
                            data.strokes.removeAllById(hidden.toHashSet())
                            removed.mapNotNullTo(gone) { it.bounds?.let(::RectF) }
                            val added = removed.map { old ->
                                val b = requireNotNull(old.bounds)
                                addStroke(RectF(b.left + dx, b.top + dy, b.right + dx, b.bottom + dy), id = old.id)
                            }
                            shown.removeAll(hidden)
                            val before = hidden
                            hidden = emptySet()
                            generation++
                            pendingScope = HistoryInvalidationScope.strokesReplaced(removed, added)
                                .merge(HistoryInvalidationScope.hiddenStrokesChanged(before.sorted(), emptyList()))
                            drawAndCheck("move${removed.map { it.id }}", realtime = false)
                        }
                        command == "expectNoDrop" -> {
                            // Every visible tile must still come from a HIGH raster, not BASE or vector.
                            val event = com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics
                                .shortTraceForNote(1L).lastOrNull()
                            val dropped = event?.tiles?.filter { it.drawnSource !in HIGH_SOURCES }
                            if (event == null || dropped == null) "expectNoDrop: no traced frame to check"
                            else if (dropped.isEmpty()) null else "visible tiles left HIGH: " + dropped.joinToString {
                                "(${it.tileX},${it.tileY} b${it.bucketPermille} ${it.drawnSource})"
                            } + " of ${event.tiles.size}"
                        }
                        command == "block" -> { rasterBlocked = true; null }
                        command == "unblock" -> { rasterBlocked = false; null }
                        command == "settle" -> settle()
                        command == "writeRealtime" -> write(realtime = true)
                        command == "write" -> write(realtime = false)
                        command.startsWith("pan:") -> {
                            val (dx, dy) = command.substringAfter(':').split(',').map { it.toFloat() }
                            docX = (docX + dx).coerceIn(0f, maxOf(0f, DOC_W - SCREEN_W / scale))
                            docY = (docY + dy).coerceIn(0f, DOC_H - SCREEN_H / scale); null
                        }
                        else -> error(command)
                    }
                    if (result != null) {
                        val trace = com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics.shortTraceForNote(1L)
                        return result + "\n--script trace--\n" + trace.takeLast(3).joinToString("\n") { event ->
                            "  event demand=${event.demandRevision} viewport=${event.actualViewport} planned=${event.plannedViewport}\n" +
                                event.tiles.joinToString("\n") { t -> "    tile x=${t.tileX} y=${t.tileY} bucket=${t.bucketPermille} " +
                                    "rev=${t.contentIdentity.contentRevision} cache=${t.cachePresent} cur=${t.inCurrent} fb=${t.inFallback} " +
                                    "drawn=${t.drawnSource} ink=${t.renderedInkStrokeCount}" }
                        }
                    }
                }
                return null
            }
            for (step in 1..steps) {
                val action = when (random.nextInt(7)) {
                    0 -> { scale = SCALES[random.nextInt(SCALES.size)]; generation++; "zoom($scale)" }
                    1 -> { docY = (docY + random.nextInt(300) - 150).coerceIn(0f, DOC_H - SCREEN_H / scale)
                        docX = (docX + random.nextInt(200) - 100).coerceIn(0f, maxOf(0f, DOC_W - SCREEN_W / scale)); "pan" }
                    2, 3 -> {
                        // A burst while the pen keeps coming back: every frame is realtime.
                        val n = 1 + random.nextInt(4)
                        repeat(n) { write(realtime = true)?.let { return it + " (burst $n)" } }
                        "burst($n)"
                    }
                    4 -> { write(realtime = false)?.let { return it }; "write" }
                    // The pen is down: realtime frames before the stroke reaches history.
                    5 -> { repeat(2) { drawAndCheck("penDown", realtime = true)?.let { return it } }; "penDown" }
                    else -> "noop"
                }
                val settled = random.nextInt(3) != 0
                log.addLast("$step:$action${if (settled) "+settle" else "+oneFrame"}"); if (log.size > 12) log.removeFirst()
                if (settled) settle()?.let { return it } else {
                    drawAndCheck("after $action (unsettled)", realtime = false)?.let { return it }
                }
            }
            return null
        } finally {
            rasterBlocked = false
            renderer.close(); frame.recycle(); background.close()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private companion object {
        const val SCREEN_W = 320
        const val SCREEN_H = 200
        const val DOC_W = 820
        const val DOC_H = 1_240
        val SCALES = floatArrayOf(0.75f, 1f, 1.25f, 1.6f, 2f, 2.5f)
        val HIGH_SOURCES = setOf("CURRENT_HIGH", "FALLBACK_HIGH", "CACHE_HIGH")
    }
}
