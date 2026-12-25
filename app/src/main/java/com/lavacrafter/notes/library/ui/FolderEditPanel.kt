// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.FolderIconColors
import com.lavacrafter.notes.FolderIconOptions
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.folderColorLabel
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_COLOR
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_NAME
import com.lavacrafter.notes.library.MAX_FOLDER_NAME_CODE_POINTS
import com.lavacrafter.notes.library.folderNameCodePointCount
import com.lavacrafter.notes.library.isValidFolderName
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanel
import com.lavacrafter.notes.ui.design.component.LavaPanelForm
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton

/** What was typed and chosen for a folder so far. */
@Stable
internal class FolderFormState private constructor(
    /** Null for a new folder. */
    val folderId: Long?,
    /** Where a new folder goes. */
    val parentId: Long?,
    private val initial: List<String>,
    values: List<String>,
) {
    var name by mutableStateOf(values[0])
    var iconName by mutableStateOf(values[1])
    var iconColor by mutableStateOf(values[2])

    /** The colours to choose from: also that of the folder, when it is none of ours. */
    val colors: List<String> = FolderIconColors + listOf(initial[2]).filter { own -> FolderIconColors.none { it.equals(own, ignoreCase = true) } }
    val isNew get() = folderId == null

    /** What was changed; null for what was not, so that saving leaves that alone. */
    val changedName get() = name.trim().takeIf { it != initial[0] }
    val changedIconName get() = iconName.takeIf { it != initial[1] }
    val changedIconColor get() = iconColor.takeIf { it != initial[2] }
    val valid get() = name.trim().isValidFolderName()
    val canSave get() = valid && (isNew || changedName != null || changedIconName != null || changedIconColor != null)

    companion object {
        fun edit(folder: FolderEntity): FolderFormState {
            val values = listOf(folder.name, folderIconOption(folder.iconName).name, folder.iconColor)
            return FolderFormState(folder.id, folder.parentId, values, values)
        }

        /** It starts with the look of [parent]. */
        fun new(parent: FolderEntity?): FolderFormState {
            val values = listOf("", parent?.let { folderIconOption(it.iconName).name } ?: DEFAULT_FOLDER_ICON_NAME, parent?.iconColor ?: DEFAULT_FOLDER_ICON_COLOR)
            return FolderFormState(null, parent?.id, values, values)
        }

        val Saver: Saver<FolderFormState?, Any> = listSaver<FolderFormState?, Any?>(
            save = { state -> state?.let { listOf(it.folderId, it.parentId) + it.initial + listOf(it.name, it.iconName, it.iconColor) }.orEmpty() },
            restore = { saved ->
                val texts = saved.drop(2).map { it as String }
                FolderFormState(saved[0] as Long?, saved[1] as Long?, texts.take(3), texts.drop(3))
            },
        )
    }
}

/** Name, colour and icon of a folder, saved together. Open while there is a [state]. */
@Composable
internal fun BoxScope.FolderEditPanel(state: FolderFormState?, onDismiss: () -> Unit, onSave: (FolderFormState) -> Unit) {
    val shown = lastNotNull(state)
    LavaFloatingPanel(
        expanded = state != null,
        onDismissRequest = onDismiss,
        focusable = true,
        dismissOnClickOutside = true,
        sheetCoversControl = true,
        modifier = Modifier.testTag("folder-edit-panel"),
    ) {
        if (shown != null) key(shown) { FolderEditForm(shown, onDismiss) { if (state != null) onSave(shown) } }
    }
}

@Composable
internal fun FolderEditForm(state: FolderFormState, onDismiss: () -> Unit, onSave: () -> Unit) {
    LavaPanelForm(
        title = stringResource(if (state.isNew) R.string.home_new_folder else R.string.home_edit_folder),
        buttons = {
            LavaButton(onClick = onDismiss, style = LavaButtonStyle.Text) { Text(stringResource(R.string.common_cancel)) }
            LavaButton(onClick = onSave, enabled = state.canSave, modifier = Modifier.testTag("folder-edit-done")) {
                Text(stringResource(if (state.isNew) R.string.home_create else R.string.canvas_done))
            }
        },
    ) {
        val color = folderIconColor(state.iconColor)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(
                Modifier.size(64.dp).background(color.copy(alpha = 0.18f), MaterialTheme.shapes.large),
                contentAlignment = Alignment.Center,
            ) { Icon(folderIconOption(state.iconName).icon, contentDescription = null, tint = color, modifier = Modifier.size(36.dp)) }
            val length = state.name.trim().folderNameCodePointCount()
            OutlinedTextField(
                value = state.name,
                onValueChange = { state.name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.home_folder_name)) },
                isError = length > MAX_FOLDER_NAME_CODE_POINTS,
                supportingText = { Text(stringResource(R.string.home_name_code_points, length, MAX_FOLDER_NAME_CODE_POINTS)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (state.canSave) onSave() }),
                // A folder that has a name may be opened for its look: no keyboard over that.
                modifier = Modifier.weight(1f).then(if (state.isNew) Modifier.focusRequester(rememberInitialFocus()) else Modifier).testTag("folder-edit-name"),
            )
        }
        Text(stringResource(R.string.home_color), style = MaterialTheme.typography.labelMedium)
        FlowRow(Modifier.fillMaxWidth().selectableGroup(), maxItemsInEachRow = 4) {
            state.colors.forEach { value ->
                LavaSelectableIconButton(
                    selected = state.iconColor.equals(value, ignoreCase = true),
                    onClick = { state.iconColor = value },
                    contentDescription = stringResource(R.string.home_folder_color_description, stringResource(folderColorLabel(value))),
                    // Not in the theme's colour, which would hide a similar one.
                    selectedContainerColor = folderIconColor(value).copy(alpha = 0.18f),
                    selectedBorderColor = folderIconColor(value),
                    modifier = Modifier.testTag("folder-edit-color:$value"),
                ) { Box(Modifier.align(Alignment.Center).size(26.dp).background(folderIconColor(value), CircleShape)) }
            }
        }
        Text(stringResource(R.string.home_icon), style = MaterialTheme.typography.labelMedium)
        FlowRow(Modifier.fillMaxWidth().selectableGroup()) {
            FolderIconOptions.forEach { option ->
                LavaSelectableIconButton(
                    selected = state.iconName == option.name,
                    onClick = { state.iconName = option.name },
                    contentDescription = stringResource(R.string.home_folder_icon_description, stringResource(option.label)),
                    selectedContainerColor = color.copy(alpha = 0.18f),
                    selectedBorderColor = color,
                    modifier = Modifier.testTag("folder-edit-icon:${option.name}"),
                ) { Icon(option.icon, contentDescription = null, tint = color, modifier = Modifier.align(Alignment.Center).size(24.dp)) }
            }
        }
    }
}
