// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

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

enum class CanvasSceneLayerBand {
    Background,
    Content,
    InkHistory,
}

data class CanvasSceneLayerDescriptor(
    val stableResourceId: String,
    val kind: CanvasSceneLayerKind,
    val band: CanvasSceneLayerBand,
    val orderInBand: Long,
    val revision: Long,
    val contentId: Long? = null,
    val sourceIndex: Int? = null,
)

internal object CanvasSceneLayerOrder {
    val comparator: Comparator<CanvasSceneLayerDescriptor> =
        compareBy<CanvasSceneLayerDescriptor>({ it.band.ordinal }, { it.orderInBand }, { it.stableResourceId })

    fun ordered(layers: List<CanvasSceneLayerDescriptor>): List<CanvasSceneLayerDescriptor> {
        return layers.sortedWith(comparator)
    }

    fun hitTestOrder(layers: List<CanvasSceneLayerDescriptor>): List<CanvasSceneLayerDescriptor> {
        return ordered(layers).asReversed()
    }
}

/** Immutable runtime adapter consumed by every persistent canvas layer. */
data class CanvasSceneSnapshot(
    val noteId: Long,
    val branchId: String,
    val pageIds: List<Long>,
    val generation: CanvasSceneGeneration,
    val sceneContentRevision: Long,
    val contentRevision: CanvasSceneContentRevision,
    val viewport: CanvasSceneViewport,
    val layers: List<CanvasSceneLayerDescriptor>,
    val contentNodes: List<CanvasSceneLayerDescriptor>,
    val hitTestNodes: List<CanvasSceneLayerDescriptor>,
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
    val imagePreviewOverride: ImageObjectData? = null,
)

data class CanvasSceneInput(
    val noteId: Long,
    val branchId: String,
    val drawingData: DrawingData,
    val sceneContentRevision: Long,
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
    val imagePreviewOverride: ImageObjectData? = null,
)

/**
 * Owns runtime scene publication. During a gesture the last complete snapshot stays frozen and
 * only its presentation transform changes. The settled snapshot is then published atomically.
 */
internal class CanvasSceneCoordinator {
    private var nextGeneration = 1L
    private var published: CanvasSceneSnapshot? = null
    private var publishedDebugContentHash: Long? = null
    private var invalidationTick by mutableLongStateOf(0L)

    fun invalidateContent() {
        invalidationTick += 1L
    }

    fun currentGeneration(): Long = published?.generation?.value ?: 0L

    fun snapshot(input: CanvasSceneInput): CanvasSceneSnapshot {
        // This observable read makes non-Compose DrawingData mutations request a new publication.
        invalidationTick
        val current = published
        if (current != null && canReuseContent(current, input)) {
            verifyDebugContentRevision(input)
            CanvasPerformanceMetrics.recordSceneFastPath()
            if (input.isInteracting) {
                return current.copy(
                    viewport = current.viewport.copy(presentationTransform = input.viewportTransform),
                    isInteracting = true,
                )
            }

            if (sameViewport(current.viewport, input) && !current.isInteracting) {
                return current
            }

            val updated = current.copy(
                generation = CanvasSceneGeneration(nextGeneration),
                viewport = CanvasSceneViewport(
                    transform = input.viewportTransform,
                    documentRect = RectF(input.viewportRect),
                    viewportSize = input.canvasDimensions,
                    presentationTransform = null,
                ),
                isInteracting = false,
            )
            nextGeneration += 1L
            published = updated
            return updated
        }

        val candidate = buildSnapshot(input, CanvasSceneGeneration(nextGeneration))
        val updated = if (input.isInteracting && current != null && sameDocument(current, input)) {
            candidate.copy(
                viewport = current.viewport.copy(presentationTransform = input.viewportTransform),
                isInteracting = true,
            )
        } else candidate
        nextGeneration += 1L
        published = updated
        publishedDebugContentHash = debugContentHash(input)
        return updated
    }

    private fun buildSnapshot(input: CanvasSceneInput, generation: CanvasSceneGeneration): CanvasSceneSnapshot {
        CanvasPerformanceMetrics.recordSceneFullBuild()
        val pageContents = input.pageContents.toList()
        val imageObjects = input.imageObjects.map { image ->
            input.imagePreviewOverride?.takeIf { it.id == image.id } ?: image
        }
        val mathWidgets = input.mathWidgets.toList()
        val pageIds = input.pageLayout?.orderedPageSpecs()?.map { it.pageId }
            ?: pageContents.map { it.pageId }
        val revisions = CanvasSceneContentRevision(
            drawing = input.drawingData.contentRevision,
            images = stableListRevision(imageObjects),
            math = stableMathListRevision(mathWidgets),
            pageBackground = stableListRevision(pageContents),
            layout = combineRevision(input.layoutRevision, input.pageLayout?.renderSignature?.toLong() ?: 0L),
        )
        val resourcePrefix = "note:${input.noteId}:branch:${input.branchId}"
        val hasPdf = input.pageLayout?.hasPdfContent == true
        CanvasPerformanceMetrics.recordContentSort()
        val layers = CanvasSceneLayerOrder.ordered(buildList {
            add(
                CanvasSceneLayerDescriptor(
                    stableResourceId = "$resourcePrefix:background",
                    kind = CanvasSceneLayerKind.PageBackground,
                    band = CanvasSceneLayerBand.Background,
                    orderInBand = 0L,
                    revision = revisions.pageBackground,
                )
            )
            if (hasPdf) {
                add(
                    CanvasSceneLayerDescriptor(
                        stableResourceId = "$resourcePrefix:pdf",
                        kind = CanvasSceneLayerKind.Pdf,
                        band = CanvasSceneLayerBand.Background,
                        orderInBand = 1L,
                        revision = revisions.pageBackground,
                    )
                )
            }
            imageObjects.forEachIndexed { index, image ->
                add(
                    CanvasSceneLayerDescriptor(
                        stableResourceId = "$resourcePrefix:image:${image.id}",
                        kind = CanvasSceneLayerKind.Image,
                        band = CanvasSceneLayerBand.Content,
                        orderInBand = index.toLong(),
                        revision = image.hashCode().toLong(),
                        contentId = image.id,
                        sourceIndex = index,
                    )
                )
            }
            mathWidgets.forEachIndexed { index, widget ->
                add(
                    CanvasSceneLayerDescriptor(
                        stableResourceId = "$resourcePrefix:${widget.stableSceneResourceId()}",
                        kind = CanvasSceneLayerKind.Math,
                        band = CanvasSceneLayerBand.Content,
                        orderInBand = imageObjects.size.toLong() + index,
                        revision = stableMathWidgetRevision(widget),
                        contentId = widget.id.takeIf { it != 0L },
                        sourceIndex = index,
                    )
                )
            }
            add(
                CanvasSceneLayerDescriptor(
                    stableResourceId = "$resourcePrefix:ink",
                    kind = CanvasSceneLayerKind.InkHistory,
                    band = CanvasSceneLayerBand.InkHistory,
                    orderInBand = 0L,
                    revision = revisions.drawing,
                )
            )
        })
        val contentNodes = layers.filter { it.band == CanvasSceneLayerBand.Content }
        return CanvasSceneSnapshot(
            noteId = input.noteId,
            branchId = input.branchId,
            pageIds = pageIds,
            generation = generation,
            sceneContentRevision = input.sceneContentRevision,
            contentRevision = revisions,
            viewport = CanvasSceneViewport(
                transform = input.viewportTransform,
                documentRect = RectF(input.viewportRect),
                viewportSize = input.canvasDimensions,
                presentationTransform = null,
            ),
            layers = layers,
            contentNodes = contentNodes,
            hitTestNodes = contentNodes.asReversed(),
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
            imagePreviewOverride = input.imagePreviewOverride,
        )
    }

    private fun sameDocument(snapshot: CanvasSceneSnapshot, input: CanvasSceneInput): Boolean {
        return snapshot.noteId == input.noteId && snapshot.branchId == input.branchId
    }

    private fun canReuseContent(snapshot: CanvasSceneSnapshot, input: CanvasSceneInput): Boolean {
        return sameDocument(snapshot, input) &&
            snapshot.imagePreviewOverride == input.imagePreviewOverride &&
            snapshot.sceneContentRevision == input.sceneContentRevision &&
            snapshot.drawingData === input.drawingData &&
            snapshot.contentRevision.drawing == input.drawingData.contentRevision &&
            snapshot.canvasConfig == input.canvasConfig &&
            snapshot.pageLayout === input.pageLayout &&
            snapshot.pageGapPx == input.pageGapPx &&
            snapshot.noteContentFileStore === input.noteContentFileStore
    }

    private fun sameViewport(viewport: CanvasSceneViewport, input: CanvasSceneInput): Boolean {
        return viewport.transform == input.viewportTransform &&
            sameRect(viewport.documentRect, input.viewportRect) &&
            viewport.viewportSize == input.canvasDimensions &&
            viewport.presentationTransform == null
    }

    private fun verifyDebugContentRevision(input: CanvasSceneInput) {
        if (!BuildConfig.DEBUG) return
        val actualHash = debugContentHash(input)
        check(actualHash == publishedDebugContentHash) {
            "Canvas content changed without sceneContentRevision advancing " +
                "noteId=${input.noteId} branchId=${input.branchId} revision=${input.sceneContentRevision}"
        }
    }

    private fun debugContentHash(input: CanvasSceneInput): Long? {
        if (!BuildConfig.DEBUG) return null
        var revision = input.noteId
        revision = combineRevision(revision, input.branchId.hashCode().toLong())
        revision = combineRevision(revision, synchronized(input.drawingData.lock) {
            stableListRevision(input.drawingData.strokes)
        })
        revision = combineRevision(revision, stableListRevision(input.pageContents))
        revision = combineRevision(revision, stableListRevision(input.imageObjects))
        revision = combineRevision(revision, stableMathListRevision(input.mathWidgets))
        revision = combineRevision(revision, input.layoutRevision)
        revision = combineRevision(revision, input.pageLayout?.renderSignature?.toLong() ?: 0L)
        revision = combineRevision(revision, input.canvasConfig.hashCode().toLong())
        revision = combineRevision(revision, input.pageGapPx.toBits().toLong())
        return revision
    }

    private fun stableListRevision(values: List<*>): Long {
        var revision = 1_125_899_906_842_597L
        values.forEach { value -> revision = combineRevision(revision, value.hashCode().toLong()) }
        return revision
    }

    private fun stableMathListRevision(widgets: List<MathWidget>): Long {
        var revision = 1_125_899_906_842_597L
        widgets.forEach { widget -> revision = combineRevision(revision, stableMathWidgetRevision(widget)) }
        return revision
    }

    private fun stableMathWidgetRevision(widget: MathWidget): Long {
        val platformHash = try {
            widget.hashCode().toLong()
        } catch (_: RuntimeException) {
            null
        }
        if (platformHash != null) return platformHash

        var revision = widget.id
        revision = combineRevision(revision, widget.bounds.left.toBits().toLong())
        revision = combineRevision(revision, widget.bounds.top.toBits().toLong())
        revision = combineRevision(revision, widget.bounds.right.toBits().toLong())
        revision = combineRevision(revision, widget.bounds.bottom.toBits().toLong())
        revision = combineRevision(revision, widget.rotationDegrees.toBits().toLong())
        revision = combineRevision(revision, widget.geoObjects.size.toLong())
        revision = combineRevision(revision, widget.pageIndex.toLong())
        revision = combineRevision(revision, widget.notePageId ?: 0L)
        revision = combineRevision(revision, widget.workspaceId ?: 0L)
        revision = combineRevision(revision, widget.workspacePageId ?: 0L)
        revision = combineRevision(revision, widget.storageRole.ordinal.toLong())
        revision = combineRevision(revision, widget.interactionMode.ordinal.toLong())
        return revision
    }

    private fun sameRect(left: RectF, right: RectF): Boolean {
        return left.left == right.left && left.top == right.top &&
            left.right == right.right && left.bottom == right.bottom
    }

    private fun combineRevision(left: Long, right: Long): Long = (left * 31L) xor right

    private fun MathWidget.stableSceneResourceId(): String {
        if (id != 0L) return "math:$id"
        return "math:legacy:${storageRole.name}:${workspaceId ?: 0L}:${workspacePageId ?: 0L}:" +
            "${notePageId ?: 0L}:${bounds.left.toBits()}:${bounds.top.toBits()}:" +
            "${bounds.right.toBits()}:${bounds.bottom.toBits()}"
    }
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
