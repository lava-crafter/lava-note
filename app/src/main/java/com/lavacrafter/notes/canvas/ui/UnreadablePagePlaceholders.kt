// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Covers each page the document session could not load with an opaque placeholder that
 * says so. Input on these pages is refused separately (CanvasInputEnvironment.isPageWritable); this
 * layer takes no pointer input itself, so scrolling over it works as anywhere else.
 */
@Composable
internal fun BoxScope.UnreadablePagePlaceholders(
    failedPageIds: Set<Long>,
    pageLayout: PageLayout?,
    viewportTransform: CanvasViewportTransform,
    offsetXPx: () -> Float = { 0f },
) {
    if (failedPageIds.isEmpty() || pageLayout == null) return
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    failedPageIds.forEach { pageId ->
        val spec = pageLayout.pageSpecById(pageId) ?: return@forEach
        val rect = pageLayout.pageRect(spec)
        val a = viewportTransform.documentToScreen(Offset(rect.left, rect.top))
        val b = viewportTransform.documentToScreen(Offset(rect.right, rect.bottom))
        val left = min(a.x, b.x)
        val top = min(a.y, b.y)
        val width = abs(b.x - a.x)
        val height = abs(b.y - a.y)
        if (width < 1f || height < 1f) return@forEach
        Box(
            modifier = Modifier
                .offset { IntOffset((left + offsetXPx()).roundToInt(), top.roundToInt()) }
                .size(with(density) { width.toDp() }, with(density) { height.toDp() })
                .background(colors.surfaceVariant)
                .border(1.dp, colors.error),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.canvas_page_unreadable),
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
