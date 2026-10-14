package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.semantics.semantics
import com.lavacrafter.notes.R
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
 onComplete:(String)->Unit, onReopen:(String)->Unit, onCopy:(String)->Unit, onDelete:(String)->Unit,
 onRestore:(String)->Unit, onPermanentDelete:(String)->Unit, onManage:()->Unit, onDismissError:()->Unit,
  time: TaskTime = TaskTime(), onDrop: (TaskDrop) -> Unit = {},
  onBatch: (Set<String>, List<TaskBatchOperation>) -> Unit = { _, _ -> }) {
 val snap=state.snapshot; val session=state.session
 var dateInput by rememberSaveable { mutableStateOf("") }; var dateError by rememberSaveable { mutableStateOf(false) }; var confirm by remember { mutableStateOf<String?>(null) }
 var filtersOpen by rememberSaveable { mutableStateOf(false) }; val states=rememberSaveableStateHolder()
  var groupMenu by remember { mutableStateOf(false) }
  var selecting by rememberSaveable(session.boardId, state.view.mode) { mutableStateOf(false) }
  var selected by rememberSaveable(session.boardId, state.view.mode) { mutableStateOf(emptyList<String>()) }
  var batchIds by remember { mutableStateOf<Set<String>?>(null) }
  var move by remember { mutableStateOf<Pair<String, String>?>(null) }
  val visibleIds = state.columns.flatMap { it.tasks }.map { it.task.id }.toSet()
  val selectedIds = selected.toSet().intersect(visibleIds)
  LaunchedEffect(visibleIds, state.loading) { if (!state.loading) selected = selected.filter { it in visibleIds } }
  LaunchedEffect(session.boardId, state.view) { batchIds = null; move = null }
  fun toggle(id: String) { selected = if (id in selected) selected - id else selected + id }
 Surface(Modifier.fillMaxSize(), color=MaterialTheme.colorScheme.surface) {
 BoxWithConstraints(Modifier.fillMaxSize()) {
 val cardWidth=when { maxWidth<300.dp -> maxWidth; windowClass.width.name=="COMPACT" -> (maxWidth*.85f).coerceAtLeast(280.dp); else -> maxWidth.coerceIn(300.dp,360.dp) }
 Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
  FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.Center) {
   OutlinedButton(onClick=onBack){Text("‹")}
   var boardMenu by remember { mutableStateOf(false) }
   Box { OutlinedButton(onClick={boardMenu=true}){Text(state.board?.name ?: stringResource(R.string.task_browser_title))}; DropdownMenu(boardMenu,{boardMenu=false}) { snap?.boards?.values?.forEach { b -> DropdownMenuItem(text={Text(b.name)},onClick={boardMenu=false;onSelectBoard(b.id)}) } } }
   OutlinedButton(onClick=onManage){Text(stringResource(R.string.task_browser_manage))}; if(state.view.mode!=TaskViewMode.TRASH) Button(onClick={onNew(null)}, modifier=Modifier.testTag("task-new")){Text(stringResource(R.string.task_browser_new))}
    OutlinedButton(onClick={filtersOpen=!filtersOpen}){Text(stringResource(if(filtersOpen) R.string.task_browser_hide_filters else R.string.task_browser_filters))}
    if(state.view.mode != TaskViewMode.TRASH) OutlinedButton(onClick={selecting=!selecting;selected=emptyList()}, modifier=Modifier.testTag("task-select-mode")) { Text(stringResource(if(selecting) R.string.task_selection_end else R.string.task_selection_start)) }
  }
  if(selecting && state.view.mode != TaskViewMode.TRASH) {
   Text(stringResource(R.string.task_selection_count, selectedIds.size, visibleIds.size), modifier=Modifier.testTag("task-selection-count"))
   FlowRow {
    OutlinedButton(onClick={selected=visibleIds.toList()}, enabled=!state.busy, modifier=Modifier.testTag("task-select-all")) { Text(stringResource(R.string.task_selection_all)) }
    OutlinedButton(onClick={selected=emptyList()}) { Text(stringResource(R.string.task_selection_clear)) }
    Button(onClick={batchIds=selectedIds}, enabled=selectedIds.isNotEmpty() && !state.busy, modifier=Modifier.testTag("task-batch-actions")) { Text(stringResource(R.string.task_selection_actions)) }
   }
  }
  if(filtersOpen) OutlinedTextField(session.search,onSearch,Modifier.fillMaxWidth(),label={Text(stringResource(R.string.task_browser_search))},singleLine=true)
  if(filtersOpen) {
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(5.dp)) {
   FilterChip(session.completed==null,{onCompleted(null)},label={Text(stringResource(R.string.task_browser_all))})
   FilterChip(session.completed==false,{onCompleted(false)},label={Text(stringResource(R.string.task_browser_open))})
   FilterChip(session.completed==true,{onCompleted(true)},label={Text(stringResource(R.string.task_browser_completed))})
   OutlinedButton(onClick={onHighlight(DateHighlight.Today)}){Text(stringResource(R.string.task_browser_today))}
   OutlinedTextField(dateInput,{dateInput=it;dateError=false},Modifier.width(145.dp),label={Text(stringResource(R.string.task_browser_date))},isError=dateError,singleLine=true)
   Button(onClick={val date=runCatching { LocalDate.parse(dateInput) }.getOrNull(); if(date==null) dateError=true else {dateError=false;onHighlight(DateHighlight.Selected(date))}}){Text(stringResource(R.string.task_browser_set))}
   OutlinedButton(onClick={onHighlight(DateHighlight.None)}){Text(stringResource(R.string.task_browser_clear))}
   if(dateError) Text(stringResource(R.string.task_browser_invalid_date),color=MaterialTheme.colorScheme.error)
  }
  }
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(4.dp)) {
    if(filtersOpen) snap?.tags?.values?.forEach { tag -> FilterChip(tag.id in session.requiredTagIds,{onTags(if(tag.id in session.requiredTagIds) session.requiredTagIds-tag.id else session.requiredTagIds+tag.id)},label={Text(tag.name + if(tag.enabled) "" else " · " + stringResource(R.string.task_browser_disabled))}) }
   var viewMenu by remember { mutableStateOf(false) }; Box { OutlinedButton(onClick={viewMenu=true}){Text(stringResource(when(state.view.mode){TaskViewMode.BOARD->R.string.task_browser_board;TaskViewMode.GROUPED->R.string.task_browser_grouped;TaskViewMode.TRASH->R.string.task_browser_trash}))}; DropdownMenu(viewMenu,{viewMenu=false}) { TaskViewMode.entries.forEach { m -> DropdownMenuItem(text={Text(stringResource(when(m){TaskViewMode.BOARD->R.string.task_browser_board;TaskViewMode.GROUPED->R.string.task_browser_grouped;TaskViewMode.TRASH->R.string.task_browser_trash}))},onClick={viewMenu=false;if(m==TaskViewMode.GROUPED) groupMenu=true else onView(m,null)}) } } }
   if(groupMenu) DropdownMenu(true,{groupMenu=false}) { snap?.groups?.values?.forEach { g -> DropdownMenuItem(text={Text(g.name)},onClick={groupMenu=false;onView(TaskViewMode.GROUPED,g.id)}) } }
   var sortMenu by remember { mutableStateOf(false) }; Box { OutlinedButton(onClick={sortMenu=true}){Text(stringResource(R.string.task_browser_sort))}; DropdownMenu(sortMenu,{sortMenu=false}) { TaskSort.entries.forEach { s -> DropdownMenuItem(text={Text(stringResource(when(s){TaskSort.MANUAL->R.string.task_browser_sort_manual;TaskSort.DUE->R.string.task_browser_sort_due;TaskSort.CREATED->R.string.task_browser_sort_created;TaskSort.MODIFIED->R.string.task_browser_sort_modified;TaskSort.TITLE->R.string.task_browser_sort_title}))},onClick={sortMenu=false;onSort(s)}) } } }
  }
  state.error?.let { Text(it,color=MaterialTheme.colorScheme.error); OutlinedButton(onClick=onDismissError){Text(stringResource(R.string.task_browser_dismiss))} }
   if(state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
   if(session.highlight != null) Text(stringResource(R.string.task_browser_highlight_label,
       if(session.highlight == "today") time.today().toString() else session.highlight), style = MaterialTheme.typography.labelMedium)
  val columns=if(state.view.mode==TaskViewMode.TRASH) listOf(ProjectedColumn("trash",stringResource(R.string.task_browser_trash),state.trash.map{ProjectedTask(it,false,emptySet())})) else state.columns
   states.SaveableStateProvider("${session.boardId}:${state.view.mode}:${state.view.groupId}:${if(state.view.mode == TaskViewMode.BOARD) state.board?.activeScope else ""}") {
     val card: @Composable (String, ProjectedTask, Modifier) -> Unit = { column, item, modifier ->
         TaskBrowserCard(item, state, time, onEdit, onComplete, onReopen, onCopy, onDelete, onRestore, { confirm = it },
             modifier, selecting, item.task.id in selectedIds, { toggle(item.task.id) },
             { batchIds = setOf(item.task.id) }, if(state.view.mode == TaskViewMode.BOARD) ({ move = item.task.id to column }) else null)
    }
    if(state.view.mode == TaskViewMode.GROUPED) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("task-grouped-list"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            columns.forEach { col ->
                item(key = "group:${col.key}") {
                    Text(if(col.key == TaskScopes.FALLBACK) stringResource(R.string.task_management_fallback) else col.title,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                }
                 items(col.tasks, key = { "${col.key}:${it.task.id}" }) { item -> card(col.key, item, Modifier) }
            }
        }
    } else {
     TaskBoard(state, columns, cardWidth, time, !selecting && !state.busy && state.view.mode == TaskViewMode.BOARD,
         onNew, onDrop, Modifier.weight(1f).fillMaxWidth(), card)
   }
  }
  }
   confirm?.let { id -> LavaDialog(title=stringResource(R.string.task_browser_confirm_title),text=stringResource(R.string.task_browser_confirm_delete),confirmLabel=stringResource(R.string.task_browser_delete),dismissLabel=stringResource(R.string.task_browser_cancel),destructive=true,onDismissRequest={confirm=null},onConfirm={confirm=null;onPermanentDelete(id)}) }
   batchIds?.let { ids -> TaskBatchDialog(state, ids, { operations -> onBatch(ids, operations); batchIds=null }, { batchIds=null }, time) }
   move?.let { (id, column) -> TaskMoveDialog(state, id, column, time, onDrop, { move=null }) }
 }
 }
}

@Composable
private fun TaskBrowserCard(item: ProjectedTask, state: TaskBrowserState, time: TaskTime,
    onEdit: (String) -> Unit, onComplete: (String) -> Unit, onReopen: (String) -> Unit,
    onCopy: (String) -> Unit, onDelete: (String) -> Unit, onRestore: (String) -> Unit, onConfirmDelete: (String) -> Unit,
    modifier: Modifier = Modifier, selecting: Boolean = false, selected: Boolean = false, onSelect: () -> Unit = {},
    onActions: () -> Unit = {}, onMove: (() -> Unit)? = null) {
    val task = item.task
    val trash = state.view.mode == TaskViewMode.TRASH
    val selectDescription = stringResource(R.string.task_selection_toggle, task.title)
    Card(modifier = modifier.fillMaxWidth().alpha(if (!trash && state.highlighting && !item.highlighted) .68f else 1f)
        .testTag("task-card-${task.id}"), onClick = { if(selecting) onSelect() else onEdit(task.id) }, enabled = !trash && !state.busy) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (!trash && selecting) Checkbox(selected, { onSelect() }, enabled = !state.busy,
                    modifier = Modifier.semantics { contentDescription = selectDescription })
                else if (!trash) Checkbox(state.snapshot?.isCompleted(task.id) == true,
                    { if (it) onComplete(task.id) else onReopen(task.id) }, enabled = !state.busy)
                Text(task.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            }
            task.dueAtUtcMillis?.let { due ->
                Text(if (task.dueDateOnly) time.dateOf(due).toString() else java.time.Instant.ofEpochMilli(due)
                    .atZone(time.zone()).toLocalDateTime().toString().replace('T', ' '), style = MaterialTheme.typography.labelMedium)
            }
            if (task.description.isNotBlank()) Text(task.description.take(180), style = MaterialTheme.typography.bodyMedium)
            state.snapshot?.tagsFor(task.id)?.forEach { tag -> Text(tag.name + if (tag.enabled) "" else
                " · " + stringResource(R.string.task_browser_disabled), style = MaterialTheme.typography.labelSmall) }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (trash) {
                    OutlinedButton(enabled = !state.busy, onClick = { onRestore(task.id) }) { Text(stringResource(R.string.task_browser_restore)) }
                    OutlinedButton(enabled = !state.busy, onClick = { onConfirmDelete(task.id) }) { Text(stringResource(R.string.task_browser_permanent_delete)) }
                } else {
                    if (!selecting) {
                        OutlinedButton(enabled = !state.busy, onClick = { onCopy(task.id) }) { Text(stringResource(R.string.task_browser_copy)) }
                        OutlinedButton(enabled = !state.busy, onClick = { onDelete(task.id) }) { Text(stringResource(R.string.task_browser_delete)) }
                        OutlinedButton(enabled = !state.busy, onClick = onActions) { Text(stringResource(R.string.task_member_actions)) }
                        onMove?.let { action -> OutlinedButton(enabled = !state.busy, onClick = action) { Text(stringResource(R.string.task_drag_move)) } }
                    }
                }
            }
        }
    }
}
