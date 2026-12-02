// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

@Composable
internal fun CanvasRoute(
    modifier: Modifier = Modifier,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier, content = content)
}

@Composable
internal fun BoxWithConstraintsScope.CanvasRouteLayers(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier,
        contentAlignment = contentAlignment,
        content = content,
    )
}

@Composable
internal fun BoxWithConstraintsScope.CanvasRouteSlots(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    surfaceLayer: @Composable BoxScope.() -> Unit,
    overlayLayer: @Composable BoxScope.() -> Unit,
    chromeLayer: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier,
        contentAlignment = contentAlignment,
    ) {
        surfaceLayer()
        overlayLayer()
        chromeLayer()
    }
}

/**
 * A restart scope of its own (Phase 9B record §19). State read inside [content] while composing invalidates only
 * [content], not the route content that calls this. Work that has to run on every viewport frame (the page demand
 * motion sample, the fast scroll visibility timer) lives in one of these, so a pan or fling does not recompose the
 * whole route content.
 */
@Composable
internal fun CanvasRouteFrameScope(content: @Composable () -> Unit) {
    content()
}
