// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.BuildConfig

/** Debug-only input-space geometry for device tests that must acquire a moving thumb. */
data class CanvasFastScrollDebugSnapshot(
    val noteId: Long,
    val trackTop: Float,
    val trackBottom: Float,
    val thumbCenterX: Float,
    val thumbCenterY: Float,
    val thumbHeight: Float,
    val observedUptimeMs: Long,
    val visible: Boolean = false,
    val interactive: Boolean = false,
)

/** Latest actual DOWN admission, not a synthesized input or geometry-only guess. */
data class CanvasFastScrollDownDebugSnapshot(
    val noteId: Long,
    val x: Float,
    val y: Float,
    val thumbHit: Boolean,
    val interactive: Boolean,
    val twoFingerOnly: Boolean,
    val stylus: Boolean,
    val palm: Boolean,
    val owner: String,
    val observedUptimeMs: Long,
)

/** Read-only, bounded-free latest state; never consulted by the input or render paths. */
object CanvasFastScrollDebugDiagnostics {
    private val latestByNoteId = mutableMapOf<Long, CanvasFastScrollDebugSnapshot>()
    private val downByNoteId = mutableMapOf<Long, CanvasFastScrollDownDebugSnapshot>()

    @Synchronized
    fun publishDown(snapshot: CanvasFastScrollDownDebugSnapshot) {
        if (BuildConfig.DEBUG) downByNoteId[snapshot.noteId] = snapshot
    }

    @Synchronized
    fun latestDownForNote(noteId: Long): CanvasFastScrollDownDebugSnapshot? =
        if (BuildConfig.DEBUG) downByNoteId[noteId] else null

    @Synchronized
    fun publish(snapshot: CanvasFastScrollDebugSnapshot) {
        if (!BuildConfig.DEBUG) return
        latestByNoteId[snapshot.noteId] = snapshot
    }

    @Synchronized
    fun latestForNote(noteId: Long): CanvasFastScrollDebugSnapshot? =
        if (BuildConfig.DEBUG) latestByNoteId[noteId] else null

    @Synchronized
    fun clear() {
        if (!BuildConfig.DEBUG) return
        latestByNoteId.clear()
        downByNoteId.clear()
    }
}

internal val FastScrollGutterWidth = 48.dp
internal val FastScrollTrackEndInset = 10.dp
internal val FastScrollTrackVerticalInset = 12.dp
internal val FastScrollThumbHeight = 42.dp
internal val FastScrollVisualTrackWidth = 2.dp
internal val FastScrollVisualThumbWidth = 5.dp

internal data class CanvasFastScrollTrack(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val thumbHeight: Float,
    val thumbVerticalHitSlop: Float,
) {
    val thumbTravel: Float get() = (bottom - top - thumbHeight).coerceAtLeast(0f)

    fun contains(position: Offset): Boolean {
        return position.x in left..right && position.y in top..bottom
    }

    fun thumbBounds(progress: Float): Rect {
        val thumbTop = top + progress.coerceIn(0f, 1f) * thumbTravel
        return Rect(left, thumbTop, right, thumbTop + thumbHeight)
    }

    fun containsThumb(position: Offset, progress: Float): Boolean {
        val thumb = thumbBounds(progress)
        return position.x in thumb.left..thumb.right &&
            position.y in (thumb.top - thumbVerticalHitSlop)..(thumb.bottom + thumbVerticalHitSlop)
    }
}

internal data class FastScrollIndicatorGeometry(
    val track: CanvasFastScrollTrack,
    val thumbBounds: Rect,
)

/** Where the track has to start so that the thumb is not under the tab bar at [tabs]; all in the canvas's own pixels. */
internal fun fastScrollTopUnderTabs(tabs: Rect?, viewportWidth: Float, viewportHeight: Float, density: Density): Float {
    if (tabs == null) return 0f
    val right = viewportWidth - with(density) { FastScrollTrackEndInset.toPx() }
    val left = right - with(density) { FastScrollGutterWidth.toPx() }
    // In a low pane the thumb needs what room there is.
    return if (tabs.left < right && tabs.right > left && tabs.bottom in 0f..viewportHeight / 2) tabs.bottom else 0f
}

internal fun canvasFastScrollTrack(
    viewportWidth: Float,
    viewportHeight: Float,
    density: Density,
    visibleDocumentHeightPx: Float = viewportHeight,
    documentHeightPx: Float? = null,
    /** The track starts below this. */
    topPx: Float = 0f,
): CanvasFastScrollTrack {
    val gutterWidth = with(density) { FastScrollGutterWidth.toPx() }
    val endInset = with(density) { FastScrollTrackEndInset.toPx() }
    val verticalInset = with(density) { FastScrollTrackVerticalInset.toPx() }
    val trackTop = maxOf(verticalInset, topPx).coerceAtMost(viewportHeight.coerceAtLeast(0f))
    val trackBottom = (viewportHeight - verticalInset).coerceAtLeast(trackTop)
    val trackHeight = trackBottom - trackTop
    val minimumThumbHeight = with(density) { FastScrollThumbHeight.toPx() }.coerceAtMost(trackHeight)
    val proportionalThumbHeight = documentHeightPx?.takeIf { it > 0f }?.let { documentHeight ->
        trackHeight * (visibleDocumentHeightPx.coerceAtLeast(0f) / documentHeight).coerceIn(0f, 1f)
    } ?: minimumThumbHeight
    return CanvasFastScrollTrack(
        left = viewportWidth - endInset - gutterWidth,
        top = trackTop,
        right = viewportWidth - endInset,
        bottom = trackBottom,
        thumbHeight = proportionalThumbHeight.coerceIn(minimumThumbHeight, trackHeight),
        thumbVerticalHitSlop = with(density) { 8.dp.toPx() },
    )
}

internal fun fastScrollIndicatorGeometry(
    viewportWidth: Float,
    viewportHeight: Float,
    density: Density,
    visibleDocumentHeightPx: Float = viewportHeight,
    documentHeightPx: Float? = null,
    progress: Float,
    topPx: Float = 0f,
): FastScrollIndicatorGeometry {
    val track = canvasFastScrollTrack(
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        density = density,
        visibleDocumentHeightPx = visibleDocumentHeightPx,
        documentHeightPx = documentHeightPx,
        topPx = topPx,
    )
    return FastScrollIndicatorGeometry(track = track, thumbBounds = track.thumbBounds(progress))
}
