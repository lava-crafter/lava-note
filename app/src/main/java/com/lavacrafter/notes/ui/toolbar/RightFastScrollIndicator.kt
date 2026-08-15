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


import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.ui.FastScrollGutterWidth
import com.lavacrafter.notes.canvas.ui.FastScrollThumbHeight
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import kotlin.math.roundToInt
import kotlin.math.max

@Composable
fun RightFastScrollIndicator(
    visible: Boolean,
    progress: Float,
    documentHeightPx: Float? = null,
    viewportScale: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val thumbHeight = FastScrollThumbHeight
    val density = LocalDensity.current
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) 120 else 220),
        label = "fastScrollAlpha",
    )

    BoxWithConstraints(
        modifier = modifier
            .width(FastScrollGutterWidth)
            .fillMaxHeight()
            .alpha(indicatorAlpha)
    ) {
        val trackHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val minimumThumbHeightPx = with(density) { thumbHeight.toPx() }
        val thumbHeightPx = documentHeightPx?.takeIf { it > 0f }?.let { documentHeight ->
            max(minimumThumbHeightPx, trackHeightPx * (trackHeightPx / viewportScale.coerceAtLeast(0.001f) / documentHeight))
        }?.coerceAtMost(trackHeightPx) ?: minimumThumbHeightPx.coerceAtMost(trackHeightPx)
        val thumbTravelPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)

        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(18.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x33222222)),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            x = 0,
                            y = (thumbTravelPx * progress.coerceIn(0f, 1f)).roundToInt(),
                        )
                    }
                    .width(18.dp)
                    .height(with(density) { thumbHeightPx.toDp() })
                    .automationTag(AutomationTags.fastScrollThumb)
                    .clip(CircleShape)
                    .background(Color(0xCC1E88E5)),
            )
        }
    }
}
