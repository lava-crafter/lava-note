// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import com.lavacrafter.notes.R
import com.lavacrafter.notes.TrashRetentionNotice
import com.lavacrafter.notes.tasks.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import java.time.LocalDate
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.ui.design.component.LavaDialog

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun TasksScreen(state: TaskBrowserState, windowClass: LavaWindowClass, onBack:()->Unit, onSelectBoard:(String)->Unit,
 onSearch:(String)->Unit, onTags:(Set<String>)->Unit, onCompleted:(Boolean?)->Unit, onHighlight:(DateHighlight)->Unit,
 onView:(TaskViewMode,String?)->Unit, onSort:(TaskSort)->Unit, onNew:(String?)->Unit, onEdit:(String)->Unit,
 onManage:()->Unit, onDismissError:()->Unit,
  time: TaskTime = TaskTime(), onDrop: (TaskDrop) -> Unit = {},
  onBatch: (Set<String>, List<TaskBatchOperation>) -> Unit = { _, _ -> },
  onCreateBoard: (String) -> Unit = {},
  onOpenSettings: (() -> Unit)? = null) {
 val snap=state.snapshot; val session=state.session
 val dragController = remember { TaskDragController() }
 var dateInput by rememberSaveable { mutableStateOf("") }; var dateError by rememberSaveable { mutableStateOf(false) }
 var filtersOpen by rememberSaveable { mutableStateOf(false) }; val states=rememberSaveableStateHolder()
  var creatingBoard by remember { mutableStateOf(false) }
  var selecting by rememberSaveable(session.boardId, state.view.mode) { mutableStateOf(false) }
  var selected by rememberSaveable(session.boardId, state.view.mode) { mutableStateOf(emptyList<String>()) }
  var batchIds by remember { mutableStateOf<Set<String>?>(null) }
  // Only a batch completed since the last composition ends selection; recreation must keep restored selection.
  var handledBatch by rememberSaveable { mutableLongStateOf(state.batchRevision) }
  LaunchedEffect(state.batchRevision) {
      if (state.batchRevision != handledBatch) { handledBatch = state.batchRevision; batchIds = null; selected = emptyList(); selecting = false }
  }
  var fabHeight by remember { mutableIntStateOf(0) }
  val density = LocalDensity.current
  val visibleIds = state.columns.flatMap { it.tasks }.map { it.task.id }.toSet()
  val selectedIds = selected.toSet().intersect(visibleIds)
  LaunchedEffect(visibleIds, state.loading) { if (!state.loading) selected = selected.filter { it in visibleIds } }
  LaunchedEffect(session.boardId, state.view) { batchIds = null }
  fun toggle(id: String) { selected = if (id in selected) selected - id else selected + id }
  val fabAvailable = !selecting && state.view.mode != TaskViewMode.TRASH
  val fabVisible = fabAvailable && dragController.active == null
  // Content and the Snackbar clear the measured FAB (font scale and navigation insets included), not a fixed guess.
  // Hiding the FAB during a drag keeps the clearance so drop targets don't shift.
  val fabClearance = if (fabAvailable) with(density) { fabHeight.toDp() } else 0.dp
 Surface(Modifier.fillMaxSize(), color=MaterialTheme.colorScheme.surface) {
 // Everything stays clear of the status bar and a cutout; lists and the new-task button handle the bottom.
 BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(
     WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
 val cardWidth=when { maxWidth<300.dp -> maxWidth; windowClass.width.name=="COMPACT" -> (maxWidth*.85f).coerceAtLeast(280.dp); else -> maxWidth.coerceIn(300.dp,360.dp) }
 Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
  if (selecting && state.view.mode != TaskViewMode.TRASH) {
      TaskSelectionToolbar(selectedIds.size, visibleIds.size, state.busy,
          { selecting = false; selected = emptyList() }, { selected = visibleIds.toList() },
          { selected = emptyList() }, { batchIds = selectedIds })
  } else {
      TaskBrowserToolbar(state, onBack, onSelectBoard, { creatingBoard = true }, onView, onSort,
          { filtersOpen = true }, { selecting = true; selected = emptyList() }, onManage, onOpenSettings)
  }
  session.highlight?.takeIf { state.view.mode != TaskViewMode.TRASH }?.let { highlight ->
      InputChip(selected = true, onClick = { onHighlight(DateHighlight.None) }, enabled = !state.busy,
          label = { Text(stringResource(R.string.task_browser_highlight_label, if (highlight == "today") time.today().toString() else highlight),
              maxLines = 1, overflow = TextOverflow.Ellipsis) },
          trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.task_browser_clear), Modifier.size(InputChipDefaults.IconSize)) },
          modifier = Modifier.testTag("task-highlight-chip"))
  }
  if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
  if (state.view.mode == TaskViewMode.TRASH) TrashRetentionNotice()
  val columns=if(state.view.mode==TaskViewMode.TRASH) listOf(ProjectedColumn("trash",stringResource(R.string.task_browser_trash),state.trash.map{ProjectedTask(it,false,emptySet())})) else state.columns
   states.SaveableStateProvider("${session.boardId}:${state.view.mode}:${state.view.groupId}:${if(state.view.mode == TaskViewMode.BOARD) state.board?.activeScope else ""}") {
     val card: @Composable (String, ProjectedTask, Modifier) -> Unit = { column, item, modifier ->
         TaskBrowserCard(item, state, time, onEdit, modifier, selecting,
             item.task.id in selectedIds, { toggle(item.task.id) })
    }
    if(state.view.mode == TaskViewMode.GROUPED) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("task-grouped-list"), contentPadding = PaddingValues(bottom = fabClearance + 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            columns.forEach { col ->
                item(key = "group:${col.key}") {
                    Text(if(col.key == TaskScopes.FALLBACK) stringResource(R.string.task_management_fallback) else col.title,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                }
                 items(col.tasks, key = { "${col.key}:${it.task.id}" }) { item -> card(col.key, item, Modifier) }
            }
        }
    } else {
     TaskBoard(state, dragController, columns, cardWidth, time, !selecting && !state.busy && state.view.mode == TaskViewMode.BOARD,
         onNew, onDrop, fabClearance + 8.dp, Modifier.weight(1f).fillMaxWidth(), card)
   }
  }
  }
   BackHandler(enabled = selecting) { selecting = false; selected = emptyList() }
   if (fabVisible) {
       Button(onClick = { onNew(null) }, enabled = !state.busy,
           modifier = Modifier.align(Alignment.BottomEnd).onSizeChanged { fabHeight = it.height }
               .padding(16.dp).navigationBarsPadding().testTag("task-new"),
           contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
           elevation = ButtonDefaults.elevatedButtonElevation()) {
           Icon(Icons.Default.Add, contentDescription = null)
           Spacer(Modifier.width(8.dp))
           Text(stringResource(R.string.task_browser_new), maxLines = 1)
       }
   }
   if (filtersOpen) TaskFiltersSheet(state, time, dateInput, dateError,
       { dateInput = it; dateError = false }, {
           val date = runCatching { LocalDate.parse(dateInput) }.getOrNull()
           dateError = date == null
           if (date != null) onHighlight(DateHighlight.Selected(date))
       }, onSearch, onTags, onCompleted, onHighlight, onDismissError, { filtersOpen = false })
   // The sheet and the dialogs show errors themselves; a Snackbar would sit behind their scrim.
   state.error?.takeIf { !filtersOpen && !creatingBoard && batchIds == null }?.let { error ->
       Snackbar(Modifier.align(Alignment.BottomCenter)
           .then(if (fabAvailable) Modifier.padding(bottom = fabClearance) else Modifier.navigationBarsPadding()).padding(12.dp),
           action = { TextButton(onClick = onDismissError) { Text(stringResource(R.string.task_browser_dismiss)) } }) {
           Text(error, maxLines = 3)
       }
   }
   if (creatingBoard && snap != null) TaskCreateBoardDialog(snap, state.busy, state.error, onCreateBoard) { creatingBoard = false }
   batchIds?.let { ids -> TaskBatchDialog(state, ids, { operations -> onBatch(ids, operations) }, { batchIds=null }, time) }
   if (dragController.active != null) {
       DisposableEffect(dragController) { onDispose { dragController.cancelBounds = Rect.Zero } }
       val label = stringResource(if (dragController.overCancel) R.string.task_drag_cancel_release else R.string.task_drag_cancel_here)
       Surface(Modifier.align(Alignment.TopStart).padding(16.dp).width(176.dp).height(80.dp)
           .onGloballyPositioned { dragController.cancelBounds = it.boundsInRoot(); dragController.refreshLanding() }
           .semantics { contentDescription = label; this.selected = dragController.overCancel }
           .testTag("task-drag-cancel-zone"), shape = MaterialTheme.shapes.medium,
           color = if (dragController.overCancel) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
           border = BorderStroke(2.dp, if (dragController.overCancel) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline)) {
           Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.labelLarge) }
       }
   }
 }
 }
}

@Composable
private fun TaskBrowserCard(item: ProjectedTask, state: TaskBrowserState, time: TaskTime,
    onEdit: (String) -> Unit, modifier: Modifier = Modifier, selecting: Boolean = false,
    selected: Boolean = false, onSelect: () -> Unit = {}) {
    val task = item.task
    val trash = state.view.mode == TaskViewMode.TRASH
    val selectDescription = stringResource(R.string.task_selection_toggle, task.title)
    Card(modifier = modifier.fillMaxWidth().alpha(if (!trash && state.highlighting && !item.highlighted) .68f else 1f)
        .testTag("task-card-${task.id}"), onClick = { if(selecting) onSelect() else onEdit(task.id) }, enabled = !state.busy) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (!trash && selecting) Checkbox(selected, { onSelect() }, enabled = !state.busy,
                    modifier = Modifier.semantics { contentDescription = selectDescription })
                Text(task.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            }
            task.dueAtUtcMillis?.let { due ->
                Text(if (task.dueDateOnly) time.dateOf(due).toString() else java.time.Instant.ofEpochMilli(due)
                    .atZone(time.zone()).toLocalDateTime().toString().replace('T', ' '), style = MaterialTheme.typography.labelMedium)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.snapshot?.tagsFor(task.id)?.forEach { tag -> TaskTagChip(tag) }
            }
        }
    }
}
