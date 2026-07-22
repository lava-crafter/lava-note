package com.lavacrafter.notes.ink
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace

interface InkInputBackend {
    val name: String
    val displayName: String

    fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long)
    fun createInkBrush(brush: Brush): InkBrush

    fun startStroke(
        event: MotionEvent,
        brush: Brush,
        pageIndex: Int,
        pageBounds: RectF,
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
        postStrokeCorrectionEnabled: Boolean = false,
    ): Int
    fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int)
    fun finishStroke(id: Int, event: MotionEvent?): Stroke?
    fun cancelStroke(id: Int)

    fun allocateStrokeId(): Int
    fun ensureNextIdAtLeast(nextValue: Int)

    fun toStrokeData(stroke: Stroke): StrokeData
    fun buildStrokeFromData(strokeData: StrokeData): Stroke?
    fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float = 0f,
        translationY: Float = 0f
    ): Stroke?

    fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke?
    fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint> = emptyList(),
        strokeUnitLengthCm: Float = androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke

    fun buildStrokeFromInkStroke(
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke

    fun startInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        brush: InkBrush,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix
    ): InProgressStrokeId

    fun addToInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        strokeId: InProgressStrokeId,
        predictedEvent: MotionEvent? = null
    )

    fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId)
    fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent)
    fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke>
    fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>)
}

class AndroidxInkBackend(private val strokeManager: StrokeManager) : InkInputBackend {
    override val name: String = "androidx"
    override val displayName: String = "AndroidX Ink"

    override fun prepareInProgressView(view: InProgressStrokesView, handoffDebounceTimeMs: Long) {
        view.setBackgroundColor(Color.TRANSPARENT)
        view.handoffDebounceTimeMs = handoffDebounceTimeMs
    }

    override fun createInkBrush(brush: Brush): InkBrush {
        return strokeManager.createInkBrush(brush)
    }

    override fun startStroke(
        event: MotionEvent,
        brush: Brush,
        pageIndex: Int,
        pageBounds: RectF,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace,
        postStrokeCorrectionEnabled: Boolean,
    ): Int {
        return strokeManager.startStroke(
            event,
            brush,
            pageIndex,
            pageBounds,
            strokeUnitLengthCm,
            coordinateSpace,
            postStrokeCorrectionEnabled,
        )
    }

    override fun addToStroke(id: Int, event: MotionEvent, pointerIndex: Int) {
        strokeManager.addToStroke(id, event, pointerIndex)
    }

    override fun finishStroke(id: Int, event: MotionEvent?): Stroke? {
        return strokeManager.finishStroke(id, event)
    }

    override fun cancelStroke(id: Int) {
        strokeManager.cancelStroke(id)
    }

    override fun allocateStrokeId(): Int {
        return strokeManager.allocateStrokeId()
    }

    override fun ensureNextIdAtLeast(nextValue: Int) {
        strokeManager.ensureNextIdAtLeast(nextValue)
    }

    override fun toStrokeData(stroke: Stroke): StrokeData {
        return strokeManager.toStrokeData(stroke)
    }

    override fun buildStrokeFromData(strokeData: StrokeData): Stroke? {
        return strokeManager.buildStrokeFromData(strokeData)
    }

    override fun buildStrokeFromData(
        strokeData: StrokeData,
        strokeId: Int,
        translationX: Float,
        translationY: Float
    ): Stroke? {
        return strokeManager.buildStrokeFromData(strokeData, strokeId, translationX, translationY)
    }

    override fun buildStrokeFromPoints(
        strokeId: Int,
        brush: Brush,
        points: List<StrokePoint>,
        pageIndex: Int,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace,
    ): Stroke? {
        return strokeManager.buildStrokeFromPoints(strokeId, brush, points, pageIndex, strokeUnitLengthCm, coordinateSpace)
    }

    override fun buildStrokeFromInkStroke(
        strokeId: Int,
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        points: List<StrokePoint>,
        strokeUnitLengthCm: Float,
        coordinateSpace: StrokeCoordinateSpace,
    ): Stroke {
        return strokeManager.buildStrokeFromInkStroke(strokeId, brush, inkStroke, pageIndex, points, strokeUnitLengthCm, coordinateSpace)
    }

    override fun buildStrokeFromInkStroke(
        brush: Brush,
        inkStroke: InkStroke,
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
    ): Stroke {
        return strokeManager.buildStrokeFromInkStroke(brush, inkStroke, pageIndex, coordinateSpace)
    }

    override fun startInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        brush: InkBrush,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix
    ): InProgressStrokeId {
        return view.startStroke(event, pointerId, brush, motionEventToWorldMatrix, strokeToWorldMatrix)
    }

    override fun addToInkStroke(
        view: InProgressStrokesView,
        event: MotionEvent,
        pointerId: Int,
        strokeId: InProgressStrokeId,
        predictedEvent: MotionEvent?
    ) {
        if (predictedEvent != null) {
            view.addToStroke(event, pointerId, strokeId, predictedEvent)
        } else {
            view.addToStroke(event, pointerId, strokeId)
        }
    }

    override fun finishInkStroke(view: InProgressStrokesView, event: MotionEvent, pointerId: Int, strokeId: InProgressStrokeId) {
        view.finishStroke(event, pointerId, strokeId)
    }

    override fun cancelInkStroke(view: InProgressStrokesView, strokeId: InProgressStrokeId, event: MotionEvent) {
        view.cancelStroke(strokeId, event)
    }

    override fun getFinishedInkStrokes(view: InProgressStrokesView): Map<InProgressStrokeId, InkStroke> {
        return view.getFinishedStrokes()
    }

    override fun removeFinishedInkStrokes(view: InProgressStrokesView, ids: Set<InProgressStrokeId>) {
        view.removeFinishedStrokes(ids)
    }
}

object InkBackendFactory {
    private const val HISTORY_TILE_SIZE_PX = 512
    private const val HISTORY_CACHE_MIN_KB = 32 * 1024 // Stay within the unified render budget on lower-memory devices.
    private const val HISTORY_CACHE_MAX_KB = 320 * 1024 // Allow high-memory tablets to retain visible high plus same-page fallback ladders.
    // Temporarily disable the Samsung-specific history-tile presentation workaround.
    private const val SAMSUNG_HISTORY_TILE_PRESENTATION_QUIRK_ENABLED = false

    private data class SamsungHistoryTilePresentationQuirk(
        val publicDeviceName: String,
        val modelPrefixes: Set<String>,
    )

    // Android does not expose a stable, user-facing public device name for this
    // decision. Keep the quirk list organized by public device families, but
    // match on Build.MODEL prefixes for the corresponding Wi-Fi / cellular
    // variants observed around the EdgeTiles presentation issue.
    private val SAMSUNG_HISTORY_TILE_PRESENTATION_QUIRKS = listOf(
        SamsungHistoryTilePresentationQuirk(
            publicDeviceName = "Galaxy Tab S11",
            modelPrefixes = setOf("SM-X730", "SM-X736"),
        ),
        SamsungHistoryTilePresentationQuirk(
            publicDeviceName = "Galaxy Tab S11 Ultra",
            modelPrefixes = setOf("SM-X930", "SM-X936"),
        ),
        SamsungHistoryTilePresentationQuirk(
            publicDeviceName = "Galaxy Tab S10+",
            modelPrefixes = setOf("SM-X820", "SM-X826"),
        ),
        SamsungHistoryTilePresentationQuirk(
            publicDeviceName = "Galaxy Tab S10 Ultra",
            modelPrefixes = setOf("SM-X920", "SM-X926"),
        ),
        SamsungHistoryTilePresentationQuirk(
            publicDeviceName = "Galaxy Tab S10 FE+",
            modelPrefixes = setOf("SM-X620", "SM-X626"),
        ),
    )

    fun createInputBackend(strokeManager: StrokeManager): InkInputBackend {
        return AndroidxInkBackend(strokeManager)
    }

    internal fun resolveHistoryTilePresentationMode(
        manufacturer: String?,
        model: String?,
    ): TiledInkHistoryRenderer.PresentationMode {
        val normalizedManufacturer = manufacturer?.trim()?.uppercase()
        val normalizedModel = model?.trim()?.uppercase()
        val hasSamsungHistoryTilePresentationQuirk = SAMSUNG_HISTORY_TILE_PRESENTATION_QUIRK_ENABLED &&
            normalizedManufacturer == "SAMSUNG" &&
            normalizedModel != null &&
            SAMSUNG_HISTORY_TILE_PRESENTATION_QUIRKS.any { quirk ->
                quirk.modelPrefixes.any { prefix -> normalizedModel.startsWith(prefix) }
            }
        return if (hasSamsungHistoryTilePresentationQuirk) {
            TiledInkHistoryRenderer.PresentationMode.SAMSUNG_SAFE
        } else {
            TiledInkHistoryRenderer.PresentationMode.LEGACY
        }
    }

    fun createHistoryRenderer(context: Context): InkHistoryRenderer {
        val activityManager = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = activityManager?.memoryClass ?: 256
        val memoryClassKb = memoryClassMb * 1024
        val renderBudget = RenderMemoryCoordinator.resolveBudget(memoryClassMb)
        val rawCacheSizeKb = renderBudget.historyCacheBytes / 1024
        val cacheSizeKb = rawCacheSizeKb.coerceIn(HISTORY_CACHE_MIN_KB, HISTORY_CACHE_MAX_KB)
        val presentationMode = resolveHistoryTilePresentationMode(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
        )
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d(
                LONG_NOTE_INK_EXPERIMENT_TAG,
                "historyTileCacheConfig: memoryClassMb=$memoryClassMb memoryClassKb=$memoryClassKb unifiedRenderBudgetBytes=${renderBudget.totalBytes} pdfBudgetBytes=${renderBudget.pdfCacheBytes} historyBudgetBytes=${renderBudget.historyCacheBytes} scratchBudgetBytes=${renderBudget.historyScratchBytes} rawCacheSizeKb=$rawCacheSizeKb cacheSizeKb=$cacheSizeKb minCacheKb=$HISTORY_CACHE_MIN_KB maxCacheKb=$HISTORY_CACHE_MAX_KB tileSizePx=$HISTORY_TILE_SIZE_PX presentationMode=${presentationMode.logName} manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} sdk=${Build.VERSION.SDK_INT}",
            )
        }
        return RenderMemoryCoordinator.registerHistoryRenderer(
            TiledInkHistoryRenderer(
                delegate = AndroidxInkHistoryRenderer(),
                tileSizePx = HISTORY_TILE_SIZE_PX,
                maxCacheSizeKb = cacheSizeKb,
                scratchPoolMaxSizeBytes = renderBudget.historyScratchBytes,
                presentationMode = presentationMode,
            )
        )
    }

    fun createBackgroundOnlyHistoryRenderer(): InkHistoryRenderer = BackgroundOnlyHistoryRenderer()
}
