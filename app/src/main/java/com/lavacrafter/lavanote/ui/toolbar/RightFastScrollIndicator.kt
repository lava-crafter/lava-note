package com.lavacrafter.notes.ui.toolbar

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
fun RightFastScrollIndicator(
    visible: Boolean,
    progress: Float,
    onProgressChange: (Float) -> Unit,
    onDragStateChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val thumbHeight = 42.dp
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .width(18.dp)
            .fillMaxHeight()
            .alpha(if (visible) 1f else 0f)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x33222222))
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        onDragStateChange(true)
                        val trackHeight = size.height.toFloat().coerceAtLeast(1f)
                        onProgressChange((offset.y / trackHeight).coerceIn(0f, 1f))
                    },
                    onDragEnd = { onDragStateChange(false) },
                    onDragCancel = { onDragStateChange(false) },
                ) { change, _ ->
                    change.consume()
                    val trackHeight = size.height.toFloat().coerceAtLeast(1f)
                    onProgressChange((change.position.y / trackHeight).coerceIn(0f, 1f))
                }
            },
    ) {
        val trackHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val thumbHeightPx = with(density) { thumbHeight.toPx() }
        val thumbTravelPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)

        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = 0,
                        y = (thumbTravelPx * progress.coerceIn(0f, 1f)).roundToInt(),
                    )
                }
                .width(18.dp)
                .height(thumbHeight)
                .clip(CircleShape)
                .background(Color(0xCC1E88E5)),
        )
    }
}
