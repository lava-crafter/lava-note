// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import kotlin.math.roundToInt

/**
 * Where the menu that was opened last belongs, in the window. What an action of the menu opens can be
 * placed there with [LavaPanelAnchor], also when the row of the menu is gone by then.
 */
internal class LavaMenuAnchor {
    var bounds: IntRect? = null
}

/** Set by a screen that opens panels from its menus. */
internal val LocalLavaMenuAnchor = staticCompositionLocalOf<LavaMenuAnchor?> { null }

/** Goes beside a menu, in what the menu opens from. */
@Composable
internal fun RecordMenuAnchor(menuOpen: Boolean) {
    val anchor = LocalLavaMenuAnchor.current ?: return
    if (menuOpen) Spacer(Modifier.onGloballyPositioned { anchor.bounds = it.parentLayoutCoordinates?.boundsInWindow()?.roundToIntRect() })
}

/**
 * Fills a screen, over its content, and holds a [LavaFloatingPanel] at [bounds] in the window; without
 * them, as after the window changed its size, near the top of the screen.
 */
@Composable
internal fun LavaPanelAnchor(bounds: IntRect?, content: @Composable BoxScope.() -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        Box(
            if (bounds != null) with(density) {
                Modifier.absoluteOffset { IntOffset(bounds.left - origin.x.roundToInt(), bounds.top - origin.y.roundToInt()) }
                    .requiredSize(bounds.width.toDp(), bounds.height.toDp())
            } else {
                Modifier.align(Alignment.TopCenter).padding(top = 56.dp).width(LavaFloatingPanelDefaults.cardWidth).height(1.dp)
            },
            content = content,
        )
    }
}
