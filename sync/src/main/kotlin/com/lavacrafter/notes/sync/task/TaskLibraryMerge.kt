// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.task

import com.lavacrafter.notes.sync.merge.Conflict
import com.lavacrafter.notes.sync.merge.RecordMerge
import com.lavacrafter.notes.sync.merge.mergeMap
import com.lavacrafter.notes.sync.merge.mergeOrderedList
import com.lavacrafter.notes.sync.merge.mergeSet
import com.lavacrafter.notes.sync.merge.mergeValue
import com.lavacrafter.notes.sync.merge.mergeValueWithoutBase

/** A text both sides changed: [kept] is in the merged library, [lost] is not. */
data class TaskLibraryConflict(val record: Record, val id: String, val field: String, val kept: String, val lost: String) {
    enum class Record { TASK, REMINDER, GROUP, TAG, BOARD }
}

data class TaskLibraryMergeResult(val library: TaskLibraryObject, val conflicts: List<TaskLibraryConflict>)

/** Scope and column names as the app stores them in boards. */
internal object BoardKeys {
    const val DATES = "dates"
    private const val TAGS = "tags:"
    private const val TAG = "tag:"
    fun tags(groupId: String) = TAGS + groupId
    fun tag(tagId: String) = TAG + tagId
    fun groupOf(scope: String): String? = scope.takeIf { it.startsWith(TAGS) }?.removePrefix(TAGS)
    fun tagOf(columnKey: String): String? = columnKey.takeIf { it.startsWith(TAG) }?.removePrefix(TAG)
}

/**
 * Merges two versions of the task library that both come from [base]; the rules are in docs/sync-tasks.md.
 * Without a common ancestor pass the library a new installation starts with. All three must be valid
 * libraries, and so is the result. Nothing depends on which side is called local except through
 * [preferLocal], so swapping the sides and negating it gives the same library.
 */
fun mergeTaskLibraries(
    base: TaskLibraryObject,
    local: TaskLibraryObject,
    remote: TaskLibraryObject,
    preferLocal: Boolean,
): TaskLibraryMergeResult {
    val b = TaskLibraryCodec.normalized(base)
    val l = TaskLibraryCodec.normalized(local)
    val r = TaskLibraryCodec.normalized(remote)
    if (l == r || r == b) return TaskLibraryMergeResult(l, emptyList())
    if (l == b) return TaskLibraryMergeResult(r, emptyList())
    val sides = unifyRoles(Sides(b, l, r))
    val merge = LibraryMerge(Sides(withoutRevived(sides), sides.local, sides.remote), preferLocal)
    val merged = repaired(merge.merge(), sides.base)
    return TaskLibraryMergeResult(
        TaskLibraryCodec.normalized(merged),
        merge.conflicts.sortedWith(compareBy({ it.record }, { it.id }, { it.field })),
    )
}

private class Sides(val base: TaskLibraryObject, val local: TaskLibraryObject, val remote: TaskLibraryObject) {
    fun map(change: (TaskLibraryObject) -> TaskLibraryObject) = Sides(change(base), change(local), change(remote))
    val all get() = listOf(base, local, remote)
}

private fun TaskLibraryObject.tagIds(): Set<String> = groups.flatMapTo(HashSet()) { group -> group.tags.map(SyncTag::id) }
private fun TaskLibraryObject.groupIds(): Set<String> = groups.mapTo(HashSet(), SyncTagGroup::id)
private fun TaskLibraryObject.taskIds(): Set<String> = tasks.mapTo(HashSet(), SyncTask::id)
private fun TaskLibraryObject.boardIds(): Set<String> = boards.mapTo(HashSet(), SyncBoard::id)

/** Replaces IDs wherever they are used. */
private fun TaskLibraryObject.withIds(
    group: (String) -> String = { it },
    tag: (String) -> String = { it },
    board: (String) -> String = { it },
): TaskLibraryObject {
    fun scope(value: String) = BoardKeys.groupOf(value)?.let { BoardKeys.tags(group(it)) } ?: value
    fun column(value: String) = BoardKeys.tagOf(value)?.let { BoardKeys.tag(tag(it)) } ?: value
    return copy(
        roles = SyncRoles(group(roles.statusGroupId), tag(roles.completedTagId), tag(roles.defaultTagId), board(roles.globalBoardId)),
        groups = groups.map { g -> g.copy(id = group(g.id), tags = g.tags.map { it.copy(id = tag(it.id)) }) },
        tasks = tasks.map { task ->
            task.copy(
                tagIds = task.tagIds.map(tag).distinct(),
                previousStatusTagId = task.previousStatusTagId?.let(tag),
                boardIds = task.boardIds.map(board).distinct(),
            )
        },
        boards = boards.map { b ->
            b.copy(
                id = board(b.id),
                activeScope = scope(b.activeScope),
                layouts = b.layouts.map { layout ->
                    layout.copy(
                        scope = scope(layout.scope),
                        defaultColumnKey = layout.defaultColumnKey?.let(::column),
                        columns = layout.columns.map { it.copy(tagId = tag(it.tagId)) },
                        orders = layout.orders.map { it.copy(columnKey = column(it.columnKey)) },
                    )
                },
            )
        },
    )
}

/**
 * A library restored from a backup has its own IDs for the status group, the completed tag and the board
 * of all tasks. There is only one of each, so where the sides know nothing of each other's, they are the same.
 */
private fun unifyRoles(sides: Sides): Sides {
    fun rename(id: (SyncRoles) -> String, existing: (TaskLibraryObject) -> Set<String>): (String) -> String {
        val first = id(sides.local.roles)
        val second = id(sides.remote.roles)
        if (first == second || sides.all.any { first in existing(it) && second in existing(it) }) return { it }
        val kept = minOf(first, second, TaskLibraryCodec.ID_ORDER)
        return { if (it == first || it == second) kept else it }
    }
    val group = rename(SyncRoles::statusGroupId) { it.groupIds() }
    val tag = rename(SyncRoles::completedTagId) { it.tagIds() }
    val board = rename(SyncRoles::globalBoardId) { it.boardIds() }
    return sides.map { it.withIds(group, tag, board) }
}

/**
 * The common ancestor without the records that one side deleted and the other changed or started to use,
 * and without the uses of them. For the merge they are then new on the side that still has them, so they stay
 * with all their uses there.
 */
private fun withoutRevived(sides: Sides): TaskLibraryObject {
    var base = sides.base
    fun eachSide(find: (side: TaskLibraryObject, other: TaskLibraryObject) -> Set<String>): Set<String> =
        find(sides.local, sides.remote) + find(sides.remote, sides.local)

    val tasks = eachSide { side, other ->
        val before = base.tasks.associateBy(SyncTask::id)
        val gone = before.keys - other.taskIds()
        val tags = side.tagIds()
        side.tasks.filter { it.id in gone && edited(before.getValue(it.id), it, tags) }.mapTo(HashSet(), SyncTask::id)
    }
    base = base.copy(
        tasks = base.tasks.filter { it.id !in tasks },
        boards = base.boards.mapLayouts { layout ->
            layout.copy(orders = layout.orders.map { order -> order.copy(taskIds = order.taskIds.filter { it !in tasks }) })
        },
    )

    val boards = eachSide { side, other ->
        val before = base.boards.associateBy(SyncBoard::id)
        val gone = before.keys - other.boardIds()
        val used = newUses(base, side) { it.boardIds }
        side.boards.filter { it.id in gone && (it.id in used || alive(before.getValue(it.id), side) != alive(it, side)) }
            .mapTo(HashSet(), SyncBoard::id)
    }
    base = base.copy(
        tasks = base.tasks.map { task -> task.copy(boardIds = task.boardIds.filter { it !in boards }) },
        boards = base.boards.filter { it.id !in boards },
    )

    val tags = HashSet<String>()
    val groups = HashSet<String>()
    for ((side, other) in listOf(sides.local to sides.remote, sides.remote to sides.local)) {
        val before = base.groups.associateBy(SyncTagGroup::id)
        val tagsBefore = base.groups.flatMap(SyncTagGroup::tags).associateBy(SyncTag::id)
        val goneTags = tagsBefore.keys - other.tagIds()
        val goneGroups = before.keys - other.groupIds()
        val usedTags = newUses(base, side) { it.tagIds }.toMutableSet()
        // A completed task has whichever tag means that after the merge.
        usedTags -= side.roles.completedTagId
        if (side.roles.completedTagId != base.roles.completedTagId) usedTags += side.roles.completedTagId
        if (side.roles.defaultTagId != base.roles.defaultTagId) usedTags += side.roles.defaultTagId
        val usedGroups = HashSet<String>()
        val layoutsBefore = base.boards.associate { board -> board.id to board.layouts.associateBy(SyncBoardLayout::scope) }
        val boardsBefore = base.boards.associateBy(SyncBoard::id)
        for (board in side.boards) {
            if (board.activeScope != boardsBefore[board.id]?.activeScope) BoardKeys.groupOf(board.activeScope)?.let { usedGroups += it }
            for (layout in board.layouts) {
                val old = layoutsBefore[board.id]?.get(layout.scope)
                if (old == null) BoardKeys.groupOf(layout.scope)?.let { usedGroups += it }
                usedTags += layout.columns.map(SyncColumn::tagId) - old?.columns.orEmpty().map(SyncColumn::tagId).toSet()
                if (layout.defaultColumnKey != old?.defaultColumnKey) layout.defaultColumnKey?.let(BoardKeys::tagOf)?.let { usedTags += it }
            }
        }
        for (group in side.groups) {
            val old = before[group.id] ?: continue
            val revived = group.tags.filter { it.id in goneTags && (it.id in usedTags || it != tagsBefore[it.id]) }
            val alive = group.tags.mapTo(HashSet(), SyncTag::id)
            if (group.id !in goneGroups) {
                tags += revived.map(SyncTag::id)
            } else if (revived.isNotEmpty() || group.id in usedGroups || group != old.copy(tags = old.tags.filter { it.id in alive })) {
                groups += group.id
                tags += alive + old.tags.map(SyncTag::id)
            }
        }
    }
    return base.copy(
        groups = base.groups.filter { it.id !in groups }.map { group -> group.copy(tags = group.tags.filter { it.id !in tags }) },
        tasks = base.tasks.map { task -> task.copy(tagIds = task.tagIds.filter { it !in tags }) },
        boards = base.boards.map { board -> board.copy(layouts = board.layouts.filter { BoardKeys.groupOf(it.scope) !in groups }) }
            .mapLayouts { layout -> layout.copy(columns = layout.columns.filter { it.tagId !in tags }) },
    )
}

private fun List<SyncBoard>.mapLayouts(change: (SyncBoardLayout) -> SyncBoardLayout): List<SyncBoard> =
    map { board -> board.copy(layouts = board.layouts.map(change)) }

/** What the tasks of [side] use that the same tasks in [base] did not. */
private fun newUses(base: TaskLibraryObject, side: TaskLibraryObject, uses: (SyncTask) -> List<String>): Set<String> {
    val before = base.tasks.associateBy(SyncTask::id)
    return side.tasks.flatMapTo(HashSet()) { task -> uses(task) - before[task.id]?.let(uses).orEmpty().toSet() }
}

/** Whether the user changed the task, apart from trashing it. Losing a tag because the tag was deleted is no change. */
private fun edited(before: SyncTask, after: SyncTask, tagsAfter: Set<String>): Boolean {
    fun content(task: SyncTask) = task.copy(updatedAt = 0, deletedAt = null, tagIds = task.tagIds.filter { it in tagsAfter })
    return content(before) != content(after) || (before.deletedAt != null && after.deletedAt == null)
}

/** The board without tasks, tags and groups that [library] does not have. */
private fun alive(board: SyncBoard, library: TaskLibraryObject): SyncBoard {
    val tasks = library.taskIds()
    val tagGroups = library.groups.associate { group -> group.id to group.tags.mapTo(HashSet(), SyncTag::id) }
    return board.copy(
        layouts = board.layouts.filter { layout -> BoardKeys.groupOf(layout.scope).let { it == null || it in tagGroups } }.map { layout ->
            val tags = BoardKeys.groupOf(layout.scope)?.let(tagGroups::getValue).orEmpty()
            fun columnExists(key: String) = BoardKeys.tagOf(key).let { it == null || it in tags }
            layout.copy(
                defaultColumnKey = layout.defaultColumnKey?.takeIf(::columnExists),
                columns = layout.columns.filter { it.tagId in tags },
                orders = layout.orders.filter { columnExists(it.columnKey) }
                    .map { order -> order.copy(taskIds = order.taskIds.filter { it in tasks }) }.filter { it.taskIds.isNotEmpty() },
            )
        },
    )
}

/** The state of a task in the status group. Being completed is a state of its own, whichever tag stands for it. */
private data class Status(val completed: Boolean, val tagIds: Set<String>, val history: Boolean, val previousTagId: String?)

private class LibraryMerge(private val sides: Sides, private val preferLocal: Boolean) {
    val conflicts = ArrayList<TaskLibraryConflict>()

    /** The group of every tag there is or was; a tag never changes its group. */
    private val groupOfTag = HashMap<String, String>().apply {
        for (library in sides.all) for (group in library.groups) for (tag in group.tags) put(tag.id, group.id)
    }
    private val multipleGroups = sides.all.flatMap(TaskLibraryObject::groups).filter(SyncTagGroup::multiple).mapTo(HashSet(), SyncTagGroup::id)

    private fun report(record: TaskLibraryConflict.Record, id: String, found: List<Conflict<*>>, texts: Set<String>) {
        for (conflict in found) if (conflict.field in texts) {
            conflicts += TaskLibraryConflict(record, id, conflict.field, conflict.kept.toString(), conflict.lost.toString())
        }
    }

    fun merge(): TaskLibraryObject {
        val (base, local, remote) = sides.all
        val tagRoles = value(base.roles, local.roles, remote.roles, preferLocal) { it.completedTagId to it.defaultTagId }
        val roles = SyncRoles(
            statusGroupId = value(base.roles, local.roles, remote.roles, preferLocal) { it.statusGroupId },
            completedTagId = tagRoles.first,
            defaultTagId = tagRoles.second,
            globalBoardId = value(base.roles, local.roles, remote.roles, preferLocal) { it.globalBoardId },
        )
        return TaskLibraryObject(
            roles = roles,
            groups = records({ it.groups }, SyncTagGroup::id, ::mergeGroup),
            tasks = records({ it.tasks }, SyncTask::id) { b, l, r -> mergeTask(b, l, r, roles) },
            boards = records({ it.boards }, SyncBoard::id, ::mergeBoard),
        )
    }

    private fun <T : Any> records(list: (TaskLibraryObject) -> List<T>, id: (T) -> String, merge: (T?, T, T) -> T): List<T> =
        records(list(sides.base), list(sides.local), list(sides.remote), id, merge)

    /** A record one side deleted is gone: those the other side changed are no longer in the base. */
    private fun <T : Any> records(base: List<T>, local: List<T>, remote: List<T>, id: (T) -> String, merge: (T?, T, T) -> T): List<T> {
        val b = base.associateBy(id)
        val l = local.associateBy(id)
        val r = remote.associateBy(id)
        return (l.keys + r.keys).mapNotNull { key ->
            val mine = l[key]
            val theirs = r[key]
            if (mine != null && theirs != null) merge(b[key], mine, theirs) else (mine ?: theirs).takeIf { key !in b }
        }
    }

    private fun <T : Any, V> value(base: T?, local: T, remote: T, prefer: Boolean, get: (T) -> V): V =
        if (base != null) mergeValue(get(base), get(local), get(remote), prefer).value
        else mergeValueWithoutBase(get(local), get(remote), prefer).value

    private fun mergeGroup(base: SyncTagGroup?, local: SyncTagGroup, remote: SyncTagGroup): SyncTagGroup {
        val merged = GROUP.merge(base, local, remote, preferLocal)
        report(TaskLibraryConflict.Record.GROUP, local.id, merged.conflicts, NAMES)
        return merged.value.copy(tags = records(base?.tags.orEmpty(), local.tags, remote.tags, SyncTag::id) { b, l, r ->
            val tag = TAG.merge(b, l, r, preferLocal)
            report(TaskLibraryConflict.Record.TAG, l.id, tag.conflicts, NAMES)
            tag.value
        })
    }

    private fun mergeTask(base: SyncTask?, local: SyncTask, remote: SyncTask, roles: SyncRoles): SyncTask {
        // The library's own time is that of its last change, which may be another task's.
        val prefer = if (local.updatedAt != remote.updatedAt) local.updatedAt > remote.updatedAt else preferLocal
        val fields = TASK.merge(base, local, remote, prefer)
        report(TaskLibraryConflict.Record.TASK, local.id, fields.conflicts, TASK_TEXTS)

        val statusBefore = base?.let { status(it, sides.base) }
        val status = value(statusBefore, status(local, sides.local), status(remote, sides.remote), prefer) { it }
        val statusTags = if (status.completed) setOf(roles.completedTagId) else status.tagIds
        val tags = LinkedHashSet<String>(statusTags)
        fun others(task: SyncTask?, side: TaskLibraryObject) =
            task?.tagIds.orEmpty().filter { groupOfTag.getValue(it) != side.roles.statusGroupId }.groupBy(groupOfTag::getValue)
        val before = others(base, sides.base)
        val mine = others(local, sides.local)
        val theirs = others(remote, sides.remote)
        for (group in mine.keys + theirs.keys) {
            val b = before[group].orEmpty().toSet()
            val l = mine[group].orEmpty().toSet()
            val r = theirs[group].orEmpty().toSet()
            tags += when {
                group in multipleGroups -> mergeSet(b, l, r)
                // Without an ancestor no tag is not a choice against one.
                base == null -> if (l.isEmpty() || (r.isNotEmpty() && !prefer)) r else l
                else -> mergeValue(b, l, r, prefer).value
            }
        }

        val links = mergeMap(base?.links.byId(SyncLink::id), local.links.byId(SyncLink::id), remote.links.byId(SyncLink::id)) { _, b, l, r ->
            value(b, l, r, prefer) { it }
        }.values
        val preferredLinks = (if (prefer) local else remote).links.mapTo(HashSet(), SyncLink::id)
        val linksBefore = base?.links.orEmpty().mapTo(HashSet(), SyncLink::id)
        val byUse = compareByDescending<SyncLink> { it.id in linksBefore }.thenComparing(SyncLink::id, TaskLibraryCodec.ID_ORDER)
        val distinctLinks = links.groupBy { Triple(it.role, it.targetKind, it.targetId) }.values.map { it.minWith(byUse) }
        val (single, many) = distinctLinks.partition { it.role == SINGLE_LINK_ROLE }
        val oneLink = single.minWithOrNull(compareByDescending<SyncLink> { it.id in preferredLinks }.then(byUse))

        val reminders = mergeMap(
            base?.reminders.byId(SyncReminder::id), local.reminders.byId(SyncReminder::id), remote.reminders.byId(SyncReminder::id),
        ) { id, b, l, r ->
            val reminder = REMINDER.merge(b, l, r, prefer)
            report(TaskLibraryConflict.Record.REMINDER, id, reminder.conflicts, setOf("message"))
            reminder.value
        }.values

        return fields.value.copy(
            updatedAt = when (base?.updatedAt) {
                local.updatedAt -> remote.updatedAt
                remote.updatedAt -> local.updatedAt
                else -> maxOf(local.updatedAt, remote.updatedAt)
            },
            deletedAt = mergeTrash(base, local, remote, prefer),
            completionHistory = status.history,
            previousStatusTagId = status.previousTagId,
            tagIds = tags.toList(),
            links = many + listOfNotNull(oneLink),
            reminders = reminders.toList(),
            boardIds = mergeSet(base?.boardIds.orEmpty().toSet(), local.boardIds.toSet(), remote.boardIds.toSet()).toList(),
        )
    }

    /** A task one side put in the trash while the other changed it stays out, or the change would be purged with it. */
    private fun mergeTrash(base: SyncTask?, local: SyncTask, remote: SyncTask, prefer: Boolean): Long? {
        if (base == null) return if (local.deletedAt == null || remote.deletedAt == null) null else maxOf(local.deletedAt, remote.deletedAt)
        if (base.deletedAt == null && (local.deletedAt == null) != (remote.deletedAt == null)) {
            val (kept, side) = if (local.deletedAt == null) local to sides.local else remote to sides.remote
            if (edited(base, kept, side.tagIds())) return null
        }
        return mergeValue(base.deletedAt, local.deletedAt, remote.deletedAt, prefer).value
    }

    private fun status(task: SyncTask, side: TaskLibraryObject): Status {
        val tags = task.tagIds.filterTo(LinkedHashSet()) { groupOfTag.getValue(it) == side.roles.statusGroupId }
        val completed = side.roles.completedTagId in tags
        return Status(completed, if (completed) emptySet() else tags, task.completionHistory, task.previousStatusTagId)
    }

    private fun mergeBoard(base: SyncBoard?, local: SyncBoard, remote: SyncBoard): SyncBoard {
        val merged = BOARD.merge(base, local, remote, preferLocal)
        report(TaskLibraryConflict.Record.BOARD, local.id, merged.conflicts, NAMES)
        return merged.value.copy(
            layouts = records(base?.layouts.orEmpty(), local.layouts, remote.layouts, SyncBoardLayout::scope, ::mergeLayout),
        )
    }

    private fun mergeLayout(base: SyncBoardLayout?, local: SyncBoardLayout, remote: SyncBoardLayout): SyncBoardLayout {
        fun names(layout: SyncBoardLayout?) = layout?.columns.orEmpty().associate { it.tagId to it.displayName }
        val before = names(base)
        val mine = names(local)
        val theirs = names(remote)
        fun orders(layout: SyncBoardLayout?) = layout?.orders.orEmpty().associate { it.columnKey to it.taskIds }
        val ordersBefore = orders(base)
        val myOrders = orders(local)
        val theirOrders = orders(remote)
        return SyncBoardLayout(
            scope = local.scope,
            defaultColumnKey = value(base, local, remote, preferLocal) { it.defaultColumnKey },
            columns = mergeOrderedList(before.keys.toList(), mine.keys.toList(), theirs.keys.toList(), preferLocal).map { tag ->
                val name = when {
                    tag !in mine -> theirs[tag]
                    tag !in theirs -> mine[tag]
                    tag in before -> mergeValue(before[tag], mine[tag], theirs[tag], preferLocal).value
                    else -> mergeValueWithoutBase(mine[tag], theirs[tag], preferLocal).value
                }
                SyncColumn(tag, name)
            },
            orders = (myOrders.keys + theirOrders.keys).map { key ->
                SyncColumnOrder(key, mergeOrderedList(ordersBefore[key].orEmpty(), myOrders[key].orEmpty(), theirOrders[key].orEmpty(), preferLocal))
            },
        )
    }

    private companion object {
        /** A task has at most one link with this role. */
        const val SINGLE_LINK_ROLE = "description"
        val NAMES = setOf("name")
        val TASK_TEXTS = setOf("title", "description", "materials")

        fun <T> List<T>?.byId(id: (T) -> String): Map<String, T> = orEmpty().associateBy(id)

        val GROUP = RecordMerge<SyncTagGroup>(
            listOf(
                RecordMerge.Field("name", { it.name }, { group, value -> group.copy(name = value) }),
                RecordMerge.Field("multiple", { it.multiple }, { group, value -> group.copy(multiple = value) }),
            ),
        )
        val TAG = RecordMerge<SyncTag>(
            listOf(
                RecordMerge.Field("name", { it.name }, { tag, value -> tag.copy(name = value) }),
                RecordMerge.Field("disabled", { it.disabled }, { tag, value -> tag.copy(disabled = value) }),
                RecordMerge.Field("color", { it.color }, { tag, value -> tag.copy(color = value) }),
            ),
        )
        val TASK = RecordMerge<SyncTask>(
            listOf(
                RecordMerge.Field("title", { it.title }, { task, value -> task.copy(title = value) }),
                RecordMerge.Field("created_at", { it.createdAt }, { task, value -> task.copy(createdAt = value) }),
                RecordMerge.Field("description", { it.description }, { task, value -> task.copy(description = value) }),
                RecordMerge.Field("materials", { Materials(it.materials, it.materialsMarkdown) }, { task, value ->
                    task.copy(materials = value.text, materialsMarkdown = value.markdown)
                }),
                RecordMerge.Field("materials_enabled", { it.materialsEnabled }, { task, value -> task.copy(materialsEnabled = value) }),
                RecordMerge.Field("due", { it.dueAt to it.dueDateOnly }, { task, value -> task.copy(dueAt = value.first, dueDateOnly = value.second) }),
                RecordMerge.Field("lead", { it.dueReminderLeadMinutes }, { task, value -> task.copy(dueReminderLeadMinutes = value) }),
            ),
        )
        val REMINDER = RecordMerge<SyncReminder>(
            listOf(
                RecordMerge.Field("at", { it.at }, { reminder, value -> reminder.copy(at = value) }),
                RecordMerge.Field("message", { it.message }, { reminder, value -> reminder.copy(message = value) }),
            ),
        )
        val BOARD = RecordMerge<SyncBoard>(
            listOf(
                RecordMerge.Field("name", { it.name }, { board, value -> board.copy(name = value) }),
                RecordMerge.Field("active_scope", { it.activeScope }, { board, value -> board.copy(activeScope = value) }),
                RecordMerge.Field("sort", { it.sort }, { board, value -> board.copy(sort = value) }),
            ),
        )
    }
}

private data class Materials(val text: String, val markdown: Boolean) {
    /** What a conflict shows. */
    override fun toString() = text
}

/** Puts right what merging the records one by one can leave: equal names, and uses of what is gone. */
private fun repaired(merged: TaskLibraryObject, base: TaskLibraryObject): TaskLibraryObject {
    var library = TaskLibraryCodec.normalized(merged)
    val protected = setOf(library.roles.completedTagId, library.roles.defaultTagId)

    // Groups with one name become one group. The status group keeps its meaning, so others give way to it.
    val oldGroups = base.groupIds()
    val groups = foldNames(library.groups, SyncTagGroup::id, SyncTagGroup::name, library.roles.statusGroupId, oldGroups)
    library = library.copy(
        groups = library.groups.groupBy { groups.kept(it.id) }.map { (id, same) ->
            val kept = same.first { it.id == id }
            kept.copy(
                name = groups.names[id] ?: kept.name,
                multiple = same.any(SyncTagGroup::multiple),
                tags = same.flatMap(SyncTagGroup::tags),
            )
        },
    ).withIds(group = groups::kept).mergeLayouts()

    val oldTags = base.tagIds()
    val folds = library.groups.map { foldNames(it.tags, SyncTag::id, SyncTag::name, library.roles.completedTagId, oldTags) }
    fun kept(tag: String): String = folds.fold(tag) { id, fold -> fold.kept(id) }
    library = library.copy(
        groups = library.groups.zip(folds) { group, fold ->
            group.copy(tags = group.tags.groupBy { fold.kept(it.id) }.map { (id, same) ->
                val tag = same.first { it.id == id }
                tag.copy(
                    name = fold.names[id] ?: tag.name,
                    disabled = same.all(SyncTag::disabled) && same.none { it.id in protected },
                    color = tag.color ?: same.firstNotNullOfOrNull(SyncTag::color),
                )
            })
        },
    ).withIds(tag = ::kept).mergeLayouts()

    val groupOfTag = library.groups.flatMap { group -> group.tags.map { it.id to group } }.toMap()
    val boards = library.boardIds()
    library = library.copy(
        tasks = library.tasks.map { task ->
            val tags = task.tagIds.filter { it in groupOfTag }.groupBy { groupOfTag.getValue(it) }.flatMap { (group, own) ->
                when {
                    group.multiple -> own
                    library.roles.completedTagId in own -> listOf(library.roles.completedTagId)
                    else -> listOf(own.minWith(TaskLibraryCodec.ID_ORDER))
                }
            }
            task.copy(tagIds = tags, boardIds = task.boardIds.filter { it in boards && it != library.roles.globalBoardId })
        },
    )
    return library.copy(boards = library.boards.map { withActiveLayout(alive(it, library), library) })
}

/** The app needs a layout for the scope a board shows. */
private fun withActiveLayout(board: SyncBoard, library: TaskLibraryObject): SyncBoard {
    if (board.layouts.any { it.scope == board.activeScope }) return board
    val group = library.groups.firstOrNull { BoardKeys.tags(it.id) == board.activeScope }
        ?: library.groups.first { it.id == library.roles.statusGroupId }
    val scope = if (board.activeScope == BoardKeys.DATES) BoardKeys.DATES else BoardKeys.tags(group.id)
    if (board.layouts.any { it.scope == scope }) return board.copy(activeScope = scope)
    val columns = if (scope == BoardKeys.DATES) emptyList() else group.tags.map { SyncColumn(it.id) }
    return board.copy(activeScope = scope, layouts = board.layouts + SyncBoardLayout(scope, columns = columns))
}

/** Joins layouts, columns and orders that got the same key. */
private fun TaskLibraryObject.mergeLayouts(): TaskLibraryObject = copy(boards = boards.map { board ->
    board.copy(layouts = board.layouts.groupBy(SyncBoardLayout::scope).map { (scope, same) ->
        SyncBoardLayout(
            scope = scope,
            defaultColumnKey = same.firstNotNullOfOrNull(SyncBoardLayout::defaultColumnKey),
            columns = same.flatMap(SyncBoardLayout::columns).distinctBy(SyncColumn::tagId),
            orders = same.flatMap(SyncBoardLayout::orders).groupBy(SyncColumnOrder::columnKey)
                .map { (key, orders) -> SyncColumnOrder(key, orders.flatMap(SyncColumnOrder::taskIds).distinct()) },
        )
    })
})

private class Fold(private val keptIds: Map<String, String>, val names: Map<String, String>) {
    fun kept(id: String): String = keptIds[id] ?: id
}

/**
 * Finds records with equal names, as the app compares them. Of these the one in [old], else the one with the smallest
 * ID, stands for all; but next to [special] the others get a name of their own.
 */
private fun <T> foldNames(records: List<T>, id: (T) -> String, name: (T) -> String, special: String, old: Set<String>): Fold {
    // Not the locale's rules: every device must find the same names equal.
    fun canonical(value: String) = value.trim().lowercase(java.util.Locale.ROOT)
    val kept = HashMap<String, String>()
    val names = HashMap<String, String>()
    val used = records.mapTo(HashSet()) { canonical(name(it)) }
    for (same in records.groupBy { canonical(name(it)) }.values) {
        val others = same.filter { id(it) != special }.sortedWith(compareByDescending<T> { id(it) in old }.thenComparing(id, TaskLibraryCodec.ID_ORDER))
        val first = others.firstOrNull() ?: continue
        others.forEach { kept[id(it)] = id(first) }
        if (others.size < same.size) {
            var number = 2
            while (canonical("${name(first)} ($number)") in used) number++
            names[id(first)] = "${name(first)} ($number)".also { used += canonical(it) }
        }
    }
    return Fold(kept, names)
}
