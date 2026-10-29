package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.FolderEntity

data class BrowserNote(val id: String, val title: String, val folderId: Long?)

internal class NoteBrowserModel(folders: List<FolderEntity>, notes: List<BrowserNote>) {
    private val hierarchy = FolderHierarchy(folders)
    val tree = hierarchy.orderedTree().filter { hierarchy.isActiveLocation(it.folder.id) }
    val notes = notes.filter { hierarchy.isActiveLocation(it.folderId) }
        .sortedWith(compareBy<BrowserNote, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id })

    fun ancestors(noteId: String?): Set<Long> = notes.firstOrNull { it.id == noteId }?.folderId?.let { id ->
        (hierarchy.ancestors(id).map { it.id } + id).toSet()
    }.orEmpty()

    fun path(note: BrowserNote): String = note.folderId?.let { id ->
        (hierarchy.ancestors(id).map { it.name } + listOfNotNull(hierarchy.folder(id)?.name)).joinToString(" / ")
    }.orEmpty()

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
    (listOf(noteId) + ids).filter { it > 0 }.distinct().take(20)
