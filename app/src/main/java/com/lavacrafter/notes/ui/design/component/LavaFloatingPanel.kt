// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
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

    /**
     * The highest shadow a popup window draws whole: Compose gives its popup windows room outside their
     * edges for an 8 dp shadow. The panel fills its window to the edge, so a touch just outside the panel
     * goes to what is below.
     */
    val elevation = 8.dp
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
    /** A sheet stays on the bottom edge even if there is room for it above the control. */
    sheetCoversControl: Boolean = false,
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
    // Of the window below: the panel's own is only as large as the panel. The keyboard takes room from the bottom.
    val keyboard by rememberUpdatedState(WindowInsets.ime.getBottom(density))
    val windowBottom by rememberUpdatedState(window.height)
    val freeHeight = (windowHeight - with(density) { keyboard.toDp() }).coerceAtLeast(0.dp)
    var transformOrigin by remember { mutableStateOf(TransformOrigin.Center) }
    val positionProvider = remember(side, sheet, sheetCoversControl, density) {
        FloatingPanelPositionProvider(
            side = side,
            sheet = sheet,
            sheetCoversControl = sheetCoversControl,
            marginPx = with(density) { margin.roundToPx() },
            gapPx = with(density) { LavaFloatingPanelDefaults.anchorGap.roundToPx() },
            visibleAnchor = { visibleAnchor },
            freeHeight = { windowBottom - keyboard },
            onPlaced = { transformOrigin = it },
        )
    }
    val panelWidth: Dp
    val maxHeight: Dp
    val shape: Shape
    if (sheet) {
        panelWidth = min(windowWidth, LavaFloatingPanelDefaults.sheetMaxWidth)
        maxHeight = (freeHeight - margin * 4).coerceAtLeast(0.dp)
        shape = MaterialTheme.shapes.extraLarge.topOnly()
    } else {
        panelWidth = min(LavaFloatingPanelDefaults.cardWidth, windowWidth - margin * 2)
        maxHeight = (freeHeight - margin * 2).coerceAtLeast(0.dp)
        shape = MaterialTheme.shapes.extraLarge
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
        FloatingPanelSurface(
            progress = { progress.value },
            sheet = sheet,
            transformOrigin = { transformOrigin },
            shape = shape,
            containerColor = containerColor,
            modifier = Modifier.width(panelWidth).heightIn(max = maxHeight).then(modifier),
            content = content,
        )
    }
}

/**
 * The panel's surface, drawn as far open as [progress] says. The shadow is on a layer of its own that
 * does not fade: a half transparent layer cuts off what is drawn outside its edges, so a shadow inside
 * it would only appear once the panel is fully open. It rises with the panel instead, and is drawn
 * around the panel only, or it would show through the panel while that is still transparent.
 */
@Composable
internal fun FloatingPanelSurface(
    progress: () -> Float,
    sheet: Boolean,
    transformOrigin: () -> TransformOrigin,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val panelShape = shape
    Box(
        Modifier.graphicsLayer {
            val p = progress()
            if (sheet) {
                translationY = (1f - p) * size.height * SHEET_TRAVEL
            } else {
                scaleX = CARD_START_SCALE + (1f - CARD_START_SCALE) * p
                scaleY = scaleX
                this.transformOrigin = transformOrigin()
            }
        },
    ) {
        Spacer(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val inside = Path().apply { addOutline(panelShape.createOutline(size, layoutDirection, this@drawWithCache)) }
                    onDrawWithContent { clipPath(inside, ClipOp.Difference) { this@onDrawWithContent.drawContent() } }
                }
                .graphicsLayer {
                    shadowElevation = LavaFloatingPanelDefaults.elevation.toPx() * progress().coerceIn(0f, 1f)
                    this.shape = panelShape
                },
        )
        Surface(
            modifier = Modifier.graphicsLayer { alpha = progress().coerceIn(0f, 1f) }.then(modifier),
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(content = content)
        }
    }
}

private const val CARD_START_SCALE = 0.85f
private const val SHEET_TRAVEL = 0.25f

/** The shape with square bottom corners, for a sheet along the bottom edge. */
internal fun Shape.topOnly(): Shape =
    (this as? CornerBasedShape)?.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) ?: this

private class FloatingPanelPositionProvider(
    private val side: LavaPanelSide,
    private val sheet: Boolean,
    private val sheetCoversControl: Boolean,
    private val marginPx: Int,
    private val gapPx: Int,
    private val visibleAnchor: () -> IntRect?,
    /** The part of the window above the keyboard. */
    private val freeHeight: () -> Int,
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
        val placement = floatingPanelPlacement(anchor, IntSize(windowSize.width, minOf(windowSize.height, freeHeight())), popupContentSize, side, layoutDirection, marginPx, gapPx, sheet, sheetCoversControl)
        onPlaced(placement.transformOrigin)
        return placement.offset
    }
}

internal data class FloatingPanelPlacement(val offset: IntOffset, val transformOrigin: TransformOrigin)

/**
 * Where a panel of size [panel] goes for a control at [anchor], both in window pixels. A card goes
 * on [side] of the control, or on the opposite side when only that one has room, lined up with the
 * control's start edge, and is pushed inside the window by at least [margin]. A sheet sits centered
 * on the bottom edge, or just above the control when it would cover the control and there is room
 * above (a toolbar docked at the bottom), unless [sheetCoversControl]. The transform origin is the point of the panel nearest the
 * control.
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
    sheetCoversControl: Boolean = false,
): FloatingPanelPlacement {
    if (sheet) {
        val aboveControl = anchor.top - gap - panel.height
        val y = if (!sheetCoversControl && anchor.bottom > window.height - panel.height && aboveControl >= 0) aboveControl else window.height - panel.height
        return FloatingPanelPlacement(IntOffset((window.width - panel.width) / 2, y), TransformOrigin(0.5f, 1f))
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
