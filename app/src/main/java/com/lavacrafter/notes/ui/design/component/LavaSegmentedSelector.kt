package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.design.LavaSpacing

data class LavaSegment<T>(
    val value: T,
    val label: String,
    val contentDescription: String = label,
    val enabled: Boolean = true,
)

/** Text-based single-choice selector with selected semantics and profile-driven shape tokens. */
@Composable
fun <T> LavaSegmentedSelector(
    options: List<LavaSegment<T>>,
    selected: T,
    onSelectionChange: (T) -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.small,
    optionModifier: (T) -> Modifier = { Modifier },
) {
    Row(
        modifier = modifier
            .selectableGroup()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        options.forEach { option ->
                LavaInteractiveSurface(
                    modifier = optionModifier(option.value)
                        .weight(1f)
                    .semantics {
                        contentDescription = option.contentDescription
                    },
                enabled = option.enabled,
                selected = option.value == selected,
                selectionSemantics = true,
                onClick = { onSelectionChange(option.value) },
                shape = MaterialTheme.shapes.extraSmall,
                minHeight = 48.dp,
                contentPadding = PaddingValues(
                    horizontal = LavaSpacing.medium,
                    vertical = LavaSpacing.small,
                ),
            ) {
                Text(option.label)
            }
        }
    }
}
