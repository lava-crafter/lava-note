// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

// A page and the list it is in are separate objects, merged separately: the list can lose a page that was
// drawn on elsewhere, or name one that has not arrived. These bring the two together before a list is stored.

/**
 * The [list] to store. While [missing] is not empty it must not be stored: the content of those pages is not
 * here, or is another page of the same ID, and the next scan would take them for deleted.
 */
data class PageListReconcile(val list: PageListObject, val missing: Set<PageListEntry>)

/**
 * Makes [list] agree with the pages: without the [deleted] ones, and with all that are [held], which are the pages
 * with content here that the peer did not delete in this version. A page [list] lacks goes after the page it followed in
 * [previous], the list before; one that was not there either goes to the end. No page may be both held and deleted.
 */
fun reconcilePageList(list: PageListObject, previous: PageListObject, held: Set<PageListEntry>, deleted: Set<Long>): PageListReconcile {
    val kept = list.pages.filter { it.pageId !in deleted }
    val listed = kept.mapTo(HashSet(), PageListEntry::pageId)
    val lacking = held.filter { it.pageId !in listed }.sortedWith(compareBy(PageListEntry::createdAt, PageListEntry::pageId))
    val pages = putBack(kept, previous.pages, lacking)
    return PageListReconcile(list.copy(pages = pages), pages.filterTo(LinkedHashSet()) { it !in held })
}

/** [meta] with the branches of [previous] that it lacks but that still have pages ([withPages]), where they were. */
fun reconcileBranches(meta: NoteMetaObject, previous: NoteMetaObject, withPages: Set<String>): NoteMetaObject {
    val listed = meta.branches.mapTo(HashSet(), BranchInfo::branchId)
    val lacking = previous.branches.filter { it.branchId in withPages && it.branchId !in listed }
    return meta.copy(branches = putBack(meta.branches, previous.branches, lacking))
}

/** Adds [lacking] to [list], each after the nearest element before it in [previous] that is there. */
private fun <T> putBack(list: List<T>, previous: List<T>, lacking: List<T>): List<T> {
    if (lacking.isEmpty()) return list
    val present = list.toHashSet()
    val rest = LinkedHashSet(lacking)
    val atFront = ArrayList<T>()
    val after = HashMap<T, MutableList<T>>()
    var run: MutableList<T> = atFront
    for (element in previous) {
        if (element in present) run = after.getOrPut(element) { ArrayList() } else if (rest.remove(element)) run += element
    }
    return atFront + list.flatMap { listOf(it) + after[it].orEmpty() } + rest
}
