package com.lavacrafter.notes.ui.toolbar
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


import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.material3.MaterialTheme
import com.lavacrafter.notes.canvas.ui.FastScrollVisualThumbWidth
import com.lavacrafter.notes.canvas.ui.FastScrollVisualTrackWidth
import com.lavacrafter.notes.canvas.ui.fastScrollIndicatorGeometry
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import kotlin.math.roundToInt

@Composable
fun RightFastScrollIndicator(
    visible: Boolean,
    progress: Float,
    documentHeightPx: Float? = null,
    visibleDocumentHeightPx: Float,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val motion = LocalLavaMotion.current
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = if (visible) motion.microMillis else motion.standardMillis,
        ),
        label = "fastScrollAlpha",
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .alpha(indicatorAlpha)
    ) {
        val geometry = fastScrollIndicatorGeometry(
            viewportWidth = constraints.maxWidth.toFloat(),
            viewportHeight = constraints.maxHeight.toFloat(),
            density = density,
            visibleDocumentHeightPx = visibleDocumentHeightPx,
            documentHeightPx = documentHeightPx,
            progress = progress,
        )
        val track = geometry.track
        val trackHeightPx = track.bottom - track.top
        val visualThumbWidthPx = with(density) { FastScrollVisualThumbWidth.toPx() }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    IntOffset(
                        x = (track.right - visualThumbWidthPx).roundToInt(),
                        y = track.top.roundToInt(),
                    )
                }
                .width(FastScrollVisualThumbWidth)
                .height(with(density) { trackHeightPx.toDp() })
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .width(FastScrollVisualTrackWidth)
                    .fillMaxHeight()
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)),
            ) {}
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            x = 0,
                            y = (geometry.thumbBounds.top - track.top).roundToInt(),
                        )
                    }
                    .width(FastScrollVisualThumbWidth)
                    .height(with(density) { geometry.thumbBounds.height.toDp() })
                    .automationTag(AutomationTags.fastScrollThumb)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)),
            )
        }
    }
}
