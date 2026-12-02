// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.data.ImageCropRect
import com.lavacrafter.notes.data.ImageObjectData
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal fun ImageObjectData.withCrop(next: ImageCropRect): ImageObjectData {
    require(next.isValid())
    if (next == crop) return this
    val fullWidth = fullSourceWidth
    val fullHeight = fullSourceHeight
    val dx = ((next.left + next.right) - (crop.left + crop.right)) * 0.5f * fullWidth
    val dy = ((next.top + next.bottom) - (crop.top + crop.bottom)) * 0.5f * fullHeight
    val angle = Math.toRadians(rotationDegrees.toDouble())
    val nextWidth = fullWidth * next.width
    val nextHeight = fullHeight * next.height
    return copy(
        xOnPage = xOnPage + width * 0.5f + (dx * cos(angle) - dy * sin(angle)).toFloat() - nextWidth * 0.5f,
        yOnPage = yOnPage + height * 0.5f + (dx * sin(angle) + dy * cos(angle)).toFloat() - nextHeight * 0.5f,
        width = nextWidth,
        height = nextHeight,
        crop = next,
    )
}

internal data class ImageCropDraft(val before: ImageObjectData, val crop: ImageCropRect) {
    val fullImage: ImageObjectData get() = before.withCrop(ImageCropRect())
    val result: ImageObjectData get() = before.withCrop(crop)
}

internal class ImageCropSession {
    var draft: ImageCropDraft? by mutableStateOf(null)
        private set
    private var drag: Drag? = null
    private data class Drag(val handle: SelectionHandle, val point: Offset, val crop: ImageCropRect)

    fun begin(image: ImageObjectData) {
        require(image.crop.isValid())
        draft = ImageCropDraft(image, image.crop)
        drag = null
    }

    fun cancel() {
        draft = null
        drag = null
    }

    fun finish(): ImageCropDraft? = draft.also { cancel() }

    fun sourcePoint(pointOnPage: Offset): Offset {
        val image = checkNotNull(draft).before
        val angle = Math.toRadians(-image.rotationDegrees.toDouble())
        val dx = pointOnPage.x - image.xOnPage - image.width * 0.5f
        val dy = pointOnPage.y - image.yOnPage - image.height * 0.5f
        return Offset(
            (dx * cos(angle) - dy * sin(angle)).toFloat() / image.fullSourceWidth + (image.crop.left + image.crop.right) * 0.5f,
            (dx * sin(angle) + dy * cos(angle)).toFloat() / image.fullSourceHeight + (image.crop.top + image.crop.bottom) * 0.5f,
        )
    }

    fun beginDrag(pointOnPage: Offset, radiusOnPage: Float): SelectionHandle {
        val current = draft ?: return SelectionHandle.NONE
        val point = sourcePoint(pointOnPage)
        val crop = current.crop
        val width = current.before.fullSourceWidth
        val height = current.before.fullSourceHeight
        val centerX = (crop.left + crop.right) * 0.5f
        val centerY = (crop.top + crop.bottom) * 0.5f
        val handles = listOf(
            SelectionHandle.TOP_LEFT to Offset(crop.left, crop.top),
            SelectionHandle.TOP_RIGHT to Offset(crop.right, crop.top),
            SelectionHandle.BOTTOM_RIGHT to Offset(crop.right, crop.bottom),
            SelectionHandle.BOTTOM_LEFT to Offset(crop.left, crop.bottom),
            SelectionHandle.TOP_CENTER to Offset(centerX, crop.top),
            SelectionHandle.RIGHT_CENTER to Offset(crop.right, centerY),
            SelectionHandle.BOTTOM_CENTER to Offset(centerX, crop.bottom),
            SelectionHandle.LEFT_CENTER to Offset(crop.left, centerY),
        )
        val candidates = if (point.x in crop.left..crop.right && point.y in crop.top..crop.bottom) {
            handles + (SelectionHandle.MOVE to Offset(centerX, centerY))
        } else handles
        val nearest = candidates.map { (handle, position) ->
            handle to hypot((point.x - position.x) * width, (point.y - position.y) * height)
        }.filter { it.second <= radiusOnPage }.minByOrNull { it.second }?.first
        val handle = nearest ?: when {
            point.x in crop.left..crop.right && abs(point.y - crop.top) * height <= radiusOnPage -> SelectionHandle.TOP_CENTER
            point.x in crop.left..crop.right && abs(point.y - crop.bottom) * height <= radiusOnPage -> SelectionHandle.BOTTOM_CENTER
            point.y in crop.top..crop.bottom && abs(point.x - crop.left) * width <= radiusOnPage -> SelectionHandle.LEFT_CENTER
            point.y in crop.top..crop.bottom && abs(point.x - crop.right) * width <= radiusOnPage -> SelectionHandle.RIGHT_CENTER
            point.x in crop.left..crop.right && point.y in crop.top..crop.bottom -> SelectionHandle.MOVE
            else -> SelectionHandle.NONE
        }
        drag = handle.takeUnless { it == SelectionHandle.NONE }?.let { Drag(it, point, crop) }
        return handle
    }

    fun updateDrag(pointOnPage: Offset) {
        val current = draft ?: return
        val start = drag ?: return
        val point = sourcePoint(pointOnPage)
        val dx = point.x - start.point.x
        val dy = point.y - start.point.y
        val original = start.crop
        val minWidth = 1f / (current.before.intrinsicWidth.takeIf { it > 0 }?.toFloat() ?: current.before.fullSourceWidth.coerceAtLeast(1f))
        val minHeight = 1f / (current.before.intrinsicHeight.takeIf { it > 0 }?.toFloat() ?: current.before.fullSourceHeight.coerceAtLeast(1f))
        val handle = start.handle
        val next = if (handle == SelectionHandle.MOVE) {
            val x = dx.coerceIn(-original.left, 1f - original.right)
            val y = dy.coerceIn(-original.top, 1f - original.bottom)
            ImageCropRect(original.left + x, original.top + y, original.right + x, original.bottom + y)
        } else {
            val left = handle in listOf(SelectionHandle.TOP_LEFT, SelectionHandle.LEFT_CENTER, SelectionHandle.BOTTOM_LEFT)
            val right = handle in listOf(SelectionHandle.TOP_RIGHT, SelectionHandle.RIGHT_CENTER, SelectionHandle.BOTTOM_RIGHT)
            val top = handle in listOf(SelectionHandle.TOP_LEFT, SelectionHandle.TOP_CENTER, SelectionHandle.TOP_RIGHT)
            val bottom = handle in listOf(SelectionHandle.BOTTOM_LEFT, SelectionHandle.BOTTOM_CENTER, SelectionHandle.BOTTOM_RIGHT)
            ImageCropRect(
                if (left) (original.left + dx).coerceIn(0f, original.right - minWidth.coerceAtMost(original.width)) else original.left,
                if (top) (original.top + dy).coerceIn(0f, original.bottom - minHeight.coerceAtMost(original.height)) else original.top,
                if (right) (original.right + dx).coerceIn(original.left + minWidth.coerceAtMost(original.width), 1f) else original.right,
                if (bottom) (original.bottom + dy).coerceIn(original.top + minHeight.coerceAtMost(original.height), 1f) else original.bottom,
            )
        }
        draft = current.copy(crop = next)
    }

    fun endDrag(cancel: Boolean = false) {
        if (cancel) drag?.let { start -> draft = draft?.copy(crop = start.crop) }
        drag = null
    }
}
