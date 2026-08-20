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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ChangeHistory
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material.icons.filled.HorizontalRule
import androidx.compose.material.icons.filled.Pentagon
import androidx.compose.material.icons.filled.Rectangle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.shape.ShapeToolMode

private fun ShapeToolMode.labelResId(): Int {
    return when (this) {
        ShapeToolMode.AUTO -> R.string.shape_mode_auto
        ShapeToolMode.LINE -> R.string.shape_mode_line
        ShapeToolMode.ARROW -> R.string.shape_mode_arrow
        ShapeToolMode.RECTANGLE -> R.string.shape_mode_rectangle
        ShapeToolMode.ELLIPSE -> R.string.shape_mode_ellipse
        ShapeToolMode.TRIANGLE -> R.string.shape_mode_triangle
        ShapeToolMode.PENTAGON -> R.string.shape_mode_pentagon
        ShapeToolMode.HEXAGON -> R.string.shape_mode_hexagon
    }
}

@Composable
internal fun ShapeSettingsPanel(
    selectedMode: ShapeToolMode,
    regularShapeEnabled: Boolean,
    onModeSelected: (ShapeToolMode) -> Unit,
    onRegularShapeEnabledChange: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val panelMaxWidth = (configuration.screenWidthDp.dp - 32.dp).coerceIn(240.dp, 360.dp)
    val panelMaxHeight = (configuration.screenHeightDp.dp * 0.72f).coerceAtLeast(260.dp)
    val shapeIconMap = remember {
        mapOf(
            ShapeToolMode.AUTO to Icons.Default.AutoFixHigh,
            ShapeToolMode.LINE to Icons.Default.HorizontalRule,
            ShapeToolMode.ARROW to Icons.AutoMirrored.Filled.ArrowForward,
            ShapeToolMode.RECTANGLE to Icons.Default.Rectangle,
            ShapeToolMode.ELLIPSE to Icons.Default.Circle,
            ShapeToolMode.TRIANGLE to Icons.Default.ChangeHistory,
            ShapeToolMode.PENTAGON to Icons.Default.Pentagon,
            ShapeToolMode.HEXAGON to Icons.Default.Hexagon,
        )
    }
    Column(
        modifier = Modifier
            .widthIn(max = panelMaxWidth)
            .heightIn(max = panelMaxHeight)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.shape_settings_title), style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.shape_regular), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Switch(
                    checked = regularShapeEnabled,
                    onCheckedChange = onRegularShapeEnabledChange,
                )
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.shape_done))
                }
            }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        Text(stringResource(R.string.shape_type), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(8.dp))
        ShapeToolMode.entries.chunked(4).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                row.forEach { mode ->
                    FilterChip(
                        selected = selectedMode == mode,
                        onClick = { onModeSelected(mode) },
                        label = {
                            val icon = shapeIconMap[mode] ?: Icons.Default.Category
                            Icon(imageVector = icon, contentDescription = stringResource(mode.labelResId()))
                        },
                        modifier = Modifier.weight(1f).padding(bottom = 8.dp)
                    )
                }
            }
        }
        Text(
            stringResource(R.string.shape_regular_note),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
