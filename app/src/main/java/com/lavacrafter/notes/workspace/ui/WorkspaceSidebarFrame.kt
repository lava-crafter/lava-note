// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.LocalBottomNoticeClearance
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarToggleDefaults
import com.lavacrafter.notes.canvas.ui.LocalSidebarRestingHeight
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.canvas.ui.SidebarSheetHeight
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanelDefaults
import com.lavacrafter.notes.ui.design.component.topOnly
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal object WorkspaceSidebarDefaults {
    val cardWidth = 320.dp

    /** Between the card and the window edges and the docked toolbar. */
    val margin = 8.dp

    /** A card let go closer than this share of its width to its open place closes. */
    const val SWIPE_CLOSE_FRACTION = 1f / 3f

    /** A fling at least this fast closes the card, or moves the sheet one height, wherever it is let go. */
    val swipeCloseVelocity = 400.dp

    /** The strip at the top of the sheet that drags it. */
    val sheetHandleHeight = 32.dp
}

/** Where the sidebar goes in the workspace: a card in wide areas, a sheet along the bottom in narrow ones. */
internal sealed interface SidebarPlacement

/**
 * Offsets of the card from the start and top edges, and its size. With [coversToggle] it lies over the
 * sidebar button that floats on the page, and shows a button of its own in the same place.
 */
internal data class SidebarCardPlacement(
    val start: Dp,
    val top: Dp,
    val width: Dp,
    val height: Dp,
    val coversToggle: Boolean,
) : SidebarPlacement

/**
 * The bottom sheet between [start] and [end], resting [bottom] above the bottom edge. It is
 * [halfHeight] or [fullHeight] tall; at full height its top is [top] from the top edge.
 */
internal data class SidebarSheetPlacement(
    val start: Dp,
    val end: Dp,
    val top: Dp,
    val bottom: Dp,
    val halfHeight: Dp,
    val fullHeight: Dp,
) : SidebarPlacement

/**
 * Places the sidebar. Areas narrower than [LavaFloatingPanelDefaults.sheetBelowWindowWidth] get a
 * sheet along the bottom edge, wider ones a card on the start side. The workspace fills the window,
 * so this is the window width, but measuring the area keeps a narrowed workspace on the sheet.
 */
internal fun sidebarPlacement(
    availableWidth: Dp,
    availableHeight: Dp,
    regions: CanvasChromeRegions,
    dockEdge: ToolbarDockEdge,
): SidebarPlacement = if (availableWidth < LavaFloatingPanelDefaults.sheetBelowWindowWidth) {
    sidebarSheetPlacement(availableHeight, regions, dockEdge)
} else {
    sidebarCardPlacement(availableWidth, availableHeight, regions, dockEdge)
}

/** Whether the sidebar button sits on the docked toolbar's band; otherwise it floats over the page. */
private fun toggleOnBand(dockEdge: ToolbarDockEdge) = dockEdge == ToolbarDockEdge.TOP || dockEdge == ToolbarDockEdge.BOTTOM

/**
 * The card on the start side, [WorkspaceSidebarDefaults.margin] from the edges and from the docked
 * toolbar. A button floating over the page does not push it down: the card shows the button itself.
 */
internal fun sidebarCardPlacement(
    availableWidth: Dp,
    availableHeight: Dp,
    regions: CanvasChromeRegions,
    dockEdge: ToolbarDockEdge,
): SidebarCardPlacement {
    val margin = WorkspaceSidebarDefaults.margin
    val top = regions.topChromeHeight + margin
    val bottom = regions.bottomChromeHeight + margin
    val usableWidth = availableWidth - regions.leftChromeWidth - regions.rightChromeWidth - margin * 2
    return SidebarCardPlacement(
        start = regions.leftChromeWidth + margin,
        top = top,
        width = min(WorkspaceSidebarDefaults.cardWidth, usableWidth).coerceAtLeast(0.dp),
        height = (availableHeight - top - bottom).coerceAtLeast(0.dp),
        coversToggle = !toggleOnBand(dockEdge),
    )
}

/**
 * The sheet spans the area between docked toolbars on the sides and rests above a toolbar docked
 * at the bottom, like a panel does above the button that opened it. Half height is half the page
 * area; full height leaves the tab bar and the sidebar button, which closes the sheet, in view.
 */
internal fun sidebarSheetPlacement(
    availableHeight: Dp,
    regions: CanvasChromeRegions,
    dockEdge: ToolbarDockEdge,
): SidebarSheetPlacement {
    val top = regions.topChromeHeight + WorkspaceSidebarDefaults.margin +
        if (toggleOnBand(dockEdge)) 0.dp else CanvasSidebarToggleDefaults.inset + CanvasSidebarToggleDefaults.size
    val bottom = regions.bottomChromeHeight
    val fullHeight = (availableHeight - top - bottom).coerceAtLeast(0.dp)
    val pageHeight = availableHeight - regions.topChromeHeight - regions.bottomChromeHeight
    return SidebarSheetPlacement(
        start = regions.leftChromeWidth,
        end = regions.rightChromeWidth,
        top = top,
        bottom = bottom,
        halfHeight = min(fullHeight, pageHeight / 2).coerceAtLeast(0.dp),
        fullHeight = fullHeight,
    )
}

/**
 * Draws the editor sidebar from [state] at [placement], and closes it with the back key. A card
 * springs in from the start edge and closes with a swipe toward it; a sheet springs up to half
 * height and its handle drags it to full height or down to close. Other closes slide it out
 * quickly, except a close without animation (a touch on the page), which removes it in the same
 * frame.
 */
@Composable
internal fun BoxScope.WorkspaceSidebarFrame(
    state: CanvasSidebarHostState,
    placement: SidebarPlacement,
    content: CanvasSidebarContent,
) {
    // Registered after the workspace's own handler, so back closes the sidebar and goes no further.
    BackHandler(enabled = state.visible) { state.close(SidebarCloseReason.Back) }

    val density = LocalDensity.current
    // A sheet gives way to the keyboard, which can cover more than the docked toolbar below it.
    val sheet = (placement as? SidebarSheetPlacement)?.let { sheetPlacement ->
        val imeBottom = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val bottom = maxOf(sheetPlacement.bottom, imeBottom)
        val fullHeight = (sheetPlacement.fullHeight - (bottom - sheetPlacement.bottom)).coerceAtLeast(0.dp)
        sheetPlacement.copy(bottom = bottom, fullHeight = fullHeight, halfHeight = min(sheetPlacement.halfHeight, fullHeight)) to
            fullHeight
    }
    // The open place: 1 for a card. For a sheet, its height as a share of full height.
    val openTarget = sheet?.let { (sheetPlacement, fullHeight) ->
        when {
            fullHeight <= 0.dp -> 0f
            state.sheetHeight == SidebarSheetHeight.Full -> 1f
            else -> (sheetPlacement.halfHeight / fullHeight).coerceIn(0f, 1f)
        }
    } ?: 1f

    val motion = LocalLavaMotion.current
    // 0 is hidden; the opening spring may overshoot the open place a little.
    val progress = remember { Animatable(0f) }
    var present by remember { mutableStateOf(false) }
    val shown = state.visible || state.keepComposed
    LaunchedEffect(shown, openTarget) {
        if (shown) {
            present = true
            progress.animateTo(openTarget, motion.defaultSpatial())
        } else if (state.closedWithoutAnimation) {
            progress.snapTo(0f)
            present = false
        } else {
            progress.animateTo(0f, motion.fastCalmSpatial())
            present = false
        }
    }
    // Decided while composing, not in the effect: a close by a touch on the page must not leave
    // the sidebar over the stroke for one more frame.
    if (!shown && (!present || state.closedWithoutAnimation)) return

    // Hidden under a dragged note, but still composed: the drag gesture lives in the sidebar.
    val hiddenForDrag = state.keepComposed && !state.visible
    val look = when (placement) {
        is SidebarCardPlacement -> sidebarCardLook(state, placement, progress, hiddenForDrag)
        is SidebarSheetPlacement -> {
            val (sheetPlacement, fullHeight) = requireNotNull(sheet)
            sidebarSheetLook(state, sheetPlacement, fullHeight, progress, hiddenForDrag)
        }
    }
    val restingHeight = sheet?.let { (_, fullHeight) -> fullHeight * openTarget - WorkspaceSidebarDefaults.sheetHandleHeight }
        ?: Dp.Unspecified
    // Rotating a phone turns the sheet into a card and back. Both are this one tree, so the content
    // keeps what the user is doing in it: a search, a scroll position, an open dialog. It must not be
    // movable content instead: closing the sidebar then crashed Compose ("Missed recording an endGroup").
    Box(look.area) {
        Surface(
            modifier = look.surface,
            shape = look.shape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = LavaFloatingPanelDefaults.elevation,
        ) {
            Column(Modifier.fillMaxSize()) {
                look.handle?.invoke()
                CompositionLocalProvider(LocalSidebarRestingHeight provides restingHeight) {
                    Box(look.content, content = content)
                }
            }
        }
    }
}

/** What differs between the card and the sheet around the same content. */
private class SidebarLook(
    val area: Modifier,
    val surface: Modifier,
    val shape: Shape,
    val content: Modifier,
    val handle: (@Composable () -> Unit)? = null,
)

@Composable
private fun BoxScope.sidebarCardLook(
    state: CanvasSidebarHostState,
    placement: SidebarCardPlacement,
    progress: Animatable<Float, AnimationVector1D>,
    hiddenForDrag: Boolean,
): SidebarLook {
    val density = LocalDensity.current
    val motion = LocalLavaMotion.current
    val scope = rememberCoroutineScope()
    val towardStart = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val travelPx = with(density) { (placement.width + placement.start).toPx() }.coerceAtLeast(1f)
    val swipeCloseVelocityPx = with(density) { WorkspaceSidebarDefaults.swipeCloseVelocity.toPx() }
    // The card follows the finger toward the start edge; let go, it closes or springs back.
    val dragState = rememberDraggableState { delta ->
        val target = (progress.value - towardStart * delta / travelPx).coerceIn(0f, 1f)
        scope.launch { progress.snapTo(target) }
    }
    return SidebarLook(
        area = Modifier.matchParentSize(),
        surface = Modifier
            .align(Alignment.TopStart)
            .padding(start = placement.start, top = placement.top)
            .size(placement.width, placement.height)
            .automationTag(AutomationTags.canvasSidebar)
            .graphicsLayer {
                translationX = towardStart * (1f - progress.value) * travelPx
                alpha = if (hiddenForDrag) 0f else 1f
            }
            .blockTouchesBelow()
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                enabled = state.visible,
                onDragStopped = { velocity ->
                    // Closed while it was dragged: the exit is running, and springing back would cancel it.
                    if (!state.visible) return@draggable
                    val towardStartVelocity = towardStart * velocity
                    if (progress.value < 1f - WorkspaceSidebarDefaults.SWIPE_CLOSE_FRACTION ||
                        towardStartVelocity > swipeCloseVelocityPx
                    ) {
                        state.close(SidebarCloseReason.Swipe)
                    } else {
                        progress.animateTo(1f, motion.fastCalmSpatial())
                    }
                },
            ),
        shape = MaterialTheme.shapes.extraLarge,
        content = Modifier.fillMaxSize(),
    )
}

@Composable
private fun BoxScope.sidebarSheetLook(
    state: CanvasSidebarHostState,
    placement: SidebarSheetPlacement,
    fullHeight: Dp,
    progress: Animatable<Float, AnimationVector1D>,
    hiddenForDrag: Boolean,
): SidebarLook {
    val density = LocalDensity.current
    val motion = LocalLavaMotion.current
    val scope = rememberCoroutineScope()
    val fullPx = with(density) { fullHeight.toPx() }.coerceAtLeast(1f)
    val halfShare = if (fullHeight > 0.dp) (placement.halfHeight / fullHeight).coerceIn(0f, 1f) else 0f
    val flingVelocityPx = with(density) { WorkspaceSidebarDefaults.swipeCloseVelocity.toPx() }
    val dragState = rememberDraggableState { delta ->
        val target = (progress.value - delta / fullPx).coerceIn(0f, 1f)
        scope.launch { progress.snapTo(target) }
    }

    fun settle(target: SidebarSheetHeight?) {
        // Closed while it was dragged: the exit is running, and springing back would cancel it.
        if (!state.visible) return
        if (target == null) {
            state.close(SidebarCloseReason.Swipe)
            return
        }
        fun shareAt(height: SidebarSheetHeight) = if (height == SidebarSheetHeight.Full) 1f else halfShare
        val share = shareAt(target)
        // The frame moves the sheet when its open place changes. Above a keyboard both heights can
        // be the same place, so changing the height alone would leave it where it was let go.
        val openPlaceChanges = share != shareAt(state.sheetHeight)
        state.sheetHeight = target
        if (!openPlaceChanges) scope.launch { progress.animateTo(share, motion.fastCalmSpatial()) }
    }

    // The app's storage notices rise above the sheet instead of covering its lower part. The top
    // edge is worked out when the notices are laid out, so a moving sheet only moves them.
    val noticeClearance = LocalBottomNoticeClearance.current
    val restingBottomInWindow = remember { mutableFloatStateOf(0f) }
    val latestFullPx = rememberUpdatedState(fullPx)
    if (noticeClearance != null) {
        DisposableEffect(noticeClearance, hiddenForDrag) {
            val sheetTop = { restingBottomInWindow.floatValue - progress.value * latestFullPx.value }
            if (!hiddenForDrag) noticeClearance.sheetTopInWindow = sheetTop
            onDispose { if (noticeClearance.sheetTopInWindow === sheetTop) noticeClearance.sheetTopInWindow = null }
        }
    }

    val handleDescription = stringResource(R.string.canvas_sidebar_resize_handle)
    val otherHeight = if (state.sheetHeight == SidebarSheetHeight.Full) SidebarSheetHeight.Half else SidebarSheetHeight.Full
    // Clipped at its resting edge: opening and closing, the sheet slides from and to there, not over a
    // toolbar docked below it. The room above full height keeps its shadow.
    return SidebarLook(
        area = Modifier
            .align(Alignment.BottomStart)
            .padding(start = placement.start, end = placement.end, bottom = placement.bottom)
            .fillMaxWidth()
            .height(fullHeight + LavaFloatingPanelDefaults.elevation * 2)
            .onGloballyPositioned { restingBottomInWindow.floatValue = it.boundsInWindow().bottom }
            .clipToBounds(),
        surface = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            // The sheet is laid out at least half height and slid down below that, so its content
            // reflows only between half and full height.
            .layout { measurable, constraints ->
                val height = (progress.value * fullPx).coerceIn(halfShare * fullPx, fullPx).roundToInt()
                val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(placeable.width, height) { placeable.place(0, 0) }
            }
            .automationTag(AutomationTags.canvasSidebar)
            .graphicsLayer {
                translationY = size.height - progress.value * fullPx
                alpha = if (hiddenForDrag) 0f else 1f
            }
            .blockTouchesBelow(),
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        content = Modifier
            .fillMaxSize()
            // Typing (the note search) needs the room above the keyboard.
            .onFocusChanged { if (it.hasFocus) state.sheetHeight = SidebarSheetHeight.Full },
        handle = {
            // Only the handle drags the sheet: the lists below scroll, and pages and notes are
            // long-pressed and dragged, without competing with it.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(WorkspaceSidebarDefaults.sheetHandleHeight)
                    .automationTag(AutomationTags.canvasSidebarHandle)
                    .semantics {
                        contentDescription = handleDescription
                        onClick(label = handleDescription) {
                            settle(otherHeight)
                            true
                        }
                    }
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        enabled = state.visible,
                        onDragStopped = { velocity ->
                            settle(sheetRestingHeight(progress.value, halfShare, velocity, flingVelocityPx))
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), MaterialTheme.shapes.extraSmall),
                )
            }
        },
    )
}

/**
 * Where a sheet let go at [share] of its full height comes to rest, or null to close: a fling
 * moves it one height up or down; otherwise it goes to the nearer height, and closes when let go
 * well below half height.
 */
internal fun sheetRestingHeight(share: Float, halfShare: Float, velocity: Float, flingVelocity: Float): SidebarSheetHeight? =
    when {
        velocity > flingVelocity -> if (share > halfShare + SHEET_SETTLE_SLACK) SidebarSheetHeight.Half else null
        velocity < -flingVelocity -> SidebarSheetHeight.Full
        share < halfShare * SHEET_CLOSE_SHARE_OF_HALF -> null
        share < (halfShare + 1f) / 2f -> SidebarSheetHeight.Half
        else -> SidebarSheetHeight.Full
    }

/** A sheet let go this close above half height counts as at half height. */
private const val SHEET_SETTLE_SLACK = 0.02f

/** A sheet let go below this share of half height closes. */
private const val SHEET_CLOSE_SHARE_OF_HALF = 0.75f

/**
 * Makes the area a pointer target of its own, so a touch on the sidebar's empty space does not
 * reach the canvas below it and draw. It consumes nothing: the sidebar's own controls still get
 * every touch.
 */
internal fun Modifier.blockTouchesBelow(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}
