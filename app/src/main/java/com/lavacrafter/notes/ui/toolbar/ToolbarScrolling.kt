// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * Fades the toolbar content out over [length] at each end where more of it is scrolled out of
 * view, so a cut-off toolbar shows that it continues. Apply before the scroll modifier: the fade
 * stays at the edges of the visible part. A horizontal toolbar in a right-to-left layout starts
 * at the right, so there the backward fade is on the right and the forward fade on the left.
 */
internal fun Modifier.toolbarScrollFade(
    scrollState: ScrollState,
    orientation: ToolbarOrientation,
    length: Dp,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = length.toPx()
        val extent = if (orientation == ToolbarOrientation.HORIZONTAL) size.width else size.height
        if (fade <= 0f || extent <= 0f) return@drawWithContent
        val mirrored = orientation == ToolbarOrientation.HORIZONTAL &&
            layoutDirection == LayoutDirection.Rtl
        fun end(atOrigin: Boolean) {
            val from = if (atOrigin) 0f else extent
            val to = if (atOrigin) fade else extent - fade
            val (start, stop) = if (orientation == ToolbarOrientation.HORIZONTAL) {
                Offset(from, 0f) to Offset(to, 0f)
            } else {
                Offset(0f, from) to Offset(0f, to)
            }
            drawRect(
                brush = Brush.linearGradient(listOf(Color.Transparent, Color.Black), start, stop),
                blendMode = BlendMode.DstIn,
            )
        }
        if (scrollState.canScrollBackward) end(atOrigin = !mirrored)
        if (scrollState.canScrollForward) end(atOrigin = mirrored)
    }

/**
 * Holds one toolbar action. When [selected] becomes true, for example when leaving the lasso
 * returns to a tool that is scrolled out of view, the toolbar scrolls to show it clear of the
 * fade of [fadeLength] at its ends. It stays where it is when [keepScrollPosition] is true: the
 * user just tapped something on the bar, and a second tap there must not meet another button.
 */
@Composable
internal fun ToolbarActionSlot(
    selected: Boolean,
    keepScrollPosition: Boolean,
    orientation: ToolbarOrientation,
    slotSize: Dp,
    fadeLength: Dp,
    content: @Composable () -> Unit,
) {
    val requester = remember { BringIntoViewRequester() }
    val density = LocalDensity.current
    LaunchedEffect(selected) {
        if (!selected || keepScrollPosition) return@LaunchedEffect
        val fade = with(density) { fadeLength.toPx() }
        val side = with(density) { slotSize.toPx() }
        val slot = Rect(0f, 0f, side, side)
        requester.bringIntoView(
            if (orientation == ToolbarOrientation.HORIZONTAL) {
                slot.copy(left = slot.left - fade, right = slot.right + fade)
            } else {
                slot.copy(top = slot.top - fade, bottom = slot.bottom + fade)
            },
        )
    }
    Box(Modifier.bringIntoViewRequester(requester)) { content() }
}
