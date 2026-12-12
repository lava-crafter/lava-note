// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.TaskScaleFixture
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.ColorFamily
import com.lavacrafter.notes.data.UiShapeProfile
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.TasksScreen
import com.lavacrafter.notes.ui.adaptive.*
import com.lavacrafter.notes.ui.design.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Actual gestures and batch callbacks -> ViewModel -> file-backed Room, with 1,000 tasks. */
class TaskScaleBoardDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val testName = org.junit.rules.TestName()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val name = "phase8-board-${UUID.randomUUID()}"
    private lateinit var db: AppDatabase
    private lateinit var vm: TasksViewModel
    private val store = ViewModelStore()
    private var dark by mutableStateOf(false)
    private var font by mutableStateOf(1f)
    private var compact by mutableStateOf(false)
    private var edited: String? = null
    private class Preferences : TaskViewPreferenceStore {
        override val values = MutableStateFlow(TaskViewPreferences())
        override suspend fun selectBoard(boardId: String) { values.value = values.value.copy(selectedBoardId = boardId) }
        override suspend fun setView(boardId: String, value: TaskViewPreference) { values.value = values.value.copy(boards = values.value.boards + (boardId to value)) }
    }
    @Before fun before() = runBlocking {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        val context = instrumentation.targetContext
        db = Room.databaseBuilder(context, AppDatabase::class.java, name).addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(database: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(database) }
        }).build()
        RoomTaskStore(db).transaction { TaskScaleFixture.snapshot() to Unit }
        val repo = TaskRepository(RoomTaskStore(db), TaskTime(Clock.fixed(Instant.parse("2026-10-12T12:00:00Z"), ZoneId.of("UTC"))) { ZoneId.of("UTC") }, TargetResolvers(emptyList()))
        compose.runOnUiThread { vm = TasksViewModel(repo, Preferences(), SavedStateHandle()).also { store.put("browser", it) } }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                LavaTheme(lavaColorScheme(dark, ColorFamily.ORANGE), lavaThemeProfile(UiShapeProfile.EXPRESSIVE)) {
                    val state by vm.state.collectAsState()
                    Surface(if (compact) Modifier.width(390.dp).fillMaxHeight() else Modifier.fillMaxSize()) {
                        TasksScreen(
                            state,
                            if (compact) LavaWindowClass.Compact else calculateLavaWindowClass(compose.activity),
                            onBack = {},
                            onSelectBoard = vm::selectBoard,
                            onSearch = vm::setSearch,
                            onTags = vm::setRequiredTags,
                            onCompleted = vm::setCompleted,
                            onHighlight = vm::setHighlight,
                            onView = vm::setView,
                            onSort = vm::setSort,
                            onNew = vm::newTask,
                            onEdit = { edited = it },
                            onManage = {},
                            onDismissError = vm::dismissError,
                            time = repo.time,
                            onDrop = vm::dropTask,
                            onBatch = vm::batchTasks
                        )
                    }
                }
            }
        }
        settled()
    }
    @After fun after() {
        compose.runOnUiThread { store.clear() }
        db.close(); instrumentation.targetContext.deleteDatabase(name)
    }
    private fun settled() {
        compose.waitUntil(45_000) { !vm.state.value.loading && !vm.state.value.busy }
        compose.waitForIdle()
        assertNull(vm.state.value.error)
    }
    private fun snapshot() = runBlocking { vm.repository.snapshot() }
    private fun card(id: String, column: String) = compose.onNode(hasTestTag("task-card-$id") and hasAnyAncestor(hasTestTag("task-column-$column")))
    private fun drag(id: String, source: String, destination: String, cancelDrop: Boolean = false) {
        val row = compose.onNodeWithTag("task-columns").fetchSemanticsNode().boundsInRoot
        val origin = card(id, source).fetchSemanticsNode().boundsInRoot
        val target = compose.onNodeWithTag("task-column-$destination").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("task-columns").performTouchInput {
            down(Offset(origin.center.x, origin.top + 30f) - row.topLeft)
            advanceEventTime(700)
            moveTo(Offset(target.center.x, target.top + 150f) - row.topLeft, delayMillis = 100)
            if (cancelDrop) cancel() else up()
        }
        settled()
    }
    private fun capture(label: String) {
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.filesDir, "test-artifacts/phase8").apply { mkdirs() }
        File(directory, "${testName.methodName}-$label.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
    }

    @Test fun roomBackedScaleDragDeduplicatesAndHighlightedSelectAllCommitsAtomicBatch() {
        val started = SystemClock.elapsedRealtime()
        val initial = snapshot()
        card("scale-task-0001", "tag:status-0").assertIsDisplayed()
        drag("scale-task-0001", "tag:status-0", "tag:status-1")
        val moved = snapshot()
        assertTrue(TaskTagAssignment("scale-task-0001", "status-1") in moved.assignments)
        assertFalse(TaskTagAssignment("scale-task-0001", "status-0") in moved.assignments)
        assertEquals(initial.tasks.size, moved.tasks.size)
        compose.runOnIdle { vm.execute { classifyBoard("global", TaskScopes.tags("category")) } }
        settled()
        card("scale-task-0002", "tag:category-1").assertIsDisplayed()
        card("scale-task-0002", "tag:category-2").assertExists()
        val beforeDuplicate = snapshot()
        drag("scale-task-0002", "tag:category-1", "tag:category-2")
        val duplicate = snapshot()
        assertFalse(TaskTagAssignment("scale-task-0002", "category-1") in duplicate.assignments)
        assertTrue(TaskTagAssignment("scale-task-0002", "category-2") in duplicate.assignments)
        assertEquals(1, compose.onAllNodes(hasTestTag("task-card-scale-task-0002") and hasAnyAncestor(hasTestTag("task-column-tag:category-2"))).fetchSemanticsNodes().size)
        fun otherOrders(value: TaskSnapshot) = value.orders.filterNot {
            it.boardId == "global" && it.scope == TaskScopes.tags("category") && it.columnKey in setOf("tag:category-1", "tag:category-2")
        }.toSet()
        assertEquals(otherOrders(beforeDuplicate), otherOrders(duplicate))
        drag("scale-task-0001", "tag:category-1", "tag:category-2", cancelDrop = true)
        assertEquals(duplicate, snapshot())
        compose.runOnIdle { vm.setHighlight(DateHighlight.Today) }
        settled()
        assertTrue(vm.state.value.columns.flatMap { it.tasks }.any { !it.highlighted })
        val activeIds = duplicate.tasks.values.filter { it.deletedAtUtcMillis == null }.map { it.id }.toSet()
        compose.onNodeWithTag("task-more-menu").performClick()
        compose.onNodeWithTag("lava-menu-item:select-tasks").performClick()
        compose.onNodeWithTag("task-select-all").performClick()
        compose.onNodeWithTag("task-selection-count").assertTextEquals(compose.activity.getString(R.string.task_selection_count_short, activeIds.size, activeIds.size))
        capture("dimmed-select-all")
        compose.onNodeWithTag("task-batch-actions").performClick()
        compose.onNodeWithTag("batch-action").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_actions_complete)).performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_actions_apply)).performClick()
        settled()
        val completed = snapshot()
        assertTrue(activeIds.all { completed.isCompleted(it) })
        assertEquals(duplicate.tasks.filterValues { it.deletedAtUtcMillis != null }, completed.tasks.filterValues { it.deletedAtUtcMillis != null })
        assertEquals(duplicate.orders, completed.orders)
        capture("batch-complete")
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "PHASE8_SCALE_UI tasks=1000 cross-column=true duplicate-dedup=true cancel-no-write=true selected=${activeIds.size} elapsedMs=${SystemClock.elapsedRealtime() - started}\n") })
    }

    @Test fun repeatedScaleBoardVisitsAndLargeFontThemesRemainReachableWithoutGrowingHeap() {
        val initial = snapshot()
        val samples = mutableListOf<Long>()
        repeat(3) {
            initial.boards.keys.forEach { id ->
                compose.runOnIdle { vm.selectBoard(id); vm.setSearch("needle") }
                settled()
                assertEquals(id, vm.state.value.session.boardId)
                assertTrue(vm.state.value.columns.flatMap { it.tasks }.all { it.task.description.contains("needle") })
            }
            System.gc()
            samples += Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        }
        assertTrue("Heap grew continuously across repeated visits: $samples", samples.last() <= samples.first() + 32 * 1024 * 1024L)
        compose.runOnIdle { vm.selectBoard("global"); vm.setSearch(""); vm.setHighlight(DateHighlight.Today) }
        settled()
        for (narrow in listOf(false, true)) for (night in listOf(false, true)) {
            compose.runOnIdle { compact = narrow; dark = night; font = 1.8f }
            compose.waitForIdle()
            compose.onNodeWithTag("task-more-menu").assertIsDisplayed()
            val dimmed = vm.state.value.columns.flatMap { it.tasks }.first { !it.highlighted }
            compose.onNodeWithTag("task-columns").performScrollToIndex(vm.state.value.columns.indexOfFirst { column -> column.tasks.any { it.task.id == dimmed.task.id } })
            val column = vm.state.value.columns.first { it.tasks.any { task -> task.task.id == dimmed.task.id } }
            // Cards also have horizontally scrollable tag chips; select the lazy list,
            // not every descendant exposing ScrollBy.
            compose.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex)
                and hasAnyAncestor(hasTestTag("task-column-${column.key}")))
                .performScrollToNode(hasTestTag("task-card-${dimmed.task.id}"))
            compose.onNodeWithTag("task-card-${dimmed.task.id}").performClick()
            assertEquals(dimmed.task.id, edited)
            capture("compact-$narrow-dark-$night-font-1.8")
        }
        assertEquals(initial, snapshot())
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "PHASE8_SCALE_MEMORY javaHeapBytes=$samples pssKb=${android.os.Debug.getPss()} repeatedBoardVisits=60\n") })
    }
}
