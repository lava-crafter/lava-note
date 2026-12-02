// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import android.widget.OverScroller

internal interface ViewportFlingScroller {
    val currentX: Int
    val currentY: Int

    fun fling(
        startX: Int,
        startY: Int,
        velocityX: Int,
        velocityY: Int,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
    )

    fun computeScrollOffset(): Boolean

    fun forceFinished(finished: Boolean)
}

internal class AndroidViewportFlingScroller(
    private val delegate: OverScroller,
) : ViewportFlingScroller {
    override val currentX: Int
        get() = delegate.currX

    override val currentY: Int
        get() = delegate.currY

    override fun fling(
        startX: Int,
        startY: Int,
        velocityX: Int,
        velocityY: Int,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
    ) {
        delegate.fling(startX, startY, velocityX, velocityY, minX, maxX, minY, maxY)
    }

    override fun computeScrollOffset(): Boolean = delegate.computeScrollOffset()

    override fun forceFinished(finished: Boolean) {
        delegate.forceFinished(finished)
    }
}
