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
    val sides = unifyReplaced(unifyRoles(Sides(b, l, r)))
    val roles = mergeRoles(sides, preferLocal)
    val merge = LibraryMerge(sides, withoutRevived(sides, roles), roles, preferLocal)
    val merged = repaired(merge.merge(), sides.base, merge.preferredTags)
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
        if (first != second && sides.all.any { first in existing(it) && second in existing(it) }) return { it }
        val same = hashSetOf(first, second)
        // Both can have the ID of a third device since the ancestor.
        val before = id(sides.base.roles)
        if (listOf(sides.local, sides.remote).none { before in existing(it) } && same.none { it in existing(sides.base) }) same += before
        val kept = minOf(first, second, TaskLibraryCodec.ID_ORDER)
        return { if (it in same) kept else it }
    }
    val group = rename(SyncRoles::statusGroupId) { it.groupIds() }
    val tag = rename(SyncRoles::completedTagId) { it.tagIds() }
    val board = rename(SyncRoles::globalBoardId) { it.boardIds() }
    // Other IDs sort differently, and the rest compares lists.
    return sides.map { TaskLibraryCodec.normalized(it.withIds(group, tag, board)) }
}

/**
 * Joining equal names, as an earlier merge with another device did, or restoring a backup gives a group or tag another
 * ID. Where a side has one of the same name in place of one of the ancestor, they are the same, under the new ID:
 * or its tasks would all seem to be changed, and what still names the old one would lose it.
 */
private fun unifyReplaced(sides: Sides): Sides {
    /** For the records of [base] a side lacks, the new ones of that name there. */
    fun <T> replacements(
        old: Set<String>, present: List<Set<String>>, base: List<T>, versions: List<List<T>>, id: (T) -> String, name: (T) -> String, special: Set<String>,
        tookOver: (version: Int, old: String, new: String) -> Boolean = { _, _, _ -> true },
    ): Map<String, String> {
        val ids = HashMap<String, String>()
        for (record in base) {
            val found = versions.withIndex().filter { (_, version) -> version.none { id(it) == id(record) } }.flatMap { (index, version) ->
                version.filter { id(it) !in old && canonicalName(name(it)) == canonicalName(name(record)) && tookOver(index, id(record), id(it)) }
            }.mapTo(HashSet(), id)
            val same = found + id(record)
            // Where one version has two of them, they are not the same, nor are two of the ancestor.
            if (found.isEmpty() || same.any { it in special || it in ids } || present.any { all -> same.count { it in all } > 1 }) continue
            val kept = found.minWith(TaskLibraryCodec.ID_ORDER)
            for (one in same) ids[one] = kept
        }
        return ids
    }
    fun versions(of: Sides) = listOf(of.local, of.remote)
    val statusGroups = sides.all.mapTo(HashSet()) { it.roles.statusGroupId }
    /**
     * A group the user deleted and made again is another one. In the same one there are tags that moved over, or tasks that
     * got its tags; and a restored library has nothing of the ancestor's any more.
     */
    fun groupTookOver(version: Int, old: String, new: String): Boolean {
        val library = versions(sides)[version]
        val before = sides.base.groups.first { it.id == old }
        val after = library.groups.first { it.id == new }
        if (before.multiple != after.multiple) return false
        val oldTags = before.tags.mapTo(HashSet(), SyncTag::id)
        val newTags = after.tags.mapTo(HashSet(), SyncTag::id)
        if (newTags.any { it in oldTags }) return true
        val tasks = library.tasks.associateBy(SyncTask::id)
        if (sides.base.tasks.any { task -> task.tagIds.any { it in oldTags } && tasks[task.id]?.tagIds.orEmpty().any { it in newTags } }) return true
        return (library.groupIds() - statusGroups).none { it in sides.base.groupIds() } &&
            (library.tagIds() - library.roles.completedTagId).none { it in sides.base.tagIds() }
    }
    val groups = replacements(
        sides.base.groupIds(), sides.all.map { it.groupIds() }, sides.base.groups, versions(sides).map { it.groups },
        SyncTagGroup::id, SyncTagGroup::name, statusGroups, ::groupTookOver,
    )
    val joined = if (groups.isEmpty()) sides else sides.map { TaskLibraryCodec.normalized(it.withIds(group = { id -> groups[id] ?: id })) }
    val completedTags = joined.all.mapTo(HashSet()) { it.roles.completedTagId }
    val tags = HashMap<String, String>()
    val tasksBefore = joined.base.tasks
    val tasksAfter = versions(joined).map { library -> library.tasks.associateBy(SyncTask::id) }
    /** A tag the user deleted and made again is another one: the tasks did not get it. */
    fun tookOver(version: Int, old: String, new: String): Boolean {
        val had = tasksBefore.filter { old in it.tagIds }.mapNotNull { tasksAfter[version][it.id] }
        return had.isEmpty() || had.any { new in it.tagIds }
    }
    for (group in joined.base.groups) {
        fun tagsOf(library: TaskLibraryObject) = library.groups.firstOrNull { it.id == group.id }?.tags.orEmpty()
        // A tag that is in another group there was moved, not replaced.
        val elsewhere = versions(joined).flatMapTo(HashSet()) { library -> library.groups.filter { it.id != group.id }.flatMap { it.tags.map(SyncTag::id) } }
        tags += replacements(joined.base.tagIds(), joined.all.map { it.tagIds() }, group.tags.filter { it.id !in elsewhere }, versions(joined).map(::tagsOf), SyncTag::id, SyncTag::name, completedTags, ::tookOver)
    }
    return if (tags.isEmpty()) joined else joined.map { TaskLibraryCodec.normalized(it.withIds(tag = { id -> tags[id] ?: id })) }
}

/** The merged roles. A tag they name stays, also if one side deleted it. */
private fun mergeRoles(sides: Sides, preferLocal: Boolean): SyncRoles {
    val (base, local, remote) = sides.all.map(TaskLibraryObject::roles)
    fun <V> merged(role: (SyncRoles) -> V): V = mergeValue(role(base), role(local), role(remote), preferLocal).value
    val globalBoardId = merged(SyncRoles::globalBoardId)
    val roles = SyncRoles(merged(SyncRoles::statusGroupId), merged(SyncRoles::completedTagId), merged(SyncRoles::defaultTagId), globalBoardId)
    // New tasks would be completed if one side made a tag the default and the other made it the completed one.
    val clash = roles.completedTagId == roles.defaultTagId && listOf(local, remote).none { it.completedTagId == it.defaultTagId }
    // The tags of the roles are in the status group, so they cannot come from different ones.
    val oneGroup = local.statusGroupId == remote.statusGroupId
    return if (oneGroup && !clash) roles else (if (preferLocal) local else remote).copy(globalBoardId = globalBoardId)
}

/** The state of a task in the status group. Being completed is a state of its own, whichever tag stands for it. */
private data class Status(val completed: Boolean, val tagIds: Set<String>, val history: Boolean, val previousTagId: String?)

/** What a [library] says about its own tasks. */
private class TaskView(val library: TaskLibraryObject) {
    val tasks = library.tasks.associateBy(SyncTask::id)
    val tagIds = library.tagIds()
    private val boardIds = library.boardIds()
    private val statusTags = library.groups.first { it.id == library.roles.statusGroupId }.tags.mapTo(HashSet(), SyncTag::id)

    fun status(task: SyncTask): Status {
        val completed = library.roles.completedTagId in task.tagIds
        val tags = if (completed) emptySet() else task.tagIds.filterTo(LinkedHashSet()) { it in statusTags }
        return Status(completed, tags, task.completionHistory, task.previousStatusTagId)
    }

    /**
     * Whether [after], a task of this library, has another status than it had [before] in [origin]. That a tag was
     * deleted, or that another one stands for completed tasks now, is no change of the task.
     */
    fun changedStatus(origin: TaskView, before: SyncTask, after: SyncTask): Boolean {
        val old = aliveStatus(origin, before)
        val new = status(after)
        // The tag it had all along became the completed tag.
        val sameTag = old.tagIds == setOf(library.roles.completedTagId) && completedByRoles(origin, old, new)
        return new != old && !sameTag
    }

    /** Whether it was the user who changed the status: replacing the completed tag can complete tasks too. */
    fun choseStatus(origin: TaskView, before: SyncTask, after: SyncTask): Boolean =
        before.updatedAt != after.updatedAt && changedStatus(origin, before, after) &&
            !completedByRoles(origin, aliveStatus(origin, before), status(after))

    private fun aliveStatus(origin: TaskView, before: SyncTask): Status =
        origin.status(before).let { it.copy(tagIds = it.tagIds.filterTo(HashSet()) { tag -> tag in tagIds }) }

    /** Completing a task records that it was, though that can have been there from an earlier time. */
    private fun completedByRoles(origin: TaskView, old: Status, new: Status) =
        library.roles.completedTagId != origin.library.roles.completedTagId && !old.completed && new.completed && new.history == old.history && new.previousTagId == old.previousTagId

    /**
     * Whether the user changed the task, apart from trashing it. Losing a tag or board that was deleted is no change, nor
     * is any other change of tags that did not move [SyncTask.updatedAt]: an earlier merge joined tags.
     */
    fun edited(origin: TaskView, before: SyncTask, after: SyncTask): Boolean {
        val tagsCount = before.updatedAt != after.updatedAt
        fun content(task: SyncTask, view: TaskView) = task.copy(
            updatedAt = 0,
            deletedAt = null,
            completionHistory = false,
            previousStatusTagId = null,
            tagIds = if (tagsCount) task.tagIds.filter { it in tagIds && it !in view.statusTags } else emptyList(),
            boardIds = task.boardIds.filter { it in boardIds },
        )
        return content(before, origin) != content(after, this) || choseStatus(origin, before, after) ||
            (before.deletedAt != null && after.deletedAt == null)
    }
}

/**
 * The common ancestor without the records that one side deleted and the other changed or started to use,
 * and without the uses of them. For the merge they are then new on the side that still has them, so they stay
 * with all their uses there.
 */
private fun withoutRevived(sides: Sides, roles: SyncRoles): TaskLibraryObject {
    var base = sides.base
    val origin = TaskView(sides.base)
    fun eachSide(find: (side: TaskLibraryObject, other: TaskLibraryObject) -> Set<String>): Set<String> =
        find(sides.local, sides.remote) + find(sides.remote, sides.local)

    val tasks = eachSide { side, other ->
        val gone = origin.tasks.keys - other.taskIds()
        val view = TaskView(side)
        side.tasks.filter { it.id in gone && view.edited(origin, origin.tasks.getValue(it.id), it) }.mapTo(HashSet(), SyncTask::id)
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

    /** Another order of the tags is no change of the group: the user cannot make one, only a merge does. */
    fun content(group: SyncTagGroup) = group.copy(tags = group.tags.sortedBy(SyncTag::id))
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
        usedTags += listOf(roles.completedTagId, roles.defaultTagId)
        val usedGroups = HashSet<String>()
        val layoutsBefore = base.boards.associate { board -> board.id to board.layouts.associateBy(SyncBoardLayout::scope) }
        val boardsBefore = base.boards.associateBy(SyncBoard::id)
        for (board in side.boards) {
            if (board.activeScope != boardsBefore[board.id]?.activeScope) BoardKeys.groupOf(board.activeScope)?.let { usedGroups += it }
            for (layout in board.layouts) {
                val old = layoutsBefore[board.id]?.get(layout.scope)
                if (old == null) BoardKeys.groupOf(layout.scope)?.let { usedGroups += it }
                // A new layout starts with a column for every tag: that nobody chose, unless some were hidden since.
                val all = side.groups.firstOrNull { BoardKeys.tags(it.id) == layout.scope }?.tags.orEmpty().map(SyncTag::id)
                val untouched = old == null && layout.columns.mapTo(HashSet(), SyncColumn::tagId).containsAll(all)
                usedTags += if (untouched) layout.columns.filter { it.displayName != null }.map(SyncColumn::tagId)
                else layout.columns.map(SyncColumn::tagId) - old?.columns.orEmpty().map(SyncColumn::tagId).toSet()
                if (layout.defaultColumnKey != old?.defaultColumnKey) layout.defaultColumnKey?.let(BoardKeys::tagOf)?.let { usedTags += it }
            }
        }
        for (group in side.groups) {
            val revived = group.tags.filter { it.id in goneTags && (it.id in usedTags || it != tagsBefore[it.id]) }
            tags += revived.map(SyncTag::id)
            // Not in the ancestor: the merge keeps the group anyway.
            val old = before[group.id] ?: continue
            val alive = group.tags.mapTo(HashSet(), SyncTag::id)
            if (group.id in goneGroups &&
                (revived.isNotEmpty() || group.id in usedGroups || content(group) != content(old.copy(tags = old.tags.filter { it.id in alive })))
            ) {
                groups += group.id
                tags += alive + old.tags.map(SyncTag::id)
            }
        }
    }
    fun columnExists(key: String) = BoardKeys.tagOf(key) !in tags
    return base.copy(
        groups = base.groups.filter { it.id !in groups }.map { group -> group.copy(tags = group.tags.filter { it.id !in tags }) },
        tasks = base.tasks.map { task -> task.copy(tagIds = task.tagIds.filter { it !in tags }) },
        boards = base.boards.map { board -> board.copy(layouts = board.layouts.filter { BoardKeys.groupOf(it.scope) !in groups }) }
            .mapLayouts { layout ->
                layout.copy(
                    defaultColumnKey = layout.defaultColumnKey?.takeIf(::columnExists),
                    columns = layout.columns.filter { it.tagId !in tags },
                    orders = layout.orders.filter { columnExists(it.columnKey) },
                )
            },
    )
}

private fun List<SyncBoard>.mapLayouts(change: (SyncBoardLayout) -> SyncBoardLayout): List<SyncBoard> =
    map { board -> board.copy(layouts = board.layouts.map(change)) }

/** What the tasks of [side] use that the same tasks in [base] did not. */
private fun newUses(base: TaskLibraryObject, side: TaskLibraryObject, uses: (SyncTask) -> List<String>): Set<String> {
    val before = base.tasks.associateBy(SyncTask::id)
    return side.tasks.flatMapTo(HashSet()) { task -> uses(task) - before[task.id]?.let(uses).orEmpty().toSet() }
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

/** [base] is [origin]'s ancestor without what is revived, see [withoutRevived]. */
private class LibraryMerge(origin: Sides, private val base: TaskLibraryObject, private val roles: SyncRoles, private val preferLocal: Boolean) {
    val conflicts = ArrayList<TaskLibraryConflict>()

    /** For tasks both sides have, the tags on the side whose changes win. */
    val preferredTags = HashMap<String, Set<String>>()
    private val local = origin.local
    private val remote = origin.remote
    private val before = TaskView(origin.base)
    private val mine = TaskView(origin.local)
    private val theirs = TaskView(origin.remote)

    /** The group of every tag there is or was. Joining two groups with one name moves the tags of one. */
    private val groupOfTag = HashMap<String, String>().apply {
        val (b, l, r) = origin.all.map { library -> library.groups.flatMap { group -> group.tags.map { it.id to group.id } }.toMap() }
        for (tag in b.keys + l.keys + r.keys) {
            val mine = l[tag]
            val theirs = r[tag]
            put(tag, if (mine != null && theirs != null) mergeValue(b[tag], mine, theirs, preferLocal).value!! else mine ?: theirs ?: b.getValue(tag))
        }
    }
    /** The tags both sides have, merged wherever each side has them: joining groups moves tags. */
    private val sharedTags: Map<String, SyncTag> = run {
        val (b, l, r) = origin.all.map { library -> library.groups.flatMap(SyncTagGroup::tags).associateBy(SyncTag::id) }
        l.keys.filter { it in r }.associateWith { id ->
            val tag = TAG.merge(b[id], l.getValue(id), r.getValue(id), preferLocal)
            report(TaskLibraryConflict.Record.TAG, id, tag.conflicts, NAMES)
            tag.value
        }
    }
    private val multipleGroups = origin.all.flatMap(TaskLibraryObject::groups).filter(SyncTagGroup::multiple).mapTo(HashSet(), SyncTagGroup::id)

    private fun report(record: TaskLibraryConflict.Record, id: String, found: List<Conflict<*>>, texts: Set<String>) {
        for (conflict in found) if (conflict.field in texts) {
            conflicts += TaskLibraryConflict(record, id, conflict.field, conflict.kept.toString(), conflict.lost.toString())
        }
    }

    fun merge(): TaskLibraryObject {
        val groups = oneGroupForEachTag(ordered(base.groups, local.groups, remote.groups, SyncTagGroup::id, ::mergeGroup))
        for (group in groups) for (tag in group.tags) groupOfTag[tag.id] = group.id
        // A task only one side has is completed by the merged completed tag too.
        fun own(view: TaskView) = { task: SyncTask ->
            if (view.status(task).completed) task.copy(tagIds = task.tagIds - view.library.roles.completedTagId + roles.completedTagId) else task
        }
        fun tasks(view: TaskView) = view.library.tasks.map { if (it.id in mine.tasks && it.id in theirs.tasks) it else own(view)(it) }
        return TaskLibraryObject(
            roles = roles,
            groups = groups,
            tasks = records(base.tasks, tasks(mine), tasks(theirs), SyncTask::id, ::mergeTask),
            boards = records(base.boards, local.boards, remote.boards, SyncBoard::id, ::mergeBoard),
        )
    }

    /** A tag the sides have in different groups, or that one side moved and the other deleted, would be there twice or again. */
    private fun oneGroupForEachTag(groups: List<SyncTagGroup>): List<SyncTagGroup> {
        val found = groups.flatMap { group -> group.tags.map { it.id to group.id } }.groupBy({ it.first }, { it.second })
        val ancestors = base.tagIds()
        fun belongs(tag: String, group: String): Boolean {
            if (tag in ancestors && (tag !in mine.tagIds || tag !in theirs.tagIds)) return false
            val candidates = found.getValue(tag)
            return group == (groupOfTag[tag].takeIf { it in candidates } ?: candidates.minWith(TaskLibraryCodec.ID_ORDER))
        }
        return groups.map { group -> group.copy(tags = group.tags.filter { belongs(it.id, group.id) }.map { sharedTags[it.id] ?: it }) }
    }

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

    /** [records] in the order that the lists of the two sides merge to. */
    private fun <T : Any> ordered(base: List<T>, local: List<T>, remote: List<T>, id: (T) -> String, merge: (T?, T, T) -> T): List<T> {
        val merged = records(base, local, remote, id, merge).associateBy(id)
        return mergeOrderedList(base.map(id), local.map(id), remote.map(id), preferLocal).map(merged::getValue)
    }

    private fun <T : Any, V> value(base: T?, local: T, remote: T, prefer: Boolean, get: (T) -> V): V =
        if (base != null) mergeValue(get(base), get(local), get(remote), prefer).value
        else mergeValueWithoutBase(get(local), get(remote), prefer).value

    private fun mergeGroup(base: SyncTagGroup?, local: SyncTagGroup, remote: SyncTagGroup): SyncTagGroup {
        val merged = GROUP.merge(base, local, remote, preferLocal)
        report(TaskLibraryConflict.Record.GROUP, local.id, merged.conflicts, NAMES)
        return merged.value.copy(tags = ordered(base?.tags.orEmpty(), local.tags, remote.tags, SyncTag::id) { _, tag, _ -> sharedTags.getValue(tag.id) })
    }

    private fun mergeTask(base: SyncTask?, local: SyncTask, remote: SyncTask): SyncTask {
        // The library's own time is that of its last change, which may be another task's.
        val prefer = if (local.updatedAt != remote.updatedAt) local.updatedAt > remote.updatedAt else preferLocal
        val fields = TASK.merge(base, local, remote, prefer)
        report(TaskLibraryConflict.Record.TASK, local.id, fields.conflicts, TASK_TEXTS)

        // Compared with the task as it was: without what is revived, a side that did nothing seems to have added it.
        val old = before.tasks[local.id]
        val localStatus = mine.status(local)
        val remoteStatus = theirs.status(remote)
        val status = if (old == null) mergeValueWithoutBase(localStatus, remoteStatus, prefer).value else {
            val chosen = mine.choseStatus(before, old, local) || theirs.choseStatus(before, old, remote)
            fun changed(view: TaskView, task: SyncTask) = if (chosen) view.choseStatus(before, old, task) else view.changedStatus(before, old, task)
            choose(before.status(old), localStatus, changed(mine, local), remoteStatus, changed(theirs, remote), prefer)
        }
        val tags = LinkedHashSet<String>(if (status.completed) setOf(roles.completedTagId) else status.tagIds)
        fun others(task: SyncTask?) =
            task?.tagIds.orEmpty().groupBy(groupOfTag::getValue).filterKeys { it != roles.statusGroupId }.mapValues { it.value.toSet() }
        val beforeOthers = others(base)
        val oldOthers = others(old)
        val localOthers = others(local)
        val remoteOthers = others(remote)
        for (group in oldOthers.keys + localOthers.keys + remoteOthers.keys) {
            val o = oldOthers[group].orEmpty()
            val l = localOthers[group].orEmpty()
            val r = remoteOthers[group].orEmpty()
            tags += when {
                group in multipleGroups -> mergeSet(beforeOthers[group].orEmpty(), l, r)
                // Without an ancestor no tag is not a choice against one.
                old == null -> if (l.isEmpty() || (r.isNotEmpty() && !prefer)) r else l
                // A deleted tag that is not revived goes in the end.
                else -> choose(o, l, l != o intersect mine.tagIds, r, r != o intersect theirs.tagIds, prefer)
            }
        }
        preferredTags[local.id] = (if (prefer) local else remote).tagIds.toSet()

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

        val merged = fields.value.copy(
            updatedAt = when (old?.updatedAt) {
                local.updatedAt -> remote.updatedAt
                remote.updatedAt -> local.updatedAt
                else -> maxOf(local.updatedAt, remote.updatedAt)
            },
            deletedAt = mergeTrash(old, local, remote, prefer),
            completionHistory = status.history,
            previousStatusTagId = status.previousTagId,
            tagIds = tags.toList(),
            links = many + listOfNotNull(oneLink),
            reminders = reminders.toList(),
            boardIds = mergeSet(base?.boardIds.orEmpty().toSet(), local.boardIds.toSet(), remote.boardIds.toSet()).toList(),
        )
        // With changes of both sides it is neither's version. A device that has seen only the newer one must be able to tell.
        fun content(task: SyncTask) = task.copy(tagIds = task.tagIds.sorted(), boardIds = task.boardIds.sorted(), links = task.links.sortedBy { it.id }, reminders = task.reminders.sortedBy { it.id })
        val bothChanged = old == null || (local.updatedAt != old.updatedAt && remote.updatedAt != old.updatedAt)
        val isNewer = listOf(local, remote).any { it.updatedAt == merged.updatedAt && content(it) == content(merged) }
        return if (bothChanged && !isNewer) merged.copy(updatedAt = merged.updatedAt + 1) else merged
    }

    /** A task one side put in the trash while the other changed it stays out, or the change would be purged with it. */
    private fun mergeTrash(base: SyncTask?, local: SyncTask, remote: SyncTask, prefer: Boolean): Long? {
        if (base == null) {
            if (local.deletedAt != null && remote.deletedAt != null) return maxOf(local.deletedAt, remote.deletedAt)
            // Nothing tells whether the other side changed it, but an older change was there before.
            fun content(task: SyncTask) = task.copy(deletedAt = null)
            val trashedIsNewer = local.updatedAt != remote.updatedAt && (local.deletedAt != null) == prefer
            val untouched = local.updatedAt == remote.updatedAt && content(local) == content(remote)
            return if (trashedIsNewer || untouched) local.deletedAt ?: remote.deletedAt else null
        }
        if (base.deletedAt == null && (local.deletedAt == null) != (remote.deletedAt == null)) {
            if (if (local.deletedAt == null) mine.edited(before, base, local) else theirs.edited(before, base, remote)) return null
        }
        return mergeValue(base.deletedAt, local.deletedAt, remote.deletedAt, prefer).value
    }

    /** The value of the side that changed it; if neither did, what it was. */
    private fun <V> choose(old: V, local: V, localChanged: Boolean, remote: V, remoteChanged: Boolean, prefer: Boolean): V = when {
        localChanged && remoteChanged -> if (prefer) local else remote
        localChanged -> local
        remoteChanged -> remote
        else -> old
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

/**
 * Puts right what merging the records one by one can leave: equal names, and uses of what is gone. Of several tags in a
 * group that allows one, a task keeps one of its [preferredTags].
 */
private fun repaired(merged: TaskLibraryObject, base: TaskLibraryObject, preferredTags: Map<String, Set<String>>): TaskLibraryObject {
    var library = TaskLibraryCodec.normalized(merged)
    val protected = setOf(library.roles.completedTagId, library.roles.defaultTagId)

    // Groups with one name become one group, in the place of the first. The status group keeps its meaning, so others
    // give way to it.
    val oldGroups = base.groupIds()
    val groups = foldNames(library.groups, SyncTagGroup::id, SyncTagGroup::name, library.roles.statusGroupId, oldGroups)
    library = library.copy(
        groups = library.groups.groupBy { groups.kept(it.id) }.map { (id, same) ->
            val kept = same.first { it.id == id }
            kept.copy(
                name = groups.names[id] ?: kept.name,
                multiple = same.any(SyncTagGroup::multiple),
                tags = kept.tags + same.filter { it.id != id }.flatMap(SyncTagGroup::tags),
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
                    else -> {
                        val preferred = preferredTags[task.id].orEmpty().mapTo(HashSet(), ::kept)
                        listOf(own.filter { it in preferred }.ifEmpty { own }.minWith(TaskLibraryCodec.ID_ORDER))
                    }
                }
            }
            task.copy(tagIds = tags, boardIds = task.boardIds.filter { it in boards && it != library.roles.globalBoardId })
        },
    )
    return library.copy(boards = library.boards.map { withActiveLayout(alive(it, library), library) }.mapLayouts(::withVisibleDefault))
}

/** One side can hide the column that the other made the default. The app refuses to import such a layout. */
private fun withVisibleDefault(layout: SyncBoardLayout): SyncBoardLayout {
    val tag = layout.defaultColumnKey?.let(BoardKeys::tagOf) ?: return layout
    return if (layout.columns.any { it.tagId == tag }) layout else layout.copy(defaultColumnKey = null)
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

/** Equal for names the app takes for the same. Not by the locale's rules: every device must find the same names equal. */
private fun canonicalName(value: String) = value.trim().lowercase(java.util.Locale.ROOT)

/**
 * Finds records with equal names, as the app compares them. Of these the one in [old], else the one with the smallest
 * ID, stands for all; but next to [special] the others get a name of their own.
 */
private fun <T> foldNames(records: List<T>, id: (T) -> String, name: (T) -> String, special: String, old: Set<String>): Fold {
    fun canonical(value: String) = canonicalName(value)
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
