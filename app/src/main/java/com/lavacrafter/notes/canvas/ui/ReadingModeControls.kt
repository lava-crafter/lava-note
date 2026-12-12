// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import kotlin.math.roundToInt

/**
 * Reading mode chrome. Hidden by default so the whole page stays readable; a tap in the centre of
 * the page shows it. Exit sits in the top start corner, page position and fit at the bottom.
 */
@Composable
internal fun BoxScope.ReadingModeControls(
    visible: Boolean,
    pageIndex: Int,
    pageCount: Int,
    screenOnStatus: ReadingScreenOnStatus,
    onExit: () -> Unit,
    onFit: () -> Unit,
    onJumpToPage: (Int) -> Unit,
    onInteraction: () -> Unit,
    onSliderHeldChanged: (Boolean) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val motion = LocalLavaMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.defaultEffects()),
        exit = fadeOut(motion.defaultEffects()),
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(12.dp),
    ) {
        Surface(
            modifier = Modifier.claimReadingTouches(),
            color = colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
            contentColor = colorScheme.onSurface,
            shape = MaterialTheme.shapes.large,
            shadowElevation = 2.dp,
        ) {
            ReadingModeAction(
                icon = Icons.Default.Close,
                description = stringResource(R.string.canvas_reading_exit),
                automationTag = AutomationTags.readingExit,
                onClick = onExit,
                modifier = Modifier.padding(4.dp),
            )
        }
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.defaultEffects()),
        exit = fadeOut(motion.defaultEffects()),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .widthIn(max = 640.dp)
            .fillMaxWidth(),
    ) {
        Surface(
            modifier = Modifier.claimReadingTouches(),
            color = colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
            contentColor = colorScheme.onSurface,
            shape = MaterialTheme.shapes.large,
            shadowElevation = 2.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.canvas_reading_page_indicator, pageIndex + 1, pageCount),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.automationTag(AutomationTags.readingPageIndicator),
                    )
                    if (pageCount > 1) {
                        ReadingPageSlider(
                            pageIndex = pageIndex,
                            pageCount = pageCount,
                            onJumpToPage = onJumpToPage,
                            onInteraction = onInteraction,
                            onHeldChanged = onSliderHeldChanged,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    ReadingModeAction(
                        icon = Icons.Default.AspectRatio,
                        description = stringResource(R.string.canvas_reading_fit_page),
                        automationTag = AutomationTags.readingFit,
                        onClick = onFit,
                    )
                }
                Text(
                    text = stringResource(screenOnStatus.messageRes()),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.automationTag(AutomationTags.readingScreenOnStatus),
                )
            }
        }
    }
}

internal fun ReadingScreenOnStatus.messageRes(): Int = when (this) {
    ReadingScreenOnStatus.Active -> R.string.canvas_reading_screen_on_active
    ReadingScreenOnStatus.DisabledByUser -> R.string.canvas_reading_screen_on_disabled
    ReadingScreenOnStatus.DisabledByPowerSaver -> R.string.canvas_reading_screen_on_power_saver
    ReadingScreenOnStatus.DisabledByLowBattery -> R.string.canvas_reading_screen_on_low_battery
    ReadingScreenOnStatus.InteractionTimedOut -> R.string.canvas_reading_screen_on_timed_out
}

@Composable
private fun ReadingPageSlider(
    pageIndex: Int,
    pageCount: Int,
    onJumpToPage: (Int) -> Unit,
    onInteraction: () -> Unit,
    onHeldChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Follows the finger while dragging; the page itself changes once, on release.
    var dragValue by remember { mutableStateOf<Float?>(null) }
    val jumpLabel = stringResource(R.string.canvas_reading_jump_to_page)
    // A finger resting on the slider changes no value, so it is watched directly: the controls must
    // not hide under it, or the slider would leave before it applies the page.
    val currentOnHeldChanged by rememberUpdatedState(onHeldChanged)
    DisposableEffect(Unit) {
        onDispose { currentOnHeldChanged(false) }
    }
    Slider(
        value = dragValue ?: pageIndex.toFloat(),
        onValueChange = {
            onInteraction()
            dragValue = it
        },
        onValueChangeFinished = {
            dragValue?.let { onJumpToPage(it.roundToInt()) }
            dragValue = null
        },
        valueRange = 0f..(pageCount - 1).toFloat(),
        // Tick marks only while they stay readable; with more pages the value is rounded on release instead.
        steps = if (pageCount <= MAX_SLIDER_TICKED_PAGES) (pageCount - 2).coerceAtLeast(0) else 0,
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    currentOnHeldChanged(true)
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        currentOnHeldChanged(false)
                    }
                }
            }
            .semantics { contentDescription = jumpLabel }
            .automationTag(AutomationTags.readingJumpToPage),
    )
}

private const val MAX_SLIDER_TICKED_PAGES = 20

/** The page under the bars takes no touches through them: a tap on a label must not turn the page. */
private fun Modifier.claimReadingTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        // Main pass runs the controls inside the bar first, so they still get their touches.
        awaitFirstDown(requireUnconsumed = false).consume()
    }
}

@Composable
private fun ReadingModeAction(
    icon: ImageVector,
    description: String,
    automationTag: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LavaTooltip(text = description) {
        LavaIconButton(
            onClick = onClick,
            contentDescription = description,
            shape = MaterialTheme.shapes.small,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            minimumSize = 48.dp,
            modifier = modifier
                .size(48.dp)
                .automationTag(automationTag),
        ) {
            Icon(imageVector = icon, contentDescription = null)
        }
    }
}
