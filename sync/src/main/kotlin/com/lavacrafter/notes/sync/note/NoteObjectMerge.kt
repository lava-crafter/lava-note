// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.engine.MergeRequest
import com.lavacrafter.notes.sync.merge.RecordMerge
import com.lavacrafter.notes.sync.merge.mergeMap
import com.lavacrafter.notes.sync.merge.mergeOrderedList
import com.lavacrafter.notes.sync.merge.mergeValue
import com.lavacrafter.notes.sync.merge.mergeValueWithoutBase

/** What both sides changed and one side lost, for the user to look at. */
sealed interface NoteConflict {
    data class BranchName(val branchId: String, val kept: String, val lost: String) : NoteConflict

    /** The whole workspace that lost. */
    data class MathWorkspace(val lost: NoteMathObject) : NoteConflict
}

/** A change to make to the note here before the object can be merged, in a later session. */
sealed interface LocalChange {
    /** Pages made on both devices took the same IDs: the ones here need others. */
    data class RenumberPages(val pageIds: Set<Long>) : LocalChange

    /** Between them the sides deleted every page of the branch, and it needs one: a blank page. */
    data object AddPage : LocalChange

    /** Likewise for the branches of the note. */
    data object AddBranch : LocalChange
}

sealed interface NoteMerge<out T> {
    data class Merged<T>(val value: T, val conflicts: List<NoteConflict> = emptyList()) : NoteMerge<T>
    data class ChangeFirst(val change: LocalChange) : NoteMerge<Nothing>
}

/** A merge in encoded form. [Merged.content] is null when the object is deleted. */
sealed interface NoteMergeOutcome {
    class Merged(val content: ByteArray?, val conflicts: List<NoteConflict>) : NoteMergeOutcome
    class ChangeFirst(val change: LocalChange) : NoteMergeOutcome

    /** A version is in a newer format, or damaged. */
    data object Deferred : NoteMergeOutcome
}

/** Merges the content objects of a note as the engine asks for it. */
class NoteObjectMerge(private val math: MathPayloads) {

    /** [used] and [ids] are for the branch of the page, when the object is one; [used] leaves that page out. */
    fun merge(request: MergeRequest, used: BranchIds, ids: NewIds): NoteMergeOutcome = try {
        val prefer = request.preferLocal
        when (val key = NoteObjectKey.parse(request.key)) {
            is NoteObjectKey.Page -> merge(request, NoteObjectCodec::decodePage, NoteObjectCodec::encode) { base, local, remote ->
                if (local != null && remote != null && local.meta.createdAt != remote.meta.createdAt) {
                    NoteMerge.ChangeFirst(LocalChange.RenumberPages(setOf(key.pageId)))
                } else {
                    val page = if (local == null || remote == null) survivor(base, local, remote) else {
                        // Of a page that had the ID before.
                        val before = base?.takeIf { it.meta.createdAt == local.meta.createdAt }
                        mergePages(before, local, remote, prefer, math, ids, request.ancestorIsLatest)
                    }
                    NoteMerge.Merged(page?.let { freeTakenIds(it, used, math, ids) })
                }
            }
            is NoteObjectKey.PageList -> merge(request, NoteObjectCodec::decodePageList, NoteObjectCodec::encode) { base, local, remote ->
                if (local == null || remote == null) NoteMerge.Merged(survivor(base, local, remote)) else mergePageLists(base, local, remote, prefer)
            }
            is NoteObjectKey.Meta -> merge(request, NoteObjectCodec::decodeNoteMeta, NoteObjectCodec::encode) { base, local, remote ->
                if (local == null || remote == null) NoteMerge.Merged(survivor(base, local, remote)) else mergeNoteMeta(base, local, remote, prefer)
            }
            is NoteObjectKey.Math -> merge(request, NoteObjectCodec::decodeNoteMath, NoteObjectCodec::encode) { base, local, remote ->
                if (local == null || remote == null) NoteMerge.Merged(survivor(base, local, remote)) else mergeNoteMath(base, local, remote, prefer)
            }
            null -> NoteMergeOutcome.Deferred
        }
    } catch (_: NoteObjectFormatException) {
        // One object must not end the session.
        NoteMergeOutcome.Deferred
    }

    private inline fun <T : Any> merge(
        request: MergeRequest, decode: (ByteArray) -> T, encode: (T) -> ByteArray, merge: (base: T?, local: T?, remote: T?) -> NoteMerge<T?>,
    ): NoteMergeOutcome =
        when (val merged = merge(request.ancestor?.let(decode), request.local.content?.let(decode), request.remote.content?.let(decode))) {
            is NoteMerge.ChangeFirst -> NoteMergeOutcome.ChangeFirst(merged.change)
            is NoteMerge.Merged -> NoteMergeOutcome.Merged(merged.value?.let(encode), merged.conflicts)
        }

    /** One side deleted the object. The deletion counts if the other did not change it. */
    private fun <T : Any> survivor(base: T?, local: T?, remote: T?): T? = (local ?: remote).takeIf { it != base }
}

/** Merges two orders of a branch's pages; [base] is null when there is no common version. */
fun mergePageLists(base: PageListObject?, local: PageListObject, remote: PageListObject, preferLocal: Boolean): NoteMerge<PageListObject> {
    val pages = mergeOrderedList(base?.pages.orEmpty(), local.pages, remote.pages, preferLocal)
    val twice = pages.groupBy(PageListEntry::pageId).filterValues { it.size > 1 }.keys
    return when {
        twice.isNotEmpty() -> NoteMerge.ChangeFirst(LocalChange.RenumberPages(twice))
        pages.isEmpty() && local.pages.isNotEmpty() && remote.pages.isNotEmpty() -> NoteMerge.ChangeFirst(LocalChange.AddPage)
        else -> NoteMerge.Merged(NoteObjectCodec.normalized(PageListObject(pages = pages)))
    }
}

private const val BRANCH_NAME = "display_name"

private val branchMerge = RecordMerge(
    listOf(
        RecordMerge.Field(BRANCH_NAME, BranchInfo::displayName) { branch, value -> branch.copy(displayName = value) },
        RecordMerge.Field("created_at", BranchInfo::createdAt) { branch, value -> branch.copy(createdAt = value) },
        RecordMerge.Field("source_branch_id", BranchInfo::sourceBranchId) { branch, value -> branch.copy(sourceBranchId = value) },
        RecordMerge.Field("icon", BranchInfo::icon) { branch, value -> branch.copy(icon = value) },
        RecordMerge.Field("color", BranchInfo::color) { branch, value -> branch.copy(color = value) },
    ),
)

private val defaultsMerge = RecordMerge(
    listOf(
        RecordMerge.Field("default_size", { it: NoteMetaObject -> it.defaultWidth to it.defaultHeight }) { meta, (width, height) ->
            meta.copy(defaultWidth = width, defaultHeight = height)
        },
        RecordMerge.Field("default_background", NoteMetaObject::defaultBackground) { meta, value -> meta.copy(defaultBackground = value) },
    ),
)

/** Merges the page defaults and branches of a note; [base] is null when there is no common version. */
fun mergeNoteMeta(base: NoteMetaObject?, local: NoteMetaObject, remote: NoteMetaObject, preferLocal: Boolean): NoteMerge<NoteMetaObject> {
    val conflicts = ArrayList<NoteConflict>()
    fun byId(meta: NoteMetaObject?) = meta?.branches.orEmpty().associateBy(BranchInfo::branchId)
    val b = byId(base)
    val l = byId(local)
    val r = byId(remote)
    val merged = mergeMap(b, l, r) { id, before, x, y ->
        val branch = branchMerge.merge(before, x, y, preferLocal)
        branch.conflicts.filter { it.field == BRANCH_NAME }.mapTo(conflicts) { NoteConflict.BranchName(id, it.kept as String, it.lost as String) }
        branch.value
    }
    if (merged.isEmpty() && l.isNotEmpty() && r.isNotEmpty()) return NoteMerge.ChangeFirst(LocalChange.AddBranch)
    // As for the elements of a page: one that stays although a side removed it is new for the order.
    val order = mergeOrderedList(b.keys.filter { it !in merged || (it in l && it in r) }, l.keys.toList(), r.keys.toList(), preferLocal)
    val defaults = defaultsMerge.merge(base, local, remote, preferLocal).value
    return NoteMerge.Merged(
        NoteObjectCodec.normalized(defaults.copy(branches = order.map(merged::getValue))),
        conflicts.sortedBy { (it as NoteConflict.BranchName).branchId },
    )
}

/** Merges two math workspaces as a whole; [base] is null when there is no common version. */
fun mergeNoteMath(base: NoteMathObject?, local: NoteMathObject, remote: NoteMathObject, preferLocal: Boolean): NoteMerge<NoteMathObject> {
    val merge = if (base == null) mergeValueWithoutBase(local, remote, preferLocal) else mergeValue(base, local, remote, preferLocal)
    return NoteMerge.Merged(merge.value, listOfNotNull(merge.conflict?.let { NoteConflict.MathWorkspace(it.lost) }))
}
