// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.task

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** What a new installation starts with, reduced: the same IDs on every device. */
internal val STARTER = TaskLibraryObject(
    roles = SyncRoles("status", "done", "ideas", "global"),
    groups = listOf(
        SyncTagGroup("status", "status", tags = listOf(SyncTag("ideas", "ideas"), SyncTag("ready", "ready"), SyncTag("done", "done"))),
        SyncTagGroup("category", "category", multiple = true, tags = listOf(SyncTag("math", "math"), SyncTag("music", "music"))),
    ),
    boards = listOf(
        SyncBoard("global", "All tasks", "tags:status", layouts = listOf(
            SyncBoardLayout("tags:status", columns = listOf("ideas", "ready", "done").map { SyncColumn(it) }),
        )),
    ),
).let(TaskLibraryCodec::normalized)

internal fun TaskLibraryObject.task(id: String) = tasks.single { it.id == id }
internal fun TaskLibraryObject.board(id: String) = boards.single { it.id == id }
internal fun TaskLibraryObject.layout(board: String, scope: String) = board(board).layouts.single { it.scope == scope }

internal fun TaskLibraryObject.with(vararg added: SyncTask) = copy(tasks = tasks.filter { t -> added.none { it.id == t.id } } + added)
internal fun TaskLibraryObject.editTask(id: String, change: (SyncTask) -> SyncTask) = copy(tasks = tasks.map { if (it.id == id) change(it) else it })
internal fun TaskLibraryObject.editGroup(id: String, change: (SyncTagGroup) -> SyncTagGroup) = copy(groups = groups.map { if (it.id == id) change(it) else it })
internal fun TaskLibraryObject.editTag(id: String, change: (SyncTag) -> SyncTag) =
    copy(groups = groups.map { group -> group.copy(tags = group.tags.map { if (it.id == id) change(it) else it }) })
internal fun TaskLibraryObject.editBoard(id: String, change: (SyncBoard) -> SyncBoard) = copy(boards = boards.map { if (it.id == id) change(it) else it })

/** As the app does it: the uses go with the record. */
internal fun TaskLibraryObject.deleteTag(id: String) = copy(
    groups = groups.map { group -> group.copy(tags = group.tags.filter { it.id != id }) },
    tasks = tasks.map { it.copy(tagIds = it.tagIds - id) },
    boards = boards.map { board ->
        board.copy(layouts = board.layouts.map { layout ->
            layout.copy(
                defaultColumnKey = layout.defaultColumnKey?.takeIf { it != "tag:$id" },
                columns = layout.columns.filter { it.tagId != id }, orders = layout.orders.filter { it.columnKey != "tag:$id" },
            )
        })
    },
)

internal fun TaskLibraryObject.deleteGroup(id: String): TaskLibraryObject =
    groups.single { it.id == id }.tags.fold(this) { library, tag -> library.deleteTag(tag.id) }.let { library ->
        library.copy(
            groups = library.groups.filter { it.id != id },
            boards = library.boards.map { board -> board.copy(layouts = board.layouts.filter { it.scope != "tags:$id" }) },
        )
    }

/** As the app does it: completed tasks get the new tag. */
internal fun TaskLibraryObject.replaceCompleted(id: String) = copy(
    roles = roles.copy(completedTagId = id),
    tasks = tasks.map { if (roles.completedTagId in it.tagIds) it.copy(tagIds = (it.tagIds - roles.completedTagId + id).distinct()) else it },
)

internal fun TaskLibraryObject.deleteTask(id: String) = copy(
    tasks = tasks.filter { it.id != id },
    boards = boards.map { board ->
        board.copy(layouts = board.layouts.map { layout -> layout.copy(orders = layout.orders.map { it.copy(taskIds = it.taskIds - id) }) })
    },
)

internal fun TaskLibraryObject.deleteBoard(id: String) =
    copy(boards = boards.filter { it.id != id }, tasks = tasks.map { it.copy(boardIds = it.boardIds - id) })

/** The app's own rules (`TaskRepository.validate`), and no reference to anything missing. */
internal fun assertValid(library: TaskLibraryObject) {
    fun unique(what: String, names: List<String>) = assertEquals(what, names.size, names.map { it.trim().lowercase() }.toSet().size)
    val groupOfTag = library.groups.flatMap { group -> group.tags.map { it.id to group } }.toMap()
    val groups = library.groups.map { it.id }.toSet()
    val boards = library.boards.map { it.id }.toSet()
    val tasks = library.tasks.map { it.id }.toSet()
    unique("group names", library.groups.map { it.name })
    library.groups.forEach { group -> unique("tag names in ${group.id}", group.tags.map { it.name }) }
    assertEquals("tag IDs", library.groups.sumOf { it.tags.size }, groupOfTag.size)
    assertEquals(false, library.groups.single { it.id == library.roles.statusGroupId }.multiple)
    for (role in listOf(library.roles.completedTagId, library.roles.defaultTagId)) {
        assertEquals("group of $role", library.roles.statusGroupId, groupOfTag[role]?.id)
        assertEquals(false, groupOfTag.getValue(role).tags.single { it.id == role }.disabled)
    }
    assertTrue(library.roles.globalBoardId in boards)
    for (task in library.tasks) {
        assertTrue("title of ${task.id}", task.title.isNotBlank())
        assertTrue(!task.dueDateOnly || task.dueAt != null)
        assertTrue("tags of $task", task.tagIds.all { it in groupOfTag })
        task.tagIds.groupBy { groupOfTag.getValue(it) }.forEach { (group, tags) -> assertTrue("$tags of ${task.id}", group.multiple || tags.size == 1) }
        assertTrue("boards of $task", task.boardIds.all { it in boards && it != library.roles.globalBoardId })
        assertTrue(task.links.count { it.role == "description" } <= 1)
        assertEquals(task.links.size, task.links.map { it.copy(id = "") }.toSet().size)
    }
    for (board in library.boards) {
        assertTrue("active layout of $board", board.layouts.any { it.scope == board.activeScope })
        for (layout in board.layouts) {
            val group = BoardKeys.groupOf(layout.scope)
            assertTrue("scope ${layout.scope}", layout.scope == "dates" || group in groups)
            assertTrue(layout.columns.all { groupOfTag[it.tagId]?.id == group })
            val default = layout.defaultColumnKey?.let(BoardKeys::tagOf)
            assertTrue("default column of $layout", default == null || layout.columns.any { it.tagId == default })
            assertTrue(layout.orders.all { order -> order.taskIds.all { it in tasks } })
        }
    }
}

/** Random changes a user could make, keeping the library valid. [prefix] makes new IDs differ between devices. */
internal class TaskLibraryEditor(
    private val random: Random,
    private val prefix: String,
    private val removals: Boolean = true,
    /** The kinds of change it makes; null for all. */
    private val only: List<Int>? = null,
) {
    private var next = 0
    private fun id() = "$prefix${next++}"

    fun edit(library: TaskLibraryObject, now: Long): TaskLibraryObject = TaskLibraryCodec.normalized(change(library, now))

    private fun change(library: TaskLibraryObject, now: Long): TaskLibraryObject {
        val roles = library.roles
        val group = library.groups.random(random)
        val board = library.boards.random(random)
        val names = listOf("math", "Art", "art ", "status", "done", "sport", "home", "work")
        val task = library.tasks.randomOrNull(random) ?: return create(library, now)
        fun edited(change: (SyncTask) -> SyncTask) = library.editTask(task.id) { change(it).copy(updatedAt = now) }
        return when (only?.random(random) ?: random.nextInt(if (removals) 28 else 19)) {
            0, 1, 2 -> create(library, now)
            3 -> edited { it.copy(title = "title $now") }
            4 -> edited { it.copy(description = "text $now") }
            5 -> edited { it.copy(dueAt = now, dueDateOnly = random.nextBoolean()) }
            6, 7 -> group.tags.randomOrNull(random)?.takeIf { it.id != roles.completedTagId }?.let { tag -> assign(library, task, group, tag.id, now) } ?: library
            8, 9 -> if (roles.completedTagId in task.tagIds) library else {
                val previous = task.tagIds.firstOrNull { id -> library.groups.single { it.id == roles.statusGroupId }.tags.any { it.id == id } }
                assign(library, task, library.groups.single { it.id == roles.statusGroupId }, roles.completedTagId, now)
                    .editTask(task.id) { it.copy(completionHistory = true, previousStatusTagId = previous) }
            }
            10 -> edited { it.copy(reminders = it.reminders + SyncReminder(id(), now, "remind")) }
            11 -> {
                val link = SyncLink(id(), if (random.nextBoolean()) "description" else "material", "note.v2", "note${random.nextInt(3)}")
                edited { t -> t.copy(links = t.links.filter { it.role != "description" || link.role != "description" }.filter { it.copy(id = link.id) != link } + link) }
            }
            12 -> newName(names, library.groups.map { it.name })?.let { name ->
                library.copy(groups = library.groups + SyncTagGroup(id(), name, random.nextBoolean(), listOf(SyncTag(id(), "one"), SyncTag(id(), "two"))))
            } ?: library
            13 -> newName(names, group.tags.map { it.name })?.let { name -> library.editGroup(group.id) { it.copy(tags = it.tags + SyncTag(id(), name)) } } ?: library
            14 -> newName(names, group.tags.map { it.name })?.let { name -> library.editTag(group.tags.randomOrNull(random)?.id ?: "") { it.copy(name = name) } } ?: library
            15 -> newName(names, library.groups.map { it.name })?.let { name -> library.editGroup(group.id) { it.copy(name = name) } } ?: library
            16 -> library.copy(boards = library.boards + SyncBoard(id(), "board $now", "dates", layouts = listOf(SyncBoardLayout("dates"))))
            17 -> if (board.id == roles.globalBoardId) library else library.editTask(task.id) { it.copy(boardIds = (it.boardIds + board.id).distinct()) }
            18 -> when (random.nextInt(3)) {
                0 -> reorder(library, board)
                1 -> library.copy(groups = library.groups.shuffled(random))
                else -> library.editGroup(group.id) { it.copy(tags = it.tags.shuffled(random)) }
            }
            19 -> edited { it.copy(deletedAt = if (it.deletedAt == null) now else null) }
            20 -> library.tasks.firstOrNull { it.deletedAt != null }?.let { library.deleteTask(it.id) } ?: library
            21 -> group.tags.filter { it.id != roles.completedTagId && it.id != roles.defaultTagId }.randomOrNull(random)?.let { library.deleteTag(it.id) } ?: library
            22 -> if (group.id == roles.statusGroupId || library.boards.any { it.activeScope == "tags:${group.id}" }) library else library.deleteGroup(group.id)
            23 -> if (board.id == roles.globalBoardId) library else library.deleteBoard(board.id)
            24 -> library.editBoard(board.id) { b ->
                val scope = "tags:${group.id}"
                b.copy(activeScope = scope, layouts = if (b.layouts.any { it.scope == scope }) b.layouts else b.layouts + SyncBoardLayout(scope, columns = group.tags.map { SyncColumn(it.id) }))
            }
            25 -> replaceCompleted(library)
            // Another default column, or one column less.
            26 -> library.editBoard(board.id) { b ->
                b.copy(layouts = b.layouts.map { it.copy(defaultColumnKey = it.columns.randomOrNull(random)?.let { column -> "tag:${column.tagId}" }) })
            }
            else -> library.editBoard(board.id) { b ->
                b.copy(layouts = b.layouts.map { layout ->
                    val hidden = layout.columns.randomOrNull(random)?.tagId
                    layout.copy(
                        columns = layout.columns.filter { it.tagId != hidden },
                        defaultColumnKey = layout.defaultColumnKey?.takeIf { it != "tag:$hidden" },
                    )
                })
            }
        }
    }

    companion object {
        /** Changes of tasks alone. */
        val TASKS = listOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 19)
        /** Changes of tags, groups, boards and roles, which may take something from tasks. */
        val STRUCTURE = listOf(12, 13, 14, 15, 16, 18, 21, 21, 22, 23, 24, 25, 25, 26, 27)
    }

    private fun newName(names: List<String>, used: List<String>) =
        names.random(random).takeIf { name -> used.none { it.trim().equals(name.trim(), ignoreCase = true) } }

    private fun create(library: TaskLibraryObject, now: Long): TaskLibraryObject {
        val task = SyncTask(id(), "task $now", createdAt = now, updatedAt = now, tagIds = listOf(library.roles.defaultTagId))
        return library.with(task).editBoard(library.roles.globalBoardId) { board ->
            board.copy(layouts = board.layouts.map { layout -> order(layout, "other") { it + task.id } })
        }
    }

    private fun assign(library: TaskLibraryObject, task: SyncTask, group: SyncTagGroup, tag: String, now: Long): TaskLibraryObject {
        val others = if (group.multiple) emptySet() else group.tags.map { it.id }.toSet()
        return library.editTask(task.id) { it.copy(tagIds = (it.tagIds - others + tag).distinct(), updatedAt = now) }
    }

    private fun reorder(library: TaskLibraryObject, board: SyncBoard) = library.editBoard(board.id) { b ->
        b.copy(layouts = b.layouts.map { layout ->
            order(layout.copy(columns = layout.columns.shuffled(random)), "other") { library.tasks.map(SyncTask::id).shuffled(random) }
        })
    }

    private fun order(layout: SyncBoardLayout, key: String, change: (List<String>) -> List<String>): SyncBoardLayout {
        val old = layout.orders.firstOrNull { it.columnKey == key }?.taskIds.orEmpty()
        return layout.copy(orders = layout.orders.filter { it.columnKey != key } + SyncColumnOrder(key, change(old).distinct()))
    }

    private fun replaceCompleted(library: TaskLibraryObject): TaskLibraryObject {
        val status = library.groups.single { it.id == library.roles.statusGroupId }
        val tag = status.tags.filter { !it.disabled && it.id != library.roles.completedTagId && it.id != library.roles.defaultTagId }
            .randomOrNull(random) ?: return library
        return library.replaceCompleted(tag.id)
    }
}
