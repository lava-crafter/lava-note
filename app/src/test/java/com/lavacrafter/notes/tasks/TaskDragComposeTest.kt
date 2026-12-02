// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1000dp-h800dp")
class TaskDragComposeTest {
    @get:Rule val compose = createComposeRule()
    private val store = MemoryTaskStore()
    private val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
    private var drops = mutableListOf<TaskDrop>()
    private fun current() = TaskBrowserState(snapshot = store.value, session = TaskBrowserSession(boardId = "global"),
        columns = TaskProjection(repo.time).board(store.value, "global"), loading = false)
    private fun show(state: TaskBrowserState = current(), batch: (Set<String>, List<TaskBatchOperation>) -> Unit = { _, _ -> }) {
        compose.setContent { TasksScreen(
            state,
            LavaWindowClass(com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass.EXPANDED),
            {},
            {},
            {},
            {},
            {},
            {},
            { _, _ -> },
            {},
            {},
            {},
            {},
            {},
            onDrop = { drops += it },
            onBatch = batch
        ) }
    }
    private fun drag(id: String, target: Offset, cancel: Boolean = false, sourceColumn: String? = null) {
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val matcher = hasTestTag("task-card-$id") and (sourceColumn?.let { hasAnyAncestor(hasTestTag("task-column-$it")) } ?: hasTestTag("task-card-$id"))
        val card = compose.onNode(matcher).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(card.left + card.width / 2, card.top + 30f) - row.topLeft)
            advanceEventTime(700)
            moveTo(target - row.topLeft, delayMillis = 100)
            if (cancel) cancel() else up()
        }
    }

    @Test fun longPressCrossColumnAndCancelUseSingleCommand() = runBlocking {
        val id = repo.create(NewTask("Drag task")); show()
        val target = compose.onNodeWithTag("task-column-tag:status-1").fetchSemanticsNode().boundsInRoot
        drag(id, Offset(target.center.x, target.top + 120f), cancel = true)
        assertTrue(drops.isEmpty())
        drag(id, Offset(target.center.x, target.top + 120f))
        assertEquals(1, drops.size); assertEquals("tag:status-1", drops.single().targetColumn)
        assertEquals("tag:status-0", drops.single().sourceColumn)
    }

    @Test fun automaticSortRejectsSameColumnButAllowsEmptyCrossColumn() = runBlocking {
        val id = repo.create(NewTask("A")); repo.setSort("global", TaskSort.TITLE); show()
        val first = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        drag(id, Offset(first.center.x, first.bottom - 10f)); assertTrue(drops.isEmpty())
        val target = compose.onNodeWithTag("task-column-tag:status-1").fetchSemanticsNode().boundsInRoot
        drag(id, Offset(target.center.x, target.top + 120f)); assertEquals(1, drops.size)
    }

    @Test fun visibleMultiColumnSelectionDeduplicatesAndIncludesDimmedTasks() = runBlocking {
        repo.classifyBoard("global", TaskScopes.tags("category"))
        val a = repo.create(NewTask("Shared", tagIds = setOf("category-0", "category-1")))
        val b = repo.create(NewTask("Dimmed"))
        var selected: Set<String>? = null
        val state = current().copy(session = current().session.copy(highlight = "today"))
        show(state) { ids, _ -> selected = ids }
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
        compose.onNodeWithTag("task-select-all").performClick()
        compose.onNodeWithContentDescription("2 selected / 2 visible (includes dimmed tasks)").assertExists()
        compose.onNodeWithTag("task-batch-actions").performClick()
        compose.onNodeWithTag("batch-action").performClick()
        compose.onNodeWithText("Complete").performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(setOf(a, b), selected)
    }

    @Test fun edgeScrollingKeepsGestureAliveAfterSourceLeavesComposition() = runBlocking {
        val id = repo.create(NewTask("Scroll source"))
        repeat(30) { repo.create(NewTask("Long list $it")) }
        show()
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val source = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(source.center.x, source.top + 30f) - row.topLeft)
            advanceEventTime(700)
        }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("task-columns").performTouchInput {
            moveTo(Offset(source.center.x, row.bottom - 8f) - row.topLeft, delayMillis = 100)
        }
        compose.mainClock.advanceTimeBy(2000)
        compose.onNodeWithTag("task-card-$id").assertDoesNotExist()
        compose.onNodeWithTag("task-drag-preview").assertExists()
        compose.onNodeWithTag("task-columns").performTouchInput { cancel() }
        compose.mainClock.autoAdvance = true
        assertTrue(drops.isEmpty())
    }

    @Test fun horizontalEdgeScrollingReachesInitiallyOffscreenColumns() = runBlocking {
        val id = repo.create(NewTask("Scroll source")); show()
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val source = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(source.center.x, source.top + 30f) - row.topLeft)
            advanceEventTime(700)
        }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("task-columns").performTouchInput {
            moveTo(Offset(row.right - 6f, row.center.y) - row.topLeft, delayMillis = 100)
        }
        compose.mainClock.advanceTimeBy(2000)
        compose.onNodeWithTag("task-column-fallback").assertIsDisplayed()
        compose.onNodeWithTag("task-columns").performTouchInput { cancel() }
        compose.mainClock.autoAdvance = true
        assertTrue(drops.isEmpty())
    }

    @Test fun sameColumnReorderUsesNeighbourAndKeepsModifiedTime() = runBlocking {
        val a = repo.create(NewTask("A")); val b = repo.create(NewTask("B")); show()
        val target = compose.onNodeWithTag("task-card-$a").fetchSemanticsNode().boundsInRoot
        val before = store.value.tasks
        drag(b, Offset(target.center.x, target.top + 5f))
        assertEquals(a, drops.single().beforeTaskId)
        repo.drop(drops.single())
        assertEquals(listOf(b, a), repo.project("global").first().tasks.map { it.task.id })
        assertEquals(before, store.value.tasks)
    }

    @Test fun duplicateDestinationCardMovesOnceWithoutReorderingOtherColumns() = runBlocking {
        repo.classifyBoard("global", TaskScopes.tags("category"))
        val a = repo.create(NewTask("Shared", tagIds = setOf("category-0", "category-1", "category-2")))
        val b = repo.create(NewTask("B", tagIds = setOf("category-1"))); show()
        val unrelated = store.value.orders.filter { it.columnKey == "tag:category-2" }
        val target = compose.onNodeWithTag("task-card-$b").fetchSemanticsNode().boundsInRoot
        drag(a, Offset(target.center.x, target.top + 5f), sourceColumn = "tag:category-0")
        repo.drop(drops.single())
        assertEquals(listOf(a, b), repo.project("global").first { it.key == "tag:category-1" }.tasks.map { it.task.id })
        assertEquals(unrelated, store.value.orders.filter { it.columnKey == "tag:category-2" })
    }

    @Test fun highlightGestureCannotMoveToOtherPartitionButCanReorderItsOwn() = runBlocking {
        val due = repo.time.input(repo.time.today())
        val a = repo.create(NewTask("Today A", dueAtUtcMillis = due))
        val b = repo.create(NewTask("Undated"))
        val c = repo.create(NewTask("Today C", dueAtUtcMillis = due))
        val state = current().copy(session = current().session.copy(highlight = "today"),
            columns = TaskProjection(repo.time).board(store.value, "global", highlight = DateHighlight.Today))
        show(state)
        val other = compose.onNodeWithTag("task-card-$b").fetchSemanticsNode().boundsInRoot
        drag(a, other.center); assertTrue(drops.isEmpty())
        val first = compose.onNodeWithTag("task-card-$a").fetchSemanticsNode().boundsInRoot
        drag(c, Offset(first.center.x, first.top + 5f))
        assertEquals(a, drops.single().beforeTaskId)
        val dueBefore = store.value.tasks
        repo.drop(drops.single()); assertEquals(dueBefore, store.value.tasks)
    }

    @Test fun normalCardsHaveNoCompletionCheckboxOrInlineMoveAction() = runBlocking {
        repo.create(NewTask("Minimal", description = "Hidden description")); show()
        compose.onNodeWithText("Hidden description").assertDoesNotExist()
        compose.onNodeWithText("Move / reorder").assertDoesNotExist()
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        Unit
    }

    @Test fun selectionRestorationWaitsForInitialSnapshotBeforePruning() = runBlocking {
        repo.create(NewTask("A")); repo.create(NewTask("B"))
        val original = current(); val browser = mutableStateOf(original)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            TasksScreen(
                browser.value,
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
                {},
                {},
                {}
            )
        }
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick(); compose.onNodeWithTag("task-select-all").performClick()
        compose.runOnIdle { browser.value = original.copy(loading = true, columns = emptyList()) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { browser.value = original }
        compose.onNodeWithContentDescription("2 selected / 2 visible (includes dimmed tasks)").assertExists()
        Unit
    }
}
