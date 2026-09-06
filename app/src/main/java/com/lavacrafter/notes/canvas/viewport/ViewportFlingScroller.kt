package com.lavacrafter.notes.canvas.viewport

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
