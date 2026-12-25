// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** A form in a [LavaFloatingPanel]: [title] and [content] scroll, the [buttons] stay below them. */
@Composable
internal fun LavaPanelForm(title: String, buttons: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints {
        // Above the keyboard of a phone on its side there is only room for the field that is typed in.
        val low = maxHeight < 220.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val buttonRow = @Composable {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End, content = buttons)
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = if (low) 8.dp else 20.dp)) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!low) Text(title, style = MaterialTheme.typography.titleLarge)
                content()
                if (low) buttonRow()
            }
            if (!low) buttonRow()
        }
    }
}
