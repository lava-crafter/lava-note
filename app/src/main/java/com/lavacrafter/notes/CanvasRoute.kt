package com.lavacrafter.notes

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
