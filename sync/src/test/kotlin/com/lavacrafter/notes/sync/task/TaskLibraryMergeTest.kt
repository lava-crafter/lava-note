// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.task

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskLibraryMergeTest {
    private val seeds = 0 until 100 * (System.getenv("SYNC_RANDOM_SEEDS")?.toIntOrNull() ?: 20)

    private val base = STARTER.with(
        SyncTask("t1", "one", 10, 10, tagIds = listOf("ideas", "math")),
        SyncTask("t2", "two", 11, 11, tagIds = listOf("ready")),
    ).let(TaskLibraryCodec::normalized)

    /** Merges both ways round and checks what must hold for every merge. */
    private fun merge(base: TaskLibraryObject, local: TaskLibraryObject, remote: TaskLibraryObject, preferLocal: Boolean = true): TaskLibraryMergeResult {
        val result = mergeTaskLibraries(base, local, remote, preferLocal)
        assertValid(result.library)
        assertEquals("swapping the sides", result, mergeTaskLibraries(base, remote, local, !preferLocal))
        assertEquals("nothing left to merge", result.library, mergeTaskLibraries(result.library, result.library, result.library, preferLocal).library)
        return result
    }

    @Test
    fun randomEditsMergeTheSameBothWaysIntoAValidLibrary() {
        for (seed in seeds) {
            val random = Random(seed)
            var now = 1000L
            fun edits(library: TaskLibraryObject, editor: TaskLibraryEditor, count: Int): TaskLibraryObject =
                (0 until count).fold(library) { state, _ -> editor.edit(state, now++) }
            try {
                val ancestor = edits(STARTER, TaskLibraryEditor(random, "o"), random.nextInt(25))
                val local = edits(ancestor, TaskLibraryEditor(random, "a"), 1 + random.nextInt(8))
                val remote = edits(ancestor, TaskLibraryEditor(random, "b"), 1 + random.nextInt(8))
                listOf(ancestor, local, remote).forEach(::assertValid)
                assertEquals(local, merge(ancestor, local, ancestor, random.nextBoolean()).library)
                assertEquals(local, merge(ancestor, local, local, random.nextBoolean()).library)
                merge(ancestor, local, remote, random.nextBoolean())
                // Two devices that never met.
                merge(STARTER, local, edits(STARTER, TaskLibraryEditor(random, "c"), 10), random.nextBoolean())
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
    }

    @Test
    fun nothingAddedIsLost() {
        for (seed in seeds) {
            val random = Random(seed + 50_000)
            var now = 1000L
            val editors = listOf("o", "a", "b").map { TaskLibraryEditor(random, it, removals = false) }
            fun edits(library: TaskLibraryObject, editor: Int) = (0 until 8).fold(library) { state, _ -> editors[editor].edit(state, now++) }
            val ancestor = edits(STARTER, 0)
            val local = edits(ancestor, 1)
            val remote = edits(ancestor, 2)
            val merged = merge(ancestor, local, remote, random.nextBoolean()).library
            for (side in listOf(local, remote)) for (task in side.tasks) {
                val found = merged.task(task.id)
                assertTrue("seed $seed: reminders of $task", found.reminders.containsAll(task.reminders))
                assertTrue("seed $seed: boards of $task", found.boardIds.containsAll(task.boardIds))
            }
        }
    }

    @Test
    fun theNewerChangeOfATaskWinsWhateverElseChangedLater() {
        // A changes the title, B changes it later, then A changes another task: A's library is the newer one.
        val local = base.editTask("t1") { it.copy(title = "from A", updatedAt = 100) }.editTask("t2") { it.copy(title = "later", updatedAt = 300) }
        val remote = base.editTask("t1") { it.copy(title = "from B", updatedAt = 200) }
        val result = merge(base, local, remote, preferLocal = true)
        assertEquals("from B", result.library.task("t1").title)
        assertEquals("later", result.library.task("t2").title)
        assertEquals(listOf(TaskLibraryConflict(TaskLibraryConflict.Record.TASK, "t1", "title", "from B", "from A")), result.conflicts)
    }

    @Test
    fun differentFieldsOfOneTaskAreBothKept() {
        val local = base.editTask("t1") { it.copy(title = "new", tagIds = listOf("ideas", "math", "music"), updatedAt = 100) }
        val remote = base.editTask("t1") { it.copy(dueAt = 5, dueDateOnly = true, tagIds = listOf("ready"), updatedAt = 200) }
        val result = merge(base, local, remote)
        val task = result.library.task("t1")
        assertEquals("new", task.title)
        assertEquals(5L to true, task.dueAt to task.dueDateOnly)
        assertEquals(listOf("music", "ready"), task.tagIds)
        assertEquals(200L, task.updatedAt)
        assertTrue(result.conflicts.isEmpty())
    }

    @Test
    fun aTaskCompletedOnOneSideFollowsTheNewCompletedTagOfTheOther() {
        val local = base.copy(roles = base.roles.copy(completedTagId = "ready"))
        val remote = base.editTask("t1") { it.copy(tagIds = listOf("done", "math"), completionHistory = true, previousStatusTagId = "ideas", updatedAt = 50) }
        val merged = merge(base, local, remote).library
        assertEquals("ready", merged.roles.completedTagId)
        assertEquals(listOf("math", "ready"), merged.task("t1").tagIds)
        assertEquals("ideas", merged.task("t1").previousStatusTagId)
    }

    @Test
    fun completingATaskDoesNotBringBackACompletedTagThatWasReplacedAndDeleted() {
        val local = base.copy(roles = base.roles.copy(completedTagId = "ready")).deleteTag("done", 40)
        val remote = base.editTask("t1") { it.copy(tagIds = listOf("done", "math"), updatedAt = 50) }
        val merged = merge(base, local, remote).library
        assertEquals(listOf("ideas", "ready"), merged.groups.single { it.id == "status" }.tags.map { it.id })
        assertEquals(listOf("math", "ready"), merged.task("t1").tagIds)
    }

    @Test
    fun aChangeKeepsATaskOutOfTheTrash() {
        val trashed = base.editTask("t1") { it.copy(deletedAt = 90, updatedAt = 90) }
        assertEquals(null, merge(base, trashed, base.editTask("t1") { it.copy(title = "still used", updatedAt = 50) }).library.task("t1").deletedAt)
        // Losing a deleted tag is not a change of the task.
        assertEquals(90L, merge(base, trashed, base.deleteTag("math", 95)).library.task("t1").deletedAt)
        assertEquals(90L, merge(base, trashed, base.editTask("t2") { it.copy(title = "x", updatedAt = 95) }).library.task("t1").deletedAt)
    }

    @Test
    fun aTaskDeletedForGoodComesBackWholeIfItWasChanged() {
        val before = base.editTask("t1") { it.copy(deletedAt = 20, reminders = listOf(SyncReminder("r", 5))) }.let(TaskLibraryCodec::normalized)
        val purged = before.deleteTask("t1")
        val restored = before.editTask("t1") { it.copy(deletedAt = null, updatedAt = 30) }
        assertEquals(restored.task("t1"), merge(before, purged, restored).library.task("t1"))
        assertTrue(merge(before, purged, before.deleteTag("math", 40)).library.tasks.none { it.id == "t1" })
    }

    @Test
    fun aDeletedTagStaysForTasksThatStartedToUseIt() {
        val deleted = base.deleteTag("math", 50)
        val used = base.editTask("t2") { it.copy(tagIds = it.tagIds + "math", updatedAt = 40) }
        val merged = merge(base, deleted, used).library
        assertEquals(listOf("math", "ready"), merged.task("t2").tagIds)
        assertEquals("the uses it had come back too", listOf("ideas", "math"), merged.task("t1").tagIds)
        assertTrue(merge(base, deleted, base.editTask("t2") { it.copy(title = "x", updatedAt = 40) }).library.groups.flatMap { it.tags }.none { it.id == "math" })
    }

    @Test
    fun aBoardKeepsTheDeletedGroupItWasClassifiedBy() {
        val deleted = base.deleteGroup("category", 50)
        val layout = SyncBoardLayout("tags:category", columns = listOf(SyncColumn("math"), SyncColumn("music")))
        val classified = base.editBoard("global") { it.copy(activeScope = "tags:category", layouts = it.layouts + layout) }
        val merged = merge(base, deleted, classified).library
        assertEquals("tags:category", merged.board("global").activeScope)
        assertEquals(layout, merged.layout("global", "tags:category"))
        assertEquals(listOf("ideas", "math"), merged.task("t1").tagIds)
    }

    @Test
    fun groupsAndTagsWithOneNameBecomeOne() {
        fun created(id: String, name: String) = base.copy(groups = base.groups + SyncTagGroup(id, name, true, listOf(SyncTag("$id-x", "Same"), SyncTag("$id-y", "only $id"))))
            .editTask("t1") { it.copy(tagIds = it.tagIds + "$id-x", updatedAt = 60) }
        val merged = merge(base, created("g1", "Course"), created("g2", " course")).library
        val group = merged.groups.single { it.name.trim().equals("course", ignoreCase = true) }
        assertEquals("g1", group.id)
        assertEquals(listOf("Same", "only g1", "only g2"), group.tags.map { it.name })
        assertEquals(listOf("g1-x", "ideas", "math"), merged.task("t1").tagIds)
    }

    @Test
    fun nothingIsMergedIntoTheStatusGroupOrTheCompletedTag() {
        val local = base.editGroup("status") { it.copy(name = "Progress") }.editTag("done") { it.copy(name = "finished") }
        val remote = base.copy(groups = base.groups + SyncTagGroup("g", "progress", true, listOf(SyncTag("gx", "x"))))
            .editGroup("status") { it.copy(tags = it.tags + SyncTag("s", "Finished")) }
        val merged = merge(base, local, remote).library
        assertEquals(mapOf("status" to "Progress", "category" to "category", "g" to "progress (2)"), merged.groups.associate { it.id to it.name })
        assertEquals("Finished (2)", merged.groups.single { it.id == "status" }.tags.single { it.id == "s" }.name)
    }

    @Test
    fun aRestoredLibraryWithItsOwnIdsJoinsOneWithTheStartingIds() {
        fun fresh(id: String) = "0-$id"
        val restored = TaskLibraryObject(
            roles = SyncRoles(fresh("status"), fresh("done"), fresh("ideas"), fresh("global")),
            groups = STARTER.groups.map { group -> group.copy(id = fresh(group.id), tags = group.tags.map { it.copy(id = fresh(it.id)) }) },
            boards = listOf(SyncBoard(fresh("global"), "All tasks", "tags:0-status", layouts = listOf(
                SyncBoardLayout("tags:0-status", columns = listOf("ideas", "ready", "done").map { SyncColumn(fresh(it)) }),
            ))),
            tasks = listOf(SyncTask("r1", "restored", 1, 1, tagIds = listOf(fresh("done")))),
        )
        val local = base.editTask("t2") { it.copy(tagIds = listOf("done"), updatedAt = 70) }
        for (prefer in listOf(true, false)) {
            val merged = merge(STARTER, local, restored, prefer).library
            assertEquals(setOf("r1", "t1", "t2"), merged.tasks.map { it.id }.toSet())
            assertEquals(1, merged.boards.size)
            assertEquals(listOf("category", "status"), merged.groups.map { it.name }.sorted())
            assertEquals(listOf("done", "ideas", "ready"), merged.groups.single { it.name == "status" }.tags.map { it.name }.sorted())
            for (task in listOf("r1", "t2")) assertEquals(listOf(merged.roles.completedTagId), merged.task(task).tagIds)
        }
    }

    @Test
    fun aNewInstallationTakesOverTheLibraryOfTheOther() {
        val used = base.deleteTag("music", 50).editTag("ready") { it.copy(name = "next") }
        assertEquals(TaskLibraryMergeResult(TaskLibraryCodec.normalized(used), emptyList()), merge(STARTER, STARTER, used))
    }

    @Test
    fun columnOrdersKeepTheMovesOfBothSides() {
        fun ordered(library: TaskLibraryObject, vararg ids: String) = library.editBoard("global") { board ->
            board.copy(layouts = board.layouts.map { it.copy(orders = listOf(SyncColumnOrder("tag:ideas", ids.toList()))) })
        }
        val tasks = listOf("a", "b", "c", "d").map { SyncTask(it, it, 1, 1, tagIds = listOf("ideas")) }
        val before = ordered(STARTER.with(*tasks.take(3).toTypedArray()), "a", "b", "c").let(TaskLibraryCodec::normalized)
        val merged = merge(before, ordered(before, "c", "a", "b"), ordered(before.with(tasks[3]), "a", "b", "d", "c")).library
        assertEquals(listOf("c", "a", "b", "d"), merged.layout("global", "tags:status").orders.single().taskIds)
    }

    @Test
    fun aTaskHasOneDescriptionLinkAndEachTargetOnce() {
        val note = SyncLink("l0", "description", "note.v2", "n0")
        val before = base.editTask("t1") { it.copy(links = listOf(note)) }.let(TaskLibraryCodec::normalized)
        fun changed(id: String, now: Long) = before.editTask("t1") {
            it.copy(links = listOf(note.copy(id = "d$id", targetId = "n$id"), SyncLink("m$id", "material", "note.v2", "same")), updatedAt = now)
        }
        val merged = merge(before, changed("1", 50), changed("2", 60)).library
        assertEquals(listOf("d2", "m1"), merged.task("t1").links.map { it.id })
    }
}
