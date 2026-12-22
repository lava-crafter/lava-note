// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import com.lavacrafter.notes.ui.design.LavaInteraction
import com.lavacrafter.notes.ui.design.LavaMotionScheme
import com.lavacrafter.notes.ui.design.LavaSpacing
import com.lavacrafter.notes.ui.design.LocalLavaMotion

@Composable
internal fun LavaInteractiveSurface(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    selectionSemantics: Boolean = false,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.small,
    minWidth: Dp = Dp.Unspecified,
    minHeight: Dp = Dp.Unspecified,
    containerColor: Color = Color.Transparent,
    contentColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(LavaSpacing.small),
    visualInset: Dp = 0.dp,
    selectedContainerColor: Color? = null,
    selectedBorderColor: Color? = null,
    /** A border drawn at rest; focus and selection borders take its place while they show. */
    borderColor: Color? = null,
    /** Container while disabled; null keeps [containerColor]. */
    disabledContainerColor: Color? = null,
    /** Content colour while disabled; null dims the enabled content colour. */
    disabledContentColor: Color? = null,
    /** The role of a clickable surface. */
    role: Role = Role.Button,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    var isFocused by remember { mutableStateOf(false) }
    val motion = LocalLavaMotion.current
    // Read through updated state: restarting the effect on a theme change would cancel a running
    // release and leave the control pressed.
    val currentMotion by rememberUpdatedState(motion)
    val pressFeedback = remember { LavaPressFeedback() }
    LaunchedEffect(interactionSource) {
        pressFeedback.follow(interactionSource) { currentMotion }
    }
    LaunchedEffect(enabled) {
        if (!enabled) pressFeedback.reset()
    }

    val colorScheme = MaterialTheme.colorScheme
    val selectedColor = selectedContainerColor ?: colorScheme.primaryContainer
    val baseColor = when {
        !enabled && disabledContainerColor != null -> disabledContainerColor
        selected -> selectedColor
        else -> containerColor
    }
    val targetColor = if (isHovered) {
        baseColor.withInteractionOverlay(colorScheme.onSurface, LavaInteraction.defaults.hoveredContainerAlpha)
    } else {
        baseColor
    }
    val animatedColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = motion.fastEffects(),
        label = "lavaInteractionContainer",
    )
    val pressedOverlayColor = colorScheme.onSurface
    val enabledContentColor = contentColor ?: when {
        selected -> colorScheme.onPrimaryContainer
        else -> colorScheme.onSurface
    }
    val resolvedContentColor = when {
        enabled -> enabledContentColor
        disabledContentColor != null -> disabledContentColor
        else -> enabledContentColor.copy(alpha = enabledContentColor.alpha * LavaInteraction.defaults.disabledContentAlpha)
    }
    val resolvedBorderColor = when {
        isFocused -> colorScheme.primary.copy(alpha = LavaInteraction.defaults.focusedBorderAlpha)
        selected -> selectedBorderColor ?: colorScheme.primary.copy(alpha = LavaInteraction.defaults.focusedBorderAlpha)
        else -> borderColor ?: Color.Transparent
    }
    val borderWidth = if (resolvedBorderColor != Color.Transparent) 1.dp else 0.dp

    val interactionModifier = Modifier
        .onFocusChanged { isFocused = it.isFocused }
        .hoverable(interactionSource)
        .let { current ->
            if (onClick == null) {
                current
            } else {
                current
                    .focusable(enabled = enabled, interactionSource = interactionSource)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = role,
                        onClick = onClick,
                    )
            }
        }

    Box(
        modifier = modifier
            .sizeIn(minWidth = minWidth, minHeight = minHeight)
            .then(interactionModifier)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
                if (selectionSemantics) {
                    this.selected = selected
                }
                if (onClick != null) {
                    this.role = role
                }
            }
            // After the input and semantics modifiers, so only the drawing shrinks.
            .lavaPressScale(pressFeedback),
        contentAlignment = Alignment.Center,
        content = {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(visualInset)
                    .background(animatedColor, shape)
                    .lavaPressOverlay(pressFeedback, pressedOverlayColor, shape)
                    .border(borderWidth, resolvedBorderColor, shape),
            )
            Box(
                modifier = Modifier
                    .padding(contentPadding),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalContentColor provides resolvedContentColor,
                ) { content() }
            }
        },
    )
}

private fun Color.withInteractionOverlay(overlay: Color, alpha: Float): Color =
    lerp(this, overlay, alpha)

/**
 * Press feedback of a Lava control: the pressed tint appears at once and the control shrinks a
 * little. On release both return, but not before the shrink is nearly complete, so a short stylus
 * tap still shows a whole press.
 */
internal class LavaPressFeedback {
    /** 0 at rest, 1 fully pressed. Driven by non-overshooting springs only, so it stays in 0..1. */
    val depth = Animatable(0f)
    val tint = Animatable(0f)

    suspend fun follow(interactions: InteractionSource, motion: () -> LavaMotionScheme) = coroutineScope {
        var pressShown: CompletableDeferred<Unit>? = null
        var pressCount = 0
        interactions.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    pressCount++
                    val shown = CompletableDeferred<Unit>()
                    pressShown = shown
                    launch {
                        try {
                            tint.snapTo(1f)
                            depth.animateTo(1f, motion().fastCalmSpatial()) {
                                if (value >= SHOWN_PRESS_DEPTH) shown.complete(Unit)
                            }
                        } finally {
                            shown.complete(Unit)
                        }
                    }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val releasedPress = pressCount
                    val shown = pressShown
                    launch {
                        shown?.await()
                        // A newer press has started meanwhile: leave the control pressed.
                        if (releasedPress != pressCount) return@launch
                        launch { tint.animateTo(0f, motion().fastEffects()) }
                        depth.animateTo(0f, motion().fastCalmSpatial())
                    }
                }
            }
        }
    }

    suspend fun reset() {
        tint.snapTo(0f)
        depth.snapTo(0f)
    }

    private companion object {
        /** A critically damped spring is visually there long before it settles. */
        const val SHOWN_PRESS_DEPTH = 0.9f
    }
}

/**
 * Shrinks what is drawn after it in the modifier chain. Layout, hit testing and the bounds that
 * earlier modifiers report stay as they are.
 */
private fun Modifier.lavaPressScale(feedback: LavaPressFeedback): Modifier = graphicsLayer {
    val tokens = LavaInteraction.defaults
    val longerSide = maxOf(size.width, size.height)
    val maxShrink = if (longerSide > 0f) tokens.maxPressedShrink.toPx() / longerSide else 0f
    val scale = 1f - feedback.depth.value * minOf(1f - tokens.pressedScale, maxShrink)
    scaleX = scale
    scaleY = scale
}

private fun Modifier.lavaPressOverlay(feedback: LavaPressFeedback, overlay: Color, shape: Shape): Modifier =
    drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawBehind {
            val tint = feedback.tint.value
            if (tint > 0f) {
                drawOutline(
                    outline = outline,
                    color = overlay.copy(alpha = overlay.alpha * LavaInteraction.defaults.pressedContainerAlpha * tint),
                )
            }
        }
    }

/**
 * Applies the same high-contrast focus treatment used by Lava's interaction surfaces to custom
 * gesture/click surfaces. The modifier deliberately does not create a focus target: callers that
 * are not backed by [clickable] should add [focusable] themselves so pointer-only surfaces do not
 * accidentally become keyboard actions.
 */
fun Modifier.lavaFocusIndicator(enabled: Boolean = true): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    val focusColor = MaterialTheme.colorScheme.primary
    val focusAlpha = LavaInteraction.defaults.focusedBorderAlpha

    this
        .onFocusChanged { isFocused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (enabled && isFocused) {
                drawRect(
                    color = focusColor.copy(alpha = focusAlpha),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
}
