// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanel
import com.lavacrafter.notes.ui.design.component.LavaPanelForm

/** The new name of what [id] names, as typed so far. It starts with the old one selected. */
@Stable
internal class NameFormState(val id: String, name: TextFieldValue) {
    constructor(id: String, name: String) : this(id, TextFieldValue(name, TextRange(0, name.length)))

    var name by mutableStateOf(name)

    companion object {
        val Saver: Saver<NameFormState?, Any> = listSaver<NameFormState?, Any?>(
            save = { state -> state?.let { listOf(it.id, it.name.text, it.name.selection.start, it.name.selection.end) }.orEmpty() },
            restore = { NameFormState(it[0] as String, TextFieldValue(it[1] as String, TextRange(it[2] as Int, it[3] as Int))) },
        )
    }
}

/** The last state that was not null, for a panel that fades out after its state is gone. */
@Composable
internal fun <T : Any> lastNotNull(state: T?): T? {
    val last = remember { arrayOf<Any?>(null) }
    if (state != null) last[0] = state
    @Suppress("UNCHECKED_CAST")
    return last[0] as T?
}

/** Focus for the field a panel opens with. */
@Composable
internal fun rememberInitialFocus(): FocusRequester {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) {
        withFrameNanos { }
        focus.requestFocus()
    }
    return focus
}

/** Renames a note or workspace, beside it as a card, or as a sheet on a phone. Open while there is a [state]. */
@Composable
internal fun BoxScope.NamePanel(state: NameFormState?, title: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val shown = lastNotNull(state)
    LavaFloatingPanel(
        expanded = state != null,
        onDismissRequest = onDismiss,
        focusable = true,
        dismissOnClickOutside = true,
        sheetCoversControl = true,
        modifier = Modifier.testTag("name-panel"),
    ) {
        if (shown != null) key(shown) {
            val name = shown.name.text.trim()
            LavaPanelForm(
                title = title,
                buttons = {
                    LavaButton(onClick = onDismiss, style = LavaButtonStyle.Text) { Text(stringResource(R.string.common_cancel)) }
                    LavaButton(onClick = { onConfirm(name) }, enabled = state != null && name.isNotEmpty()) { Text(stringResource(R.string.home_rename)) }
                },
            ) {
                OutlinedTextField(
                    value = shown.name,
                    onValueChange = { shown.name = it },
                    label = { Text(stringResource(R.string.home_note_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (state != null && name.isNotEmpty()) onConfirm(name) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(rememberInitialFocus()).testTag("name-panel-name"),
                )
            }
        }
    }
}
