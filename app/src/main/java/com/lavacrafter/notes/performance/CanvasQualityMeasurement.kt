// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import kotlin.math.max
import kotlin.math.min

internal fun android.graphics.RectF.toQualityRect() = QualityRect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

/** UI-thread traversal context, established before dirty children record their display lists. */
internal object CanvasMeasurementTraversal {
    private val tokens = java.util.WeakHashMap<android.view.View, Long>()
    private var sequence = 0L
    fun begin(root: android.view.View): Long = (++sequence).also { tokens[root] = it }
    fun current(root: android.view.View): Long = tokens[root] ?: 0L
    fun remove(root: android.view.View) { tokens.remove(root) }
}

/** Immutable document-space geometry. No Android clock, View, recorder, or cache dependency. */
internal data class QualityRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val valid get() = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() && right > left && bottom > top
    val area get() = if (valid) (right - left) * (bottom - top) else 0.0
    fun intersect(other: QualityRect): QualityRect? = QualityRect(
        max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom),
    ).takeIf { it.valid }
    fun subtract(other: QualityRect): List<QualityRect> {
        val overlap = intersect(other) ?: return listOf(this)
        return listOf(
            QualityRect(left, top, right, overlap.top), QualityRect(left, overlap.bottom, right, bottom),
            QualityRect(left, overlap.top, overlap.left, overlap.bottom),
            QualityRect(overlap.right, overlap.top, right, overlap.bottom),
        ).filter { it.valid }
    }
    fun asList() = listOf(left, top, right, bottom)
}

/** A production stop supplies the terminal transform before asynchronous Views catch up.
 * This binds only the target identity; actual layer stamps/viewport checks still gate frames. */
internal class CanvasMeasurementViewportBinding {
    private var terminal: Pair<QualityRect, Double>? = null
    fun stopped(rect: QualityRect, scale: Double) { terminal = rect to scale }
    fun interactionStarted() { terminal = null }
    fun resolve(actualRect: QualityRect, actualScale: Double): Pair<QualityRect, Double> {
        val target = terminal ?: return actualRect to actualScale
        if (target.first == actualRect && target.second == actualScale) terminal = null
        return target
    }
}

/** Background-only draws rebase each page; the collector's denominator remains document-space. */
internal fun pageDrawRectInDocument(draw: QualityRect, drawPage: QualityRect, documentPage: QualityRect) =
    QualityRect(draw.left + documentPage.left - drawPage.left, draw.top + documentPage.top - drawPage.top,
        draw.right + documentPage.left - drawPage.left, draw.bottom + documentPage.top - drawPage.top)

/** Union once in prepare, not a full-page stroke walk on each frame. Overflow is unknown, not empty. */
internal fun disjointQualityRects(rects: List<QualityRect>, limit: Int = 4096): List<QualityRect>? {
    if (rects.any { !it.valid }) return null
    if (rects.isEmpty()) return emptyList()
    // Sweep the union once at prepare time. Repeated/overlapping dense strokes must not turn
    // each edit into an O(strokes * fragments) allocation storm on the UI thread.
    data class Event(val x: Double, val low: Int, val high: Int, val delta: Int)
    val ys = rects.flatMap { listOf(it.top, it.bottom) }.distinct().sorted()
    val yIndex = ys.withIndex().associate { it.value to it.index }
    val events = rects.flatMap {
        listOf(Event(it.left, yIndex.getValue(it.top), yIndex.getValue(it.bottom), 1),
            Event(it.right, yIndex.getValue(it.top), yIndex.getValue(it.bottom), -1))
    }.sortedBy { it.x }
    val counts = IntArray(ys.size * 4)
    val covered = BooleanArray(ys.size * 4)
    val occupied = BooleanArray(ys.size * 4)
    fun update(node: Int, left: Int, right: Int, low: Int, high: Int, delta: Int) {
        if (low >= right || high <= left) return
        if (low <= left && high >= right) counts[node] += delta else {
            val middle = (left + right) / 2
            update(node * 2, left, middle, low, high, delta)
            update(node * 2 + 1, middle, right, low, high, delta)
        }
        covered[node] = counts[node] > 0 || (right - left > 1 && covered[node * 2] && covered[node * 2 + 1])
        occupied[node] = counts[node] > 0 || (right - left > 1 && (occupied[node * 2] || occupied[node * 2 + 1]))
    }
    var visits = 0
    fun bands(node: Int, left: Int, right: Int, result: MutableList<Pair<Double, Double>>) {
        if (++visits > 1_000_000) return
        if (!occupied[node]) return
        if (covered[node]) {
            val old = result.lastOrNull()
            if (old?.second == ys[left]) result[result.lastIndex] = old.first to ys[right]
            else result += ys[left] to ys[right]
        } else if (right - left > 1) {
            val middle = (left + right) / 2
            bands(node * 2, left, middle, result)
            bands(node * 2 + 1, middle, right, result)
        }
    }
    val result = mutableListOf<QualityRect>()
    var previous = emptyMap<Pair<Double, Double>, Int>()
    var index = 0
    while (index < events.size) {
        val x = events[index].x
        while (index < events.size && events[index].x == x) {
            val event = events[index++]
            update(1, 0, ys.lastIndex, event.low, event.high, event.delta)
        }
        if (index == events.size) break
        val right = events[index].x
        val strips = mutableListOf<Pair<Double, Double>>()
        bands(1, 0, ys.lastIndex, strips)
        if (visits > 1_000_000) return null
        val current = linkedMapOf<Pair<Double, Double>, Int>()
        for (strip in strips) {
            val oldIndex = previous[strip]?.takeIf { result[it].right == x }
            if (oldIndex != null) {
                result[oldIndex] = result[oldIndex].copy(right = right)
                current[strip] = oldIndex
            } else {
                current[strip] = result.size
                result += QualityRect(x, strip.first, right, strip.second)
            }
        }
        previous = current
        if (result.size > limit) return null
    }
    return result
}

/** History draws are page-clipped. Bounds outside that clip are proven non-displayable, not gaps. */
internal fun pageClippedQualityRects(rects: List<QualityRect>, page: QualityRect): List<QualityRect>? {
    if (!page.valid || rects.any { !it.valid }) return null
    return disjointQualityRects(rects.mapNotNull { it.intersect(page) })
}

/** Lower-density target geometry is never substituted for a 10x physical viewport. */
internal fun visibleRasterCapacity(pages: List<QualityRect>, viewport: QualityRect, scale: Double,
                                   edge: Int = 512, padding: Int = 0): Map<String, Any?> {
    var count = 0
    var bytes = 0L
    var largest = 0L
    for (page in pages) {
        val visible = page.intersect(viewport) ?: continue
        val width = kotlin.math.ceil((page.right - page.left) * scale).toInt()
        val height = kotlin.math.ceil((page.bottom - page.top) * scale).toInt()
        val x0 = kotlin.math.floor((visible.left - page.left) * scale / edge).toInt().coerceAtLeast(0)
        val y0 = kotlin.math.floor((visible.top - page.top) * scale / edge).toInt().coerceAtLeast(0)
        val x1 = (kotlin.math.ceil((visible.right - page.left) * scale / edge).toInt() - 1).coerceAtLeast(x0)
        val y1 = (kotlin.math.ceil((visible.bottom - page.top) * scale / edge).toInt() - 1).coerceAtLeast(y0)
        for (y in y0..y1) for (x in x0..x1) {
            if (++count > 4096) return mapOf("capacityKnown" to false, "capacityFailure" to "target-grid-overflow")
            val tileBytes = (minOf(edge, width - x * edge).coerceAtLeast(0) + 2L * padding) *
                (minOf(edge, height - y * edge).coerceAtLeast(0) + 2L * padding) * 4L
            bytes += tileBytes
            largest = maxOf(largest, tileBytes)
        }
    }
    return mapOf("capacityKnown" to true, "visibleTargetTileCount" to count, "estimatedTargetBytes" to bytes,
        "nextReplacementBytes" to largest, "estimateScale" to scale,
        "estimateScope" to "visible-page-raster-upper-bound")
}

internal enum class DisplayQuality { Missing, Low, NearHigh, High }

internal data class QualityDrawRegion(
    val rect: QualityRect,
    val rasterScale: Double,
    val vector: Boolean = false,
    val contentValid: Boolean = true,
)

/**
 * What a draw pass recorded for one layer, copied so a worker can compute its quality later (9B record §16). [compute]
 * is the body [LayerQualityCollector.finish] had before: clip the required area, run [measureLayerQuality], then
 * apply the collector's own flags and the final capacity.
 */
internal class QualityInputs(
    private val layer: String, private val viewport: QualityRect, private val liveScale: Double,
    private val required: List<QualityRect>?, private val clipRequired: Boolean, private val overflow: Boolean,
    private val draws: List<QualityDrawRegion>, private val denominator: String,
    private val allHighTilesComplete: Boolean, private val invalidOutput: Boolean,
    private val finalCapacity: Map<String, Any?>, private val passCapacity: Map<String, Any?>,
) {
    fun compute(): LayerQuality {
        val clipped = if (clipRequired) required?.takeIf { viewport.valid && it.all(QualityRect::valid) }
            ?.mapNotNull { it.intersect(viewport) } else required
        val result = MeasurementTrace.section("p9b:m-quality") {
            measureLayerQuality(layer, if (overflow) null else clipped, draws, liveScale,
                denominator, allHighTilesComplete, passCapacity, normalizedRequired = true)
        }
        return result.copy(allHighTilesComplete = allHighTilesComplete && result.complete && !invalidOutput,
            applicability = if (invalidOutput && result.applicability == "not-applicable") "unknown" else result.applicability,
            contentValid = result.contentValid && !invalidOutput,
            unknownReason = if (overflow) "selected-region-fragment-budget" else result.unknownReason,
            capacity = finalCapacity)
    }
}

/** The single Profile-only thread that computes deferred layer qualities, in submission order. */
internal object MeasurementWorker {
    private val executor by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread({
                // Below the UI thread and RenderThread; the stubbed android.jar of plain JVM tests may not have it.
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                catch (_: RuntimeException) {}
                runnable.run()
            }, "canvas-measurement").apply { isDaemon = true }
        }
    }
    fun execute(task: Runnable) = executor.execute(task)
}

/** Where measurement costs go; the recorder in Profile runs, a fake in tests. */
internal fun interface MeasurementCostSink {
    fun cost(nanos: Long, frameToken: Long?, kind: String)

    companion object {
        val Recorder = MeasurementCostSink { nanos, frameToken, kind ->
            CanvasPerformanceMetrics.measurement?.cost(nanos, frameToken, kind)
        }
    }
}

/**
 * A layer quality that is either known or being computed by [MeasurementWorker]. [get] waits for it.
 *
 * The worker takes no lock and reports nothing: the recorder reads layers inside its own monitor (frameCommitted),
 * so a worker that called the recorder would wait on the thread that waits on it (the 9B record §17 deadlock).
 * The reading thread reports instead, once: the worker's time as `draw-measurement-deferred` (no frame token), and
 * a wait on the reading thread as `draw-measurement-wait` against the frame that reads it ([get]'s
 * `readerFrameToken`; the recorder resolves a frame's layers before it takes that frame's measurement overhead),
 * so UI time spent on measurement is not hidden. A failed computation, [Error]s included, gives an unknown quality
 * instead of crashing the Profile run.
 */
internal class DeferredLayerQuality private constructor(
    private val layer: String,
    private val task: java.util.concurrent.FutureTask<Timed>?,
    @Volatile private var value: LayerQuality?,
    private val sink: MeasurementCostSink,
) {
    /** What the worker hands back: the quality (null when it failed), its own time, and the failure's name. */
    class Timed(val quality: LayerQuality?, val nanos: Long, val failure: String?)

    val isDone get() = value != null || task?.isDone == true

    /** A wait is charged to [readerFrameToken]: the frame the reading thread is working on, or none. */
    @Synchronized fun get(readerFrameToken: Long? = null): LayerQuality {
        value?.let { return it }
        val pending = checkNotNull(task)
        val timed = if (pending.isDone) outcome(pending) else {
            val started = android.os.SystemClock.elapsedRealtimeNanos()
            MeasurementTrace.section("p9b:m-wait") { outcome(pending) }.also {
                sink.cost(android.os.SystemClock.elapsedRealtimeNanos() - started, readerFrameToken, "draw-measurement-wait")
            }
        }
        sink.cost(timed.nanos, null, "draw-measurement-deferred")
        val resolved = timed.quality ?: LayerQuality(layer, "unknown", "unknown", contentValid = false,
            unknownReason = "deferred-quality-failed", unknownDetail = mapOf("error" to timed.failure))
        value = resolved
        return resolved
    }

    companion object {
        fun done(quality: LayerQuality) = DeferredLayerQuality(quality.layer, null, quality, MeasurementCostSink.Recorder)

        /** The task body already maps a [Throwable] to a failure; this keeps a cancelled or failed future from escaping. */
        private fun outcome(task: java.util.concurrent.FutureTask<Timed>): Timed = try { task.get() } catch (error: Exception) {
            Timed(null, 0L, ((error as? java.util.concurrent.ExecutionException)?.cause ?: error).javaClass.simpleName)
        }

        fun submit(layer: String, sink: MeasurementCostSink = MeasurementCostSink.Recorder,
                   compute: () -> LayerQuality): DeferredLayerQuality {
            val task = java.util.concurrent.FutureTask {
                val started = android.os.SystemClock.elapsedRealtimeNanos()
                // Throwable, not Exception: an OutOfMemoryError on a dense page is an unknown quality, not a crash.
                val (quality, failure) = try { compute() to null } catch (error: Throwable) { null to error.javaClass.simpleName }
                Timed(quality, android.os.SystemClock.elapsedRealtimeNanos() - started, failure)
            }
            MeasurementWorker.execute(task)
            return DeferredLayerQuality(layer, task, null, sink)
        }
    }
}

/** A list of layer qualities that resolves each one when it is first read, so recorder code is unchanged. */
internal class DeferredLayerList(private val items: List<DeferredLayerQuality>) : AbstractList<LayerQuality>() {
    override val size get() = items.size
    override fun get(index: Int): LayerQuality = items[index].get()
    /** Resolves every layer now, charging any wait to [readerFrameToken]. */
    fun resolve(readerFrameToken: Long?) { items.forEach { it.get(readerFrameToken) } }
}

/** Lives only for a profile draw pass; renderers describe their existing, successful clip calls. */
internal class LayerQualityCollector(val layer: String, val viewport: QualityRect, val liveScale: Double) {
    private var required: List<QualityRect>? = null
    private val draws = ArrayList<QualityDrawRegion>()
    private var overflow = false
    private var invalidOutput = false
    private var actualRasterScale: Double? = null
    private val selectedResources = java.util.IdentityHashMap<android.graphics.Bitmap, Long>()
    private val pageOutcomes = ArrayList<Map<String, Any?>>()
    private val missingTargets = ArrayList<Map<String, Any?>>()
    private var missingTargetCount = 0
    var allHighTilesComplete = false
    var capacity: Map<String, Any?> = emptyMap()
    var denominator = if (layer == "pdf") "visible-page" else "content-bounds"
    var measurementNanos = 0L
        private set
    fun addMeasurementCost(nanos: Long) { measurementNanos += nanos.coerceAtLeast(0L) }
    private var requiredProvider: (() -> List<QualityRect>?)? = null
    fun required(rects: List<QualityRect>?) {
        requiredProvider = null
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        required = rects?.takeIf { viewport.valid && it.all(QualityRect::valid) }
            ?.mapNotNull { it.intersect(viewport) }
        addMeasurementCost(android.os.SystemClock.elapsedRealtimeNanos() - started)
    }
    /**
     * The required area, computed in [finish] instead of during the draw. Measurement-only content
     * bounds then cost nothing before the frame's draw stamp (Phase 8B §9.2); a later [required] replaces it.
     */
    fun requiredLazy(provider: () -> List<QualityRect>?) { requiredProvider = provider }
    fun draw(rect: QualityRect, rasterScale: Double, vector: Boolean = false, contentValid: Boolean = true,
             included: List<QualityRect>? = null, excluded: List<QualityRect> = emptyList(), resource: android.graphics.Bitmap? = null) {
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        try {
        var parts = listOfNotNull(rect.intersect(viewport))
        if (included != null) parts = parts.flatMap { part -> included.mapNotNull(part::intersect) }
        for (exclusion in excluded) {
            parts = parts.flatMap { it.subtract(exclusion) }
            if (parts.size + draws.size > 4096) { overflow = true; return }
        }
        if (parts.size + draws.size > 4096) { overflow = true; return }
        draws += parts.map { QualityDrawRegion(it, rasterScale, vector, contentValid) }
        if (parts.isNotEmpty() && !vector) actualRasterScale = min(actualRasterScale ?: rasterScale, rasterScale)
        if (parts.isNotEmpty() && !contentValid) invalidOutput = true
        if (parts.isNotEmpty() && resource != null && !resource.isRecycled) selectedResources[resource] = resource.allocationByteCount.toLong()
        } finally { addMeasurementCost(android.os.SystemClock.elapsedRealtimeNanos() - started) }
    }
    /** Why one page drew what it drew; observation only, bounded so a frame cannot grow unboundedly. */
    fun pageOutcome(pageIndex: Int, outcome: String, highTilesDrawn: Int, planMatchesViewport: Boolean?) {
        if (pageOutcomes.size >= MAX_PAGE_OUTCOMES) return
        pageOutcomes += mapOf("pageIndex" to pageIndex, "outcome" to outcome,
            "highTilesDrawn" to highTilesDrawn, "planMatchesViewport" to planMatchesViewport)
    }
    /** Target tiles this frame did not draw at target density, and where each one stands (Phase 7 §17.51). */
    fun missingTargets(described: List<Map<String, Any?>>, total: Int) {
        missingTargetCount += total
        described.take((MAX_MISSING_TARGETS - missingTargets.size).coerceAtLeast(0)).let(missingTargets::addAll)
    }
    /** The quality computed on the calling thread (tests, and anything that needs the value at once). */
    fun finish(): LayerQuality = finishDeferred(offThread = false).get()

    /**
     * Phase 9B record §16: on the UI thread only the inputs are taken (the required provider, which reads renderer
     * state, and copies of what the draw pass recorded); clipping the required area to the viewport and the quality
     * pass run on [MeasurementWorker]. The result is the one [finish] gives on the same inputs. [measurementNanos]
     * keeps the UI-thread part only; the worker reports its time as `draw-measurement-deferred` (no frame token).
     */
    fun finishDeferred(offThread: Boolean = true,
                       sink: MeasurementCostSink = MeasurementCostSink.Recorder): DeferredLayerQuality {
        // The provider reports its own cost (e.g. scene-content-bounds): it stays outside this segment so each
        // nanosecond is counted once (PR-8B review R4).
        val provided = requiredProvider?.let { provider -> MeasurementTrace.section("p9b:m-required") { provider() } }
        val fromProvider = requiredProvider != null
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        val inputs = QualityInputs(layer, viewport, liveScale, if (fromProvider) provided else required, fromProvider,
            overflow, ArrayList(draws), denominator, allHighTilesComplete, invalidOutput,
            capacity + mapOf("actualDisplayedBytes" to selectedResources.values.sum(), "actualRasterScale" to actualRasterScale) +
                (if (pageOutcomes.isEmpty()) emptyMap() else mapOf("pageOutcomes" to pageOutcomes.toList())) +
                (if (missingTargetCount == 0) emptyMap() else mapOf("missingTargetCount" to missingTargetCount,
                    "missingTargets" to missingTargets.toList())), capacity)
        addMeasurementCost(android.os.SystemClock.elapsedRealtimeNanos() - started)
        return if (offThread) DeferredLayerQuality.submit(layer, sink) { inputs.compute() }
            else DeferredLayerQuality.done(inputs.compute())
    }
    private companion object {
        const val MAX_PAGE_OUTCOMES = 16
        const val MAX_MISSING_TARGETS = RenderResidencyProbe.MAX_DESCRIBED_KEYS
    }
}

internal data class LayerQuality(
    val layer: String,
    val applicability: String,
    val denominator: String,
    val requiredArea: Double = 0.0,
    val missingArea: Double = 0.0,
    val lowArea: Double = 0.0,
    val nearHighArea: Double = 0.0,
    val highArea: Double = 0.0,
    val vectorArea: Double = 0.0,
    val invalidContentArea: Double = 0.0,
    val allHighTilesComplete: Boolean = false,
    val contentValid: Boolean = true,
    val capacity: Map<String, Any?> = emptyMap(),
    val unknownReason: String? = null,
    /** Profile evidence for an unknown layer, e.g. whether a stale stamp was a skipped redraw. */
    val unknownDetail: Map<String, Any?>? = null,
) {
    /** Current content covers the view; resolution/stop latency are separate gates. */
    val contentCovered get() = (applicability == "not-applicable" && contentValid) ||
        (applicability == "applicable" && requiredArea > 0.0 && contentValid &&
            listOf(requiredArea, missingArea, lowArea, nearHighArea, highArea, invalidContentArea)
                .all { it.isFinite() && it >= 0.0 } &&
            missingArea + invalidContentArea <= requiredArea * 1e-6 &&
            lowArea + nearHighArea + highArea >= requiredArea * (1.0 - 1e-6))
    val complete get() = (applicability == "not-applicable" && contentValid) ||
        (applicability == "applicable" && requiredArea > 0.0 && contentValid &&
            missingArea + lowArea + nearHighArea + invalidContentArea <= requiredArea * 1e-6 &&
            highArea >= requiredArea * (1.0 - 1e-6))
    fun asMap(): Map<String, Any?> = linkedMapOf(
        "layer" to layer, "applicability" to applicability, "denominator" to denominator,
        "requiredArea" to requiredArea, "missingArea" to missingArea, "lowArea" to lowArea,
        "nearHighArea" to nearHighArea, "highArea" to highArea, "vectorArea" to vectorArea,
        "invalidContentArea" to invalidContentArea, "allHighTilesComplete" to allHighTilesComplete,
        "contentValid" to contentValid, "capacity" to capacity,
        "unknownReason" to unknownReason,
    ).apply { if (unknownDetail != null) put("unknownDetail", unknownDetail) }
}

/**
 * Counts selected pixels, not resident resources. PDF is painter ordered; transparent ink takes
 * the worst contributing density, so a sharp appended vector cannot hide blurred older ink.
 * Inputs are the successful draw clips, including exclusions, with a bounded fragment budget.
 */
internal fun measureLayerQuality(
    layer: String,
    required: List<QualityRect>?,
    drawn: List<QualityDrawRegion>,
    liveScale: Double,
    denominator: String,
    allHighTilesComplete: Boolean = false,
    capacity: Map<String, Any?> = emptyMap(),
    fragmentLimit: Int = 4096,
    normalizedRequired: Boolean = false,
): LayerQuality {
    fun unknown() = LayerQuality(layer, "unknown", "unknown", contentValid = false, capacity = capacity,
        unknownReason = "unconfirmed-required-content-or-fragment-budget")
    if (required == null || !liveScale.isFinite() || liveScale <= 0.0 ||
        drawn.any { !it.rect.valid || !it.rasterScale.isFinite() || it.rasterScale <= 0.0 }) return unknown()
    val union = if (normalizedRequired) required.takeIf { it.size <= fragmentLimit && it.all { rect -> rect.valid } }
        ?: return unknown() else disjointQualityRects(required, fragmentLimit) ?: return unknown()
    if (union.isEmpty()) return if (drawn.any { !it.contentValid }) unknown()
        else LayerQuality(layer, "not-applicable", denominator, capacity = capacity)
    data class Cell(val rect: QualityRect, val quality: DisplayQuality, val vector: Boolean, val valid: Boolean)
    var cells = union.map { Cell(it, DisplayQuality.Missing, false, true) }
    for (draw in drawn) {
        val q = draw.rasterScale / liveScale
        val quality = when {
            draw.vector || q + 1e-6 >= 1.0 -> DisplayQuality.High
            // Fast motion requires q strictly above 0.9; the tolerance may not round 0.9 up to it.
            q - 1e-6 > 0.9 -> DisplayQuality.NearHigh
            else -> DisplayQuality.Low
        }
        val next = ArrayList<Cell>()
        for (cell in cells) {
            val overlap = cell.rect.intersect(draw.rect)
            if (overlap == null) next += cell else {
                next += cell.rect.subtract(draw.rect).map { cell.copy(rect = it) }
                val compositeInk = layer == "ink" && cell.quality != DisplayQuality.Missing
                next += Cell(
                    overlap,
                    if (compositeInk) minOf(cell.quality, quality) else quality,
                    if (compositeInk) cell.vector && draw.vector else draw.vector,
                    draw.contentValid && (!compositeInk || cell.valid),
                )
            }
            if (next.size > fragmentLimit) return unknown()
        }
        cells = next
    }
    fun area(quality: DisplayQuality) = cells.filter { it.quality == quality && it.valid }.sumOf { it.rect.area }
    val invalid = cells.filterNot { it.valid }.sumOf { it.rect.area }
    return LayerQuality(
        layer, "applicable", denominator, union.sumOf { it.area }, area(DisplayQuality.Missing),
        area(DisplayQuality.Low), area(DisplayQuality.NearHigh), area(DisplayQuality.High),
        cells.filter { it.vector && it.valid && it.quality == DisplayQuality.High }.sumOf { it.rect.area },
        invalid, allHighTilesComplete, invalid == 0.0, capacity,
    )
}

internal data class CanvasMeasurementIdentity(
    val ownerId: String,
    val paneId: String,
    val noteId: Long,
    val branchId: String,
    val contentRevision: Long,
    val pdfRevision: Long,
    val geometryRevision: Long,
    val viewportGeneration: Long,
    val viewport: QualityRect,
    val liveScale: Double,
    val pdfDemandRevision: Long,
    val inkDemandRevision: Long,
) {
    val valid get() = ownerId.isNotBlank() && paneId.isNotBlank() && noteId > 0 && branchId.isNotBlank() &&
        viewport.valid && liveScale.isFinite() && liveScale > 0.0 && viewportGeneration >= 0 &&
        contentRevision >= 0 &&
        pdfDemandRevision >= 0 && inkDemandRevision >= 0
    fun sameViewAndContent(other: CanvasMeasurementIdentity) = copy(
        pdfDemandRevision = other.pdfDemandRevision, inkDemandRevision = other.inkDemandRevision,
    ) == other
    /** What made [other] a different view or content (Phase 7 F3: why a stop was superseded). */
    fun changedViewOrContent(other: CanvasMeasurementIdentity): List<String> = buildList {
        if (noteId != other.noteId || branchId != other.branchId) add("note-or-branch")
        if (contentRevision != other.contentRevision) add("content")
        if (pdfRevision != other.pdfRevision) add("pdf-source")
        if (geometryRevision != other.geometryRevision) add("geometry")
        if (viewport != other.viewport) add("viewport")
        if (liveScale != other.liveScale) add("scale")
        if (isEmpty() && viewportGeneration != other.viewportGeneration) add("generation")
    }
    fun asMap(): Map<String, Any?> = linkedMapOf(
        "ownerId" to ownerId, "paneId" to paneId, "noteId" to noteId, "branchId" to branchId,
        "contentRevision" to contentRevision, "pdfRevision" to pdfRevision,
        "geometryRevision" to geometryRevision, "viewportGeneration" to viewportGeneration,
        "viewport" to viewport.asList(), "liveScale" to liveScale,
        "pdfDemandRevision" to pdfDemandRevision, "inkDemandRevision" to inkDemandRevision,
    )
}

internal data class PaneQualityFrame(val identity: CanvasMeasurementIdentity, val layers: List<LayerQuality>) {
    val complete get() = identity.valid && layers.size == 2 && layers.map { it.layer }.toSet() == setOf("pdf", "ink") &&
        layers.any { it.applicability == "applicable" } && layers.all { it.complete }
    fun asMap() = mapOf("identity" to identity.asMap(), "layers" to layers.map { it.asMap() })
}

internal data class CanvasQualityFrame(
    val frameToken: Long,
    val drawnAtNanos: Long,
    val panes: List<PaneQualityFrame>,
    val committedAtNanos: Long? = null,
    val measurementOverheadNanos: Long = 0L,
    val workloadId: Long? = null,
    /** The traversal's Choreographer vsync on this recorder's clock; null when unknown. */
    val vsyncAtNanos: Long? = null,
) {
    fun asMap() = mapOf(
        "frameToken" to frameToken, "drawnAtNanos" to drawnAtNanos,
        "committedAtNanos" to committedAtNanos, "panes" to panes.map { it.asMap() },
        "measurementOverheadNanos" to measurementOverheadNanos,
        "workloadId" to workloadId, "vsyncAtNanos" to vsyncAtNanos,
    )
}

internal data class CanvasStopMeasurement(
    val stopId: Long,
    var target: CanvasMeasurementIdentity,
    val reason: String,
    val source: String,
    val cacheState: String,
    val stoppedAtNanos: Long,
    val expectedOwners: Set<String>,
    val expectedTargets: MutableMap<String, CanvasMeasurementIdentity> = linkedMapOf(),
    val workload: Map<String, Any?> = emptyMap(),
    var status: String = "pending",
    var terminalAtNanos: Long? = null,
    var demandPublishedAtNanos: Long? = null,
    var frameCommittedAtNanos: Long? = null,
    var frameToken: Long? = null,
    var failureReason: String? = null,
    var progress: Map<String, Any?> = emptyMap(),
    var firstContentFrameAtNanos: Long? = null,
    var firstNoMissingFrameAtNanos: Long? = null,
    var missingUntilNanos: Long? = null,
    var finalDemandPublications: List<Map<String, Any?>> = emptyList(),
    var firstDemandPublishedAtNanos: Long? = null,
    var firstFinalDemandPublications: List<Map<String, Any?>> = emptyList(),
    val operationGeneration: Long? = null,
    val publicationStages: MutableMap<String, Long> = linkedMapOf(),
    var supersededBy: List<String>? = null,
    /** How a completed stop ended: `frame-after-final-demand`, or `displayed-at-final-demand` (Phase 7 §17.13). */
    var completion: String? = null,
) {
    fun asMap(): Map<String, Any?> = linkedMapOf(
        "stopId" to stopId, "ownerId" to target.ownerId, "paneId" to target.paneId,
        "noteId" to target.noteId, "branchId" to target.branchId, "reason" to reason, "source" to source,
        "cacheState" to cacheState, "stoppedAtNanos" to stoppedAtNanos, "status" to status,
        "terminalAtNanos" to terminalAtNanos, "demandPublishedAtNanos" to demandPublishedAtNanos,
        "frameCommittedAtNanos" to frameCommittedAtNanos, "frameToken" to frameToken,
        "failureReason" to failureReason, "supersededBy" to supersededBy, "completion" to completion,
        "target" to target.asMap(), "progress" to progress,
        "firstContentFrameAtNanos" to firstContentFrameAtNanos,
        "firstNoMissingFrameAtNanos" to firstNoMissingFrameAtNanos, "missingUntilNanos" to missingUntilNanos,
        "expectedOwners" to expectedOwners.toList(),
        "expectedTargets" to expectedTargets.values.map { it.asMap() },
        "fixtureId" to workload["fixtureId"], "trajectoryId" to workload["trajectoryId"],
        "paneCount" to workload["paneCount"], "requestedScale" to workload["requestedScale"],
        "liveScale" to target.liveScale,
        "workloadId" to workload["startedAtNanos"],
        "finalDemandPublications" to finalDemandPublications,
        "firstDemandPublishedAtNanos" to firstDemandPublishedAtNanos,
        "firstFinalDemandPublications" to firstFinalDemandPublications,
        "operationGeneration" to operationGeneration,
        "publicationStages" to publicationStages.toMap(),
    )
}

/** Profile-only bounded evidence. Tests instantiate this directly even though debug recorders are off. */
/** Entries kept per armed trace list; a restore window is about 15-20 frames x 3 panes. */
private const val MAX_TRACE_ENTRIES = 1024
/** Page-demand passes kept between checkpoints; each scrollbar page change starts one (Phase 7 §14). */
private const val MAX_PAGE_DEMANDS = 1024
/** Cache admissions/removals and reclaim requests kept between checkpoints (Phase 7 §17.51). */
private const val MAX_RESIDENCY_EVENTS = 16384

internal class CanvasMeasurementRecorder(
    private val clock: () -> Long,
    private val capacity: Int = 16384,
    private val timeoutNanos: Long = 20_000_000_000L,
) {
    private val identities = linkedMapOf<String, CanvasMeasurementIdentity>()
    private val stops = linkedMapOf<Long, CanvasStopMeasurement>()
    private val frames = linkedMapOf<Long, CanvasQualityFrame>()
    private val tasks = ArrayDeque<Map<String, Any?>>()
    private val workloads = ArrayDeque<Map<String, Any?>>()
    /** How far an older-stamped task may land after a newer one (cross-thread lock waits are far shorter). */
    private val TASK_ORDER_SLACK_NANOS = 1_000_000_000L
    private val coldViews = linkedMapOf<Long, MutableMap<String, Any?>>()
    private val activeColdViews = linkedMapOf<String, Long>()
    private var nextColdViewId = 0L
    private var currentWorkload: Map<String, Any?> = emptyMap()
    private var nextStopId = 0L
    private var overflowCount = 0L
    private var sampleCount = 0L
    private var totalCostNanos = 0L
    private var maxCostNanos = 0L
    private var peakRetainedBytesEstimate = 0L
    private val frameCosts = linkedMapOf<Long, Long>()
    private val costsByKind = linkedMapOf<String, LongArray>()
    var cacheState: String = "first-open"
        private set
    private val finalDemands = linkedMapOf<String, MutableMap<String, Pair<CanvasMeasurementIdentity, Long>>>()
    // Record-only identity/layout evidence for one bounded window (Phase 6 §90). Off unless armed,
    // so trajectory raws and their measurement cost are unchanged.
    var traceArmed = false
        private set
    private val identityTrace = ArrayDeque<Map<String, Any?>>()
    private val layoutTrace = ArrayDeque<Map<String, Any?>>()
    private val dispatchTrace = ArrayDeque<Map<String, Any?>>()
    private var traceOverflowCount = 0L
    private val pageDemands = ArrayDeque<Map<String, Any?>>()
    private var pageDemandOverflowCount = 0L
    private val residencyEvents = ArrayDeque<Map<String, Any?>>()
    private var residencyOverflowCount = 0L
    // What each pane shows: its newest committed pane, plus frames drawn since then whose commit is
    // still pending. A traversal that changes nothing commits only with the next real render (§17.12).
    private val displayedPanes = linkedMapOf<String, DisplayedPane>()
    private val awaitingCommit = linkedSetOf<Long>()

    private class DisplayedPane(val frameToken: Long, val drawnAtNanos: Long, val committedAtNanos: Long, val pane: PaneQualityFrame)

    private val renderDispatchCounts = sortedMapOf<String, Long>()
    /** A render-state dispatch repeating the previous scene and motion input, by kind (Phase 7 §17.14). */
    @Synchronized fun renderDispatchCounted(kind: String) {
        renderDispatchCounts[kind] = (renderDispatchCounts[kind] ?: 0L) + 1L
    }

    @Synchronized fun armTrace(armed: Boolean) {
        traceArmed = armed
        if (!armed) return
        identityTrace.clear(); layoutTrace.clear(); dispatchTrace.clear(); traceOverflowCount = 0L
    }
    @Synchronized fun traceSince(atNanos: Long): Map<String, Any?> = mapOf(
        "identityChanges" to identityTrace.filter { (it["atNanos"] as Long) >= atNanos },
        "layoutRevisions" to layoutTrace.filter { (it["atNanos"] as Long) >= atNanos },
        "renderDispatches" to dispatchTrace.filter { (it["atNanos"] as Long) >= atNanos },
        "maxRecorded" to MAX_TRACE_ENTRIES, "overflowCount" to traceOverflowCount,
    )
    @Synchronized fun layoutRevisionBumped(stateId: Int, layoutRevision: Int, source: String, detail: Map<String, Any?>?) {
        if (traceArmed) appendTrace(layoutTrace, mapOf("atNanos" to clock(), "stateId" to stateId,
            "layoutRevision" to layoutRevision, "source" to source, "detail" to detail))
    }
    /** One render-state dispatch to a pane's coordinator; [event] is the event class name. */
    @Synchronized fun renderDispatchTraced(ownerId: String?, event: String, sceneGeneration: Long) {
        if (traceArmed) appendTrace(dispatchTrace, mapOf("atNanos" to clock(), "ownerId" to ownerId,
            "event" to event, "sceneGeneration" to sceneGeneration))
    }
    private fun traceIdentity(old: CanvasMeasurementIdentity?, identity: CanvasMeasurementIdentity, source: String) {
        if (!traceArmed || old == identity) return
        appendTrace(identityTrace, mapOf("atNanos" to clock(), "ownerId" to identity.ownerId, "paneId" to identity.paneId,
            "source" to source, "valid" to identity.valid, "changed" to old?.let { identityDiff(it, identity) }))
    }
    private fun appendTrace(trace: ArrayDeque<Map<String, Any?>>, entry: Map<String, Any?>) {
        if (trace.size >= MAX_TRACE_ENTRIES) { trace.removeFirst(); traceOverflowCount++ }
        trace.addLast(entry)
    }

    /** [source] names the caller; it is recorded only while [armTrace] is on. */
    @Synchronized fun updateIdentity(identity: CanvasMeasurementIdentity, source: String = "recorder") {
        // Before layout there is no physical viewport to target. Its first-open request clock
        // remains in the workload and will be used when the first valid geometry arrives.
        if (!identity.valid) {
            // Ignore pre-layout registrations, but never keep a formerly valid pane's old
            // identity as proof after its current geometry/content becomes unknown.
            if (identity.ownerId in identities) {
                traceIdentity(identities[identity.ownerId], identity, source)
                identities[identity.ownerId] = identity
                finalDemands.remove(identity.ownerId)
                stops.values.filter { it.status == "pending" && identity.ownerId in it.expectedOwners }.forEach {
                    terminate(it, "superseded", "invalid-current-identity", clock())
                }
                terminateColdView(identity.ownerId, "superseded", "invalid-current-identity", clock())
            }
            return
        }
        val old = identities.put(identity.ownerId, identity)
        traceIdentity(old, identity, source)
        val sourceBinding = old != null && old.pdfRevision == 0L && identity.pdfRevision != 0L &&
            old.copy(pdfRevision = identity.pdfRevision, viewportGeneration = identity.viewportGeneration).sameViewAndContent(identity)
        if (sourceBinding) {
            // PDF binding changes only the PDF source, not the already-published ink demand.
            // Keep its original time; do not require a fictitious second ink publication.
            finalDemands[identity.ownerId]?.let { demands ->
                demands.remove("pdf")
                demands["ink"]?.takeIf { it.first.inkDemandRevision == identity.inkDemandRevision }?.let {
                    demands["ink"] = identity to it.second
                }
            }
            stops.values.filter { it.status == "pending" && identity.ownerId in it.expectedOwners }.forEach {
                it.expectedTargets[identity.ownerId] = identity
                if (it.target.ownerId == identity.ownerId) it.target = identity
                refreshDemandPublication(it)
            }
            activeColdView(identity.ownerId)?.set("target", identity.asMap())
        }
        if (old == null) beginColdView(identity)
        if (old != null && !sourceBinding && !old.sameViewAndContent(identity)) {
            finalDemands.remove(identity.ownerId)
            val changed = old.changedViewOrContent(identity)
            terminateOwner(identity.ownerId, "superseded", "viewport-or-content-changed", changed)
            terminateColdView(identity.ownerId, "superseded", "viewport-or-content-changed", clock())
            // Initial layout/source/materialization can change before a note has its first useful
            // frame. Preserve those invalid targets, then observe the ready target from the SAME
            // open request time; do not reset the first-open clock or lose the load entirely.
            // A programmatic cold jump (Phase 9 record §12) likewise follows the view to where the
            // jump lands, timed from the jump command.
            if (currentWorkload["trajectoryId"] == "first-open-v1" ||
                currentWorkload["cacheState"] == "first-open" ||
                currentWorkload["trajectoryId"] == "cold-jump-v1") beginColdView(identity)
            stops.values.filter { it.status == "pending" && identity.ownerId in it.expectedOwners }.forEach {
                terminate(it, "superseded", "another-pane-viewport-or-content-changed", clock(), changed)
            }
        }
        activeColdView(identity.ownerId)?.takeIf { it["status"] == "pending" }?.set("target", identity.asMap())
        stops.values.filter { it.status == "pending" && it.expectedTargets[identity.ownerId]?.sameViewAndContent(identity) == true }
            .forEach {
                if (it.expectedTargets[identity.ownerId] == identity) return@forEach
                it.expectedTargets[identity.ownerId] = identity
                if (it.target.ownerId == identity.ownerId) it.target = identity
                refreshDemandPublication(it)
            }
    }

    @Synchronized fun removeOwner(ownerId: String, status: String) {
        terminateOwner(ownerId, status, status)
        // A whole-screen target requiring this pane is also no longer observable.
        stops.values.filter { it.status == "pending" && ownerId in it.expectedOwners }.forEach {
            terminate(it, status, status, clock())
        }
        identities.remove(ownerId)
        finalDemands.remove(ownerId)
        displayedPanes.remove(ownerId)
        terminateColdView(ownerId, status, status, clock())
        activeColdViews.remove(ownerId)
    }

    @Synchronized fun beginStop(identity: CanvasMeasurementIdentity, reason: String, source: String,
                                operationGeneration: Long? = null): Long {
        updateIdentity(identity, "stop")
        terminateOwner(identity.ownerId, "superseded", "new-stop")
        val id = ++nextStopId
        val stop = CanvasStopMeasurement(id, identity, reason, source, cacheState, clock(), identities.keys.toSet(),
            identities.toMutableMap(), currentWorkload, operationGeneration = operationGeneration)
        boundedPut(stops, id, stop)
        refreshDemandPublication(stop)
        beginColdView(identity)
        return id
    }

    @Synchronized fun interactionStarted(ownerId: String) {
        finalDemands.remove(ownerId)
        terminateColdView(ownerId, "superseded", "new-input", clock())
        terminateOwner(ownerId, "superseded", "new-input")
        stops.values.filter { it.status == "pending" && ownerId in it.expectedOwners }.forEach {
            terminate(it, "superseded", "another-pane-new-input", clock())
        }
    }

    @Synchronized fun stopPublicationStage(ownerId: String, stage: String) {
        val stop = stops.values.lastOrNull { it.target.ownerId == ownerId && it.status == "pending" } ?: return
        stop.publicationStages.putIfAbsent(stage, clock())
    }

    @Synchronized fun demandPublished(identity: CanvasMeasurementIdentity, layer: String, final: Boolean,
                                     publishedAtNanos: Long = clock()) {
        updateIdentity(identity, "demand-published")
        if (!identity.valid || layer !in setOf("pdf", "ink")) return
        require(publishedAtNanos >= 0 && publishedAtNanos <= clock()) { "Invalid demand event time" }
        val demands = finalDemands.getOrPut(identity.ownerId) { linkedMapOf() }
        if (final) demands[layer] = identity to publishedAtNanos else demands.remove(layer)
        stops.values.filter { it.status == "pending" && identity.ownerId in it.expectedOwners }.forEach {
            refreshDemandPublication(it)
        }
    }

    private fun refreshDemandPublication(stop: CanvasStopMeasurement) {
        stop.finalDemandPublications = stop.expectedTargets.values.flatMap { target ->
            listOf("pdf", "ink").map { layer ->
                val publication = finalDemands[target.ownerId]?.get(layer)
                val published = publication?.first
                val revision = if (layer == "pdf") published?.pdfDemandRevision else published?.inkDemandRevision
                val expectedRevision = if (layer == "pdf") target.pdfDemandRevision else target.inkDemandRevision
                mapOf("ownerId" to target.ownerId, "layer" to layer, "expectedRevision" to expectedRevision,
                    "publishedRevision" to revision, "publishedAtNanos" to publication?.second,
                    "identity" to published?.asMap(), "status" to when {
                        published == null -> "missing"
                        !published.sameViewAndContent(target) -> "view-or-content-mismatch"
                        revision != expectedRevision -> "revision-mismatch"
                        target.ownerId == stop.target.ownerId && publication.second < stop.stoppedAtNanos -> "before-stop"
                        else -> "matched"
                    })
            }
        }
        val publications = stop.expectedTargets.values.flatMap { target ->
            listOf("pdf", "ink").map { layer ->
                finalDemands[target.ownerId]?.get(layer)?.takeIf { (published, _) ->
                    published.sameViewAndContent(target) &&
                        (if (layer == "pdf") published.pdfDemandRevision == target.pdfDemandRevision
                         else published.inkDemandRevision == target.inkDemandRevision)
                }?.second
            }
        }
        // A final PDF signal cannot stand in for an unpublished current ink demand (or pane).
        // Stationary panes may retain their verified current demands; the pane that actually
        // stopped must publish after this stop. Never synthesize a timestamp by clamping an old event.
        val targetPublishedAfterStop = listOf("pdf", "ink").all { layer ->
            (finalDemands[stop.target.ownerId]?.get(layer)?.second ?: Long.MIN_VALUE) >= stop.stoppedAtNanos
        }
        stop.demandPublishedAtNanos = if (targetPublishedAfterStop && publications.isNotEmpty() && publications.all { it != null })
            publications.filterNotNull().max() else null
        if (stop.firstDemandPublishedAtNanos == null && stop.demandPublishedAtNanos != null) {
            stop.firstDemandPublishedAtNanos = stop.demandPublishedAtNanos
            stop.firstFinalDemandPublications = stop.finalDemandPublications
        }
        completeIfDisplayed(stop)
    }

    /**
     * Phase 7 §17.13 terminal B. A final demand that changes no pixels draws no frame after it, so the
     * stop also ends when, at its final demand publication, every expected pane already shows its target
     * view and content complete: the newest committed pane and every frame drawn since. The terminal is
     * the later of that publication and the commit of what is shown.
     */
    private fun completeIfDisplayed(stop: CanvasStopMeasurement) {
        val published = stop.demandPublishedAtNanos ?: return
        if (stop.status != "pending" || stop.expectedOwners != identities.keys.toSet()) return
        val shown = stop.expectedOwners.map { owner ->
            val target = stop.expectedTargets[owner] ?: return
            val current = identities[owner] ?: return
            val displayed = displayedPanes[owner] ?: return
            val later = awaitingCommit.mapNotNull(frames::get).filter { it.drawnAtNanos > displayed.drawnAtNanos }
                .mapNotNull { frame -> frame.panes.firstOrNull { it.identity.ownerId == owner } }
            if ((later + displayed.pane).any { !it.complete || !it.identity.sameViewAndContent(target) ||
                    !it.identity.sameViewAndContent(current) }) return
            displayed
        }
        val last = shown.maxBy { it.committedAtNanos }
        stop.status = "completed"
        stop.completion = "displayed-at-final-demand"
        stop.terminalAtNanos = maxOf(published, last.committedAtNanos)
        stop.frameCommittedAtNanos = last.committedAtNanos
        stop.frameToken = last.frameToken
    }

    @Synchronized fun recordPane(frameToken: Long, pane: PaneQualityFrame, drawnAtNanos: Long = clock(),
                                 vsyncAtNanos: Long? = null) {
        val old = frames[frameToken]
        if (old?.committedAtNanos != null) return
        val panes = old?.panes.orEmpty().filterNot { it.identity.ownerId == pane.identity.ownerId } + pane
        if (old == null) awaitingCommit += frameToken
        boundedPut(frames, frameToken, CanvasQualityFrame(frameToken, maxOf(old?.drawnAtNanos ?: drawnAtNanos, drawnAtNanos), panes,
            workloadId = old?.workloadId ?: currentWorkload["startedAtNanos"] as? Long,
            vsyncAtNanos = vsyncAtNanos ?: old?.vsyncAtNanos))
    }

    @Synchronized fun frameCommitted(frameToken: Long, atNanos: Long = clock()) {
        val frame = frames[frameToken] ?: return
        if (frame.committedAtNanos != null) return
        if (atNanos < frame.drawnAtNanos) return
        // The observation deadline must not depend on whether polling or this callback won.
        // Keep the late frame as evidence, but never upgrade a timed-out target to success.
        expire(atNanos)
        // Resolve the deferred layers first: a wait for the worker is this frame's UI time and must be in its
        // overhead snapshot below (PR-9B review), not added to frameCosts after the frame was stored.
        frame.panes.forEach { (it.layers as? DeferredLayerList)?.resolve(frameToken) }
        val committed = frame.copy(committedAtNanos = atNanos, measurementOverheadNanos = frameCosts[frameToken] ?: 0L)
        frames[frameToken] = committed
        awaitingCommit.remove(frameToken)
        awaitingCommit.retainAll(frames.keys)
        committed.panes.forEach { pane ->
            val shown = displayedPanes[pane.identity.ownerId]
            if (shown == null || frame.drawnAtNanos >= shown.drawnAtNanos) {
                displayedPanes[pane.identity.ownerId] = DisplayedPane(frameToken, frame.drawnAtNanos, atNanos, pane)
            }
        }
        committed.panes.forEach { pane ->
            val cold = activeColdView(pane.identity.ownerId) ?: return@forEach
            val registered = identities[pane.identity.ownerId] ?: return@forEach
            // Same view and content as registered, which a pending cold view's target always is (updateIdentity
            // sets it on every registration; Phase 9 §5): a demand revision that moved on after this frame
            // republishes a demand and draws nothing when no pixel changes, so the frame that shows it never
            // commits until the next real render (Phase 8B §8.3, Phase 9 §5.1).
            if (cold["status"] != "pending" || !registered.sameViewAndContent(pane.identity)) return@forEach
            if (frame.drawnAtNanos < (cold["requestedAtNanos"] as Long)) return@forEach
            if (cold["firstContentFrameAtNanos"] == null && pane.layers.any { it.contentValid && it.highArea + it.nearHighArea + it.lowArea > 0 }) {
                cold["firstContentFrameAtNanos"] = atNanos
            }
            if (pane.layers.any { it.applicability == "unknown" || it.missingArea > 0 || !it.contentValid }) cold["missingUntilNanos"] = atNanos
            else if (cold["firstNoMissingFrameAtNanos"] == null && pane.layers.any { it.applicability == "applicable" }) cold["firstNoMissingFrameAtNanos"] = atNanos
            if (pane.complete) {
                cold["completionBasis"] = if (pane.identity == registered) "exact" else "demand-revision-only"
                cold["registeredTarget"] = registered.asMap()
                // The target is the identity the completing frame showed, so the record stays self-consistent.
                cold["target"] = pane.identity.asMap()
                cold["firstJointHighFrameAtNanos"] = atNanos
                cold["frameToken"] = frameToken
                cold["status"] = "completed"
                cold["terminalAtNanos"] = atNanos
            }
        }
        for (stop in stops.values.filter { it.status == "pending" }) {
            val matching = committed.panes.associateBy { it.identity.ownerId }
            val targetPane = matching[stop.target.ownerId]
            stop.progress = mapOf("frameToken" to frameToken, "panes" to committed.panes.map { it.asMap() })
            if (targetPane?.identity == stop.target && frame.drawnAtNanos >= stop.stoppedAtNanos) {
                if (stop.firstContentFrameAtNanos == null && targetPane.layers.any { it.contentValid && it.highArea + it.nearHighArea + it.lowArea > 0 }) stop.firstContentFrameAtNanos = atNanos
                if (targetPane.layers.any { it.applicability == "unknown" || it.missingArea > 0 || !it.contentValid }) stop.missingUntilNanos = atNanos
                else if (stop.firstNoMissingFrameAtNanos == null) stop.firstNoMissingFrameAtNanos = atNanos
            }
            if (stop.demandPublishedAtNanos == null || frame.drawnAtNanos < (stop.demandPublishedAtNanos ?: Long.MAX_VALUE) ||
                targetPane?.identity != stop.target || stop.expectedOwners != identities.keys.toSet()) continue
            val allPanes = stop.expectedOwners.all { owner ->
                val pane = matching[owner]
                pane != null && pane.identity == identities[owner] && pane.identity == stop.expectedTargets[owner] && pane.complete
            }
            if (!allPanes) continue
            stop.status = "completed"
            stop.completion = "frame-after-final-demand"
            stop.terminalAtNanos = atNanos
            stop.frameCommittedAtNanos = atNanos
            stop.frameToken = frameToken
        }
        stops.values.filter { it.status == "pending" }.forEach(::completeIfDisplayed)
        expire(atNanos)
    }

    @Synchronized fun expire(atNanos: Long = clock()) {
        stops.values.filter { it.status == "pending" && atNanos - it.stoppedAtNanos >= timeoutNanos }.forEach {
            terminate(it, "timeout", "no-current-joint-high-frame-commit", atNanos)
        }
        coldViews.values.filter { it["status"] == "pending" && atNanos - (it["requestedAtNanos"] as Long) >= timeoutNanos }.forEach {
            it["status"] = "timeout"; it["terminalAtNanos"] = atNanos; it["failureReason"] = "no-current-pane-high-frame-commit"
        }
    }

    @Synchronized fun task(layer: String, ownerId: String, demandRevision: Long, taskId: Long, stage: String,
                            timestampNanos: Long = clock(), failureReason: String? = null, bytes: Long? = null, workClass: String? = null,
                            evidence: Map<String, Any?> = emptyMap()) {
        boundedAdd(tasks, evidence + mapOf("layer" to layer, "ownerId" to ownerId, "demandRevision" to demandRevision,
            "taskId" to taskId, "stage" to stage, "timestampNanos" to timestampNanos,
            "failureReason" to failureReason, "bytes" to bytes, "workClass" to workClass))
    }

    /** One finished [PageDemandProbe] pass. Its own overflow count keeps the contract's [overflowCount] at zero. */
    @Synchronized fun pageDemand(value: Map<String, Any?>) {
        if (pageDemands.size >= MAX_PAGE_DEMANDS) { pageDemands.removeFirst(); pageDemandOverflowCount++ }
        pageDemands.addLast(value)
    }

    /** One [RenderResidencyProbe] event. Its own overflow count keeps the contract's [overflowCount] at zero. */
    @Synchronized fun residency(value: Map<String, Any?>) {
        if (residencyEvents.size >= MAX_RESIDENCY_EVENTS) { residencyEvents.removeFirst(); residencyOverflowCount++ }
        residencyEvents.addLast(value)
    }

    @Synchronized fun workload(value: Map<String, Any?>) {
        cacheState = value["cacheState"] as? String ?: "first-open"
        currentWorkload = value
        boundedAdd(workloads, value)
    }
    @Synchronized fun workloadCompleted(value: Map<String, Any?>) {
        // An outer pane/open workload can finish after nested inputs caused checkpoints. Publish
        // its terminal update without changing which workload owns subsequent draws or inputs.
        if (workloads.none { it["startedAtNanos"] == value["startedAtNanos"] }) boundedAdd(workloads, value.toMap())
    }
    @Synchronized fun annotatePending(ownerId: String, reason: String) {
        stops.values.filter { it.status == "pending" && it.target.ownerId == ownerId }.forEach { it.failureReason = reason }
    }

    @Synchronized fun cost(nanos: Long, frameToken: Long? = null, kind: String = "aggregation") {
        sampleCount++
        totalCostNanos += nanos.coerceAtLeast(0L)
        maxCostNanos = maxOf(maxCostNanos, nanos)
        if (frameToken != null) boundedPut(frameCosts, frameToken, (frameCosts[frameToken] ?: 0L) + nanos.coerceAtLeast(0L))
        val stats = costsByKind.getOrPut(kind) { LongArray(3) }
        stats[0]++; stats[1] += nanos.coerceAtLeast(0L); stats[2] = maxOf(stats[2], nanos)
        peakRetainedBytesEstimate = maxOf(peakRetainedBytesEstimate, frames.size * 2048L + stops.size * 1024L + tasks.size * 256L)
    }
    @Synchronized fun noteOverflow() { overflowCount++ }
    @Synchronized fun evidenceOverflowCount() = overflowCount

    @Synchronized fun latestStop(ownerId: String) = stops.values.lastOrNull { it.target.ownerId == ownerId }?.copy()
    @Synchronized fun stop(id: Long) = stops[id]?.let { it.copy(publicationStages = LinkedHashMap(it.publicationStages)) }
    @Synchronized fun hasPendingStops() = stops.values.any { it.status == "pending" }
    @Synchronized fun hasPendingMeasurements() = hasPendingStops() || coldViews.values.any { it["status"] == "pending" }
    /** The newest cold view (link) this workload requested for [ownerId]: its id and status. */
    @Synchronized fun latestColdView(workloadId: Long, ownerId: String): Pair<Long, String>? =
        coldViews.values.lastOrNull { it["workloadId"] == workloadId && it["ownerId"] == ownerId }?.let {
            (it["coldViewId"] as Long) to (it["status"] as String)
        }
    @Synchronized fun ownerIdentities() = identities.values.toList()
    /** A previous traversal cannot satisfy a newly requested profile work window. */
    @Synchronized fun jointHighFrameAfter(atNanos: Long, owners: Set<String>): Map<String, Any?>? {
        val frame = frames.values.lastOrNull { it.committedAtNanos != null } ?: return null
        if (owners.isEmpty() || frame.drawnAtNanos < atNanos || (frame.committedAtNanos ?: 0L) < atNanos ||
            !identities.keys.containsAll(owners)) return null
        if (owners.any { owner -> frame.panes.none { it.identity.ownerId == owner &&
                it.identity == identities[owner] && it.complete } }) return null
        return frame.asMap()
    }
    /** Lifecycle evidence is fresh, identity-exact and fully covered, but not a HIGH verdict. */
    @Synchronized fun jointContentFrameAfter(atNanos: Long, expected: List<Map<String, Any?>>): Map<String, Any?>? {
        val frame = frames.values.lastOrNull { it.committedAtNanos != null } ?: return null
        return frame.takeIf { contentFrameMatches(it, atNanos, expected) }?.asMap()
    }
    /** Why [jointContentFrameAfter] would reject the latest committed frame now (record-only; empty = accepted). */
    @Synchronized fun latestContentFrameRejections(atNanos: Long, expected: List<Map<String, Any?>>): Map<String, Any?> {
        val frame = frames.values.lastOrNull { it.committedAtNanos != null }
        return mapOf("atNanos" to clock(), "frameToken" to frame?.frameToken,
            "rejections" to (frame?.let { contentFrameRejections(it, atNanos, expected) } ?: mapOf("*" to "no-committed-frame")))
    }
    /** Every retained committed frame since [atNanos] that [jointContentFrameAfter] would accept, oldest first. */
    @Synchronized fun jointContentFramesSince(atNanos: Long, expected: List<Map<String, Any?>>): List<Map<String, Any?>> =
        frames.values.filter { it.committedAtNanos != null && contentFrameMatches(it, atNanos, expected) }.map { it.asMap() }
    /**
     * Every retained committed frame drawn since [atNanos], oldest first, accepted or not: `accepted` is what
     * [jointContentFramesSince] would decide, and each pane says whether its identity is still the current one.
     */
    @Synchronized fun committedFramesSince(atNanos: Long, expected: List<Map<String, Any?>>): List<Map<String, Any?>> =
        frames.values.filter { it.committedAtNanos != null && it.drawnAtNanos >= atNanos }.map { frame ->
            val rejections = contentFrameRejections(frame, atNanos, expected)
            frame.asMap() + mapOf("accepted" to rejections.isEmpty(), "rejections" to rejections,
                "currentIdentityOwners" to frame.panes.filter { it.identity == identities[it.identity.ownerId] }
                    .map { it.identity.ownerId },
                "identityDiffs" to frame.panes.mapNotNull { pane ->
                    identities[pane.identity.ownerId]?.takeIf { it != pane.identity }
                        ?.let { pane.identity.ownerId to identityDiff(pane.identity, it) }
                }.toMap())
        }
    private fun contentFrameMatches(frame: CanvasQualityFrame, atNanos: Long, expected: List<Map<String, Any?>>): Boolean =
        contentFrameRejections(frame, atNanos, expected).isEmpty()
    /** Expected owner -> the first rule its pane fails; "*" when the frame itself is ineligible. Empty = accepted. */
    private fun contentFrameRejections(frame: CanvasQualityFrame, atNanos: Long, expected: List<Map<String, Any?>>): Map<String, String> {
        if (expected.isEmpty() || expected.map { it["ownerId"] }.toSet().size != expected.size) return mapOf("*" to "expected-invalid")
        if (frame.drawnAtNanos < atNanos) return mapOf("*" to "drawn-before")
        if ((frame.committedAtNanos ?: 0L) < frame.drawnAtNanos) return mapOf("*" to "not-committed")
        return expected.mapNotNull { item ->
            val owner = item["ownerId"].toString()
            val panes = frame.panes.filter { it.identity.ownerId == item["ownerId"] }
            val reasons = panes.map { pane ->
                val identity = pane.identity
                when {
                    !identity.valid -> "identity-invalid"
                    identity != identities[identity.ownerId] -> "identity-not-current"
                    identity.noteId != item["noteId"] || identity.branchId != item["branchId"] -> "note-or-branch-mismatch"
                    identity.contentRevision != item["contentRevision"] ->
                        "content-revision-mismatch:${identity.contentRevision}!=${item["contentRevision"]}"
                    pane.layers.size != 2 || pane.layers.map { it.layer }.toSet() != setOf("pdf", "ink") -> "layers-incomplete"
                    !pane.layers.all { it.contentCovered } -> "content-not-covered"
                    else -> null
                }
            }
            when {
                panes.isEmpty() -> owner to "pane-missing"
                reasons.any { it == null } -> null
                else -> owner to reasons.first()!!
            }
        }.toMap()
    }
    private fun identityDiff(from: CanvasMeasurementIdentity, to: CanvasMeasurementIdentity): Map<String, Any?> {
        val a = from.asMap(); val b = to.asMap()
        return b.filter { (key, value) -> a[key] != value }.mapValues { (key, value) -> listOf(a[key], value) }
    }
    @Synchronized fun jointHighComplete(): Boolean = frames.values.lastOrNull { it.committedAtNanos != null }?.let { frame ->
        identities.isNotEmpty() && identities.all { (owner, identity) -> frame.panes.any { it.identity.ownerId == owner && it.identity == identity && it.complete } }
    } == true
    /**
     * What the newest committed frame shows against what is registered now: "exact" (same identity),
     * "demand-revision-only" (same view and content; only a demand revision moved on after the frame,
     * which republishes a demand and draws nothing when no pixel changes), or "unsettled".
     */
    @Synchronized fun jointHighSettleBasis(sinceNanos: Long? = null): String {
        val frame = frames.values.lastOrNull { it.committedAtNanos != null } ?: return "unsettled"
        // With [sinceNanos], a frame drawn before it (e.g. before a measurement cache clear) proves nothing.
        if (sinceNanos != null && frame.drawnAtNanos < sinceNanos) return "unsettled"
        if (identities.isEmpty()) return "unsettled"
        var exact = true
        for ((owner, identity) in identities) {
            val pane = frame.panes.firstOrNull { it.identity.ownerId == owner && it.identity.sameViewAndContent(identity) && it.complete }
                ?: return "unsettled"
            if (pane.identity != identity) exact = false
        }
        return if (exact) "exact" else "demand-revision-only"
    }
    /** Visual settle for workloads that wait for an open or a repair: [jointHighComplete] without the demand-revision-only gap. */
    @Synchronized fun jointHighSettled(sinceNanos: Long? = null): Boolean = jointHighSettleBasis(sinceNanos) != "unsettled"

    /** First "transition-finished" task of [ownerId] stamped at or after [atNanos] (the bounded-mutation repair ended), or null. */
    /**
     * Earliest `transition-finished` of [ownerId] stamped at or after [atNanos]. Stamps are taken before the recorder
     * lock on several threads, so append order is only roughly time order: the newest-first scan stops only once it
     * is [TASK_ORDER_SLACK_NANOS] older than [atNanos], not at the first older stamp.
     */
    @Synchronized fun transitionFinishedSince(ownerId: String, atNanos: Long): Long? {
        var earliest: Long? = null
        for (i in tasks.indices.reversed()) {
            val t = tasks[i]
            val at = t["timestampNanos"] as? Long ?: continue
            if (at < atNanos - TASK_ORDER_SLACK_NANOS) break
            if (at >= atNanos && t["stage"] == "transition-finished" && t["ownerId"] == ownerId &&
                (earliest == null || at < earliest)) earliest = at
        }
        return earliest
    }

    @Synchronized fun snapshot(): Map<String, Any?> {
        expire()
        return linkedMapOf(
            "schemaVersion" to 2, "fixtureVersion" to "joint-v1", "trajectoryVersion" to "input-v1",
            "thresholdVersion" to "baseline-v1", "nearHighBoundary" to "exclusive-0.9", "clock" to "elapsedRealtimeNanos",
            "completionSignal" to "frameCommit", "frameCommitBinding" to CanvasFrameCommitBinding.VERSION,
            "minimumStopSamples" to 20,
            "thresholds" to mapOf("ordinaryHighFraction" to .995, "nearHighFraction" to .995,
                "stopP95Nanos" to 100_000_000L, "stopMaxNanos" to 200_000_000L,
                "coldFirstContentMaxNanos" to 1_000_000_000L, "coldJointHighMaxNanos" to 2_000_000_000L,
                "coldMissingMaxNanos" to 1_000_000_000L),
            "stops" to stops.values.map { it.asMap() }, "frames" to frames.values.map { it.asMap() },
            "tasks" to tasks.toList(), "workloads" to workloads.toList(), "overflowCount" to overflowCount,
            "coldViews" to coldViews.values.map { it.toMap() },
            "pageDemands" to pageDemands.toList(), "pageDemandOverflowCount" to pageDemandOverflowCount,
            "residencyEvents" to residencyEvents.toList(), "residencyOverflowCount" to residencyOverflowCount,
            "renderDispatchCounts" to renderDispatchCounts.toMap(),
            "measurementCost" to mapOf("sampleCount" to sampleCount, "totalNanos" to totalCostNanos,
                "maxNanos" to maxCostNanos, "retainedBytesEstimate" to
                    (frames.values.sumOf { 128L + it.panes.sumOf { pane -> 256L + pane.layers.size * 256L } } +
                         stops.size * 1024L + tasks.size * 192L),
                "peakRetainedBytesEstimate" to peakRetainedBytesEstimate,
                "scope" to "instrumented-code-time;not-total-draw-time;retained-bytes-estimate-not-heap-size",
                "byKind" to costsByKind.mapValues { (_, stats) -> mapOf("count" to stats[0], "totalNanos" to stats[1], "maxNanos" to stats[2]) }),
        )
    }

    /** Checkpoint off the draw path, then release exported evidence. Pending targets remain live. */
    @Synchronized fun exportSegment(): Map<String, Any?> {
        val result = snapshot()
        stops.entries.removeAll { it.value.status != "pending" }
        coldViews.entries.removeAll { it.value["status"] != "pending" }
        activeColdViews.entries.removeAll { it.value !in coldViews }
        val lastCommitted = frames.values.lastOrNull { it.committedAtNanos != null }?.frameToken
        val pendingTokens = stops.values.mapNotNull { it.progress["frameToken"] as? Long }.toSet()
        val awaitingCommit = frames.values.filter { it.committedAtNanos == null }.map { it.frameToken }
        frames.keys.retainAll(pendingTokens + listOfNotNull(lastCommitted) + awaitingCommit)
        frameCosts.keys.retainAll(frames.keys)
        tasks.clear()
        pageDemands.clear()
        residencyEvents.clear()
        workloads.clear()
        // The current mutable workload may still receive its observed content sample.
        if (currentWorkload.isNotEmpty()) workloads.addLast(currentWorkload)
        return result
    }

    private fun terminateOwner(ownerId: String, status: String, reason: String, supersededBy: List<String>? = null) {
        stops.values.filter { it.status == "pending" && it.target.ownerId == ownerId }.forEach {
            terminate(it, status, reason, clock(), supersededBy)
        }
    }
    private fun activeColdView(ownerId: String) = activeColdViews[ownerId]?.let(coldViews::get)
    private fun terminateColdView(ownerId: String, status: String, reason: String, time: Long) {
        activeColdView(ownerId)?.takeIf { it["status"] == "pending" }?.let {
            it["status"] = status; it["terminalAtNanos"] = time; it["failureReason"] = reason
        }
    }
    private fun beginColdView(identity: CanvasMeasurementIdentity) {
        if (!identity.valid || cacheState == "warm-raster" || currentWorkload["noteId"] != identity.noteId) return
        val requested = currentWorkload["startedAtNanos"] as? Long ?: return
        val fixture = currentWorkload["fixtureId"] as? String ?: return
        val old = activeColdView(identity.ownerId)
        if (old?.get("workloadId") == requested && old["target"] == identity.asMap()) return
        terminateColdView(identity.ownerId, "superseded", "new-cold-target", clock())
        val id = ++nextColdViewId
        boundedPut(coldViews, id, linkedMapOf(
            "coldViewId" to id, "workloadId" to requested,
            "ownerId" to identity.ownerId, "paneId" to identity.paneId, "cacheState" to cacheState,
            "fixtureId" to fixture, "target" to identity.asMap(), "requestedAtNanos" to requested,
            "firstContentFrameAtNanos" to null, "firstNoMissingFrameAtNanos" to null,
            "firstJointHighFrameAtNanos" to null, "missingUntilNanos" to null,
            "frameToken" to null, "terminalAtNanos" to null, "failureReason" to null, "status" to "pending"))
        activeColdViews[identity.ownerId] = id
    }
    private fun terminate(stop: CanvasStopMeasurement, status: String, reason: String, time: Long,
        supersededBy: List<String>? = null) {
        stop.status = status
        stop.terminalAtNanos = time
        stop.failureReason = reason
        stop.supersededBy = supersededBy
    }
    private fun <T> boundedAdd(queue: ArrayDeque<T>, value: T) {
        if (queue.size >= capacity) { overflowCount++; queue.removeFirst() }
        queue.addLast(value)
    }
    private fun <K, V> boundedPut(map: MutableMap<K, V>, key: K, value: V) {
        if (key !in map && map.size >= capacity) { overflowCount++; map.remove(map.keys.first()) }
        map[key] = value
    }
}
