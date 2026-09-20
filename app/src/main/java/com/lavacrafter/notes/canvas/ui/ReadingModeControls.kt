package com.lavacrafter.notes.canvas.ui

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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip

@Composable
internal fun BoxScope.ReadingModeControls(
    visible: Boolean,
    pageIndex: Int,
    pageCount: Int,
    screenOnStatus: ReadingScreenOnStatus,
    onExit: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onFit: () -> Unit,
) {
    if (!visible && screenOnStatus == ReadingScreenOnStatus.Active) return

    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(16.dp),
        color = colorScheme.surfaceContainerHigh,
        contentColor = colorScheme.onSurface,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (visible) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                ReadingModeAction(
                    icon = Icons.Default.Close,
                    description = stringResource(R.string.canvas_reading_exit),
                    automationTag = AutomationTags.readingExit,
                    onClick = onExit,
                )
                Text(
                    text = stringResource(R.string.canvas_reading_page_indicator, pageIndex + 1, pageCount),
                    color = colorScheme.onSurface,
                    modifier = Modifier.automationTag(AutomationTags.readingPageIndicator),
                )
                ReadingModeAction(
                    icon = Icons.Default.AspectRatio,
                    description = stringResource(R.string.canvas_reading_fit_page),
                    automationTag = AutomationTags.readingFit,
                    onClick = onFit,
                )
            }
            if (visible) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                ReadingModeAction(
                    icon = Icons.Default.KeyboardArrowLeft,
                    description = stringResource(R.string.canvas_reading_previous_page),
                    automationTag = AutomationTags.readingPrevious,
                    onClick = onPrevious,
                )
                ReadingModeAction(
                    icon = Icons.Default.KeyboardArrowRight,
                    description = stringResource(R.string.canvas_reading_next_page),
                    automationTag = AutomationTags.readingNext,
                    onClick = onNext,
                )
            }
            Text(
                text = stringResource(
                    when (screenOnStatus) {
                        ReadingScreenOnStatus.Active -> R.string.canvas_reading_screen_on_active
                        ReadingScreenOnStatus.DisabledByUser -> R.string.canvas_reading_screen_on_disabled
                        ReadingScreenOnStatus.DisabledByPowerSaver -> R.string.canvas_reading_screen_on_power_saver
                        ReadingScreenOnStatus.DisabledByLowBattery -> R.string.canvas_reading_screen_on_low_battery
                        ReadingScreenOnStatus.InteractionTimedOut -> R.string.canvas_reading_screen_on_timed_out
                    }
                ),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReadingModeAction(
    icon: ImageVector,
    description: String,
    automationTag: String?,
    onClick: () -> Unit,
) {
    LavaTooltip(text = description) {
        LavaIconButton(
            onClick = onClick,
            contentDescription = description,
            shape = MaterialTheme.shapes.small,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            minimumSize = 48.dp,
            modifier = Modifier
                .size(48.dp)
                .automationTag(automationTag),
        ) {
            Icon(imageVector = icon, contentDescription = null)
        }
    }
}
