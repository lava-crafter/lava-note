// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class TaskDragControllerTest {
    private val time = TaskTime(Clock.fixed(Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC)) { ZoneOffset.UTC }
    private val source = TaskScopes.tag("status-0")
    private val target = TaskScopes.tag("status-1")
    private val store = MemoryTaskStore()
    private val repo = TaskRepository(store, time, TargetResolvers(emptyList()))
    private fun state(highlight: DateHighlight = DateHighlight.None) = TaskBrowserState(snapshot = store.value,
        session = TaskBrowserSession(boardId = "global", highlight = if (highlight == DateHighlight.Today) "today" else null),
        columns = TaskProjection(time).board(store.value, "global", highlight = highlight), loading = false)
    private fun controller(state: TaskBrowserState, id: String): TaskDragController = TaskDragController().apply {
        update(state, time)
        viewport = Rect(0f, 0f, 600f, 600f)
        columnBounds[source] = Rect(0f, 0f, 290f, 600f)
        columnBounds[target] = Rect(300f, 0f, 590f, 600f)
        cardBounds[TaskDragController.CardKey(source, id)] = Rect(0f, 0f, 290f, 100f)
    }

    @Test fun emptyColumnDropIsOneCommandPreviewDoesNotWriteAndCancelDoesNotDrop() = runBlocking {
        val id = repo.create(NewTask("A"))
        val old = store.value
        val drag = controller(state(), id)
        drag.start(id, source, Offset(50f, 50f))
        drag.move(Offset(300f, 0f), 10f)
        assertEquals(target, drag.landing?.targetColumn)
        assertEquals(old, store.value)
        drag.cancel()
        assertNull(drag.finish())
        drag.start(id, source, Offset(50f, 50f)); drag.move(Offset(300f, 0f), 10f)
        repo.drop(requireNotNull(drag.finish()))
        assertEquals(setOf("status-1"), store.value.tagsFor(id).filter { it.groupId == "status" }.map { it.id }.toSet())
        assertNull(drag.finish())
    }

    @Test fun slopAndOutsideViewportNeverCommit() = runBlocking {
        val id = repo.create(NewTask("A")); val drag = controller(state(), id)
        drag.start(id, source, Offset(50f, 50f)); drag.move(Offset(2f, 2f), 10f)
        assertNull(drag.finish())
        drag.start(id, source, Offset(50f, 50f)); drag.move(Offset(800f, 0f), 10f)
        assertNull(drag.finish())
    }

    @Test fun sortClassificationFiltersAndSelectionChangesCancelActiveGesture() = runBlocking {
        val id = repo.create(NewTask("A")); val original = state()
        val changes = listOf(original.copy(busy = true), original.copy(view = TaskViewPreference(TaskViewMode.GROUPED, "status")),
            original.copy(session = original.session.copy(search = "A")), original.copy(session = original.session.copy(highlight = "today")),
            original.copy(snapshot = store.value.copy(boards = store.value.boards + ("global" to store.value.boards.getValue("global").copy(sort = TaskSort.TITLE)))))
        changes.forEach { changed ->
            val drag = controller(original, id); drag.start(id, source, Offset(50f, 50f)); drag.move(Offset(300f, 0f), 10f)
            drag.update(changed, time); assertNull(drag.active); assertNull(drag.finish())
        }
    }

    @Test fun highlightOppositePartitionRejectsButPartitionBoundaryAcceptsEnd() = runBlocking {
        val a = repo.create(NewTask("Today", dueAtUtcMillis = time.input(time.today()), dueDateOnly = true))
        val b = repo.create(NewTask("Tomorrow"))
        val current = state(DateHighlight.Today)
        val drag = controller(current, a)
        drag.cardBounds[TaskDragController.CardKey(source, b)] = Rect(0f, 120f, 290f, 220f)
        drag.start(a, source, Offset(50f, 50f)); drag.move(Offset(0f, 100f), 10f)
        assertNull(drag.landing)
        drag.move(Offset(0f, -40f), 10f)
        assertNotNull(drag.landing)
        assertNull(drag.landing?.beforeTaskId)
        assertNull(taskDropCommand(current, a, source, source, b, time))
    }

    @Test fun neighbourIdentityRatherThanCardIndexAndAutomaticCrossColumnDrops() = runBlocking {
        val a = repo.create(NewTask("A")); val b = repo.create(NewTask("B"), columnKey = target)
        val drag = controller(state(), a)
        drag.cardBounds[TaskDragController.CardKey(target, b)] = Rect(300f, 100f, 590f, 200f)
        drag.start(a, source, Offset(50f, 50f)); drag.move(Offset(300f, 60f), 10f)
        assertEquals(b, drag.finish()?.beforeTaskId)
        repo.setSort("global", TaskSort.TITLE)
        assertNull(taskDropCommand(state(), a, source, source, null, time))
        assertNull(taskDropCommand(state(), a, source, target, b, time)?.beforeTaskId)
    }

    @Test fun midnightOrZoneSwitchCancelsInsteadOfReinterpretingDrop() = runBlocking {
        val id = repo.create(NewTask("A"))
        val drag = controller(state(DateHighlight.Today), id)
        drag.start(id, source, Offset(50f, 50f))
        drag.update(state(DateHighlight.Today), TaskTime(Clock.fixed(time.clock.instant().plusSeconds(86400), ZoneOffset.UTC)) { ZoneOffset.UTC })
        assertNull(drag.active)
        val zone = controller(state(), id); zone.start(id, source, Offset(50f, 50f))
        zone.update(state(), TaskTime(time.clock) { ZoneId.of("Asia/Shanghai") }); assertNull(zone.active)
    }

    @Test fun edgeVelocitySupportsBothAxesAndIsBounded() {
        assertEquals(0f, taskEdgeVelocity(200f, 0f, 400f, 56f, 700f))
        assertEquals(-700f, taskEdgeVelocity(0f, 0f, 400f, 56f, 700f))
        assertEquals(700f, taskEdgeVelocity(400f, 0f, 400f, 56f, 700f))
        assertEquals(0f, taskEdgeVelocity(401f, 0f, 400f, 56f, 700f))
        assertTrue(taskEdgeVelocity(390f, 0f, 400f, 56f, 700f) in 0f..700f)
    }
    @Test fun cancelZoneWinsOverColumnPausesScrollingAndReleaseProducesNoCommand() = runBlocking {
        val id = repo.create(NewTask("Cancel")); val original = store.value
        val drag = controller(state(), id)
        drag.cancelBounds = Rect(300f, 0f, 450f, 150f)
        drag.start(id, source, Offset(50f, 50f))
        drag.move(Offset(300f, 0f), 10f)
        assertTrue(drag.overCancel); assertFalse(drag.canAutoScroll); assertNull(drag.landing)
        assertNull(drag.finish()); assertEquals(original, store.value)
    }
    @Test fun leavingCancelZoneRestoresLandingAndScrollingWithoutRestartingDrag() = runBlocking {
        val id = repo.create(NewTask("Resume"))
        val drag = controller(state(), id)
        drag.cancelBounds = Rect(300f, 0f, 450f, 150f)
        drag.start(id, source, Offset(50f, 50f)); drag.move(Offset(300f, 0f), 10f)
        drag.move(Offset(150f, 180f), 10f)
        assertFalse(drag.overCancel); assertTrue(drag.canAutoScroll)
        assertEquals(target, drag.finish()?.targetColumn)
    }

}
