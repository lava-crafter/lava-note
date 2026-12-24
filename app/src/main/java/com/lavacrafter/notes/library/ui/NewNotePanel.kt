// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanel
import com.lavacrafter.notes.ui.design.component.LavaPanelSide
import com.lavacrafter.notes.ui.paper.PaperPagePreview
import com.lavacrafter.notes.ui.paper.PaperPicker
import com.lavacrafter.notes.ui.paper.rememberPaperPickerState
import java.util.Date

/** The name of a note made without asking for one: the date and time, in the user's order and clock. */
internal fun newNoteTitle(context: Context, date: Date = Date()): String {
    val locale = context.resources.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "MMMdHm" else "MMMdhm")
    return java.text.SimpleDateFormat(pattern, locale).format(date)
}

/**
 * Name, place and paper of a new note. Opens next to what it is in, as a card, or as a sheet on a phone.
 * [onCreate] gets a blank title when none was typed; the last argument says to keep the paper for later notes.
 */
@Composable
internal fun BoxScope.NewNotePanel(
    expanded: Boolean,
    defaults: NotePageDefaults,
    folderName: String,
    onChooseFolder: () -> Unit,
    onDismiss: () -> Unit,
    onCreate: (title: String, paper: NotePageDefaults, keepPaper: Boolean) -> Unit,
) {
    LavaFloatingPanel(
        expanded = expanded,
        onDismissRequest = onDismiss,
        side = LavaPanelSide.ABOVE,
        focusable = true,
        dismissOnClickOutside = true,
        modifier = Modifier.testTag("new-note-panel"),
    ) { NewNoteForm(defaults, folderName, onChooseFolder, onDismiss, onCreate) }
}

@Composable
internal fun NewNoteForm(
    defaults: NotePageDefaults,
    folderName: String,
    onChooseFolder: () -> Unit,
    onDismiss: () -> Unit,
    onCreate: (title: String, paper: NotePageDefaults, keepPaper: Boolean) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var keepPaper by remember { mutableStateOf(false) }
    val picker = rememberPaperPickerState(defaults)
    val paper = picker.paper
    Column(Modifier.padding(20.dp)) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.home_new_note), style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                    PaperPagePreview(paper ?: defaults, side = 104.dp, modifier = Modifier.testTag("new-note-preview"))
                }
                Column(Modifier.weight(1f)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.new_note_name)) },
                        placeholder = { Text(stringResource(R.string.new_note_name_automatic), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.fillMaxWidth().testTag("new-note-name"),
                    )
                    LavaButton(onClick = onChooseFolder, style = LavaButtonStyle.Text, modifier = Modifier.testTag("new-note-folder")) {
                        Text(stringResource(R.string.new_note_in, folderName), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            PaperPicker(picker)
            // The settings only know the sizes with a name.
            val canKeep = picker.config != null
            if (picker.advanced) {
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(keepPaper && canKeep, enabled = canKeep, role = Role.Checkbox) { keepPaper = it }
                        .testTag("new-note-keep-paper"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = keepPaper && canKeep, onCheckedChange = null, enabled = canKeep, modifier = Modifier.padding(12.dp))
                    Text(stringResource(if (canKeep) R.string.new_note_keep_paper else R.string.new_note_keep_paper_named_only))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
            LavaButton(onClick = onDismiss, style = LavaButtonStyle.Text) { Text(stringResource(R.string.common_cancel)) }
            LavaButton(
                onClick = { paper?.let { onCreate(title.trim(), it, keepPaper && picker.config != null) } },
                enabled = paper != null,
                modifier = Modifier.testTag("new-note-create"),
            ) { Text(stringResource(R.string.home_create)) }
        }
    }
}
