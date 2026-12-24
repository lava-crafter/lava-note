// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.documentBounds
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import kotlin.math.ceil
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt

private const val DEFAULT_LASSO_TOUCH_TOLERANCE = 12f
internal const val SELECTION_ROTATION_HANDLE_OFFSET_PX = 48f

data class SelectionMenuAnchor(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

fun SelectionBounds.toRectF(): RectF = RectF(left, top, right, bottom)

fun selectionMenuAnchorForBounds(
    bounds: SelectionBounds?,
    transform: SelectionTransform,
    viewportTransform: CanvasViewportTransform
): SelectionMenuAnchor? {
    val currentBounds = bounds ?: return null
    val handlePositions = selectionHandlePositions(
        currentBounds,
        transform,
        SELECTION_ROTATION_HANDLE_OFFSET_PX / viewportTransform.safeScale,
    )
    val screenPoints = listOf(
        handlePositions.topLeft,
        handlePositions.topCenter,
        handlePositions.topRight,
        handlePositions.rightCenter,
        handlePositions.bottomRight,
        handlePositions.bottomCenter,
        handlePositions.bottomLeft,
        handlePositions.leftCenter,
        handlePositions.rotation,
    ).map(viewportTransform::documentToScreen)
    return SelectionMenuAnchor(
        left = screenPoints.minOf(Offset::x),
        top = screenPoints.minOf(Offset::y),
        right = screenPoints.maxOf(Offset::x),
        bottom = screenPoints.maxOf(Offset::y),
    )
}

fun selectionMenuOffset(
    anchor: SelectionMenuAnchor,
    overlayWidth: Float,
    overlayHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    margin: Float,
    gap: Float,
    /** What lies over the page there and would cover the menu. */
    covered: Rect? = null,
): Offset {
    val safeMargin = margin.coerceAtLeast(0f)
    val safeGap = gap.coerceAtLeast(0f)
    val maxX = (viewportWidth - overlayWidth - safeMargin).coerceAtLeast(0f)
    val maxY = (viewportHeight - overlayHeight - safeMargin).coerceAtLeast(0f)
    val minX = safeMargin.coerceAtMost(maxX)
    val minY = safeMargin.coerceAtMost(maxY)
    val centeredX = (anchor.centerX - overlayWidth * 0.5f).coerceIn(minX, maxX)
    val centeredY = (anchor.centerY - overlayHeight * 0.5f).coerceIn(minY, maxY)

    fun isFree(at: Offset) = covered == null || !Rect(at, Size(overlayWidth, overlayHeight)).overlaps(covered)

    val aboveY = anchor.top - safeGap - overlayHeight
    if (aboveY >= safeMargin) Offset(centeredX, aboveY.coerceAtMost(maxY)).let { if (isFree(it)) return it }

    val belowY = anchor.bottom + safeGap
    if (belowY + overlayHeight <= viewportHeight - safeMargin) Offset(centeredX, belowY.coerceAtLeast(minY)).let { if (isFree(it)) return it }

    val rightX = anchor.right + safeGap
    if (rightX + overlayWidth <= viewportWidth - safeMargin) Offset(rightX.coerceAtLeast(minX), centeredY).let { if (isFree(it)) return it }

    val leftX = anchor.left - safeGap - overlayWidth
    if (leftX >= safeMargin) Offset(leftX.coerceAtMost(maxX), centeredY).let { if (isFree(it)) return it }

    val candidates = listOfNotNull(
        Offset(centeredX, aboveY.coerceIn(minY, maxY)),
        Offset(centeredX, belowY.coerceIn(minY, maxY)),
        Offset(rightX.coerceIn(minX, maxX), centeredY),
        Offset(leftX.coerceIn(minX, maxX), centeredY),
        covered?.let { Offset(centeredX, (it.bottom + safeMargin).coerceIn(minY, maxY)) },
    )
    return candidates.filter(::isFree).ifEmpty { candidates }.minBy { candidate ->
        val overlapWidth = (
            min(candidate.x + overlayWidth, anchor.right) - max(candidate.x, anchor.left)
            ).coerceAtLeast(0f)
        val overlapHeight = (
            min(candidate.y + overlayHeight, anchor.bottom) - max(candidate.y, anchor.top)
            ).coerceAtLeast(0f)
        overlapWidth * overlapHeight
    }
}

fun constrainOverlayToViewport(
    anchor: Offset,
    overlayWidth: Float,
    overlayHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    margin: Float,
    /** What lies over the page there and would cover the overlay. */
    covered: Rect? = null,
): Offset {
    val safeMargin = margin.coerceAtLeast(0f)
    val maxX = (viewportWidth - overlayWidth - safeMargin).coerceAtLeast(0f)
    val maxY = (viewportHeight - overlayHeight - safeMargin).coerceAtLeast(0f)
    val minX = safeMargin.coerceAtMost(maxX)
    val minY = safeMargin.coerceAtMost(maxY)
    val at = Offset(
        x = anchor.x.coerceIn(minX, maxX),
        y = anchor.y.coerceIn(minY, maxY),
    )
    if (covered == null || !Rect(at, Size(overlayWidth, overlayHeight)).overlaps(covered)) return at
    return at.copy(y = (covered.bottom + safeMargin).coerceIn(minY, maxY))
}

fun imageObjectSelectionBounds(imageObject: ImageObjectData, pageLayout: PageLayout?): SelectionBounds? {
    val frameBounds = imageObjectFrameBounds(imageObject, pageLayout) ?: return null
    if (imageObject.rotationDegrees == 0f) return frameBounds
    val bounds = frameBounds.toRectF()
    val matrix = Matrix().apply {
        postRotate(imageObject.rotationDegrees, bounds.centerX(), bounds.centerY())
    }
    val rotated = RectF(bounds)
    matrix.mapRect(rotated)
    return SelectionBounds(rotated.left, rotated.top, rotated.right, rotated.bottom)
}

fun imageObjectFrameBounds(imageObject: ImageObjectData, pageLayout: PageLayout?): SelectionBounds? {
    val pageTop = pageLayout?.pageTop(imageObject.pageIndex) ?: 0f
    val pageLeft = pageLayout?.pageSpec(imageObject.pageIndex)?.let { pageLayout.pageLeft(it) } ?: 0f
    val bounds = imageObject.documentBounds(pageTop, pageLeft)
    if (bounds.width() <= 0f || bounds.height() <= 0f) {
        return null
    }
    return SelectionBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
}

fun mathWidgetFrameBounds(widget: MathWidget): SelectionBounds? {
    val bounds = widget.bounds
    if (bounds.width() <= 0f || bounds.height() <= 0f) return null
    return SelectionBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
}

fun mathWidgetSelectionBounds(widget: MathWidget): SelectionBounds? {
    val bounds = mathWidgetFrameBounds(widget) ?: return null
    if (widget.rotationDegrees == 0f) return bounds
    val rotated = bounds.toRectF()
    Matrix().apply {
        postRotate(widget.rotationDegrees, bounds.centerX, bounds.centerY)
    }.mapRect(rotated)
    return SelectionBounds(rotated.left, rotated.top, rotated.right, rotated.bottom)
}

fun mathWidgetDocumentPolygon(widget: MathWidget): List<Offset> {
    val bounds = widget.bounds
    val points = floatArrayOf(
        bounds.left, bounds.top,
        bounds.right, bounds.top,
        bounds.right, bounds.bottom,
        bounds.left, bounds.bottom,
    )
    Matrix().apply {
        postRotate(widget.rotationDegrees, bounds.centerX(), bounds.centerY())
    }.mapPoints(points)
    return points.toList().chunked(2).map { Offset(it[0], it[1]) }
}

fun hitTestImageObject(
    imageObjects: List<ImageObjectData>,
    pageLayout: PageLayout?,
    point: Offset
): ImageObjectData? {
    return imageObjects.asReversed().firstOrNull { imageObject ->
        val pageTop = pageLayout?.pageTop(imageObject.pageIndex) ?: 0f
        val pageLeft = pageLayout?.pageSpec(imageObject.pageIndex)?.let { pageLayout.pageLeft(it) } ?: 0f
        val bounds = imageObject.documentBounds(pageTop, pageLeft)
        val inversePoint = floatArrayOf(point.x, point.y)
        Matrix().apply {
            postRotate(-imageObject.rotationDegrees, bounds.centerX(), bounds.centerY())
        }.mapPoints(inversePoint)
        bounds.contains(inversePoint[0], inversePoint[1])
    }
}

fun imageObjectDocumentPolygon(imageObject: ImageObjectData, pageLayout: PageLayout?): List<Offset> {
    val pageTop = pageLayout?.pageTop(imageObject.pageIndex) ?: 0f
    val pageLeft = pageLayout?.pageSpec(imageObject.pageIndex)?.let { pageLayout.pageLeft(it) } ?: 0f
    val bounds = imageObject.documentBounds(pageTop, pageLeft)
    val points = floatArrayOf(
        bounds.left, bounds.top,
        bounds.right, bounds.top,
        bounds.right, bounds.bottom,
        bounds.left, bounds.bottom,
    )
    Matrix().apply { postRotate(imageObject.rotationDegrees, bounds.centerX(), bounds.centerY()) }.mapPoints(points)
    return points.toList().chunked(2).map { Offset(it[0], it[1]) }
}

fun lassoIntersectsPolygon(lasso: List<Offset>, polygon: List<Offset>): Boolean {
    if (lasso.size < 3 || polygon.size < 3) return false
    if (polygon.any { pointInPolygon(it, lasso) } || lasso.any { pointInPolygon(it, polygon) }) return true
    return polygon.indices.any { polygonIndex ->
        val a = polygon[polygonIndex]
        val b = polygon[(polygonIndex + 1) % polygon.size]
        lasso.indices.any { lassoIndex ->
            segmentsIntersect(a, b, lasso[lassoIndex], lasso[(lassoIndex + 1) % lasso.size])
        }
    }
}

fun lassoIntersectsRect(lasso: List<Offset>, rect: RectF): Boolean = lassoIntersectsPolygon(
    lasso,
    listOf(Offset(rect.left, rect.top), Offset(rect.right, rect.top), Offset(rect.right, rect.bottom), Offset(rect.left, rect.bottom)),
)

private fun pointInPolygon(point: Offset, polygon: List<Offset>): Boolean {
    var inside = false
    var previous = polygon.last()
    polygon.forEach { current ->
        if ((current.y > point.y) != (previous.y > point.y)) {
            val verticalDelta = previous.y - current.y
            if (kotlin.math.abs(verticalDelta) <= 0.0001f) return@forEach
            val crossingX = (previous.x - current.x) * (point.y - current.y) /
                verticalDelta + current.x
            if (point.x < crossingX) inside = !inside
        }
        previous = current
    }
    return inside
}

private fun segmentsIntersect(a: Offset, b: Offset, c: Offset, d: Offset): Boolean {
    fun cross(p: Offset, q: Offset, r: Offset): Float =
        (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x)
    val abC = cross(a, b, c)
    val abD = cross(a, b, d)
    val cdA = cross(c, d, a)
    val cdB = cross(c, d, b)
    fun within(p: Offset, q: Offset, r: Offset): Boolean =
        q.x in minOf(p.x, r.x)..maxOf(p.x, r.x) && q.y in minOf(p.y, r.y)..maxOf(p.y, r.y)
    val epsilon = 0.0001f
    if (kotlin.math.abs(abC) <= epsilon && within(a, c, b)) return true
    if (kotlin.math.abs(abD) <= epsilon && within(a, d, b)) return true
    if (kotlin.math.abs(cdA) <= epsilon && within(c, a, d)) return true
    if (kotlin.math.abs(cdB) <= epsilon && within(c, b, d)) return true
    return (abC > 0f) != (abD > 0f) && (cdA > 0f) != (cdB > 0f)
}

fun isImageTransformHandle(handle: SelectionHandle): Boolean {
    return handle != SelectionHandle.NONE
}

fun transformImageObject(
    imageObject: ImageObjectData,
    startBounds: SelectionBounds,
    transform: SelectionTransform,
    pageLayout: PageLayout?
): ImageObjectData {
    val matrix = buildSelectionMatrix(startBounds, transform)
    val imageBounds = imageObjectFrameBounds(imageObject, pageLayout) ?: return imageObject
    val centerPoint = floatArrayOf(imageBounds.centerX, imageBounds.centerY)
    matrix.mapPoints(centerPoint)
    val width = (imageObject.width * kotlin.math.abs(transform.scaleX)).coerceAtLeast(16f)
    val height = (imageObject.height * kotlin.math.abs(transform.scaleY)).coerceAtLeast(16f)
    val center = Offset(centerPoint[0], centerPoint[1])
    val left = center.x - width * 0.5f
    val top = center.y - height * 0.5f
    val targetPage = pageLayout?.pageSpecForCanvasPoint(center.x, center.y)
    val targetPageIndex = targetPage?.index ?: imageObject.pageIndex
    val pageTop = targetPage?.topPx ?: pageLayout?.pageTop(targetPageIndex) ?: 0f
    val layout = pageLayout
    val pageLeft = when {
        targetPage != null -> requireNotNull(layout).pageLeft(targetPage)
        layout != null -> layout.pageSpec(targetPageIndex)?.let { layout.pageLeft(it) } ?: 0f
        else -> 0f
    }
    return imageObject.copy(
        pageIndex = targetPageIndex,
        pageId = targetPage?.pageId ?: imageObject.pageId,
        xOnPage = left - pageLeft,
        yOnPage = top - pageTop,
        width = width,
        height = height,
        rotationDegrees = normalizeRotationDegrees(imageObject.rotationDegrees + transform.rotationDegrees),
    )
}

internal fun normalizeRotationDegrees(value: Float): Float {
    var normalized = value % 360f
    if (normalized > 180f) normalized -= 360f
    if (normalized <= -180f) normalized += 360f
    return normalized
}

fun SelectionBounds.centerOffset(): Offset = Offset(centerX, centerY)

fun SelectionTransform.isIdentity(): Boolean {
    return translationX == 0f && translationY == 0f && scaleX == 1f && scaleY == 1f && rotationDegrees == 0f
}

fun buildSelectionMatrix(bounds: SelectionBounds, transform: SelectionTransform): Matrix {
    val matrix = Matrix()
    val centerX = bounds.centerX
    val centerY = bounds.centerY
    matrix.postTranslate(-centerX, -centerY)
    matrix.postScale(transform.scaleX, transform.scaleY)
    matrix.postRotate(transform.rotationDegrees)
    matrix.postTranslate(centerX + transform.translationX, centerY + transform.translationY)
    return matrix
}

fun buildSelectionDeltaMatrix(
    bounds: SelectionBounds,
    from: SelectionTransform,
    to: SelectionTransform,
): Matrix? {
    val inverseFrom = Matrix()
    if (!buildSelectionMatrix(bounds, from).invert(inverseFrom)) return null
    return Matrix().apply { setConcat(buildSelectionMatrix(bounds, to), inverseFrom) }
}

fun selectionFrameAfterTransform(
    bounds: SelectionBounds,
    transform: SelectionTransform,
): Pair<SelectionBounds, SelectionTransform> {
    val center = floatArrayOf(bounds.centerX, bounds.centerY)
    buildSelectionMatrix(bounds, transform).mapPoints(center)
    val width = (bounds.width * kotlin.math.abs(transform.scaleX)).coerceAtLeast(1f)
    val height = (bounds.height * kotlin.math.abs(transform.scaleY)).coerceAtLeast(1f)
    return SelectionBounds(
        left = center[0] - width * 0.5f,
        top = center[1] - height * 0.5f,
        right = center[0] + width * 0.5f,
        bottom = center[1] + height * 0.5f,
    ) to SelectionTransform(rotationDegrees = normalizeRotationDegrees(transform.rotationDegrees))
}

fun selectionHandlePositions(
    bounds: SelectionBounds,
    transform: SelectionTransform,
    rotationHandleOffset: Float
): SelectionHandlePositions {
    val matrix = buildSelectionMatrix(bounds, transform)
    return SelectionHandlePositions(
        topLeft = mapPoint(matrix, bounds.left, bounds.top),
        topCenter = mapPoint(matrix, bounds.centerX, bounds.top),
        topRight = mapPoint(matrix, bounds.right, bounds.top),
        rightCenter = mapPoint(matrix, bounds.right, bounds.centerY),
        bottomRight = mapPoint(matrix, bounds.right, bounds.bottom),
        bottomCenter = mapPoint(matrix, bounds.centerX, bounds.bottom),
        bottomLeft = mapPoint(matrix, bounds.left, bounds.bottom),
        leftCenter = mapPoint(matrix, bounds.left, bounds.centerY),
        rotation = mapPoint(matrix, bounds.centerX, bounds.top - rotationHandleOffset),
        center = mapPoint(matrix, bounds.centerX, bounds.centerY)
    )
}

fun hitTestSelectionHandle(
    point: Offset,
    bounds: SelectionBounds,
    transform: SelectionTransform,
    handleRadius: Float,
    rotationHandleOffset: Float,
    edgeResizeEnabled: Boolean = true,
): SelectionHandle {
    val positions = selectionHandlePositions(bounds, transform, rotationHandleOffset)
    return when {
        distance(point, positions.rotation) <= handleRadius -> SelectionHandle.ROTATE
        distance(point, positions.topLeft) <= handleRadius -> SelectionHandle.TOP_LEFT
        edgeResizeEnabled && distance(point, positions.topCenter) <= handleRadius -> SelectionHandle.TOP_CENTER
        distance(point, positions.topRight) <= handleRadius -> SelectionHandle.TOP_RIGHT
        edgeResizeEnabled && distance(point, positions.rightCenter) <= handleRadius -> SelectionHandle.RIGHT_CENTER
        distance(point, positions.bottomRight) <= handleRadius -> SelectionHandle.BOTTOM_RIGHT
        edgeResizeEnabled && distance(point, positions.bottomCenter) <= handleRadius -> SelectionHandle.BOTTOM_CENTER
        distance(point, positions.bottomLeft) <= handleRadius -> SelectionHandle.BOTTOM_LEFT
        edgeResizeEnabled && distance(point, positions.leftCenter) <= handleRadius -> SelectionHandle.LEFT_CENTER
        else -> SelectionHandle.NONE
    }
}

fun hitTestSelectionTouchHandle(
    point: Offset,
    bounds: SelectionBounds,
    transform: SelectionTransform,
    cornerRadius: Float,
    edgeRadius: Float,
    rotationRadius: Float,
    rotationHandleOffset: Float,
    edgeResizeEnabled: Boolean = true,
): SelectionHandle {
    val positions = selectionHandlePositions(bounds, transform, rotationHandleOffset)
    val bodyHit = hitTestSelectionBody(point, bounds, transform)

    // Large accessibility touch radii overlap heavily on small images. When the
    // pointer is close to a visible handle, choose the nearest visible handle before
    // applying the broader corner/body fallbacks.
    val preciseHandleRadius = rotationHandleOffset * 0.25f
    val preciseHandle = buildList {
        add(SelectionHandle.ROTATE to positions.rotation)
        add(SelectionHandle.TOP_LEFT to positions.topLeft)
        add(SelectionHandle.TOP_RIGHT to positions.topRight)
        add(SelectionHandle.BOTTOM_RIGHT to positions.bottomRight)
        add(SelectionHandle.BOTTOM_LEFT to positions.bottomLeft)
        if (edgeResizeEnabled) {
            add(SelectionHandle.TOP_CENTER to positions.topCenter)
            add(SelectionHandle.RIGHT_CENTER to positions.rightCenter)
            add(SelectionHandle.BOTTOM_CENTER to positions.bottomCenter)
            add(SelectionHandle.LEFT_CENTER to positions.leftCenter)
        }
    }.map { (handle, handlePoint) -> handle to distance(point, handlePoint) }
        .filter { (_, handleDistance) -> handleDistance <= preciseHandleRadius }
        .minByOrNull { (_, handleDistance) -> handleDistance }
        ?.first
    if (preciseHandle != null) return preciseHandle

    if (bodyHit) {
        val centerDistance = distance(point, positions.center)
        val nearestCornerDistance = minOf(
            distance(point, positions.topLeft),
            distance(point, positions.topRight),
            distance(point, positions.bottomRight),
            distance(point, positions.bottomLeft),
        )
        if (centerDistance <= nearestCornerDistance) return SelectionHandle.MOVE
        return when {
            distance(point, positions.topLeft) <= cornerRadius -> SelectionHandle.TOP_LEFT
            distance(point, positions.topRight) <= cornerRadius -> SelectionHandle.TOP_RIGHT
            distance(point, positions.bottomRight) <= cornerRadius -> SelectionHandle.BOTTOM_RIGHT
            distance(point, positions.bottomLeft) <= cornerRadius -> SelectionHandle.BOTTOM_LEFT
            else -> SelectionHandle.MOVE
        }
    }

    // The generous top-edge touch target can overlap the raised rotation handle on
    // high-density devices. Prefer the explicit handle while the pointer is outside
    // the selection body so a visible rotation handle can always start rotation.
    if (distance(point, positions.rotation) <= rotationRadius &&
        isPointOutwardFromCenter(point, positions.rotation, positions.center)
    ) {
        return SelectionHandle.ROTATE
    }

    val broadCandidates = buildList {
        addHandleCandidate(point, SelectionHandle.TOP_LEFT, positions.topLeft, cornerRadius)
        addHandleCandidate(point, SelectionHandle.TOP_RIGHT, positions.topRight, cornerRadius)
        addHandleCandidate(point, SelectionHandle.BOTTOM_RIGHT, positions.bottomRight, cornerRadius)
        addHandleCandidate(point, SelectionHandle.BOTTOM_LEFT, positions.bottomLeft, cornerRadius)
        if (edgeResizeEnabled && isPointOutwardFromCenter(point, positions.topCenter, positions.center)) {
            addHandleCandidate(point, SelectionHandle.TOP_CENTER, positions.topCenter, edgeRadius)
        }
        if (edgeResizeEnabled && isPointOutwardFromCenter(point, positions.rightCenter, positions.center)) {
            addHandleCandidate(point, SelectionHandle.RIGHT_CENTER, positions.rightCenter, edgeRadius)
        }
        if (edgeResizeEnabled && isPointOutwardFromCenter(point, positions.bottomCenter, positions.center)) {
            addHandleCandidate(point, SelectionHandle.BOTTOM_CENTER, positions.bottomCenter, edgeRadius)
        }
        if (edgeResizeEnabled && isPointOutwardFromCenter(point, positions.leftCenter, positions.center)) {
            addHandleCandidate(point, SelectionHandle.LEFT_CENTER, positions.leftCenter, edgeRadius)
        }
    }
    return broadCandidates.minByOrNull { it.second }?.first ?: SelectionHandle.NONE
}

private fun MutableList<Pair<SelectionHandle, Float>>.addHandleCandidate(
    point: Offset,
    handle: SelectionHandle,
    handlePoint: Offset,
    radius: Float,
) {
    val handleDistance = distance(point, handlePoint)
    if (handleDistance <= radius) add(handle to handleDistance)
}

private fun isPointOutwardFromCenter(point: Offset, handle: Offset, center: Offset): Boolean {
    val pointerX = point.x - handle.x
    val pointerY = point.y - handle.y
    val outwardX = handle.x - center.x
    val outwardY = handle.y - center.y
    return pointerX * outwardX + pointerY * outwardY >= 0f
}

fun isSelectionInteractionHit(
    screenPoint: Offset,
    bounds: SelectionBounds,
    transform: SelectionTransform,
    viewportTransform: CanvasViewportTransform,
    touchRadiusPx: Float,
): Boolean {
    val documentPoint = viewportTransform.screenToDocument(screenPoint)
    val scale = viewportTransform.safeScale
    return hitTestSelectionTouchHandle(
        point = documentPoint,
        bounds = bounds,
        transform = transform,
        cornerRadius = touchRadiusPx / scale,
        edgeRadius = (touchRadiusPx * 0.58f) / scale,
        rotationRadius = (touchRadiusPx * 0.48f) / scale,
        rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX / scale,
    ) != SelectionHandle.NONE
}

fun hitTestSelectionBody(point: Offset, bounds: SelectionBounds, transform: SelectionTransform): Boolean {
    val matrix = buildSelectionMatrix(bounds, transform)
    val inverse = Matrix()
    if (!matrix.invert(inverse)) return false
    val mapped = floatArrayOf(point.x, point.y)
    inverse.mapPoints(mapped)
    return mapped[0] >= bounds.left &&
        mapped[0] <= bounds.right &&
        mapped[1] >= bounds.top &&
        mapped[1] <= bounds.bottom
}

fun buildSelectionPath(bounds: SelectionBounds, matrix: Matrix): Path {
    val path = Path()
    val points = floatArrayOf(
        bounds.left, bounds.top,
        bounds.right, bounds.top,
        bounds.right, bounds.bottom,
        bounds.left, bounds.bottom
    )
    matrix.mapPoints(points)
    path.moveTo(points[0], points[1])
    path.lineTo(points[2], points[3])
    path.lineTo(points[4], points[5])
    path.lineTo(points[6], points[7])
    path.close()
    return path
}

fun buildLassoPath(points: List<Offset>): Path {
    val path = Path()
    if (points.isEmpty()) {
        return path
    }
    if (points.size == 1) {
        val point = points[0]
        path.addCircle(point.x, point.y, DEFAULT_LASSO_TOUCH_TOLERANCE * 1.5f, Path.Direction.CW)
        return path
    }

    path.moveTo(points[0].x, points[0].y)
    for (index in 1 until points.size) {
        val point = points[index]
        path.lineTo(point.x, point.y)
    }
    path.close()
    return path
}

fun strokeSelectionBounds(stroke: Stroke, pageRect: RectF? = null): SelectionBounds? {
    StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRect)?.let { bounds ->
        if (bounds.width() > 0f && bounds.height() > 0f) {
            return SelectionBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
    }

    val points = strokePointsInDocument(stroke, pageRect) ?: return null
    if (points.isNotEmpty()) {
        var left = points[0].x
        var top = points[0].y
        var right = points[0].x
        var bottom = points[0].y
        for (index in 1 until points.size) {
            val point = points[index]
            left = min(left, point.x)
            top = min(top, point.y)
            right = max(right, point.x)
            bottom = max(bottom, point.y)
        }
        return SelectionBounds(left, top, right, bottom)
    }

    return null
}

fun selectionBoundsFromStrokes(strokes: List<Stroke>): SelectionBounds? {
    return selectionBoundsFromStrokes(strokes) { null }
}

fun selectionBoundsFromStrokes(
    strokes: List<Stroke>,
    pageRectResolver: (Stroke) -> RectF?,
): SelectionBounds? {
    var bounds: SelectionBounds? = null
    for (stroke in strokes) {
        val strokeBounds = strokeSelectionBounds(stroke, pageRectResolver(stroke)) ?: continue
        bounds = if (bounds == null) {
            strokeBounds
        } else {
            SelectionBounds(
                left = min(bounds.left, strokeBounds.left),
                top = min(bounds.top, strokeBounds.top),
                right = max(bounds.right, strokeBounds.right),
                bottom = max(bounds.bottom, strokeBounds.bottom)
            )
        }
    }
    return bounds
}

fun selectionBoundsFromStrokeData(strokeData: List<StrokeData>): SelectionBounds? {
    var bounds: SelectionBounds? = null
    for (stroke in strokeData) {
        val points = stroke.points
        if (points.isEmpty()) {
            continue
        }

        var left = points[0].x
        var top = points[0].y
        var right = points[0].x
        var bottom = points[0].y

        for (index in 1 until points.size) {
            val point = points[index]
            left = min(left, point.x)
            top = min(top, point.y)
            right = max(right, point.x)
            bottom = max(bottom, point.y)
        }

        val strokeBounds = SelectionBounds(left, top, right, bottom)
        bounds = if (bounds == null) {
            strokeBounds
        } else {
            SelectionBounds(
                left = min(bounds.left, strokeBounds.left),
                top = min(bounds.top, strokeBounds.top),
                right = max(bounds.right, strokeBounds.right),
                bottom = max(bounds.bottom, strokeBounds.bottom)
            )
        }
    }
    return bounds
}

fun strokeIntersectsLasso(stroke: Stroke, lassoPoints: List<Offset>): Boolean {
    return strokeIntersectsLasso(stroke, lassoPoints, pageRect = null)
}

fun strokeIntersectsLasso(stroke: Stroke, lassoPoints: List<Offset>, pageRect: RectF?): Boolean {
    if (lassoPoints.isEmpty()) {
        return false
    }

    val strokePoints = stroke.points
    val lassoPointsInStrokeSpace = lassoPointsInStrokeSpace(stroke, lassoPoints, pageRect) ?: return false

    if (lassoPointsInStrokeSpace.size < 3) {
        return strokePointsTouchPolyline(strokePoints, lassoPointsInStrokeSpace, DEFAULT_LASSO_TOUCH_TOLERANCE * 1.5f)
    }

    val strokeBounds = strokeSelectionBoundsInOwnSpace(stroke) ?: return false
    val lassoBounds = selectionBoundsFromPoints(lassoPointsInStrokeSpace) ?: return false
    if (!RectF.intersects(strokeBounds.toRectF(), lassoBounds.toRectF())) {
        return false
    }

    val path = buildLassoPath(lassoPointsInStrokeSpace)
    val region = regionFromPath(path)
    val points = strokePoints
    if (points.isNotEmpty()) {
        if (points.any { region.contains(it.x.roundToInt(), it.y.roundToInt()) }) {
            return true
        }

        for (index in 1 until points.size) {
            val start = points[index - 1]
            val end = points[index]
            if (segmentTouchesRegion(start, end, region)) {
                return true
            }
        }
    }

    return false
}

fun transformStroke(stroke: Stroke, matrix: Matrix, strokeManager: StrokeManager): Stroke? {
    return transformStroke(stroke, matrix, strokeManager, pageRect = null)
}

fun transformStroke(
    stroke: Stroke,
    matrix: Matrix,
    strokeManager: StrokeManager,
    pageRect: RectF?,
    targetPageRect: RectF? = pageRect,
    targetPageIndex: Int = stroke.pageIndex,
    targetPageId: Long = stroke.pageId,
): Stroke? {
    val mappedPoints = transformStrokePointsToTargetSpace(
        stroke = stroke,
        matrix = matrix,
        sourcePageRect = pageRect,
        targetPageRect = targetPageRect,
    ) ?: if (stroke.points.isEmpty()) {
        return stroke
    } else {
        return null
    }
    return strokeManager.buildStrokeFromPoints(
        strokeId = stroke.id,
        brush = stroke.brush,
        points = mappedPoints,
        pageIndex = targetPageIndex,
        strokeUnitLengthCm = stroke.strokeUnitLengthCm,
        coordinateSpace = stroke.coordinateSpace,
    )?.copy(pageId = targetPageId)
}

internal fun transformStrokePointsToTargetSpace(
    stroke: Stroke,
    matrix: Matrix,
    sourcePageRect: RectF?,
    targetPageRect: RectF?,
): List<StrokePoint>? {
    val sourcePointsInDocument = strokePointsInDocument(stroke, sourcePageRect) ?: return null
    val mappedPointsInDocument = sourcePointsInDocument.map { point ->
        val pointArray = floatArrayOf(point.x, point.y)
        matrix.mapPoints(pointArray)
        StrokePoint(
            x = pointArray[0],
            y = pointArray[1],
            pressure = point.pressure,
            elapsedTimeMillis = point.elapsedTimeMillis,
            tiltRadians = point.tiltRadians,
            orientationRadians = point.orientationRadians
        )
    }

    return when (stroke.coordinateSpace) {
        StrokeCoordinateSpace.DocumentGlobal -> mappedPointsInDocument
        StrokeCoordinateSpace.PageLocal -> {
            val resolvedPageRect = targetPageRect ?: return null
            mappedPointsInDocument.map { point ->
                point.copy(
                    x = point.x - resolvedPageRect.left,
                    y = point.y - resolvedPageRect.top,
                )
            }
        }
    }
}

private fun strokePointsInDocument(stroke: Stroke, pageRect: RectF?): List<StrokePoint>? {
    return when (stroke.coordinateSpace) {
        StrokeCoordinateSpace.DocumentGlobal -> stroke.points
        StrokeCoordinateSpace.PageLocal -> {
            val resolvedPageRect = pageRect ?: return null
            stroke.points.map { point ->
                point.copy(
                    x = point.x + resolvedPageRect.left,
                    y = point.y + resolvedPageRect.top,
                )
            }
        }
    }
}

private fun strokeSelectionBoundsInOwnSpace(stroke: Stroke): SelectionBounds? {
    stroke.bounds?.let { bounds ->
        if (bounds.width() > 0f && bounds.height() > 0f) {
            return SelectionBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
    }

    val points = stroke.points
    if (points.isEmpty()) {
        return null
    }
    var left = points[0].x
    var top = points[0].y
    var right = points[0].x
    var bottom = points[0].y
    for (index in 1 until points.size) {
        val point = points[index]
        left = min(left, point.x)
        top = min(top, point.y)
        right = max(right, point.x)
        bottom = max(bottom, point.y)
    }
    return SelectionBounds(left, top, right, bottom)
}

private fun lassoPointsInStrokeSpace(stroke: Stroke, lassoPoints: List<Offset>, pageRect: RectF?): List<Offset>? {
    return when (stroke.coordinateSpace) {
        StrokeCoordinateSpace.DocumentGlobal -> lassoPoints
        StrokeCoordinateSpace.PageLocal -> {
            val resolvedPageRect = pageRect ?: return null
            lassoPoints.map { point ->
                Offset(
                    x = point.x - resolvedPageRect.left,
                    y = point.y - resolvedPageRect.top,
                )
            }
        }
    }
}

fun computeSelectionTransform(start: SelectionGestureStart, currentPointer: Offset): SelectionTransform {
    val bounds = start.bounds
    return when (start.handle) {
        SelectionHandle.MOVE -> {
            val deltaX = currentPointer.x - start.pointerCanvas.x
            val deltaY = currentPointer.y - start.pointerCanvas.y
            SelectionTransform(
                translationX = start.transform.translationX + deltaX,
                translationY = start.transform.translationY + deltaY,
                scaleX = start.transform.scaleX,
                scaleY = start.transform.scaleY,
                rotationDegrees = start.transform.rotationDegrees
            )
        }

        SelectionHandle.ROTATE -> {
            val center = Offset(bounds.centerX + start.transform.translationX, bounds.centerY + start.transform.translationY)
            val startAngle = angleDegrees(start.pointerCanvas, center)
            val currentAngle = angleDegrees(currentPointer, center)
            SelectionTransform(
                translationX = start.transform.translationX,
                translationY = start.transform.translationY,
                scaleX = start.transform.scaleX,
                scaleY = start.transform.scaleY,
                rotationDegrees = start.transform.rotationDegrees + (currentAngle - startAngle)
            )
        }

        SelectionHandle.TOP_LEFT,
        SelectionHandle.TOP_CENTER,
        SelectionHandle.TOP_RIGHT,
        SelectionHandle.RIGHT_CENTER,
        SelectionHandle.BOTTOM_RIGHT,
        SelectionHandle.BOTTOM_CENTER,
        SelectionHandle.BOTTOM_LEFT,
        SelectionHandle.LEFT_CENTER -> {
            val startCenter = Offset(bounds.centerX + start.transform.translationX, bounds.centerY + start.transform.translationY)
            val localPointer = inverseRotateAroundCenter(currentPointer, startCenter, start.transform.rotationDegrees)
            
            val baseWidth = max(bounds.width, 1f)
            val baseHeight = max(bounds.height, 1f)
            
            val hw = baseWidth * 0.5f * start.transform.scaleX
            val hh = baseHeight * 0.5f * start.transform.scaleY
            
            val left = startCenter.x - hw
            val right = startCenter.x + hw
            val top = startCenter.y - hh
            val bottom = startCenter.y + hh
            
            val minDimX = baseWidth * 0.05f
            val minDimY = baseHeight * 0.05f
            
            var newLeft = left
            var newRight = right
            var newTop = top
            var newBottom = bottom

            when (start.handle) {
                SelectionHandle.TOP_LEFT -> {
                    newLeft = min(localPointer.x, right - minDimX)
                    newTop = min(localPointer.y, bottom - minDimY)
                }
                SelectionHandle.TOP_CENTER -> {
                    newTop = min(localPointer.y, bottom - minDimY)
                }
                SelectionHandle.TOP_RIGHT -> {
                    newRight = max(localPointer.x, left + minDimX)
                    newTop = min(localPointer.y, bottom - minDimY)
                }
                SelectionHandle.RIGHT_CENTER -> {
                    newRight = max(localPointer.x, left + minDimX)
                }
                SelectionHandle.BOTTOM_RIGHT -> {
                    newRight = max(localPointer.x, left + minDimX)
                    newBottom = max(localPointer.y, top + minDimY)
                }
                SelectionHandle.BOTTOM_CENTER -> {
                    newBottom = max(localPointer.y, top + minDimY)
                }
                SelectionHandle.BOTTOM_LEFT -> {
                    newLeft = min(localPointer.x, right - minDimX)
                    newBottom = max(localPointer.y, top + minDimY)
                }
                SelectionHandle.LEFT_CENTER -> {
                    newLeft = min(localPointer.x, right - minDimX)
                }
            }

            val isCorner = start.handle == SelectionHandle.TOP_LEFT || start.handle == SelectionHandle.TOP_RIGHT || 
                           start.handle == SelectionHandle.BOTTOM_LEFT || start.handle == SelectionHandle.BOTTOM_RIGHT
            
            if (isCorner) {
                val scaleRatioX = (newRight - newLeft) / (right - left)
                val scaleRatioY = (newBottom - newTop) / (bottom - top)
                val uniformScaleRatio = max(scaleRatioX, scaleRatioY)
                
                val newW = (right - left) * uniformScaleRatio
                val newH = (bottom - top) * uniformScaleRatio
                
                when (start.handle) {
                    SelectionHandle.TOP_LEFT -> {
                        newLeft = right - newW
                        newTop = bottom - newH
                    }
                    SelectionHandle.TOP_RIGHT -> {
                        newRight = left + newW
                        newTop = bottom - newH
                    }
                    SelectionHandle.BOTTOM_LEFT -> {
                        newLeft = right - newW
                        newBottom = top + newH
                    }
                    SelectionHandle.BOTTOM_RIGHT -> {
                        newRight = left + newW
                        newBottom = top + newH
                    }
                }
            }

            val newCenterLocal = Offset((newLeft + newRight) / 2f, (newTop + newBottom) / 2f)
            val newCenterWorld = inverseRotateAroundCenter(newCenterLocal, startCenter, -start.transform.rotationDegrees)

            SelectionTransform(
                translationX = newCenterWorld.x - bounds.centerX,
                translationY = newCenterWorld.y - bounds.centerY,
                scaleX = (newRight - newLeft) / baseWidth,
                scaleY = (newBottom - newTop) / baseHeight,
                rotationDegrees = start.transform.rotationDegrees
            )
        }

        SelectionHandle.NONE -> start.transform
    }
}

fun selectionContentTransform(
    transform: SelectionTransform,
    gestureStartTransform: SelectionTransform,
): SelectionTransform = transform.copy(
    rotationDegrees = transform.rotationDegrees - gestureStartTransform.rotationDegrees,
)

fun selectionBoundsFromPoints(points: List<Offset>): SelectionBounds? {
    if (points.isEmpty()) {
        return null
    }
    var left = points[0].x
    var top = points[0].y
    var right = points[0].x
    var bottom = points[0].y
    for (index in 1 until points.size) {
        val point = points[index]
        left = min(left, point.x)
        top = min(top, point.y)
        right = max(right, point.x)
        bottom = max(bottom, point.y)
    }
    return SelectionBounds(left, top, right, bottom)
}

private fun regionFromPath(path: Path): Region {
    val bounds = RectF()
    path.computeBounds(bounds, true)
    val regionBounds = RectF(
        bounds.left - DEFAULT_LASSO_TOUCH_TOLERANCE,
        bounds.top - DEFAULT_LASSO_TOUCH_TOLERANCE,
        bounds.right + DEFAULT_LASSO_TOUCH_TOLERANCE,
        bounds.bottom + DEFAULT_LASSO_TOUCH_TOLERANCE
    )
    val region = Region()
    region.setPath(path, Region(
        regionBounds.left.roundToInt(),
        regionBounds.top.roundToInt(),
        regionBounds.right.roundToInt(),
        regionBounds.bottom.roundToInt()
    ))
    return region
}

private fun segmentTouchesRegion(start: StrokePoint, end: StrokePoint, region: Region): Boolean {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val segmentLength = hypot(dx, dy)
    val sampleCount = max(2, ceil(segmentLength / DEFAULT_LASSO_TOUCH_TOLERANCE).toInt())
    for (sampleIndex in 0..sampleCount) {
        val t = sampleIndex.toFloat() / sampleCount.toFloat()
        val x = start.x + dx * t
        val y = start.y + dy * t
        if (region.contains(x.roundToInt(), y.roundToInt())) {
            return true
        }
    }
    return false
}

private fun strokePointsTouchPolyline(points: List<StrokePoint>, polyline: List<Offset>, tolerance: Float): Boolean {
    if (points.isEmpty() || polyline.isEmpty()) {
        return false
    }

    for (index in 1 until points.size) {
        val start = points[index - 1]
        val end = points[index]
        val dx = end.x - start.x
        val dy = end.y - start.y
        val segmentLength = hypot(dx, dy)
        val sampleCount = max(2, ceil(segmentLength / tolerance).toInt())
        for (sampleIndex in 0..sampleCount) {
            val t = sampleIndex.toFloat() / sampleCount.toFloat()
            val x = start.x + dx * t
            val y = start.y + dy * t
            if (pointTouchesPolyline(Offset(x, y), polyline, tolerance)) {
                return true
            }
        }
    }
    return false
}

private fun pointTouchesPolyline(point: Offset, polyline: List<Offset>, tolerance: Float): Boolean {
    if (polyline.size == 1) {
        return hypot(point.x - polyline[0].x, point.y - polyline[0].y) <= tolerance
    }

    for (index in 1 until polyline.size) {
        val start = polyline[index - 1]
        val end = polyline[index]
        if (distancePointToSegment(point, start, end) <= tolerance) {
            return true
        }
    }

    if (polyline.size > 2) {
        val start = polyline.last()
        val end = polyline.first()
        if (distancePointToSegment(point, start, end) <= tolerance) {
            return true
        }
    }

    return false
}

private fun distancePointToSegment(point: Offset, start: Offset, end: Offset): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    if (dx == 0f && dy == 0f) {
        return hypot(point.x - start.x, point.y - start.y)
    }
    val lengthSquared = dx * dx + dy * dy
    val projection = (((point.x - start.x) * dx) + ((point.y - start.y) * dy)) / lengthSquared
    val clamped = projection.coerceIn(0f, 1f)
    val projectedX = start.x + clamped * dx
    val projectedY = start.y + clamped * dy
    return hypot(point.x - projectedX, point.y - projectedY)
}

private fun mapPoint(matrix: Matrix, x: Float, y: Float): Offset {
    val values = floatArrayOf(x, y)
    matrix.mapPoints(values)
    return Offset(values[0], values[1])
}

private fun inverseRotateAroundCenter(point: Offset, center: Offset, degrees: Float): Offset {
    if (degrees == 0f) {
        return point
    }
    val radians = Math.toRadians((-degrees).toDouble())
    val dx = point.x - center.x
    val dy = point.y - center.y
    val rotatedX = (dx * cos(radians) - dy * sin(radians)).toFloat()
    val rotatedY = (dx * sin(radians) + dy * cos(radians)).toFloat()
    return Offset(center.x + rotatedX, center.y + rotatedY)
}

private fun angleDegrees(point: Offset, center: Offset): Float {
    return Math.toDegrees(atan2((point.y - center.y).toDouble(), (point.x - center.x).toDouble())).toFloat()
}

private fun distance(first: Offset, second: Offset): Float {
    return hypot(first.x - second.x, first.y - second.y)
}

data class SelectionHandlePositions(
    val topLeft: Offset,
    val topCenter: Offset,
    val topRight: Offset,
    val rightCenter: Offset,
    val bottomRight: Offset,
    val bottomCenter: Offset,
    val bottomLeft: Offset,
    val leftCenter: Offset,
    val rotation: Offset,
    val center: Offset
)
