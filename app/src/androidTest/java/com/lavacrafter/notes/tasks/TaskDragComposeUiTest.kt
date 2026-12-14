// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.LavaTheme
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.ui.design.lavaThemeProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Device-backed gesture coverage. Repository writes are deliberately explicit after UI callbacks. */
class TaskDragComposeUiTest {
    @org.junit.Before fun prepareOrientation() {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }
    private class Store(var value: TaskSnapshot = TaskDefaults.snapshot()) : TaskStore {
        override suspend fun snapshot() = value
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(value); value = next; return result
        }
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val store = Store()
    private val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
    private val drops = mutableListOf<TaskDrop>()

    private fun state() = TaskBrowserState(snapshot = store.value, session = TaskBrowserSession(boardId = "global"),
        columns = TaskProjection(repo.time).board(store.value, "global"), loading = false)

    private fun show(s: TaskBrowserState = state(), batch: (Set<String>, List<TaskBatchOperation>) -> Unit = { _, _ -> }) {
        compose.setContent { LavaTheme(lavaColorScheme(false, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
            TasksScreen(
                s,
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
                {},
                onDrop = { drops += it },
                onBatch = batch
            )
        } }
    }

    private fun drag(id: String, target: Offset, cancel: Boolean = false, sourceColumn: String? = null) {
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val card = compose.onNode(hasTestTag("task-card-$id") and (sourceColumn?.let { hasAnyAncestor(hasTestTag("task-column-$it")) }
            ?: hasTestTag("task-card-$id"))).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(card.center.x, card.top + 30f) - row.topLeft)
            advanceEventTime(700)
            moveTo(target - row.topLeft, delayMillis = 100)
            if (cancel) cancel() else up()
        }
    }

    @Test fun crossColumnDropEmitsOneCommandAndCancelEmitsNone() = runBlocking {
        val id = repo.create(NewTask("Device drag")); show()
        val column = compose.onNodeWithTag("task-column-tag:status-1").fetchSemanticsNode().boundsInRoot
        drag(id, Offset(column.center.x, column.top + 140f), cancel = true)
        assertTrue(drops.isEmpty())
        drag(id, Offset(column.center.x, column.top + 140f))
        assertEquals(1, drops.size)
        assertEquals(id, drops.single().taskId)
        assertEquals("tag:status-0", drops.single().sourceColumn)
        assertEquals("tag:status-1", drops.single().targetColumn)
        // UI only emits a command; this test applies the repository operation explicitly.
        repo.drop(drops.single())
        assertTrue(store.value.tasks.containsKey(id))
    }

    @Test fun automaticSortRejectsSameColumnAndAllowsCrossColumn() = runBlocking {
        val id = repo.create(NewTask("Sorted drag")); repo.setSort("global", TaskSort.TITLE); show()
        val card = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        drag(id, Offset(card.center.x, card.center.y + 25f))
        assertTrue(drops.isEmpty())
        val column = compose.onNodeWithTag("task-column-tag:status-1").fetchSemanticsNode().boundsInRoot
        drag(id, Offset(column.center.x, column.top + 140f))
        assertEquals(1, drops.size)
        assertEquals("tag:status-1", drops.single().targetColumn)
    }

    @Test fun sameColumnReorderPreservesContentAndUsesStableNeighbour() = runBlocking {
        val a = repo.create(NewTask("A")); val b = repo.create(NewTask("B")); show()
        val first = compose.onNodeWithTag("task-card-$a").fetchSemanticsNode().boundsInRoot
        val tasks = store.value.tasks
        drag(b, Offset(first.center.x, first.top + 5f))
        assertEquals(a, drops.single().beforeTaskId)
        repo.drop(drops.single())
        assertEquals(listOf(b, a), repo.project("global").first().tasks.map { it.task.id })
        assertEquals(tasks, store.value.tasks)
    }

    @Test fun duplicateTargetCardIsDeduplicatedAtLandingWithoutChangingOtherOrder() = runBlocking {
        repo.classifyBoard("global", TaskScopes.tags("category"))
        val a = repo.create(NewTask("Shared", tagIds = setOf("category-0", "category-1", "category-2")))
        val b = repo.create(NewTask("B", tagIds = setOf("category-1"))); show()
        val otherOrders = store.value.orders.filter { it.columnKey == "tag:category-2" }
        val target = compose.onNodeWithTag("task-card-$b").fetchSemanticsNode().boundsInRoot
        drag(a, Offset(target.center.x, target.top + 5f), sourceColumn = "tag:category-0")
        repo.drop(drops.single())
        assertEquals(listOf(a, b), repo.project("global").first { it.key == "tag:category-1" }.tasks.map { it.task.id })
        assertEquals(otherOrders, store.value.orders.filter { it.columnKey == "tag:category-2" })
    }

    @Test fun highlightingRejectsOtherPartitionAndAllowsOwnPartitionReorder() = runBlocking {
        val due = repo.time.input(repo.time.today())
        val a = repo.create(NewTask("Today A", dueAtUtcMillis = due)); val b = repo.create(NewTask("Undated"))
        val c = repo.create(NewTask("Today C", dueAtUtcMillis = due))
        show(state().copy(session = state().session.copy(highlight = "today"),
            columns = TaskProjection(repo.time).board(store.value, "global", highlight = DateHighlight.Today)))
        val other = compose.onNodeWithTag("task-card-$b").fetchSemanticsNode().boundsInRoot
        drag(a, other.center); assertTrue(drops.isEmpty())
        val first = compose.onNodeWithTag("task-card-$a").fetchSemanticsNode().boundsInRoot
        drag(c, Offset(first.center.x, first.top + 5f)); assertEquals(a, drops.single().beforeTaskId)
        val tasks = store.value.tasks
        repo.drop(drops.single()); assertEquals(tasks, store.value.tasks)
    }

    @Test fun filteredLandingAndDeletedNeighbourRejectWithoutPartialWrite() = runBlocking {
        val a = repo.create(NewTask("Visible A")); val b = repo.create(NewTask("Visible B")); repo.create(NewTask("Hidden"))
        val filter = TaskFilter(search = "Visible")
        show(state().copy(session = state().session.copy(search = "Visible"),
            columns = TaskProjection(repo.time).board(store.value, "global", filter)))
        val target = compose.onNodeWithTag("task-card-$a").fetchSemanticsNode().boundsInRoot
        drag(b, Offset(target.center.x, target.top + 5f))
        assertEquals(filter, drops.single().filter)
        repo.delete(setOf(a)); val before = store.value
        assertTrue(runCatching { repo.drop(drops.single()) }.isFailure)
        assertEquals(before, store.value)
    }

    @Test fun verticalEdgeScrollSurvivesSourceDisposalAndCancellation() = runBlocking {
        val id = repo.create(NewTask("Long list source")); repeat(40) { repo.create(NewTask("Item $it")) }; show()
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val source = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(source.center.x, source.top + 30f) - row.topLeft); advanceEventTime(700)
        }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("task-columns").performTouchInput { moveTo(Offset(source.center.x, row.bottom - 8f) - row.topLeft, delayMillis = 100) }
        compose.mainClock.advanceTimeBy(2200)
        compose.onNodeWithTag("task-card-$id").assertDoesNotExist()
        compose.onNodeWithTag("task-drag-preview").assertExists()
        compose.onNodeWithTag("task-columns").performTouchInput { cancel() }
        compose.mainClock.autoAdvance = true
        assertTrue(drops.isEmpty())
    }

    @Test fun horizontalEdgeScrollReachesOffscreenColumnAndCancelsWithoutWriting() = runBlocking {
        val id = repo.create(NewTask("Horizontal source")); show()
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val source = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(source.center.x, source.top + 30f) - row.topLeft); advanceEventTime(700)
        }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("task-columns").performTouchInput { moveTo(Offset(row.right - 6f, row.center.y) - row.topLeft, delayMillis = 100) }
        compose.mainClock.advanceTimeBy(5000)
        compose.onNodeWithTag("task-column-fallback").assertIsDisplayed()
        compose.onNodeWithTag("task-columns").performTouchInput { cancel() }
        compose.mainClock.autoAdvance = true
        assertTrue(drops.isEmpty())
    }

    @Test fun selectAllDeduplicatesDimmedCardsAndBatchDeleteRequiresConfirmation() = runBlocking {
        repo.classifyBoard("global", TaskScopes.tags("category"))
        val a = repo.create(NewTask("Shared", tagIds = setOf("category-0", "category-1")))
        val b = repo.create(NewTask("Undated"))
        var selected: Set<String>? = null; var operations: List<TaskBatchOperation>? = null
        show(state().copy(session = state().session.copy(highlight = "today"))) { ids, ops -> selected = ids; operations = ops }
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
        compose.onNodeWithTag("task-select-all").performClick()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.task_selection_count, 2, 2)).assertIsDisplayed()
        compose.onNodeWithTag("task-batch-actions").performClick()
        compose.onNodeWithTag("batch-action").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_actions_delete)).performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_actions_apply)).performClick()
        assertNull(selected)
        compose.onNodeWithText(compose.activity.getString(R.string.task_actions_delete_message, 2)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_actions_delete)).performClick()
        assertEquals(setOf(a, b), selected)
        assertEquals(listOf(TaskBatchOperation.Delete), operations)
        repo.batch(selected!!, operations!!)
        assertTrue(store.value.tasks.values.all { it.deletedAtUtcMillis != null })
    }

    @Test fun normalCardsShowOnlyTitleDueAndTagsWithoutCompletionOrActions() = runBlocking {
        repo.create(NewTask("Minimal card", description = "Description only in detail", dueAtUtcMillis = repo.time.input(repo.time.today()))); show()
        compose.onNodeWithText("Minimal card").assertIsDisplayed()
        compose.onNodeWithText("Description only in detail").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.task_browser_copy)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.task_drag_move)).assertDoesNotExist()
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        Unit
    }

    private fun nativeCancel(tool: Int, resume: Boolean) = runBlocking {
        val id = repo.create(NewTask("Native pointer $tool")); show()
        val original = store.value
        val source = compose.onNodeWithTag("task-card-$id").fetchSemanticsNode().boundsInRoot
        val target = compose.onNodeWithTag("task-column-tag:status-1").fetchSemanticsNode().boundsInRoot
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val downTime = android.os.SystemClock.uptimeMillis()
        var point = Offset(source.center.x, source.top + 24f)
        fun event(action: Int) {
            val properties = android.view.MotionEvent.PointerProperties().apply { this.id = 0; toolType = tool }
            val coordinates = android.view.MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = if (action == android.view.MotionEvent.ACTION_UP) 0f else .5f; size = .1f }
            val location = IntArray(2)
            compose.activity.window.decorView.getLocationOnScreen(location)
            coordinates.x += location[0]; coordinates.y += location[1]
            val input = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, 1,
                arrayOf(properties), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0,
                if (tool == android.view.MotionEvent.TOOL_TYPE_STYLUS) android.view.InputDevice.SOURCE_STYLUS else android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(input, true)) } finally { input.recycle() }
        }
        var pressed = false
        compose.mainClock.autoAdvance = false
        try {
            event(android.view.MotionEvent.ACTION_DOWN)
            pressed = true
            compose.mainClock.advanceTimeBy(750)
            android.os.SystemClock.sleep(650)
            point += Offset(20f, 10f); event(android.view.MotionEvent.ACTION_MOVE)
            compose.mainClock.advanceTimeBy(96)
            val cancel = compose.onNodeWithTag("task-drag-cancel-zone").fetchSemanticsNode().boundsInRoot
            point = cancel.center; event(android.view.MotionEvent.ACTION_MOVE)
            compose.mainClock.advanceTimeBy(96)
            compose.onNodeWithTag("task-drag-cancel-zone").assertIsSelected()
            compose.onNodeWithTag("task-drag-cancel").assertDoesNotExist()
            val column = compose.onNodeWithTag("task-column-tag:status-0").fetchSemanticsNode().boundsInRoot
            compose.mainClock.advanceTimeBy(1000)
            assertEquals(column, compose.onNodeWithTag("task-column-tag:status-0").fetchSemanticsNode().boundsInRoot)
            val screenshots = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "ui-phase6").apply { mkdirs() }
            check(androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(java.io.File(screenshots, "cancel-tool-$tool.png")))
            if (resume) {
                point = Offset(target.center.x, target.top + 140f); event(android.view.MotionEvent.ACTION_MOVE)
                compose.mainClock.advanceTimeBy(96)
                compose.onNodeWithTag("task-drag-cancel-zone").assertIsNotSelected()
            }
            event(android.view.MotionEvent.ACTION_UP)
            pressed = false
            compose.mainClock.advanceTimeBy(96)
        } finally {
            if (pressed) event(android.view.MotionEvent.ACTION_CANCEL)
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithTag("task-drag-cancel-zone").assertDoesNotExist()
        assertEquals(original, store.value)
        if (resume) { assertEquals(1, drops.size); assertEquals("tag:status-1", drops.single().targetColumn) }
        else assertTrue(drops.isEmpty())
    }
    @Test fun nativeFingerDropOnTopLeftCancelWritesNothing() = nativeCancel(android.view.MotionEvent.TOOL_TYPE_FINGER, false)
    @Test fun nativeStylusDropOnTopLeftCancelWritesNothing() = nativeCancel(android.view.MotionEvent.TOOL_TYPE_STYLUS, false)
    @Test fun nativeStylusCanLeaveCancelZoneAndContinueCrossColumnDrag() = nativeCancel(android.view.MotionEvent.TOOL_TYPE_STYLUS, true)

}
