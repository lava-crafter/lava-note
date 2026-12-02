// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.runtime.mutableStateOf
import org.robolectric.annotation.Config
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TasksScreenTest {
 @get:Rule val compose=createComposeRule()
 private val task=TaskRecord("t","Task",1,1)
 private fun state(mode:TaskViewMode=TaskViewMode.BOARD, highlighted:Boolean=false)=TaskBrowserState(
  snapshot=TaskSnapshot(TaskRoles("status","done","default","b"),tasks=mapOf("t" to task),boards=mapOf("b" to TaskBoard("b","Board","all"))),
  session=TaskBrowserSession(boardId="b",highlight=if(highlighted) "today" else null),view=TaskViewPreference(mode),
  columns=listOf(ProjectedColumn("c1","Column one",listOf(ProjectedTask(task,false,emptySet()))),ProjectedColumn("c2","Column two",emptyList())),
  trash=if(mode==TaskViewMode.TRASH) listOf(task) else emptyList(),loading=false)
 private fun show(mode:TaskViewMode=TaskViewMode.BOARD,highlighted:Boolean=false,
  edit:()->Unit={}) = compose.setContent {
  TasksScreen(
      state(mode,highlighted),
      LavaWindowClass.Compact,
      {},
      {},
      {},
      {},
      {},
      {},
      {_,_->},
      {},
      {},
      {edit()},
      {},
      {}
  )
 }
 @Test fun dimmedCardRemainsClickableAndColumnsRender() {
  var edits=0; show(highlighted=true,edit={edits++})
   compose.onNodeWithText("Column one").assertExists()
   compose.onNodeWithTag("task-card-t").performClick(); assertEquals(1,edits)
   compose.onNodeWithTag("task-columns").performScrollToIndex(1)
   compose.onNodeWithText("Column two").assertExists()
 }
  @Test fun trashCardOpensReadOnlyDetailAndHasNoInlineDestructiveActions() {
   var opened = 0
   show(TaskViewMode.TRASH, edit = { opened++ })
   compose.onNodeWithTag("task-card-t").assertIsEnabled().performClick()
   assertEquals(1, opened)
   compose.onNodeWithText("Restore").assertDoesNotExist()
   compose.onNodeWithText("Delete forever").assertDoesNotExist()
  }
  @Test fun switchingBoardsRetainsEachHorizontalScrollContext() {
   val initial = state().copy(columns = (1..5).map { ProjectedColumn("c$it", "Column $it", emptyList()) })
   val current = mutableStateOf(initial)
   compose.setContent {
    TasksScreen(
        current.value,
        LavaWindowClass.Compact,
        {},
        {},
        {},
        {},
        {},
        {},
        {_,_->},
        {},
        {},
        {},
        {},
        {}
    )
   }
   compose.onNodeWithTag("task-columns").performScrollToIndex(2)
   compose.onNodeWithText("Column 3").assertIsDisplayed()
   compose.runOnIdle { current.value = initial.copy(session = initial.session.copy(boardId = "other")) }
   compose.onNodeWithText("Column 1").assertIsDisplayed()
   compose.runOnIdle { current.value = initial }
   compose.onNodeWithText("Column 3").assertIsDisplayed()
  }
  @Test fun independentGroupViewIsVerticalAndCardRemainsEditable() {
   var edited = false
   compose.setContent {
    TasksScreen(
        state(TaskViewMode.GROUPED),
        LavaWindowClass.Compact,
        {},
        {},
        {},
        {},
        {},
        {},
        {_,_->},
        {},
        {},
        {edited=true},
        {},
        {}
    )
   }
   compose.onNodeWithTag("task-grouped-list").assertExists()
   compose.onNodeWithText("Column two").assertExists()
   compose.onNodeWithTag("task-card-t").performClick()
   assertTrue(edited)
  }
 @Test
 @Config(sdk = [35], qualifiers = "w900dp-h360dp")
 fun largeFontLandscapeToolbarLeavesVisibleClickableCards() {
  var edited = false
  compose.setContent {
   androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.8f)) {
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.requiredSize(900.dp, 360.dp)) {
     TasksScreen(
         state(),
         LavaWindowClass.Compact,
         {},
         {},
         {},
         {},
         {},
         {},
         { _, _ -> },
         {},
         {},
         { edited = true },
         {},
         {}
     )
    }
   }
  }
  compose.onNodeWithTag("task-card-t").assertIsDisplayed().performClick()
  assertTrue(edited)
 }

}
