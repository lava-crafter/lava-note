// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import kotlin.math.roundToInt

internal data class WorkspaceNoteDrag(
    val noteId: Long,
    val title: String,
    val pointer: Offset,
    val tabRef: com.lavacrafter.notes.workspace.WorkspaceTabRef? = null,
)

@Composable
internal fun BoxScope.WorkspaceDragLayer(
    drag: WorkspaceNoteDrag,
    hit: WorkspaceDropHit,
    workspaceBounds: Rect,
    cancelHeightPx: Float,
    modifier: Modifier,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val accent = when (hit) {
        is WorkspaceDropHit.Pane -> (if (hit.enabled) colors.primary else colors.error).copy(alpha = 0.6f)
        WorkspaceDropHit.Cancel, WorkspaceDropHit.None -> Color.Transparent
    }
    // The cancel band is told apart by darkness, not hue: any hue could clash with the theme's.
    val cancelBand = colors.inverseSurface.copy(alpha = if (hit == WorkspaceDropHit.Cancel) 0.9f else 0.55f)
    Canvas(modifier) {
        if (hit is WorkspaceDropHit.Pane) {
            val preview = Rect(
                hit.previewBounds.left - workspaceBounds.left,
                hit.previewBounds.top - workspaceBounds.top,
                hit.previewBounds.right - workspaceBounds.left,
                hit.previewBounds.bottom - workspaceBounds.top,
            )
            drawRect(accent, topLeft = preview.topLeft, size = preview.size)
        }
        val cancelTop = size.height - cancelHeightPx
        drawRect(
            color = cancelBand,
            topLeft = Offset(0f, cancelTop),
            size = androidx.compose.ui.geometry.Size(size.width, cancelHeightPx),
        )
        drawCircle(colors.primary, radius = with(density) { 10.dp.toPx() }, center = drag.pointer - workspaceBounds.topLeft)
    }
    Surface(
        modifier = Modifier.offset {
            val local = drag.pointer - workspaceBounds.topLeft
            IntOffset(local.x.roundToInt() + 14, local.y.roundToInt() + 14)
        },
        tonalElevation = 8.dp,
        shape = MaterialTheme.shapes.small,
    ) { Text(drag.title, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) }
    Text(
        text = stringResource(R.string.common_cancel),
        color = colors.inverseOnSurface,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
    )
}
