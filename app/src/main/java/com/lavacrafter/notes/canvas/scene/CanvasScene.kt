package com.lavacrafter.notes.canvas.scene

import android.graphics.RectF
import android.util.Log
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout

@JvmInline
value class CanvasSceneGeneration(val value: Long)

data class CanvasSceneViewport(
    val transform: CanvasViewportTransform,
    val documentRect: RectF,
    val viewportSize: Size?,
    val presentationTransform: CanvasViewportTransform?,
)

data class CanvasSceneContentRevision(
    val drawing: Long,
    val images: Long,
    val math: Long,
    val pageBackground: Long,
    val layout: Long,
)

enum class CanvasSceneLayerKind {
    PageBackground,
    Pdf,
    InkHistory,
    Image,
    Math,
}

data class CanvasSceneLayerDescriptor(
    val stableResourceId: String,
    val kind: CanvasSceneLayerKind,
    val revision: Long,
)

/** Immutable runtime adapter consumed by every persistent canvas layer. */
data class CanvasSceneSnapshot(
    val noteId: Long,
    val branchId: String,
    val pageIds: List<Long>,
    val generation: CanvasSceneGeneration,
    val contentRevision: CanvasSceneContentRevision,
    val viewport: CanvasSceneViewport,
    val layers: List<CanvasSceneLayerDescriptor>,
    val drawingData: DrawingData,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size?,
    val pageLayout: PageLayout?,
    val pageGapPx: Float,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val mathWidgets: List<MathWidget>,
    val noteContentFileStore: NoteContentFileStore?,
    val isInteracting: Boolean,
)

data class CanvasSceneInput(
    val noteId: Long,
    val branchId: String,
    val drawingData: DrawingData,
    val layoutRevision: Long,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size?,
    val pageLayout: PageLayout?,
    val pageGapPx: Float,
    val pageContents: List<PageContentData>,
    val imageObjects: List<ImageObjectData>,
    val mathWidgets: List<MathWidget>,
    val noteContentFileStore: NoteContentFileStore?,
    val viewportTransform: CanvasViewportTransform,
    val viewportRect: RectF,
    val isInteracting: Boolean,
)

/**
 * Owns runtime scene publication. During a gesture the last complete snapshot stays frozen and
 * only its presentation transform changes. The settled snapshot is then published atomically.
 */
internal class CanvasSceneCoordinator {
    private var nextGeneration = 1L
    private var published: CanvasSceneSnapshot? = null
    private var invalidationTick by mutableLongStateOf(0L)

    fun invalidateContent() {
        invalidationTick += 1L
    }

    fun currentGeneration(): Long = published?.generation?.value ?: 0L

    fun snapshot(input: CanvasSceneInput): CanvasSceneSnapshot {
        // This observable read makes non-Compose DrawingData mutations request a new publication.
        invalidationTick
        val current = published
        if (input.isInteracting && current != null && sameDocument(current, input)) {
            return current.copy(
                viewport = current.viewport.copy(presentationTransform = input.viewportTransform),
                isInteracting = true,
            )
        }

        val candidate = buildSnapshot(input, CanvasSceneGeneration(nextGeneration))
        if (current != null && samePublication(current, candidate) && !current.isInteracting) {
            return current
        }
        nextGeneration += 1L
        published = candidate
        return candidate
    }

    private fun buildSnapshot(input: CanvasSceneInput, generation: CanvasSceneGeneration): CanvasSceneSnapshot {
        val pageContents = input.pageContents.toList()
        val imageObjects = input.imageObjects.toList()
        val mathWidgets = input.mathWidgets.toList()
        val pageIds = input.pageLayout?.orderedPageSpecs()?.map { it.pageId }
            ?: pageContents.map { it.pageId }
        val revisions = CanvasSceneContentRevision(
            drawing = input.drawingData.contentRevision,
            images = stableListRevision(imageObjects),
            math = stableListRevision(mathWidgets),
            pageBackground = stableListRevision(pageContents),
            layout = combineRevision(input.layoutRevision, input.pageLayout?.renderSignature?.toLong() ?: 0L),
        )
        val resourcePrefix = "note:${input.noteId}:branch:${input.branchId}"
        val hasPdf = input.pageLayout?.hasPdfContent == true
        return CanvasSceneSnapshot(
            noteId = input.noteId,
            branchId = input.branchId,
            pageIds = pageIds,
            generation = generation,
            contentRevision = revisions,
            viewport = CanvasSceneViewport(
                transform = input.viewportTransform,
                documentRect = RectF(input.viewportRect),
                viewportSize = input.canvasDimensions,
                presentationTransform = null,
            ),
            layers = buildList {
                add(CanvasSceneLayerDescriptor("$resourcePrefix:background", CanvasSceneLayerKind.PageBackground, revisions.pageBackground))
                if (hasPdf) add(CanvasSceneLayerDescriptor("$resourcePrefix:pdf", CanvasSceneLayerKind.Pdf, revisions.pageBackground))
                add(CanvasSceneLayerDescriptor("$resourcePrefix:ink", CanvasSceneLayerKind.InkHistory, revisions.drawing))
                add(CanvasSceneLayerDescriptor("$resourcePrefix:image", CanvasSceneLayerKind.Image, revisions.images))
                add(CanvasSceneLayerDescriptor("$resourcePrefix:math", CanvasSceneLayerKind.Math, revisions.math))
            },
            drawingData = input.drawingData,
            canvasConfig = input.canvasConfig,
            canvasDimensions = input.canvasDimensions,
            pageLayout = input.pageLayout,
            pageGapPx = input.pageGapPx,
            pageContents = pageContents,
            imageObjects = imageObjects,
            mathWidgets = mathWidgets,
            noteContentFileStore = input.noteContentFileStore,
            isInteracting = input.isInteracting,
        )
    }

    private fun sameDocument(snapshot: CanvasSceneSnapshot, input: CanvasSceneInput): Boolean {
        return snapshot.noteId == input.noteId && snapshot.branchId == input.branchId
    }

    private fun samePublication(left: CanvasSceneSnapshot, right: CanvasSceneSnapshot): Boolean {
        return left.noteId == right.noteId &&
            left.branchId == right.branchId &&
            left.pageIds == right.pageIds &&
            left.contentRevision == right.contentRevision &&
            left.viewport.transform == right.viewport.transform &&
            sameRect(left.viewport.documentRect, right.viewport.documentRect) &&
            left.viewport.viewportSize == right.viewport.viewportSize &&
            left.canvasConfig == right.canvasConfig &&
            left.pageGapPx == right.pageGapPx
    }

    private fun stableListRevision(values: List<*>): Long {
        var revision = 1_125_899_906_842_597L
        values.forEach { value -> revision = combineRevision(revision, value.hashCode().toLong()) }
        return revision
    }

    private fun sameRect(left: RectF, right: RectF): Boolean {
        return left.left == right.left && left.top == right.top &&
            left.right == right.right && left.bottom == right.bottom
    }

    private fun combineRevision(left: Long, right: Long): Long = (left * 31L) xor right
}

internal object CanvasSceneDiagnostics {
    private data class Consumption(
        val generation: Long,
        val frameBucket: Long,
    )

    private val consumed = LinkedHashMap<String, Consumption>()

    @Synchronized
    fun record(layer: String, snapshot: CanvasSceneSnapshot, cacheCoverage: String = "unknown") {
        if (!BuildConfig.DEBUG) return
        val timestampNanos = System.nanoTime()
        val frameBucket = timestampNanos / FRAME_BUCKET_NANOS
        consumed[layer] = Consumption(snapshot.generation.value, frameBucket)
        val sameFrame = consumed.filterValues { it.frameBucket == frameBucket }
        val generations = sameFrame.values.mapTo(linkedSetOf()) { it.generation }
        if (generations.size > 1) {
            Log.w(
                TAG,
                "scene-generation-mismatch frameBucket=$frameBucket consumed=${sameFrame.mapValues { it.value.generation }} viewport=${snapshot.viewport.documentRect} transform=${snapshot.viewport.presentationTransform} timestampNanos=$timestampNanos cacheCoverage=$cacheCoverage",
            )
        }
    }

    private const val TAG = "CanvasScene"
    private const val FRAME_BUCKET_NANOS = 8_333_333L
}
