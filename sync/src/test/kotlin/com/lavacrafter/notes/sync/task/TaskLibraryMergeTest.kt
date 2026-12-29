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
        assertEquals("newer than either version", 201L, task.updatedAt)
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
        val local = base.copy(roles = base.roles.copy(completedTagId = "ready")).deleteTag("done")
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
        assertEquals(90L, merge(base, trashed, base.deleteTag("math")).library.task("t1").deletedAt)
        assertEquals(90L, merge(base, trashed, base.editTask("t2") { it.copy(title = "x", updatedAt = 95) }).library.task("t1").deletedAt)
    }

    @Test
    fun aTaskDeletedForGoodComesBackWholeIfItWasChanged() {
        val before = base.editTask("t1") { it.copy(deletedAt = 20, reminders = listOf(SyncReminder("r", 5))) }.let(TaskLibraryCodec::normalized)
        val purged = before.deleteTask("t1")
        val restored = before.editTask("t1") { it.copy(deletedAt = null, updatedAt = 30) }
        assertEquals(restored.task("t1"), merge(before, purged, restored).library.task("t1"))
        assertTrue(merge(before, purged, before.deleteTag("math")).library.tasks.none { it.id == "t1" })
    }

    @Test
    fun aDeletedTagStaysForTasksThatStartedToUseIt() {
        val deleted = base.deleteTag("math")
        val used = base.editTask("t2") { it.copy(tagIds = it.tagIds + "math", updatedAt = 40) }
        val merged = merge(base, deleted, used).library
        assertEquals(listOf("math", "ready"), merged.task("t2").tagIds)
        assertEquals("the uses it had come back too", listOf("ideas", "math"), merged.task("t1").tagIds)
        assertTrue(merge(base, deleted, base.editTask("t2") { it.copy(title = "x", updatedAt = 40) }).library.groups.flatMap { it.tags }.none { it.id == "math" })
    }

    @Test
    fun aBoardKeepsTheDeletedGroupItWasClassifiedBy() {
        val deleted = base.deleteGroup("category")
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
        val used = base.deleteTag("music").editTag("ready") { it.copy(name = "next") }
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

    private fun TaskLibraryObject.complete(id: String, now: Long) = editTask(id) { task ->
        val status = groups.single { it.id == roles.statusGroupId }.tags.map { it.id }
        task.copy(
            tagIds = task.tagIds - status.toSet() + roles.completedTagId, completionHistory = true,
            previousStatusTagId = task.tagIds.firstOrNull { it in status }, updatedAt = now,
        )
    }
    private fun TaskLibraryObject.isCompleted(id: String) = roles.completedTagId in task(id).tagIds
    private fun TaskLibraryObject.trash(id: String, now: Long) = editTask(id) { it.copy(deletedAt = now, updatedAt = now) }

    /** One side changes tasks only and the other tags, groups, boards and roles only: the changes of the tasks all stay. */
    @Test
    fun changesOfTasksSurviveAnyChangeOfTagsAndBoards() {
        for (seed in seeds) {
            val random = Random(seed + 100_000)
            var now = 1000L
            fun edits(library: TaskLibraryObject, editor: TaskLibraryEditor, count: Int) = (0 until count).fold(library) { state, _ -> editor.edit(state, now++) }
            try {
                val ancestor = edits(STARTER, TaskLibraryEditor(random, "o"), 25)
                val changed = edits(ancestor, TaskLibraryEditor(random, "a", only = TaskLibraryEditor.TASKS), 6)
                val other = edits(ancestor, TaskLibraryEditor(random, "b", only = TaskLibraryEditor.STRUCTURE), 6)
                val merged = merge(ancestor, changed, other, random.nextBoolean()).library
                val tags = merged.groups.flatMap { it.tags }.map { it.id }.toSet()
                val status = changed.groups.single { it.id == changed.roles.statusGroupId }.tags.map { it.id }.toSet()
                for (task in changed.tasks) {
                    val found = merged.task(task.id)
                    fun own(t: SyncTask) = t.copy(tagIds = emptyList(), boardIds = emptyList(), previousStatusTagId = null)
                    assertEquals("trash and fields", own(task), own(found))
                    if (changed.isCompleted(task.id)) assertTrue("still completed: $found", merged.isCompleted(task.id))
                    // Two replacements of the completed tag can complete a task.
                    else if (!merged.isCompleted(task.id)) assertTrue("status of $found", found.tagIds.containsAll(task.tagIds.filter { it in status && it in tags }))
                }
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
    }

    /** Joining groups with one name moves tags, and a device that has not seen it yet can still change the old group. */
    @Test
    fun threeDevicesThatSyncInPairsKeepValidLibraries() {
        for (seed in seeds step 4) {
            val random = Random(seed + 200_000)
            var now = 1000L
            val libraries = Array(3) { STARTER }
            val editors = listOf("a", "b", "c").map { TaskLibraryEditor(random, it) }
            val ancestors = HashMap<Set<Int>, TaskLibraryObject>()
            try {
                repeat(12) {
                    for (i in 0..2) repeat(random.nextInt(4)) { libraries[i] = editors[i].edit(libraries[i], now++) }
                    val (x, y) = listOf(0, 1, 2).shuffled(random)
                    val merged = merge(ancestors[setOf(x, y)] ?: STARTER, libraries[x], libraries[y], random.nextBoolean()).library
                    libraries[x] = merged
                    libraries[y] = merged
                    ancestors[setOf(x, y)] = merged
                }
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
    }

    @Test
    fun completingATaskSurvivesTheDeletionOfTheTagItHad() {
        val merged = merge(base, base.complete("t2", 50), base.deleteTag("ready").editTask("t2") { it.copy(title = "x", updatedAt = 60) }).library
        assertTrue(merged.isCompleted("t2"))
        assertTrue(merged.task("t2").completionHistory)
        // The same for the only tag of another group.
        val single = base.editGroup("category") { it.copy(multiple = false) }
        val moved = single.editTask("t1") { it.copy(tagIds = listOf("ideas", "music"), updatedAt = 50) }
        val deleted = single.deleteTag("math").editTask("t1") { it.copy(title = "x", updatedAt = 60) }
        assertEquals(listOf("ideas", "music"), merge(single, moved, deleted).library.task("t1").tagIds)
    }

    @Test
    fun aNewCompletedTaskStaysCompletedUnderTheOthersCompletedTag() {
        val created = base.with(SyncTask("new", "new", 40, 40, tagIds = listOf("ideas"))).complete("new", 41)
        for (other in listOf(base.replaceCompleted("ready"), base.replaceCompleted("ready").deleteTag("done"))) {
            assertEquals(listOf("ready"), merge(base, created, other).library.task("new").tagIds)
        }
    }

    @Test
    fun bothRolesCanChangeAtOnce() {
        val library = base.editGroup("status") { it.copy(tags = it.tags + SyncTag("busy", "busy")) }.let(TaskLibraryCodec::normalized)
        val completed = library.replaceCompleted("ready").deleteTag("done")
        val default = library.copy(roles = library.roles.copy(defaultTagId = "busy"))
        for (prefer in listOf(true, false)) {
            val merged = merge(library, completed, default, prefer).library
            assertEquals("ready" to "busy", merged.roles.completedTagId to merged.roles.defaultTagId)
            // One tag cannot be both, so one side's choice counts; what it names stays.
            val clash = merge(library, completed, library.copy(roles = library.roles.copy(defaultTagId = "ready")), prefer).library
            assertEquals(if (prefer) "ready" to "ideas" else "done" to "ready", clash.roles.completedTagId to clash.roles.defaultTagId)
        }
    }

    @Test
    fun aTagThatMovedToAnotherGroupIsInOneGroupOnly() {
        val before = base.copy(groups = base.groups + SyncTagGroup("g2", "Course", true, listOf(SyncTag("x", "x"))))
            .editTask("t1") { it.copy(tagIds = it.tagIds + "x") }.let(TaskLibraryCodec::normalized)
        val joined = before.copy(groups = before.groups.filter { it.id != "g2" } + SyncTagGroup("g1", "course", true, listOf(SyncTag("x", "x"), SyncTag("y", "y"))))
        val renamed = before.editGroup("g2") { it.copy(name = "Courses") }
        val merged = merge(before, joined, renamed).library
        assertEquals(listOf("g1"), merged.groups.filter { group -> group.tags.any { it.id == "x" } }.map { it.id })
        assertTrue("x" in merged.task("t1").tagIds)
        assertTrue(merge(before, joined, before.deleteTag("x")).library.groups.flatMap { it.tags }.none { it.id == "x" })
    }

    @Test
    fun deletingABoardOrReplacingTheCompletedTagLeavesTheTrashAlone() {
        val board = SyncBoard("bb", "Board", "dates", layouts = listOf(SyncBoardLayout("dates")))
        val before = base.copy(boards = base.boards + board).editTask("t1") { it.copy(boardIds = listOf("bb")) }.complete("t2", 12).let(TaskLibraryCodec::normalized)
        for (id in listOf("t1", "t2")) {
            for (other in listOf(before.deleteBoard("bb"), before.replaceCompleted("ready"), before.replaceCompleted("ideas").deleteTag("done"))) {
                assertEquals(60L, merge(before, before.trash(id, 60), other).library.task(id).deletedAt)
                assertTrue(merge(before, before.deleteTask(id), other).library.tasks.none { it.id == id })
            }
        }
    }

    @Test
    fun aTagOrBoardThatStaysDoesNotMakeItsTasksChanged() {
        val board = SyncBoard("bb", "Board", "dates", layouts = listOf(SyncBoardLayout("dates")))
        val before = base.copy(boards = base.boards + board).editTask("t1") { it.copy(boardIds = listOf("bb")) }.let(TaskLibraryCodec::normalized)
        val tagRenamed = merge(before, before.trash("t1", 60).deleteTag("math"), before.editTag("math") { it.copy(name = "maths") }).library
        assertEquals(60L, tagRenamed.task("t1").deletedAt)
        assertEquals(listOf("ideas", "math"), tagRenamed.task("t1").tagIds)
        val boardRenamed = merge(before, before.trash("t1", 60).deleteBoard("bb"), before.editBoard("bb") { it.copy(name = "Plan") }).library
        assertEquals(60L, boardRenamed.task("t1").deletedAt)
        assertEquals(listOf("bb"), boardRenamed.task("t1").boardIds)
        val completed = before.complete("t2", 50).deleteTag("ready")
        val renamed = before.editTag("ready") { it.copy(name = "next") }.editTask("t2") { it.copy(title = "x", updatedAt = 60) }
        assertTrue(merge(before, completed, renamed).library.isCompleted("t2"))
    }

    @Test
    fun anotherOrderOfTheSameTagsIsNoChange() {
        val before = base.editTask("t1") { it.copy(tagIds = listOf("done", "math")) }.let(TaskLibraryCodec::normalized)
        val other = before.editGroup("status") { it.copy(tags = it.tags + SyncTag("zz", "finished")) }.replaceCompleted("zz").deleteTag("done")
        assertEquals(60L, merge(before, before.trash("t1", 60), other).library.task("t1").deletedAt)
    }

    @Test
    fun aTagThatStaysKeepsItsOrderAndItsPlaceAsDefaultColumn() {
        val layout = SyncBoardLayout("tags:category", "tag:math", listOf(SyncColumn("math"), SyncColumn("music")), listOf(SyncColumnOrder("tag:math", listOf("t2", "t1"))))
        val before = base.editBoard("global") { it.copy(layouts = it.layouts + layout) }.let(TaskLibraryCodec::normalized)
        val used = before.editTask("t2") { it.copy(tagIds = it.tagIds + "math", updatedAt = 40) }
        assertEquals(layout, merge(before, before.deleteTag("math"), used).library.layout("global", "tags:category"))
    }

    @Test
    fun whenTwoGroupsBecomeOneTheNewerTagOfATaskStays() {
        fun created(group: String, tag: String, now: Long) = base.copy(groups = base.groups + SyncTagGroup(group, "Project", false, listOf(SyncTag(tag, "tag $tag"))))
            .editTask("t2") { it.copy(tagIds = it.tagIds + tag, updatedAt = now) }
        assertEquals(listOf("9", "ready"), merge(base, created("g1", "1", 50), created("g2", "9", 60)).library.task("t2").tagIds)
        assertEquals(listOf("1", "ready"), merge(base, created("g1", "1", 60), created("g2", "9", 50)).library.task("t2").tagIds)
    }

    @Test
    fun aDefaultColumnTheOtherSideHidIsNoDefault() {
        fun changed(change: (SyncBoardLayout) -> SyncBoardLayout) = base.editBoard("global") { it.copy(layouts = it.layouts.map(change)) }
        val default = changed { it.copy(defaultColumnKey = "tag:ready") }
        val hidden = changed { layout -> layout.copy(columns = layout.columns.filter { it.tagId != "ready" }) }
        assertEquals(null, merge(base, default, hidden).library.layout("global", "tags:status").defaultColumnKey)
    }

    /** One side joined a tag or group with one of the same name from a third device, which gave it another ID. */
    private fun TaskLibraryObject.renumbered(group: String, newGroup: String, tag: String, newTag: String) = copy(
        groups = groups.map { g ->
            if (g.id != group) g else g.copy(id = newGroup, tags = g.tags.map { if (it.id == tag) it.copy(id = newTag) else it })
        },
        tasks = tasks.map { task -> task.copy(tagIds = task.tagIds.map { if (it == tag) newTag else it }) },
    )

    @Test
    fun aTagThatWasJoinedWithAnotherDoesNotMakeItsTasksChanged() {
        for ((group, newGroup) in listOf("category" to "category", "category" to "a-category")) {
            val joined = base.renumbered(group, newGroup, "math", "a-math").let(TaskLibraryCodec::normalized)
            val trashed = merge(base, base.trash("t1", 60), joined).library
            assertEquals(60L, trashed.task("t1").deletedAt)
            assertEquals(listOf("a-math", "ideas"), trashed.task("t1").tagIds)
            assertTrue(merge(base, base.deleteTask("t1"), joined).library.tasks.none { it.id == "t1" })
        }
        val status = base.renumbered("status", "status", "ready", "a-ready").editTask("t2") { it.copy(title = "x", updatedAt = 90) }
        val completed = merge(base, base.complete("t2", 50), status).library
        assertTrue(completed.isCompleted("t2"))
        assertEquals("a-ready", completed.task("t2").previousStatusTagId)
    }

    @Test
    fun aTagDeletedAndMadeAgainIsAnotherOne() {
        val again = base.deleteTag("ready").editGroup("status") { it.copy(tags = it.tags + SyncTag("r2", "ready")) }
        assertEquals(60L, merge(base, base.trash("t2", 60), again).library.task("t2").deletedAt)
    }

    @Test
    fun aTagChangedWhileItsGroupWasJoinedKeepsTheChange() {
        val before = base.copy(groups = base.groups + SyncTagGroup("g2", "Course", true, listOf(SyncTag("x", "x")))).let(TaskLibraryCodec::normalized)
        // The group it joined was already there, under another name.
        val joined = before.copy(groups = before.groups.filter { it.id != "g2" })
            .editGroup("category") { it.copy(name = "course", tags = it.tags + SyncTag("x", "x")) }
        val changed = before.editTag("x") { it.copy(name = "algebra", color = "#112233") }
        val merged = merge(before, joined, changed).library
        assertEquals(listOf(SyncTag("x", "algebra", color = "#112233")), merged.groups.flatMap { it.tags }.filter { it.id == "x" })
        val conflicts = merge(before, joined.editTag("x") { it.copy(name = "geometry") }, changed).conflicts
        assertEquals(listOf(TaskLibraryConflict(TaskLibraryConflict.Record.TAG, "x", "name", "geometry", "algebra")), conflicts)
    }

    @Test
    fun reopeningATaskFindsItsStatusAfterTheFirstSyncWithARestoredDevice() {
        val restored = TaskLibraryObject(
            roles = SyncRoles("0-status", "0-done", "0-ideas", "0-global"),
            groups = STARTER.groups.map { group -> group.copy(id = "0-${group.id}", tags = group.tags.map { it.copy(id = "0-${it.id}") }) },
            boards = listOf(SyncBoard("0-global", "All tasks", "dates", layouts = listOf(SyncBoardLayout("dates")))),
        )
        val local = STARTER.with(SyncTask("t", "t", 1, 1, tagIds = listOf("ready"))).complete("t", 5)
        for (prefer in listOf(true, false)) {
            val merged = merge(STARTER, local, restored, prefer).library
            val previous = merged.task("t").previousStatusTagId
            assertEquals("ready", merged.groups.single { it.id == merged.roles.statusGroupId }.tags.singleOrNull { it.id == previous }?.name)
        }
    }

    /** The other side also had tags and groups joined with those of a third device. */
    @Test
    fun changesOfTasksSurviveJoinedTags() {
        for (seed in seeds) {
            val random = Random(seed + 300_000)
            var now = 1000L
            fun edits(library: TaskLibraryObject, editor: TaskLibraryEditor, count: Int) = (0 until count).fold(library) { state, _ -> editor.edit(state, now++) }
            try {
                val ancestor = edits(STARTER, TaskLibraryEditor(random, "o"), 25)
                val changed = edits(ancestor, TaskLibraryEditor(random, "a", only = TaskLibraryEditor.TASKS), 6)
                val group = ancestor.groups.filter { it.tags.any { tag -> tag.id != ancestor.roles.completedTagId } }.random(random)
                val tag = group.tags.filter { it.id != ancestor.roles.completedTagId }.random(random).id
                val newGroup = if (group.id == ancestor.roles.statusGroupId || group.tags.size == 1 || random.nextBoolean()) group.id else "0-group"
                val ids = { id: String -> if (id == tag) "0-tag" else id }
                val joined = TaskLibraryCodec.normalized(
                    ancestor.renumbered(group.id, newGroup, tag, "0-tag").let { library ->
                        library.copy(
                            roles = library.roles.copy(defaultTagId = ids(library.roles.defaultTagId)),
                            tasks = library.tasks.map { it.copy(previousStatusTagId = it.previousStatusTagId?.let(ids)) },
                            boards = library.boards.map { board ->
                                fun scope(value: String) = if (value == "tags:${group.id}") "tags:$newGroup" else value
                                fun key(value: String) = if (value == "tag:$tag") "tag:0-tag" else value
                                board.copy(activeScope = scope(board.activeScope), layouts = board.layouts.map { layout ->
                                    layout.copy(
                                        scope = scope(layout.scope), defaultColumnKey = layout.defaultColumnKey?.let(::key),
                                        columns = layout.columns.map { it.copy(tagId = ids(it.tagId)) },
                                        orders = layout.orders.map { it.copy(columnKey = key(it.columnKey)) },
                                    )
                                })
                            },
                        )
                    },
                )
                assertValid(joined)
                val merged = merge(ancestor, changed, joined, random.nextBoolean()).library
                for (task in changed.tasks) {
                    val expected = task.copy(tagIds = task.tagIds.map(ids).sortedWith(TaskLibraryCodec.ID_ORDER), previousStatusTagId = task.previousStatusTagId?.let(ids))
                    assertEquals(expected, merged.task(task.id))
                }
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
    }

    @Test
    fun completingATaskAgainIsAChange() {
        val before = base.editTask("t2") { it.copy(completionHistory = true, previousStatusTagId = "ready") }.let(TaskLibraryCodec::normalized)
        val other = before.editTask("t2") { it.copy(tagIds = listOf("ideas"), updatedAt = 50) }
        assertTrue(merge(before, before.complete("t2", 100), other).library.isCompleted("t2"))
        assertEquals(null, merge(before, before.complete("t2", 100), before.trash("t2", 60)).library.task("t2").deletedAt)
    }

    @Test
    fun aTaskStaysInTheTrashWhenBothSidesTookTheIdsOfAThirdDevice() {
        fun taken(library: TaskLibraryObject): TaskLibraryObject {
            fun id(value: String) = if (value in setOf("status", "done", "global", "ideas", "ready")) "0-$value" else value
            return TaskLibraryCodec.normalized(TaskLibraryObject(
                roles = SyncRoles("0-status", "0-done", "0-ideas", "0-global"),
                groups = library.groups.map { g -> g.copy(id = id(g.id), tags = g.tags.map { it.copy(id = id(it.id)) }) },
                tasks = library.tasks.map { it.copy(tagIds = it.tagIds.map(::id)) },
                boards = listOf(SyncBoard("0-global", "All tasks", "tags:0-status", layouts = listOf(
                    SyncBoardLayout("tags:0-status", columns = listOf("0-ideas", "0-ready", "0-done").map { SyncColumn(it) }),
                ))),
            ))
        }
        val now = taken(base)
        assertEquals(60L, merge(base, now.trash("t2", 60), now.editTask("t1") { it.copy(title = "x", updatedAt = 70) }).library.task("t2").deletedAt)
        assertTrue(merge(base, now.deleteTask("t2"), now.editTask("t1") { it.copy(title = "x", updatedAt = 70) }).library.tasks.none { it.id == "t2" })
        // Only the title is a change of the other side.
        assertTrue(merge(base, now.complete("t2", 50), now.editTask("t2") { it.copy(title = "x", updatedAt = 90) }).library.isCompleted("t2"))
    }

    @Test
    fun twoTagsOfTheAncestorDoNotBecomeOne() {
        val before = base.copy(groups = base.groups + SyncTagGroup("g", "G", true, listOf(SyncTag("x1", "math"), SyncTag("x2", "algebra"))) +
            SyncTagGroup("h", "H", true, listOf(SyncTag("h2", "algebra")))).let(TaskLibraryCodec::normalized)
        val joined = before.copy(groups = before.groups.filter { it.id != "g" && it.id != "h" } +
            SyncTagGroup("h", "G", true, listOf(SyncTag("x1", "math"), SyncTag("h2", "algebra"))))
        val renamed = before.deleteTag("x2").editTag("x1") { it.copy(name = "algebra") }
        merge(before, joined, renamed)
        // A new tag that has the name of one tag here and of another there.
        fun added(gone: String, name: String) = before.deleteTag(gone).editGroup("g") { it.copy(tags = it.tags + SyncTag("n", name)) }
        merge(before, added("x1", "math"), added("x2", "algebra"))
    }

    @Test
    fun withoutAnAncestorATrashedTaskStaysInTheTrashUnlessTheOtherSideIsNewer() {
        val here = base.with(SyncTask("n", "n", 5, 5, tagIds = listOf("ideas"))).let(TaskLibraryCodec::normalized)
        val trashed = here.trash("n", 60)
        assertEquals(60L, merge(STARTER, trashed, here).library.task("n").deletedAt)
        assertEquals(60L, merge(STARTER, trashed, here.editTask("n") { it.copy(title = "x", updatedAt = 50) }).library.task("n").deletedAt)
        assertEquals(null, merge(STARTER, trashed, here.editTask("n") { it.copy(title = "x", updatedAt = 70) }).library.task("n").deletedAt)
    }

    @Test
    fun aBoardGroupedForTheFirstTimeDoesNotBringBackADeletedTag() {
        val layout = SyncBoardLayout("tags:category", columns = listOf(SyncColumn("math"), SyncColumn("music")))
        fun grouped(layout: SyncBoardLayout) = base.editBoard("global") { it.copy(activeScope = "tags:category", layouts = it.layouts + layout) }
        val merged = merge(base, base.deleteTag("music"), grouped(layout)).library
        assertEquals(listOf("math"), merged.groups.single { it.id == "category" }.tags.map { it.id })
        assertEquals(listOf("math"), merged.layout("global", "tags:category").columns.map { it.tagId })
        val named = grouped(layout.copy(columns = listOf(SyncColumn("math"), SyncColumn("music", "Songs"))))
        assertEquals(2, merge(base, base.deleteTag("music"), named).library.groups.single { it.id == "category" }.tags.size)
    }

    @Test
    fun joiningTwoTagsOfTheAncestorDoesNotMakeTheirTasksChanged() {
        val joined = base.editTask("t1") { it.copy(tagIds = listOf("ideas", "music")) }
            .editGroup("category") { it.copy(tags = listOf(SyncTag("music", "algebra"))) }
        assertEquals(60L, merge(base, base.trash("t1", 60), joined).library.task("t1").deletedAt)
        assertTrue(merge(base, base.deleteTask("t1"), joined).library.tasks.none { it.id == "t1" })
    }

    @Test
    fun restoringATaskCountsWithoutAnAncestor() {
        val trashed = base.with(SyncTask("n", "n", 5, 60, tagIds = listOf("ideas"), deletedAt = 60)).let(TaskLibraryCodec::normalized)
        val restored = trashed.editTask("n") { it.copy(deletedAt = null, updatedAt = 70) }
        assertEquals(null, merge(STARTER, trashed, restored).library.task("n").deletedAt)
    }

    @Test
    fun aGroupDeletedAndMadeAgainIsAnotherOne() {
        fun again(multiple: Boolean) = base.deleteGroup("category").let {
            it.copy(groups = it.groups + SyncTagGroup("new", "category", multiple, listOf(SyncTag("n1", "art"))))
        }
        val tagged = base.with(SyncTask("n", "n", 5, 5, tagIds = listOf("ideas", "math", "music")))
        assertEquals(listOf("ideas", "math", "music"), merge(base, again(false), tagged).library.task("n").tagIds)
        val layout = SyncBoardLayout("tags:category", "tag:music", listOf(SyncColumn("music", "Songs"), SyncColumn("math")))
        val arranged = base.editBoard("global") { it.copy(activeScope = "tags:category", layouts = it.layouts + layout) }
        val merged = merge(base, again(true), arranged).library
        val kept = merged.layout("global", merged.board("global").activeScope)
        assertEquals("tag:music" to layout.columns, kept.defaultColumnKey to kept.columns)
    }

    @Test
    fun aChangeOfAThirdDeviceKeepsATaskOutOfTheTrash() {
        val titled = base.editTask("t2") { it.copy(title = "x", updatedAt = 50) }
        // The first two have synced; then one of them takes the older change of a third.
        val combined = merge(base, titled, base.complete("t2", 40)).library
        assertTrue(combined.isCompleted("t2"))
        assertEquals(null, merge(titled, combined, titled.trash("t2", 60)).library.task("t2").deletedAt)
        assertTrue(merge(titled, combined, titled.deleteTask("t2")).library.tasks.any { it.id == "t2" })
    }

    @Test
    fun columnsPickedForANewBoardKeepTheirTags() {
        val board = SyncBoard("bb", "Songs", "tags:category", layouts = listOf(SyncBoardLayout("tags:category", columns = listOf(SyncColumn("music")))))
        val merged = merge(base, base.deleteTag("music"), base.copy(boards = base.boards + board)).library
        assertEquals(listOf("music"), merged.layout("bb", "tags:category").columns.map { it.tagId })
    }

    @Test
    fun aTagAddedByADeviceWithoutAnAncestorKeepsATaskOutOfTheTrash() {
        val task = base.with(SyncTask("n", "n", 5, 5, tagIds = listOf("ideas"))).let(TaskLibraryCodec::normalized)
        val renamed = task.editTask("n") { it.copy(title = "x", updatedAt = 60) }
        val combined = merge(STARTER, task.editTask("n") { it.copy(tagIds = it.tagIds + "music", updatedAt = 50) }, renamed).library
        assertEquals("x" to listOf("ideas", "music"), combined.task("n").let { it.title to it.tagIds })
        assertEquals(null, merge(renamed, combined, renamed.trash("n", 70)).library.task("n").deletedAt)
    }

    private fun TaskLibraryObject.orderTags(group: String, vararg ids: String) =
        editGroup(group) { g -> g.copy(tags = ids.map { id -> g.tags.single { it.id == id } }) }
    private fun TaskLibraryObject.addTags(group: String, vararg ids: String) = editGroup(group) { it.copy(tags = it.tags + ids.map { id -> SyncTag(id, id) }) }
    private fun TaskLibraryObject.tagsOf(group: String) = groups.single { it.id == group }.tags.map { it.id }

    private val priorities = base.copy(groups = base.groups + SyncTagGroup("p", "priority", tags = listOf("low", "middle", "high").map { SyncTag(it, it) }))

    @Test
    fun anOrderOneSideChangedStaysWhicheverIsNewer() {
        val reordered = priorities.orderTags("p", "high", "low", "middle").let { it.copy(groups = it.groups.reversed()) }
        val used = priorities.addTags("p", "urgent").editTask("t1") { it.copy(title = "x", updatedAt = 50) }
        for (prefer in listOf(true, false)) {
            val result = merge(priorities, reordered, used, prefer)
            assertEquals(listOf("p", "category", "status"), result.library.groups.map { it.id })
            assertEquals(listOf("high", "urgent", "low", "middle"), result.library.tagsOf("p"))
            assertTrue(result.conflicts.isEmpty())
        }
    }

    @Test
    fun theNewerOrderCountsIfBothSidesChangedIt() {
        val local = priorities.orderTags("p", "high", "middle", "low")
        val remote = priorities.orderTags("p", "middle", "low", "high")
        assertEquals(local, merge(priorities, local, remote, preferLocal = true).library)
        assertEquals(remote, merge(priorities, local, remote, preferLocal = false).library)
        assertTrue(merge(priorities, local, remote).conflicts.isEmpty())
    }

    @Test
    fun tagsAddedOnBothSidesFollowThoseTheyWereAddedAfter() {
        val local = priorities.addTags("p", "z1", "a1")
        val remote = priorities.addTags("p", "z2", "a2")
        assertEquals(listOf("low", "middle", "high", "z2", "a2", "z1", "a1"), merge(priorities, local, remote, preferLocal = true).library.tagsOf("p"))
        assertEquals(listOf("low", "middle", "high", "z1", "a1", "z2", "a2"), merge(priorities, local, remote, preferLocal = false).library.tagsOf("p"))
    }

    @Test
    fun aJoinedGroupIsInThePlaceOfTheFirstWithItsOwnTagsFirst() {
        fun course(id: String) = SyncTagGroup(id, "Course", true, listOf(SyncTag("$id-z", "z $id"), SyncTag("$id-same", "Same"), SyncTag("$id-a", "a $id")))
        val local = base.copy(groups = base.groups + course("g1"))
        val remote = base.copy(groups = listOf(course("g2")) + base.groups)
        for (prefer in listOf(true, false)) {
            val merged = merge(base, local, remote, prefer).library
            assertEquals(listOf("g1", "status", "category"), merged.groups.map { it.id })
            assertEquals(listOf("g1-z", "g1-same", "g1-a", "g2-z", "g2-a"), merged.tagsOf("g1"))
        }
    }

    @Test
    fun aTagOrGroupThatComesBackIsInItsOldPlace() {
        for (prefer in listOf(true, false)) {
            val tag = merge(priorities, priorities.deleteTag("middle"), priorities.editTask("t1") { it.copy(tagIds = it.tagIds + "middle", updatedAt = 50) }, prefer)
            assertEquals(listOf("low", "middle", "high"), tag.library.tagsOf("p"))
            val group = merge(priorities, priorities.deleteGroup("category"), priorities.editGroup("category") { it.copy(name = "subject") }, prefer)
            assertEquals(listOf("status", "category", "p"), group.library.groups.map { it.id })
            assertEquals(listOf("math", "music"), group.library.tagsOf("category"))
        }
    }

    @Test
    fun anotherOrderOfItsTagsDoesNotBringBackADeletedGroup() {
        val reordered = priorities.orderTags("p", "high", "middle", "low")
        assertEquals(listOf("status", "category"), merge(priorities, priorities.deleteGroup("p"), reordered).library.groups.map { it.id })
    }
}
