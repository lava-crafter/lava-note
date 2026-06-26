package com.lavacrafter.notes.math

import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import java.io.Serializable

private const val DEFAULT_EMBED_WIDTH_FRACTION = 0.65f
private const val DEFAULT_EMBED_GRID_SPACING = 64f

const val MATH_EMBED_RETURN_TARGET_STATE_KEY = "math_embed_return_target"
const val MATH_EMBED_RESULT_STATE_KEY = "math_embed_result"
const val MATH_EMBED_REFRESH_TOKEN_STATE_KEY = "math_embed_refresh_token"

data class MathEmbedReturnTarget(
    val noteId: Long,
    val notePageIndex: Int,
    val viewportCenterDocumentX: Float,
    val viewportCenterDocumentY: Float,
    val editingEmbedId: Long? = null,
) : Serializable {
    fun viewportCenterInDocument(): Offset = Offset(viewportCenterDocumentX, viewportCenterDocumentY)
}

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

fun notePageIndexToStoredMathPageIndex(notePageIndex: Int): Int {
    return notePageIndex.coerceAtLeast(0) + 1
}

fun MathWidget.isWorkspaceWidgetForMathPage(): Boolean {
    return storageRole == MathWidgetStorageRole.WORKSPACE || (storageRole == MathWidgetStorageRole.LEGACY && pageIndex == 0)
}

fun MathWidget.isRenderableOnMainNote(): Boolean {
    return storageRole != MathWidgetStorageRole.WORKSPACE
}

fun MathWidget.notePageIndexForCanvas(): Int? {
    return when (storageRole) {
        MathWidgetStorageRole.WORKSPACE -> null
        MathWidgetStorageRole.NOTE_PAGE,
        MathWidgetStorageRole.EMBED -> (pageIndex - 1).takeIf { it >= 0 }
        MathWidgetStorageRole.LEGACY -> pageIndex.coerceAtLeast(0)
    }
}

fun MathWidget.matchesCanvasNotePage(notePageIndex: Int): Boolean {
    return notePageIndexForCanvas() == notePageIndex.coerceAtLeast(0)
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
    return widgets.flatMap { widget -> widget.geoObjects }
}

fun syncEmbedWidgetsWithWorkspace(
    widgets: List<MathWidget>,
    workspaceGeoObjects: List<GeoObject>,
): List<MathWidget> {
    return widgets.map { widget ->
        if (widget.storageRole == MathWidgetStorageRole.EMBED || widget.interactionMode == MathWidgetInteractionMode.EMBED) {
            widget.copy(geoObjects = workspaceGeoObjects)
        } else {
            widget
        }
    }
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

fun buildMathEmbedWidget(
    workspaceWidgets: List<MathWidget>,
    selectedRectInMathCoordinates: RectF,
    notePageIndex: Int,
    boundsInDocument: RectF,
): MathWidget {
    val workspaceGeoObjects = collectWorkspaceGeoObjects(workspaceWidgets)
    return MathWidget(
        id = nextMathWidgetId(),
        geoObjects = workspaceGeoObjects,
        bounds = RectF(boundsInDocument),
        contentViewport = RectF(selectedRectInMathCoordinates),
        gridVisible = true,
        axisVisible = true,
        gridSpacingPx = DEFAULT_EMBED_GRID_SPACING,
        gridSubdivisions = 4,
        backgroundColor = Color.TRANSPARENT,
        frameColor = 0xFF90A4AE.toInt(),
        gridColor = 0xFFD7DCE1.toInt(),
        axisColor = Color.BLACK,
        measurementDisplayMode = MathMeasurementDisplayMode.OFF,
        showMeasurements = false,
        interactionMode = MathWidgetInteractionMode.EMBED,
        pageIndex = notePageIndexToStoredMathPageIndex(notePageIndex),
        storageRole = MathWidgetStorageRole.EMBED,
    )
}
