// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanel
import com.lavacrafter.notes.ui.design.component.LavaPanelSide
import com.lavacrafter.notes.ui.paper.PaperPagePreview
import com.lavacrafter.notes.ui.paper.PaperPicker
import com.lavacrafter.notes.ui.paper.PaperPickerState
import com.lavacrafter.notes.ui.paper.paperConfigOf
import java.util.Date
import kotlinx.serialization.json.Json

/** The name of a note made without asking for one: the date and time, in the user's order and clock. */
internal fun newNoteTitle(context: Context, date: Date = Date()): String {
    val locale = context.resources.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "MMMdHm" else "MMMdhm")
    return java.text.SimpleDateFormat(pattern, locale).format(date)
}

/** What was typed and chosen so far. Kept outside the panel, which is made anew when the window changes its form. */
@Stable
internal class NewNoteFormState(val defaults: NotePageDefaults, config: CanvasConfig? = paperConfigOf(defaults.defaultPageSize)) {
    var title by mutableStateOf("")
    var keepPaper by mutableStateOf(false)
    val picker = PaperPickerState(defaults, config)

    companion object {
        /** For when the activity is made anew, as by split screen or unfolding. */
        val Saver: Saver<NewNoteFormState?, Any> = listSaver<NewNoteFormState?, Any?>(
            save = { state ->
                if (state == null) emptyList() else with(state.picker) {
                    listOf(
                        Json.encodeToString(state.defaults), initialConfig?.format?.name, initialConfig?.orientation?.name,
                        state.title, state.keepPaper, kind.name, config?.format?.name, config?.orientation?.name,
                        widthText, heightText, spacingPx, advanced,
                    )
                }
            },
            restore = { saved ->
                fun config(at: Int) = (saved[at] as String?)?.let { CanvasConfig(CanvasFormat.valueOf(it), CanvasOrientation.valueOf(saved[at + 1] as String)) }
                NewNoteFormState(Json.decodeFromString(saved[0] as String), config(1)).apply {
                    title = saved[3] as String
                    keepPaper = saved[4] as Boolean
                    picker.restore(
                        PageBackgroundKind.valueOf(saved[5] as String), config(6),
                        saved[8] as String, saved[9] as String, saved[10] as Float, saved[11] as Boolean,
                    )
                }
            },
        )
    }
}

/**
 * Name, place and paper of a new note. Opens next to what it is in, as a card, or as a sheet on a phone.
 * [onCreate] gets a blank title when none was typed; the last argument says to keep the paper for later notes.
 */
@Composable
internal fun BoxScope.NewNotePanel(
    expanded: Boolean,
    state: NewNoteFormState,
    folderName: String,
    onChooseFolder: () -> Unit,
    onDismiss: () -> Unit,
    /** A note is being made: another has to wait. */
    creating: Boolean = false,
    onCreate: (title: String, paper: NotePageDefaults, keepPaper: Boolean) -> Unit,
) {
    LavaFloatingPanel(
        expanded = expanded,
        onDismissRequest = onDismiss,
        side = LavaPanelSide.ABOVE,
        focusable = true,
        dismissOnClickOutside = true,
        sheetCoversControl = true,
        modifier = Modifier.testTag("new-note-panel"),
    ) { NewNoteForm(state, folderName, onChooseFolder, onDismiss, creating, onCreate) }
}

@Composable
internal fun NewNoteForm(
    state: NewNoteFormState,
    folderName: String,
    onChooseFolder: () -> Unit,
    onDismiss: () -> Unit,
    creating: Boolean = false,
    onCreate: (title: String, paper: NotePageDefaults, keepPaper: Boolean) -> Unit,
) {
    val picker = state.picker
    val paper = picker.paper
    val buttons = @Composable {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
            LavaButton(onClick = onDismiss, style = LavaButtonStyle.Text) { Text(stringResource(R.string.common_cancel)) }
            LavaButton(
                onClick = { paper?.let { onCreate(state.title.trim(), it, state.keepPaper && picker.config != null) } },
                enabled = paper != null && !creating,
                modifier = Modifier.testTag("new-note-create"),
            ) { Text(stringResource(R.string.home_create)) }
        }
    }
    BoxWithConstraints { Column(Modifier.padding(horizontal = 20.dp, vertical = if (maxHeight < leastHeightForFixedButtons()) 8.dp else 20.dp)) {
        // Above the keyboard of a phone on its side there is only room for the field that is typed in.
        val low = this@BoxWithConstraints.maxHeight < leastHeightForFixedButtons()
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!low) Text(stringResource(R.string.home_new_note), style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                    PaperPagePreview(paper ?: state.defaults, side = 104.dp, modifier = Modifier.testTag("new-note-preview"))
                }
                Column(Modifier.weight(1f)) {
                    OutlinedTextField(
                        value = state.title,
                        onValueChange = { state.title = it },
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
                        .toggleable(state.keepPaper && canKeep, enabled = canKeep, role = Role.Checkbox) { state.keepPaper = it }
                        .testTag("new-note-keep-paper"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = state.keepPaper && canKeep, onCheckedChange = null, enabled = canKeep, modifier = Modifier.padding(12.dp))
                    Text(stringResource(if (canKeep) R.string.new_note_keep_paper else R.string.new_note_keep_paper_named_only))
                }
            }
            if (low) buttons()
        }
        if (!low) buttons()
    } }
}

/** With less the buttons would leave no room for the name. */
@Composable
private fun leastHeightForFixedButtons() = 220.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
