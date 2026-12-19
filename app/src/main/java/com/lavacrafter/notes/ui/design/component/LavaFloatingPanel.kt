// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import kotlin.math.roundToInt

/** Where a floating panel opens next to the control that opened it. */
internal enum class LavaPanelSide { BELOW, ABOVE, LEFT, RIGHT }

internal object LavaFloatingPanelDefaults {
    /** Windows narrower than this show the panel as a sheet along the bottom edge. */
    val sheetBelowWindowWidth = 600.dp
    val cardWidth = 360.dp
    val sheetMaxWidth = 640.dp

    /** The least distance between a card and the window edges. */
    val windowMargin = 8.dp
    val anchorGap = 8.dp

    /** As high as the toolbar is lifted while it is dragged. */
    val elevation = 10.dp

    /** Transparent room around the card inside its window, so the shadow is not cut off. */
    val shadowRoom = 12.dp
}

/**
 * A panel that floats over the content, next to the control that opened it: a card that grows from
 * the control in wide windows, a sheet along the bottom edge in windows narrower than
 * [LavaFloatingPanelDefaults.sheetBelowWindowWidth]. Call it inside the control's [BoxScope], as a
 * dropdown menu.
 *
 * It is its own window above the content, so it stays above layers that draw over the composition
 * (low-latency ink). With [focusable] false a touch outside it is not modal: it reaches what is
 * below, which decides whether to close the panel. Set [closeWithoutAnimation] in the same frame as
 * [expanded] turns false to remove the panel at once instead of fading it out, for a close by a
 * touch that goes on to draw: a fading window would cover what is drawn.
 */
@Composable
internal fun BoxScope.LavaFloatingPanel(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    side: LavaPanelSide = LavaPanelSide.BELOW,
    focusable: Boolean = false,
    dismissOnClickOutside: Boolean = false,
    closeWithoutAnimation: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = LocalLavaMotion.current
    val progress = remember { Animatable(0f) }
    LaunchedEffect(expanded, closeWithoutAnimation) {
        when {
            expanded -> progress.animateTo(1f, motion.defaultCalmSpatial())
            closeWithoutAnimation -> progress.snapTo(0f)
            else -> progress.animateTo(0f, motion.fastEffects())
        }
    }
    // Only the part of the control that is in view counts, for a control on a scrolled toolbar.
    var visibleAnchor by remember { mutableStateOf<IntRect?>(null) }
    Spacer(
        Modifier.matchParentSize().onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            visibleAnchor = IntRect(
                bounds.left.roundToInt(),
                bounds.top.roundToInt(),
                bounds.right.roundToInt(),
                bounds.bottom.roundToInt(),
            )
        },
    )
    val showing = expanded || (!closeWithoutAnimation && progress.value > 0f)
    if (!showing) return

    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val windowWidth = with(density) { window.width.toDp() }
    val windowHeight = with(density) { window.height.toDp() }
    val sheet = windowWidth < LavaFloatingPanelDefaults.sheetBelowWindowWidth
    val margin = LavaFloatingPanelDefaults.windowMargin
    val room = LavaFloatingPanelDefaults.shadowRoom
    var transformOrigin by remember { mutableStateOf(TransformOrigin.Center) }
    val positionProvider = remember(side, sheet, density) {
        FloatingPanelPositionProvider(
            side = side,
            sheet = sheet,
            marginPx = with(density) { margin.roundToPx() },
            gapPx = with(density) { LavaFloatingPanelDefaults.anchorGap.roundToPx() },
            roomPx = with(density) { room.roundToPx() },
            visibleAnchor = { visibleAnchor },
            onPlaced = { transformOrigin = it },
        )
    }
    val panelWidth: Dp
    val maxHeight: Dp
    val shape: Shape
    val roomModifier: Modifier
    if (sheet) {
        panelWidth = min(windowWidth, LavaFloatingPanelDefaults.sheetMaxWidth)
        maxHeight = (windowHeight - margin * 4).coerceAtLeast(0.dp)
        shape = MaterialTheme.shapes.extraLarge.topOnly()
        roomModifier = Modifier.padding(top = room)
    } else {
        panelWidth = min(LavaFloatingPanelDefaults.cardWidth, windowWidth - margin * 2)
        maxHeight = (windowHeight - margin * 2).coerceAtLeast(0.dp)
        shape = MaterialTheme.shapes.extraLarge
        roomModifier = Modifier.padding(room)
    }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(
            focusable = focusable,
            dismissOnBackPress = focusable,
            dismissOnClickOutside = dismissOnClickOutside,
        ),
    ) {
        Surface(
            modifier = roomModifier
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    if (sheet) {
                        translationY = (1f - p) * size.height * SHEET_TRAVEL
                    } else {
                        scaleX = CARD_START_SCALE + (1f - CARD_START_SCALE) * p
                        scaleY = scaleX
                        this.transformOrigin = transformOrigin
                    }
                }
                .width(panelWidth)
                .heightIn(max = maxHeight)
                .then(modifier),
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = LavaFloatingPanelDefaults.elevation,
        ) {
            Column(content = content)
        }
    }
}

private const val CARD_START_SCALE = 0.85f
private const val SHEET_TRAVEL = 0.25f

private fun Shape.topOnly(): Shape =
    (this as? CornerBasedShape)?.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) ?: this

private class FloatingPanelPositionProvider(
    private val side: LavaPanelSide,
    private val sheet: Boolean,
    private val marginPx: Int,
    private val gapPx: Int,
    private val roomPx: Int,
    private val visibleAnchor: () -> IntRect?,
    private val onPlaced: (TransformOrigin) -> Unit,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val anchor = visibleAnchor()?.let { visible ->
            if (visible.overlaps(anchorBounds)) visible.intersect(anchorBounds) else null
        } ?: anchorBounds
        // The popup holds the panel inside transparent room for its shadow: the sheet has it on top only.
        val roomX = if (sheet) 0 else roomPx
        val panel = IntSize(popupContentSize.width - 2 * roomX, popupContentSize.height - (if (sheet) 1 else 2) * roomPx)
        val placement = floatingPanelPlacement(anchor, windowSize, panel, side, layoutDirection, marginPx, gapPx, sheet)
        onPlaced(placement.transformOrigin)
        return IntOffset(placement.offset.x - roomX, placement.offset.y - roomPx)
    }
}

internal data class FloatingPanelPlacement(val offset: IntOffset, val transformOrigin: TransformOrigin)

/**
 * Where a panel of size [panel] goes for a control at [anchor], both in window pixels. A card goes
 * on [side] of the control, or on the opposite side when only that one has room, lined up with the
 * control's start edge, and is pushed inside the window by at least [margin]. A sheet sits centered
 * on the bottom edge. The transform origin is the point of the panel nearest the control.
 */
internal fun floatingPanelPlacement(
    anchor: IntRect,
    window: IntSize,
    panel: IntSize,
    side: LavaPanelSide,
    layoutDirection: LayoutDirection,
    margin: Int,
    gap: Int,
    sheet: Boolean,
): FloatingPanelPlacement {
    if (sheet) {
        return FloatingPanelPlacement(
            IntOffset((window.width - panel.width) / 2, window.height - panel.height),
            TransformOrigin(0.5f, 1f),
        )
    }
    fun clampX(x: Int) = x.coerceIn(margin, (window.width - margin - panel.width).coerceAtLeast(margin))
    fun clampY(y: Int) = y.coerceIn(margin, (window.height - margin - panel.height).coerceAtLeast(margin))
    val roomBelow = window.height - margin - anchor.bottom - gap
    val roomAbove = anchor.top - gap - margin
    val roomRight = window.width - margin - anchor.right - gap
    val roomLeft = anchor.left - gap - margin
    val resolved = when (side) {
        LavaPanelSide.BELOW -> if (panel.height > roomBelow && panel.height <= roomAbove) LavaPanelSide.ABOVE else side
        LavaPanelSide.ABOVE -> if (panel.height > roomAbove && panel.height <= roomBelow) LavaPanelSide.BELOW else side
        LavaPanelSide.RIGHT -> if (panel.width > roomRight && panel.width <= roomLeft) LavaPanelSide.LEFT else side
        LavaPanelSide.LEFT -> if (panel.width > roomLeft && panel.width <= roomRight) LavaPanelSide.RIGHT else side
    }
    val offset = when (resolved) {
        LavaPanelSide.BELOW, LavaPanelSide.ABOVE -> {
            val startAligned = if (layoutDirection == LayoutDirection.Ltr) anchor.left else anchor.right - panel.width
            val y = if (resolved == LavaPanelSide.BELOW) anchor.bottom + gap else anchor.top - gap - panel.height
            IntOffset(clampX(startAligned), clampY(y))
        }
        LavaPanelSide.RIGHT, LavaPanelSide.LEFT -> {
            val x = if (resolved == LavaPanelSide.RIGHT) anchor.right + gap else anchor.left - gap - panel.width
            IntOffset(clampX(x), clampY(anchor.top))
        }
    }
    fun fraction(value: Int, start: Int, length: Int) =
        if (length <= 0) 0.5f else ((value - start).toFloat() / length).coerceIn(0f, 1f)
    val origin = when (resolved) {
        LavaPanelSide.BELOW -> TransformOrigin(fraction(anchor.center.x, offset.x, panel.width), 0f)
        LavaPanelSide.ABOVE -> TransformOrigin(fraction(anchor.center.x, offset.x, panel.width), 1f)
        LavaPanelSide.RIGHT -> TransformOrigin(0f, fraction(anchor.center.y, offset.y, panel.height))
        LavaPanelSide.LEFT -> TransformOrigin(1f, fraction(anchor.center.y, offset.y, panel.height))
    }
    return FloatingPanelPlacement(offset, origin)
}
