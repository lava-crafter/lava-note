// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TaskBatchDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskBatchDialogTest {
    @get:Rule val compose = createComposeRule()
    private fun state(selection: TagSelection = TagSelection.SINGLE): TaskBrowserState {
        val group = TagGroup("g", "Status", selection)
        return TaskBrowserState(snapshot = TaskSnapshot(TaskRoles("g", "done", "default", "global"),
            groups = mapOf("g" to group), tags = mapOf("a" to TaskTag("a", "g", "Alpha"), "b" to TaskTag("b", "g", "Beta")),
            boards = mapOf("global" to TaskBoard("global", "Global", "all"), "one" to TaskBoard("one", "One", "all"), "two" to TaskBoard("two", "Two", "all"))), loading = false)
    }
    private fun choose(label: String) { compose.onNodeWithTag("batch-action").performClick(); compose.onNodeWithText(label).performScrollTo().performClick(); compose.mainClock.advanceTimeBy(500) }

    @Test fun clearSingleSelectionSubmitsEmptyTags() {
        var applied: List<TaskBatchOperation>? = null
        compose.setContent { TaskBatchDialog(state(), setOf("t"), { applied = it }, {}) }
        choose("Set group tags/status")
        compose.onNodeWithText("Status").performClick()
        compose.onNodeWithTag("batch-clear-group").performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(TaskBatchOperation.SetGroupTags("g", emptySet()), applied?.single())
    }

    @Test fun multipleTagSelectionSubmitsSet() {
        var applied: List<TaskBatchOperation>? = null
        compose.setContent { TaskBatchDialog(state(TagSelection.MULTIPLE), setOf("t"), { applied = it }, {}) }
        choose("Set group tags/status")
        compose.onNodeWithText("Status").performClick()
        compose.onNodeWithTag("group-tag-a").performClick(); compose.onNodeWithTag("group-tag-b").performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(setOf("a", "b"), (applied?.single() as TaskBatchOperation.SetGroupTags).tagIds)
    }

    @Test fun deleteRequiresConfirmationAndShowsCount() {
        var applied = false
        compose.setContent { TaskBatchDialog(state(), setOf("t", "t2"), { applied = it.single() == TaskBatchOperation.Delete }, {}) }
        choose("Delete")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("This action moves 2 selected tasks to trash.").assertIsDisplayed()
        assertFalse(applied)
        compose.onNodeWithText("Delete").performClick()
        assertTrue(applied)
    }

    @Test fun globalBoardCannotBeRemovedOrTransferSource() {
        var applied: List<TaskBatchOperation>? = null
        compose.setContent { TaskBatchDialog(state(), setOf("t"), { applied = it }, {}) }
        choose("Remove board")
        compose.onAllNodesWithText("Global").assertCountEquals(0)
        choose("Transfer board")
        compose.onNodeWithText("Source board").assertIsDisplayed()
        // Global is absent from source choices; it remains available only as a destination.
        compose.onNodeWithText("Global").performScrollTo().assertIsDisplayed()
        // Select a non-global source and the global destination; the source chooser excludes global.
        compose.onAllNodesWithText("One")[0].performScrollTo().performClick()
        compose.onNodeWithText("Global").performScrollTo().performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(TaskBatchOperation.TransferBoard("one", "global"), applied?.single())
    }

    @Test fun invalidDueInputBlocksSubmission() {
        var applied = false
        compose.setContent { TaskBatchDialog(state(), setOf("t"), { applied = true }, {}) }
        choose("Set due date/time")
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithTag("batch-error").assertIsDisplayed()
        assertFalse(applied)
    }

    @Test fun crossGroupTagChoicesAreDistinctAndSingleGroupAdditionsReplaceSelection() {
        val original = state(); val snapshot = original.snapshot!!
        val other = TagGroup("other", "Other", TagSelection.MULTIPLE)
        val input = original.copy(snapshot = snapshot.copy(groups = snapshot.groups + (other.id to other),
            tags = snapshot.tags + ("c" to TaskTag("c", other.id, "Alpha"))))
        var applied: List<TaskBatchOperation>? = null
        compose.setContent { TaskBatchDialog(input, setOf("t"), { applied = it }, {}) }
        choose("Add tag")
        compose.onNodeWithText("Status / Alpha").assertIsDisplayed()
        compose.onNodeWithText("Other / Alpha").assertIsDisplayed()
        compose.onNodeWithTag("batch-tag-a").performClick(); compose.onNodeWithTag("batch-tag-b").performClick()
        compose.onNodeWithTag("batch-tag-c").performClick(); compose.onNodeWithText("Apply").performClick()
        assertEquals(TaskBatchOperation.AddTags(setOf("b", "c")), applied?.single())
    }
}
