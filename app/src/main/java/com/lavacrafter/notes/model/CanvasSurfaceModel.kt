// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

import android.graphics.RectF
import android.util.Size

const val DEFAULT_INFINITE_GRID_SIZE_PX = 48f

sealed interface CanvasSurfaceModel {
    data class Paged(
        val pageLayout: PageLayout?,
        val documentBounds: RectF,
    ) : CanvasSurfaceModel

    data class Infinite(
        val contentBounds: RectF?,
        val gridSizePx: Float = DEFAULT_INFINITE_GRID_SIZE_PX,
    ) : CanvasSurfaceModel
}

fun resolveCanvasSurfaceModel(
    canvasConfig: CanvasConfig,
    pageLayout: PageLayout?,
    contentBounds: RectF?,
): CanvasSurfaceModel? {
    return resolveCanvasSurfaceModel(
        canvasConfig = canvasConfig,
        pageLayout = pageLayout,
        contentBounds = contentBounds,
        canvasDimensions = null,
    )
}

fun resolveCanvasSurfaceModel(
    canvasConfig: CanvasConfig,
    pageLayout: PageLayout?,
    contentBounds: RectF?,
    canvasDimensions: Size?,
    infiniteGridSizePx: Float = DEFAULT_INFINITE_GRID_SIZE_PX,
): CanvasSurfaceModel? {
    if (canvasConfig.format == CanvasFormat.INFINITE) {
        return CanvasSurfaceModel.Infinite(
            contentBounds = contentBounds?.let(::RectF),
            gridSizePx = infiniteGridSizePx,
        )
    }

    val documentBounds = pageLayout?.let {
        RectF(0f, 0f, it.documentWidthPx, it.documentHeightPx)
    } ?: canvasDimensions?.let {
        RectF(0f, 0f, it.width.toFloat(), it.height.toFloat())
    } ?: canvasConfig.dimensions?.let {
        RectF(0f, 0f, it.width.toFloat(), it.height.toFloat())
    }

    return documentBounds?.let {
        CanvasSurfaceModel.Paged(
            pageLayout = pageLayout,
            documentBounds = it,
        )
    }
}
