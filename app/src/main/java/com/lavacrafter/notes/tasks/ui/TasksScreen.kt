package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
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
 time: TaskTime = TaskTime()) {
 val snap=state.snapshot; val session=state.session
 var dateInput by rememberSaveable { mutableStateOf("") }; var dateError by rememberSaveable { mutableStateOf(false) }; var confirm by remember { mutableStateOf<String?>(null) }
 var filtersOpen by rememberSaveable { mutableStateOf(false) }; val states=rememberSaveableStateHolder()
 var groupMenu by remember { mutableStateOf(false) }
 BoxWithConstraints(Modifier.fillMaxSize()) {
 val cardWidth=when { maxWidth<300.dp -> maxWidth; windowClass.width.name=="COMPACT" -> (maxWidth*.85f).coerceAtLeast(280.dp); else -> maxWidth.coerceIn(300.dp,360.dp) }
 Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
  FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.Center) {
   TextButton(onClick=onBack){Text("‹")}
   var boardMenu by remember { mutableStateOf(false) }
   Box { TextButton(onClick={boardMenu=true}){Text(state.board?.name ?: stringResource(R.string.task_browser_title))}; DropdownMenu(boardMenu,{boardMenu=false}) { snap?.boards?.values?.forEach { b -> DropdownMenuItem(text={Text(b.name)},onClick={boardMenu=false;onSelectBoard(b.id)}) } } }
   TextButton(onClick=onManage){Text(stringResource(R.string.task_browser_manage))}; if(state.view.mode!=TaskViewMode.TRASH) TextButton(onClick={onNew(null)}){Text(stringResource(R.string.task_browser_new))}
   TextButton(onClick={filtersOpen=!filtersOpen}){Text(stringResource(if(filtersOpen) R.string.task_browser_hide_filters else R.string.task_browser_filters))}
  }
  if(filtersOpen) OutlinedTextField(session.search,onSearch,Modifier.fillMaxWidth(),label={Text(stringResource(R.string.task_browser_search))},singleLine=true)
  if(filtersOpen) {
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(5.dp)) {
   FilterChip(session.completed==null,{onCompleted(null)},label={Text(stringResource(R.string.task_browser_all))})
   FilterChip(session.completed==false,{onCompleted(false)},label={Text(stringResource(R.string.task_browser_open))})
   FilterChip(session.completed==true,{onCompleted(true)},label={Text(stringResource(R.string.task_browser_completed))})
   TextButton(onClick={onHighlight(DateHighlight.Today)}){Text(stringResource(R.string.task_browser_today))}
   OutlinedTextField(dateInput,{dateInput=it;dateError=false},Modifier.width(145.dp),label={Text(stringResource(R.string.task_browser_date))},isError=dateError,singleLine=true)
   TextButton(onClick={val date=runCatching { LocalDate.parse(dateInput) }.getOrNull(); if(date==null) dateError=true else {dateError=false;onHighlight(DateHighlight.Selected(date))}}){Text(stringResource(R.string.task_browser_set))}
   TextButton(onClick={onHighlight(DateHighlight.None)}){Text(stringResource(R.string.task_browser_clear))}
   if(dateError) Text(stringResource(R.string.task_browser_invalid_date),color=MaterialTheme.colorScheme.error)
  }
  }
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(4.dp)) {
    if(filtersOpen) snap?.tags?.values?.forEach { tag -> FilterChip(tag.id in session.requiredTagIds,{onTags(if(tag.id in session.requiredTagIds) session.requiredTagIds-tag.id else session.requiredTagIds+tag.id)},label={Text(tag.name + if(tag.enabled) "" else " · " + stringResource(R.string.task_browser_disabled))}) }
   var viewMenu by remember { mutableStateOf(false) }; Box { TextButton(onClick={viewMenu=true}){Text(stringResource(when(state.view.mode){TaskViewMode.BOARD->R.string.task_browser_board;TaskViewMode.GROUPED->R.string.task_browser_grouped;TaskViewMode.TRASH->R.string.task_browser_trash}))}; DropdownMenu(viewMenu,{viewMenu=false}) { TaskViewMode.entries.forEach { m -> DropdownMenuItem(text={Text(stringResource(when(m){TaskViewMode.BOARD->R.string.task_browser_board;TaskViewMode.GROUPED->R.string.task_browser_grouped;TaskViewMode.TRASH->R.string.task_browser_trash}))},onClick={viewMenu=false;if(m==TaskViewMode.GROUPED) groupMenu=true else onView(m,null)}) } } }
   if(groupMenu) DropdownMenu(true,{groupMenu=false}) { snap?.groups?.values?.forEach { g -> DropdownMenuItem(text={Text(g.name)},onClick={groupMenu=false;onView(TaskViewMode.GROUPED,g.id)}) } }
   var sortMenu by remember { mutableStateOf(false) }; Box { TextButton(onClick={sortMenu=true}){Text(stringResource(R.string.task_browser_sort))}; DropdownMenu(sortMenu,{sortMenu=false}) { TaskSort.entries.forEach { s -> DropdownMenuItem(text={Text(stringResource(when(s){TaskSort.MANUAL->R.string.task_browser_sort_manual;TaskSort.DUE->R.string.task_browser_sort_due;TaskSort.CREATED->R.string.task_browser_sort_created;TaskSort.MODIFIED->R.string.task_browser_sort_modified;TaskSort.TITLE->R.string.task_browser_sort_title}))},onClick={sortMenu=false;onSort(s)}) } } }
  }
  state.error?.let { Text(it,color=MaterialTheme.colorScheme.error); TextButton(onClick=onDismissError){Text(stringResource(R.string.task_browser_dismiss))} }
   if(state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
   if(session.highlight != null) Text(stringResource(R.string.task_browser_highlight_label,
       if(session.highlight == "today") time.today().toString() else session.highlight), style = MaterialTheme.typography.labelMedium)
  val columns=if(state.view.mode==TaskViewMode.TRASH) listOf(ProjectedColumn("trash",stringResource(R.string.task_browser_trash),state.trash.map{ProjectedTask(it,false,emptySet())})) else state.columns
   states.SaveableStateProvider("${session.boardId}:${state.view.mode}:${state.view.groupId}:${if(state.view.mode == TaskViewMode.BOARD) state.board?.activeScope else ""}") {
    val card: @Composable (ProjectedTask) -> Unit = { item ->
        TaskBrowserCard(item, state, time, onEdit, onComplete, onReopen, onCopy, onDelete, onRestore, { confirm = it })
    }
    if(state.view.mode == TaskViewMode.GROUPED) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("task-grouped-list"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            columns.forEach { col ->
                item(key = "group:${col.key}") {
                    Text(if(col.key == TaskScopes.FALLBACK) stringResource(R.string.task_management_fallback) else col.title,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                }
                items(col.tasks, key = { "${col.key}:${it.task.id}" }) { item -> card(item) }
            }
        }
    } else {
    val rowState= rememberLazyListState()
     LazyRow(Modifier.weight(1f).fillMaxWidth().testTag("task-columns"),state=rowState, horizontalArrangement=Arrangement.spacedBy(10.dp)) {
    items(columns,key={it.key}) { col ->
      Column(Modifier.width(cardWidth).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(12.dp)).padding(10.dp)) {
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){ Text(when(col.key) {
            TaskScopes.FALLBACK -> stringResource(R.string.task_management_fallback)
            TaskScopes.UNDATED -> stringResource(R.string.task_management_undated)
            else -> col.title
        },Modifier.weight(1f),style=MaterialTheme.typography.titleMedium, color = if(col.highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface); if(state.view.mode!=TaskViewMode.TRASH) TextButton(onClick={onNew(col.key)}){Text(stringResource(R.string.task_browser_new))} }
      LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(col.tasks,key={"${col.key}:${it.task.id}"}) { item ->
        val task=item.task
         card(item)
       }
      }
     }
    }
    }
   }
  }
  }
  confirm?.let { id -> LavaDialog(title=stringResource(R.string.task_browser_confirm_title),text=stringResource(R.string.task_browser_confirm_delete),confirmLabel=stringResource(R.string.task_browser_delete),dismissLabel=stringResource(R.string.task_browser_cancel),destructive=true,onDismissRequest={confirm=null},onConfirm={confirm=null;onPermanentDelete(id)}) }
 }
}

@Composable
private fun TaskBrowserCard(item: ProjectedTask, state: TaskBrowserState, time: TaskTime,
    onEdit: (String) -> Unit, onComplete: (String) -> Unit, onReopen: (String) -> Unit,
    onCopy: (String) -> Unit, onDelete: (String) -> Unit, onRestore: (String) -> Unit, onConfirmDelete: (String) -> Unit) {
    val task = item.task
    val trash = state.view.mode == TaskViewMode.TRASH
    Card(modifier = Modifier.fillMaxWidth().alpha(if (!trash && state.highlighting && !item.highlighted) .68f else 1f)
        .testTag("task-card-${task.id}"), onClick = { onEdit(task.id) }, enabled = !trash) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (!trash) Checkbox(state.snapshot?.isCompleted(task.id) == true,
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
                    TextButton(enabled = !state.busy, onClick = { onRestore(task.id) }) { Text(stringResource(R.string.task_browser_restore)) }
                    TextButton(enabled = !state.busy, onClick = { onConfirmDelete(task.id) }) { Text(stringResource(R.string.task_browser_permanent_delete)) }
                } else {
                    TextButton(enabled = !state.busy, onClick = { onCopy(task.id) }) { Text(stringResource(R.string.task_browser_copy)) }
                    TextButton(enabled = !state.busy, onClick = { onDelete(task.id) }) { Text(stringResource(R.string.task_browser_delete)) }
                }
            }
        }
    }
}
