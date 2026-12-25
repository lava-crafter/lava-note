// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.FolderEntity

data class BrowserNote(
    val id: String,
    val title: String,
    val folderId: Long?,
    val previewPath: String? = null,
    val previewRevision: Long? = null,
    /** Width to height of the first page, for a cover without a preview. */
    val pageRatio: Float = 0.707f,
)

internal class NoteBrowserModel(folders: List<FolderEntity>, notes: List<BrowserNote>) {
    private val hierarchy = FolderHierarchy(folders)
    val tree = hierarchy.orderedTree().filter { hierarchy.isActiveLocation(it.folder.id) }
    val notes = notes.filter { hierarchy.isActiveLocation(it.folderId) }
        .sortedWith(compareBy(NaturalNameOrder, BrowserNote::title).thenBy(NaturalNameOrder, BrowserNote::id))

    fun ancestors(noteId: String?): Set<Long> = notes.firstOrNull { it.id == noteId }?.folderId?.let { id ->
        (hierarchy.ancestors(id).map { it.id } + id).toSet()
    }.orEmpty()

    fun folderAncestors(id: Long): List<Long> = hierarchy.ancestors(id).map { it.id }

    fun path(note: BrowserNote): String = note.folderId?.let(::folderPath).orEmpty()

    fun folderParentPath(id: Long): String = hierarchy.ancestors(id).joinToString(" / ") { it.name }

    fun folderPath(id: Long): String =
        (hierarchy.ancestors(id).map { it.name } + listOfNotNull(hierarchy.folder(id)?.name)).joinToString(" / ")

    fun recent(ids: List<Long>): List<BrowserNote> {
        val byId = notes.associateBy { it.id }
        return ids.distinct().mapNotNull { byId[it.toString()] }.take(8)
    }

    fun search(query: String): List<BrowserNote> = notes.filter { it.title.contains(query.trim(), ignoreCase = true) }
}

internal fun updatedRecentNoteIds(ids: List<Long>, noteId: Long): List<Long> =
    (listOf(noteId) + ids).filter { it > 0 }.distinct().take(RECENT_OPENED_HISTORY_LIMIT)
