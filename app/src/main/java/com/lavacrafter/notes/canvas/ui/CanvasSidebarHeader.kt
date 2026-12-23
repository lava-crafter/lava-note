// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.NoteNameDialog
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaTooltip

/** The open note as the sidebar names it. A note outside every folder has no [folderColor]. */
internal data class CanvasSidebarNote(val title: String, val folderColor: Color?)

/** What the header's menu does with the note. Every action but renaming closes the sidebar. */
internal data class CanvasNoteActions(
    val onImportImage: () -> Unit = {},
    val onOpenPdfImport: () -> Unit = {},
    val onNavigateToMathPage: () -> Unit = {},
    val onOpenPdfExport: () -> Unit = {},
    val onEnterReading: () -> Unit = {},
    val onRename: (String) -> Unit = {},
    val imageImportInFlight: Boolean = false,
    val pdfImportInFlight: Boolean = false,
    val pdfExportInFlight: Boolean = false,
)

/**
 * The note's name and actions, above the tabs. [compact] adds what [CanvasSidebarPageRow] shows, for a
 * sidebar too low for that row, such as the card on a phone held sideways.
 */
@Composable
internal fun CanvasSidebarHeader(
    note: CanvasSidebarNote,
    /** One-based; null while the note has no pages to count. */
    currentPageNumber: Int?,
    pageCount: Int,
    branches: CanvasNoteBranches,
    branchDialogs: NoteBranchDialogState,
    actions: CanvasNoteActions,
    onCloseSidebar: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
    /** The sidebar button is at the start of the header, with its top 4dp in. */
    besideToggle: Boolean = false,
) {
    // Not saved: a restored sidebar starts closed, and the dialog would come up whenever it is next opened.
    var renaming by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(start = if (besideToggle) 8.dp else 16.dp, end = 4.dp, top = if (compact && !besideToggle) 0.dp else 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            note.folderColor?.let { color ->
                Box(
                    Modifier
                        .padding(end = 8.dp)
                        .size(10.dp)
                        .background(color, CircleShape)
                        .automationTag(AutomationTags.canvasSidebarFolderColor),
                )
            }
            Text(
                text = note.title,
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).automationTag(AutomationTags.canvasSidebarNoteTitle),
            )
            if (compact) {
                Row(Modifier.leavingWidth(MIN_NAME_WIDTH + MENU_BUTTON_WIDTH), verticalAlignment = Alignment.CenterVertically) {
                    PagePosition(currentPageNumber, pageCount, Modifier.weight(1f, fill = false).hiddenWhenCut())
                    BranchButton(branches, branchDialogs, Modifier.widthIn(max = 112.dp))
                }
            }
            NoteMenu(actions, onRename = { renaming = true }, onCloseSidebar = onCloseSidebar)
        }
    }
    if (renaming) {
        NoteNameDialog(
            title = stringResource(R.string.home_rename_note),
            initialName = note.title,
            confirmLabel = stringResource(R.string.home_rename),
            onDismiss = { renaming = false },
            onConfirm = { title ->
                actions.onRename(title)
                renaming = false
            },
        )
    }
}

/** What the one-row header keeps for the note's name, however long the branch's is. */
private val MIN_NAME_WIDTH = 72.dp

private val MENU_BUTTON_WIDTH = 48.dp

/** Takes at most what is left beside [reserved], for the parts of a row that come after this one. */
private fun Modifier.leavingWidth(reserved: Dp) = layout { measurable, constraints ->
    val maxWidth = (constraints.maxWidth - reserved.roundToPx()).coerceAtLeast(0)
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = maxWidth))
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}

/** Half a page number would read as another one. */
private fun Modifier.hiddenWhenCut() = layout { measurable, constraints ->
    if (measurable.maxIntrinsicWidth(constraints.maxHeight) > constraints.maxWidth) {
        layout(0, 0) {}
    } else {
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }
}

/** The page on screen and the branch, above the page list they belong to. */
@Composable
internal fun CanvasSidebarPageRow(
    /** One-based; null while the note has no pages to count. */
    currentPageNumber: Int?,
    pageCount: Int,
    branches: CanvasNoteBranches,
    branchDialogs: NoteBranchDialogState,
) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        PagePosition(currentPageNumber, pageCount)
        BranchButton(branches, branchDialogs, Modifier.weight(1f, fill = false))
    }
}

@Composable
private fun PagePosition(currentPageNumber: Int?, pageCount: Int, modifier: Modifier = Modifier) {
    if (currentPageNumber == null) return
    val description = stringResource(R.string.canvas_sidebar_page_position, currentPageNumber, pageCount)
    Text(
        text = "$currentPageNumber / $pageCount",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        softWrap = false,
        modifier = modifier.semantics { contentDescription = description },
    )
}

@Composable
private fun BranchButton(branches: CanvasNoteBranches, dialogs: NoteBranchDialogState, modifier: Modifier) {
    val branchName = branches.active?.displayName ?: return
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.canvas_sidebar_branch_row, branchName)
    Box(modifier) {
        LavaButton(
            onClick = { expanded = true },
            style = LavaButtonStyle.Text,
            modifier = Modifier
                .automationTag(AutomationTags.canvasSidebarShowBranches)
                .semantics { contentDescription = description },
        ) {
            Text(branchName, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        NoteBranchMenu(expanded, onDismissRequest = { expanded = false }, note = branches, dialogs = dialogs)
    }
}

@Composable
private fun NoteMenu(actions: CanvasNoteActions, onRename: () -> Unit, onCloseSidebar: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.canvas_more_options)
    val running = when {
        actions.imageImportInFlight -> stringResource(R.string.canvas_menu_importing_image)
        actions.pdfImportInFlight -> stringResource(R.string.canvas_pdf_importing)
        actions.pdfExportInFlight -> stringResource(R.string.canvas_menu_exporting_pdf)
        else -> null
    }

    @Composable
    fun action(id: String, label: Int, icon: ImageVector, onClick: () -> Unit, inFlight: Boolean = false, inFlightLabel: Int = label) =
        LavaContextAction(
            id = id,
            label = stringResource(if (inFlight) inFlightLabel else label),
            onClick = {
                onCloseSidebar()
                onClick()
            },
            enabled = !inFlight,
            leadingIcon = {
                if (inFlight) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(icon, null)
            },
        )

    Box {
        LavaTooltip(text = description) {
            LavaIconButton(
                onClick = { expanded = true },
                contentDescription = description,
                modifier = Modifier
                    .automationTag(AutomationTags.canvasActionMore)
                    .semantics { if (running != null) stateDescription = running },
            ) {
                if (running != null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.MoreVert, contentDescription = null)
            }
        }
        LavaMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            actions = listOf(
                action(
                    "image", R.string.canvas_menu_insert_image, Icons.Default.Add, actions.onImportImage,
                    actions.imageImportInFlight, R.string.canvas_menu_importing_image,
                ),
                action(
                    "pdf", R.string.canvas_menu_insert_pdf, Icons.Default.PictureAsPdf, actions.onOpenPdfImport,
                    actions.pdfImportInFlight, R.string.canvas_pdf_importing,
                ),
                action(
                    "math-workspace", R.string.canvas_menu_math_workspace, Icons.Default.Functions,
                    actions.onNavigateToMathPage,
                ),
                action(
                    "export-pdf", R.string.canvas_menu_export_pdf, Icons.Default.PictureAsPdf, actions.onOpenPdfExport,
                    actions.pdfExportInFlight, R.string.canvas_menu_exporting_pdf,
                ),
                action(
                    "reading-mode", R.string.canvas_menu_reading, Icons.AutoMirrored.Filled.MenuBook,
                    actions.onEnterReading,
                ),
                // Stays open: the new name shows right here.
                LavaContextAction(
                    id = "rename",
                    label = stringResource(R.string.home_rename),
                    onClick = onRename,
                    leadingIcon = { Icon(Icons.Default.Edit, null) },
                ),
            ),
        )
    }
}
