// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import java.io.Serializable

private const val DEFAULT_EMBED_WIDTH_FRACTION = 0.425f
private const val DEFAULT_EMBED_GRID_SPACING = 64f
private const val DEFAULT_MATH_WORKSPACE_PAGE_INDEX = 0
private const val DEFAULT_EMBED_BACKGROUND_COLOR = Color.WHITE

const val MATH_EMBED_RETURN_TARGET_STATE_KEY = "math_embed_return_target"
const val MATH_EMBED_RESULT_STATE_KEY = "math_embed_result"
const val MATH_EMBED_REFRESH_TOKEN_STATE_KEY = "math_embed_refresh_token"

data class MathEmbedReturnTarget(
    val noteId: Long,
    val branchId: String = "main",
    val notePageId: Long = 0L,
    val workspaceId: Long = DEFAULT_MATH_WORKSPACE_ID,
    val workspacePageId: Long = DEFAULT_MATH_WORKSPACE_PAGE_ID,
    /** Visual convenience for positioning only; never persisted as embed ownership. */
    val notePageIndex: Int = 0,
    val viewportCenterDocumentX: Float,
    val viewportCenterDocumentY: Float,
    val editingEmbedId: Long? = null,
    val targetContentViewportLeft: Float? = null,
    val targetContentViewportTop: Float? = null,
    val targetContentViewportRight: Float? = null,
    val targetContentViewportBottom: Float? = null,
) : Serializable {
    fun viewportCenterInDocument(): Offset = Offset(viewportCenterDocumentX, viewportCenterDocumentY)

    fun targetContentViewport(): RectF? {
        val left = targetContentViewportLeft ?: return null
        val top = targetContentViewportTop ?: return null
        val right = targetContentViewportRight ?: return null
        val bottom = targetContentViewportBottom ?: return null
        return rectOf(left, top, right, bottom)
    }
}

const val DEFAULT_MATH_WORKSPACE_ID = 1L
const val DEFAULT_MATH_WORKSPACE_PAGE_ID = 1L

fun MathEmbedReturnTarget.forMathPage(workspaceId: Long, pageId: Long): MathEmbedReturnTarget = copy(
    workspaceId = workspaceId,
    workspacePageId = pageId,
    editingEmbedId = null,
    targetContentViewportLeft = null,
    targetContentViewportTop = null,
    targetContentViewportRight = null,
    targetContentViewportBottom = null,
)

data class MathEmbedInsertPayload(
    val returnTarget: MathEmbedReturnTarget,
    val selectedRectLeft: Float,
    val selectedRectTop: Float,
    val selectedRectRight: Float,
    val selectedRectBottom: Float,
) : Serializable {
    fun selectedRect(): RectF {
        return rectOf(selectedRectLeft, selectedRectTop, selectedRectRight, selectedRectBottom)
    }
}


data class MathEmbedUpsertResult(
    val widgets: List<MathWidget>,
    val selectedWidgetId: Long,
)

fun notePageIndexToStoredMathPageIndex(notePageIndex: Int): Int {
    return notePageIndex.coerceAtLeast(0) + 1
}

fun MathWidget.isWorkspaceWidgetForMathPage(): Boolean {
    return storageRole == MathWidgetStorageRole.WORKSPACE ||
        (storageRole == MathWidgetStorageRole.LEGACY && pageIndex == DEFAULT_MATH_WORKSPACE_PAGE_INDEX)
}

fun MathWidget.isRenderableOnMainNote(): Boolean {
    return !isWorkspaceWidgetForMathPage()
}

fun MathWidget.notePageIndexForCanvas(): Int? {
    return when (storageRole) {
        MathWidgetStorageRole.WORKSPACE -> null
        MathWidgetStorageRole.NOTE_PAGE,
        MathWidgetStorageRole.EMBED -> (pageIndex - 1).takeIf { it >= 0 }
        MathWidgetStorageRole.LEGACY -> pageIndex
            .takeIf { it != DEFAULT_MATH_WORKSPACE_PAGE_INDEX }
            ?.coerceAtLeast(0)
    }
}

fun MathWidget.matchesCanvasNotePage(notePageIndex: Int): Boolean {
    return notePageIndexForCanvas() == notePageIndex.coerceAtLeast(0)
}

fun MathWidget.matchesCanvasNotePage(pageId: Long, notePageIndex: Int): Boolean {
    return notePageId?.let { it == pageId } ?: matchesCanvasNotePage(notePageIndex)
}

fun normalizeMathEmbedSelectionRect(start: Offset, end: Offset): RectF {
    return rectOf(
        minOf(start.x, end.x),
        minOf(start.y, end.y),
        maxOf(start.x, end.x),
        maxOf(start.y, end.y),
    )
}

fun collectWorkspaceGeoObjects(widgets: List<MathWidget>): List<GeoObject> {
    // An undefined construction shows nowhere, embeds included.
    return widgets.filter { it.isDefined }.flatMap { widget -> widget.geoObjects }
}

fun syncEmbedWidgetsWithWorkspace(
    widgets: List<MathWidget>,
    workspaceGeoObjects: List<GeoObject>,
): List<MathWidget> {
    return widgets.map { widget ->
        if (widget.storageRole == MathWidgetStorageRole.EMBED || widget.interactionMode == MathWidgetInteractionMode.EMBED) {
            widget.copy(
                geoObjects = workspaceGeoObjects,
                embedSourceMissing = false,
                embedDisplaySources = emptyList(),
            ).normalizedEmbedDisplay()
        } else {
            widget
        }
    }
}

fun syncEmbedWidgetsWithWorkspaceWidgets(
    widgets: List<MathWidget>,
    workspaceWidgets: List<MathWidget>,
): List<MathWidget> {
    return widgets.map { widget ->
        if (widget.isEmbedWidget()) {
            widget.withResolvedEmbedSource(workspaceWidgets)
        } else {
            widget
        }
    }
}

/**
 * [pages]: every existing math page of the note with its coordinate system, from the loader.
 * Embeds take their page's coordinate system and know that the page exists (an existing empty page
 * is not a missing source). Null keeps what each embed already has (callers without the pages,
 * re-resolving already loaded widgets).
 */
fun resolveMathEmbedWidgets(widgets: List<MathWidget>, pages: Map<Long, MathCoordinateSettings?>? = null): List<MathWidget> {
    val known = if (pages == null) widgets else widgets.map { widget ->
        if (!widget.isEmbedWidget()) widget else {
            val pageId = widget.workspacePageId
            widget.copy(embedCoordinates = pageId?.let(pages::get), embedSourcePageExists = pageId != null && pageId in pages)
        }
    }
    return resolveMathEmbedContent(known)
}

private fun resolveMathEmbedContent(widgets: List<MathWidget>): List<MathWidget> {
    val workspaceWidgets = widgets.filter { it.isWorkspaceWidgetForMathPage() }
    if (workspaceWidgets.isEmpty()) {
        return widgets.map { widget ->
            if (widget.isEmbedWidget() && widget.hasExplicitEmbedSource()) {
                widget.copy(
                    geoObjects = emptyList(),
                    embedSourceMissing = !widget.embedSourcePageExists,
                    embedDisplaySources = emptyList(),
                ).normalizedEmbedDisplay()
            } else {
                widget
            }
        }
    }
    return syncEmbedWidgetsWithWorkspaceWidgets(widgets, workspaceWidgets)
}

fun MathWidget.hasExplicitEmbedSource(): Boolean {
    return workspaceId != null && workspacePageId != null || embedSourceWorkspacePageIndex != null
}

private fun MathWidget.withResolvedEmbedSource(workspaceWidgets: List<MathWidget>): MathWidget {
    val explicitSource = hasExplicitEmbedSource()
    val sourceWidgets = workspaceWidgetsForEmbed(workspaceWidgets, this)
    if (explicitSource && sourceWidgets.isEmpty()) {
        return copy(
            geoObjects = emptyList(),
            embedSourceMissing = !embedSourcePageExists,
            embedDisplaySources = emptyList(),
        ).normalizedEmbedDisplay()
    }
    if (!explicitSource && sourceWidgets.isEmpty()) {
        return copy(embedSourceMissing = false).normalizedEmbedDisplay()
    }
    return copy(
        geoObjects = collectWorkspaceGeoObjects(sourceWidgets),
        workspaceId = workspaceId ?: sourceWidgets.firstOrNull()?.workspaceId,
        workspacePageId = workspacePageId ?: sourceWidgets.firstOrNull()?.workspacePageId,
        embedSourceWorkspacePageIndex = embedSourceWorkspacePageIndex ?: sourceWidgets.firstOrNull()?.pageIndex,
        embedSourceWidgetIds = embedSourceWidgetIds.ifEmpty { sourceWidgets.map { it.id }.filter { it > 0L } },
        embedSourceMissing = false,
        embedDisplaySources = sourceWidgets.toEmbedDisplaySources(),
    ).normalizedEmbedDisplay()
}

private fun List<MathWidget>.toEmbedDisplaySources(): List<MathEmbedDisplaySource> {
    return filter { it.isDefined }.map { source ->
        MathEmbedDisplaySource(
            widgetId = source.id,
            geoObjects = source.geoObjects,
            measurementDisplayMode = source.measurementDisplayMode,
            showMeasurements = source.showMeasurements,
            label = source.label,
            dependency = source.dependency,
        )
    }
}

private fun workspaceWidgetsForEmbed(
    workspaceWidgets: List<MathWidget>,
    embedWidget: MathWidget,
): List<MathWidget> {
    val workspacePageId = embedWidget.workspacePageId
    val pageScopedWidgets = if (workspacePageId != null) {
        workspaceWidgets.filter {
            it.workspaceId == embedWidget.workspaceId && it.workspacePageId == workspacePageId
        }
    } else {
        val workspacePageIndex = embedWidget.embedSourceWorkspacePageIndex
        if (workspacePageIndex != null) workspaceWidgets.filter { it.pageIndex == workspacePageIndex } else workspaceWidgets
    }
    return pageScopedWidgets
}

fun computeDefaultMathEmbedBounds(
    selectedRectInMathCoordinates: RectF,
    notePageRect: RectF,
    visibleDocumentRect: RectF,
    viewportCenterInDocument: Offset,
    widthFraction: Float = DEFAULT_EMBED_WIDTH_FRACTION,
): RectF {
    val safeSelectedWidth = rectWidth(selectedRectInMathCoordinates).coerceAtLeast(1f)
    val safeSelectedHeight = rectHeight(selectedRectInMathCoordinates).coerceAtLeast(1f)
    val aspectRatio = safeSelectedHeight / safeSelectedWidth
    val visibleRectOnPage = intersectionOrNull(notePageRect, visibleDocumentRect)
    val referenceWidth = if (visibleRectOnPage != null && rectWidth(visibleRectOnPage) > 0f) {
        rectWidth(visibleRectOnPage)
    } else {
        rectWidth(notePageRect)
    }
    val targetWidth = (referenceWidth * widthFraction)
        .coerceAtLeast(96f)
        .coerceAtMost(rectWidth(notePageRect).coerceAtLeast(96f) * 0.92f)
    val targetHeight = (targetWidth * aspectRatio)
        .coerceAtLeast(96f)
        .coerceAtMost(rectHeight(notePageRect).coerceAtLeast(96f) * 0.92f)
    val desiredLeft = viewportCenterInDocument.x - targetWidth * 0.5f
    val desiredTop = viewportCenterInDocument.y - targetHeight * 0.5f
    val clampedLeft = desiredLeft.coerceIn(notePageRect.left, notePageRect.right - targetWidth)
    val clampedTop = desiredTop.coerceIn(notePageRect.top, notePageRect.bottom - targetHeight)
    return rectOf(
        clampedLeft,
        clampedTop,
        clampedLeft + targetWidth,
        clampedTop + targetHeight,
    )
}

private fun rectOf(left: Float, top: Float, right: Float, bottom: Float): RectF {
    return RectF().apply {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
    }
}

private fun copyOf(rect: RectF): RectF {
    return rectOf(rect.left, rect.top, rect.right, rect.bottom)
}

private fun MathWidget.normalizedEmbedDisplay(): MathWidget {
    if (!isEmbedWidget()) {
        return this
    }
    return copy(
        gridVisible = true,
        axisVisible = true,
        backgroundColor = DEFAULT_EMBED_BACKGROUND_COLOR,
    )
}

private fun rectWidth(rect: RectF): Float = rect.right - rect.left

private fun rectHeight(rect: RectF): Float = rect.bottom - rect.top

private fun intersectionOrNull(first: RectF, second: RectF): RectF? {
    val left = maxOf(first.left, second.left)
    val top = maxOf(first.top, second.top)
    val right = minOf(first.right, second.right)
    val bottom = minOf(first.bottom, second.bottom)
    if (right <= left || bottom <= top) {
        return null
    }
    return rectOf(left, top, right, bottom)
}

fun upsertMathEmbedWidget(
    widgets: List<MathWidget>,
    payload: MathEmbedInsertPayload,
    notePageRect: RectF,
    visibleDocumentRect: RectF,
): MathEmbedUpsertResult {
    val selectedRect = payload.selectedRect()
    val allWorkspaceWidgets = widgets.filter { it.isWorkspaceWidgetForMathPage() }
    val explicitWorkspaceWidgets = allWorkspaceWidgets.filter {
        it.workspaceId == payload.returnTarget.workspaceId &&
            it.workspacePageId == payload.returnTarget.workspacePageId
    }
    // Only old snapshots without workspace IDs may use the former page-index fallback.  Never
    // substitute widgets from a different explicitly identified workspace/page.
    val workspaceWidgets = explicitWorkspaceWidgets.ifEmpty {
        val legacyWorkspaceWidgets = allWorkspaceWidgets.filter {
            it.workspaceId == null || it.workspacePageId == null
        }
        if (legacyWorkspaceWidgets.size == allWorkspaceWidgets.size) {
            legacyWorkspaceWidgets.filter {
                it.pageIndex == payload.returnTarget.workspacePageId.toInt()
            }.ifEmpty { legacyWorkspaceWidgets }
        } else {
            emptyList()
        }
    }
    val workspaceGeoObjects = collectWorkspaceGeoObjects(workspaceWidgets)
    val syncedWidgets = syncEmbedWidgetsWithWorkspaceWidgets(
        widgets = widgets,
        workspaceWidgets = allWorkspaceWidgets,
    )
    val sourceWorkspace = workspaceWidgets.firstOrNull()
    val sourceWorkspacePageIndex = sourceWorkspace?.pageIndex ?: DEFAULT_MATH_WORKSPACE_PAGE_INDEX
    val editingEmbedId = payload.returnTarget.editingEmbedId
    if (editingEmbedId != null) {
        var updatedWidgetId: Long? = null
        val updatedWidgets = syncedWidgets.map { widget ->
            if (widget.id == editingEmbedId && widget.isEmbedWidget()) {
                updatedWidgetId = widget.id
                widget.copy(
                    geoObjects = workspaceGeoObjects,
                    contentViewport = copyOf(selectedRect),
                    gridVisible = true,
                    axisVisible = true,
                    backgroundColor = DEFAULT_EMBED_BACKGROUND_COLOR,
                    interactionMode = MathWidgetInteractionMode.EMBED,
                    storageRole = MathWidgetStorageRole.EMBED,
                    // An edited embed stays on its page (its bounds are kept relative to that page), whichever
                    // page the canvas showed when its workspace opened.
                    notePageId = widget.notePageId ?: payload.returnTarget.notePageId.takeIf { it > 0L },
                    pageIndex = if (widget.notePageId != null) widget.pageIndex
                        else notePageIndexToStoredMathPageIndex(payload.returnTarget.notePageIndex),
                    workspaceId = payload.returnTarget.workspaceId,
                    workspacePageId = payload.returnTarget.workspacePageId,
                    embedSourceWorkspacePageIndex = sourceWorkspacePageIndex,
                    embedSourceWidgetIds = emptyList(),
                    embedSourceMissing = workspaceWidgets.isEmpty(),
                )
            } else {
                widget
            }
        }
        val selectedWidgetId = updatedWidgetId
        if (selectedWidgetId != null) {
            return MathEmbedUpsertResult(
                widgets = updatedWidgets,
                selectedWidgetId = selectedWidgetId,
            )
        }
    }

    val embedBounds = computeDefaultMathEmbedBounds(
        selectedRectInMathCoordinates = selectedRect,
        notePageRect = notePageRect,
        visibleDocumentRect = visibleDocumentRect,
        viewportCenterInDocument = payload.returnTarget.viewportCenterInDocument(),
    )
    val embedWidget = buildMathEmbedWidget(
        workspaceWidgets = workspaceWidgets,
        selectedRectInMathCoordinates = selectedRect,
        notePageIndex = payload.returnTarget.notePageIndex,
        boundsInDocument = embedBounds,
        notePageId = payload.returnTarget.notePageId,
        workspaceId = payload.returnTarget.workspaceId,
        workspacePageId = payload.returnTarget.workspacePageId,
    )
    return MathEmbedUpsertResult(
        widgets = syncedWidgets + embedWidget,
        selectedWidgetId = embedWidget.id,
    )
}

fun buildMathEmbedWidget(
    workspaceWidgets: List<MathWidget>,
    selectedRectInMathCoordinates: RectF,
    notePageIndex: Int,
    boundsInDocument: RectF,
    notePageId: Long = 0L,
    workspaceId: Long = DEFAULT_MATH_WORKSPACE_ID,
    workspacePageId: Long = DEFAULT_MATH_WORKSPACE_PAGE_ID,
): MathWidget {
    val workspaceGeoObjects = collectWorkspaceGeoObjects(workspaceWidgets)
    return MathWidget(
        id = nextMathWidgetId(),
        geoObjects = workspaceGeoObjects,
        bounds = copyOf(boundsInDocument),
        contentViewport = copyOf(selectedRectInMathCoordinates),
        gridVisible = true,
        axisVisible = true,
        gridSpacingPx = DEFAULT_EMBED_GRID_SPACING,
        gridSubdivisions = 4,
        backgroundColor = DEFAULT_EMBED_BACKGROUND_COLOR,
        frameColor = 0xFF90A4AE.toInt(),
        gridColor = 0xFFD7DCE1.toInt(),
        axisColor = Color.BLACK,
        measurementDisplayMode = MathMeasurementDisplayMode.OFF,
        showMeasurements = false,
        interactionMode = MathWidgetInteractionMode.EMBED,
        pageIndex = notePageIndexToStoredMathPageIndex(notePageIndex),
        notePageId = notePageId.takeIf { it > 0L },
        storageRole = MathWidgetStorageRole.EMBED,
        workspaceId = workspaceId,
        workspacePageId = workspacePageId,
        embedSourceWorkspacePageIndex = workspaceWidgets.firstOrNull()?.pageIndex ?: DEFAULT_MATH_WORKSPACE_PAGE_INDEX,
        embedSourceWidgetIds = workspaceWidgets.map { it.id }.filter { it > 0L },
        embedSourceMissing = workspaceWidgets.isEmpty(),
        embedDisplaySources = workspaceWidgets.toEmbedDisplaySources(),
    )
}
