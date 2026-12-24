// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.withTransaction
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * The one way app code writes the note library, the `folders` and `notes` tables. Every write runs in
 * [transaction], which records each row it changes and, before the transaction commits, hands the net
 * changes to the listeners added with [addChangeListener].
 *
 * Unlike [com.lavacrafter.notes.data.tasks.RoomTaskStore.transaction], the block does not get a copy of
 * the whole library to return changed: rows have local auto-generated IDs that copies and restores need
 * inside the same transaction (to put the note's directory in place, or as a child folder's parent), so
 * each write goes to Room at once and only its before and after images are kept. For the rows a
 * transaction touches, [LibraryChanges] is what comparing a snapshot before and after would give.
 *
 * One instance per database: [AppDatabase.libraryStore].
 */
class LibraryStore internal constructor(private val database: AppDatabase) {
    private val dao = database.noteDao()
    private val listeners = CopyOnWriteArrayList<LibraryChangeListener>()

    /**
     * Adds [listener] for every later transaction that changed something. It runs inside the transaction,
     * before the commit, so whatever it writes to the database commits with the change, and a failure
     * rolls the whole write back. Close the returned handle to remove it.
     */
    fun addChangeListener(listener: LibraryChangeListener): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    /**
     * Runs [block] in one Room transaction; the library rows it writes through its [LibraryTransaction]
     * commit together with anything else the block writes. A call inside another [transaction] of this
     * store shares the outer one's [LibraryTransaction], so listeners hear once, from the outermost call,
     * and its [LibraryTransaction.onFailureBeforeCommit] actions run when the outermost one fails.
     */
    suspend fun <T> transaction(block: suspend (LibraryTransaction) -> T): T {
        val outer = currentCoroutineContext()[ActiveLibraryTransaction]?.takeIf { it.store === this }
        return database.withTransaction {
            if (outer != null) return@withTransaction block(outer.transaction)
            val transaction = LibraryTransaction(dao)
            try {
                withContext(ActiveLibraryTransaction(this, transaction)) {
                    try {
                        val result = block(transaction)
                        val changes = transaction.changes()
                        if (!changes.isEmpty) listeners.forEach { it.onLibraryChanged(changes) }
                        result
                    } catch (failure: Throwable) {
                        transaction.failedBeforeCommit(failure)
                        throw failure
                    }
                }
            } catch (failure: Throwable) {
                // withContext itself throws when the caller was cancelled while the block ran to its end.
                // After a failure inside nothing is left to run here.
                transaction.failedBeforeCommit(failure)
                throw failure
            }
        }
    }

    private class ActiveLibraryTransaction(
        val store: LibraryStore,
        val transaction: LibraryTransaction,
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ActiveLibraryTransaction>
    }
}

/** Hears the library changes of each transaction before it commits; see [LibraryStore.addChangeListener]. */
fun interface LibraryChangeListener {
    suspend fun onLibraryChanged(changes: LibraryChanges)
}

/** A row as it was before the transaction ([before], null when inserted) and after it ([after], null when deleted). */
data class RowChange<T : Any>(val before: T?, val after: T?)

/** The net library changes of one transaction, by local ID; a row that ends as it started is not listed. */
data class LibraryChanges(
    val folders: Map<Long, RowChange<FolderEntity>>,
    val notes: Map<Long, RowChange<NoteEntity>>,
) {
    val isEmpty: Boolean get() = folders.isEmpty() && notes.isEmpty()
}

/**
 * The writes of one [LibraryStore.transaction]. Each goes to the database at once, so reads through
 * [NoteDao] in the same transaction see it; reads need nothing from here.
 */
class LibraryTransaction internal constructor(private val dao: NoteDao) {
    private val folders = linkedMapOf<Long, RowChange<FolderEntity>>()
    private val notes = linkedMapOf<Long, RowChange<NoteEntity>>()
    private val failureActions = mutableListOf<(Throwable) -> Unit>()

    /**
     * Runs [action] with the failure if the transaction fails before it commits: the block or a change
     * listener threw. It runs before Room rolls back, while the transaction still holds the write lock,
     * so it can undo work outside the database that is keyed by IDs this transaction was given: no other
     * transaction can be given them yet. It does not run when the commit itself fails. A failure of
     * [action] is added to the transaction's failure as suppressed.
     */
    fun onFailureBeforeCommit(action: (Throwable) -> Unit) {
        failureActions += action
    }

    internal fun failedBeforeCommit(failure: Throwable) {
        failureActions.forEach { action ->
            try {
                action(failure)
            } catch (error: Throwable) {
                failure.addSuppressed(error)
            }
        }
        failureActions.clear()
    }

    /** Inserts [folder] and returns its local ID. Never replaces: a clash on the unique uuid fails. */
    suspend fun insertFolder(folder: FolderEntity): Long {
        val id = dao.insertFolder(folder)
        record(folders, id, null, folder.copy(id = id))
        return id
    }

    /** The local ID of the active root folder named [name], inserted when there is none. */
    suspend fun ensureRootFolder(name: String): Long =
        dao.getRootFolderByName(name)?.id ?: insertFolder(FolderEntity(name = name))

    /** Writes [folder] over the row with its ID; nothing happens when the row is missing or already equal. */
    suspend fun updateFolder(folder: FolderEntity) {
        val current = dao.getFolderById(folder.id) ?: return
        if (current == folder) return
        dao.updateFolder(folder)
        record(folders, folder.id, current, folder)
    }

    /**
     * Deletes the folders with [ids]. Notes still in them are kept with no folder (the foreign key sets
     * `folderId` to null); they are recorded as changed too.
     */
    suspend fun deleteFolders(ids: List<Long>) {
        if (ids.isEmpty()) return
        val current = dao.getFoldersByIds(ids)
        if (current.isEmpty()) return
        val orphaned = dao.getNotesInFolders(current.map { it.id })
        dao.deleteFoldersByIds(ids)
        current.forEach { record(folders, it.id, it, null) }
        if (orphaned.isNotEmpty()) {
            val after = dao.getNotesByIds(orphaned.map { it.id }).associateBy { it.id }
            orphaned.forEach { record(notes, it.id, it, after[it.id]) }
        }
    }

    /** Inserts [note] and returns its local ID. Never replaces: a clash on the unique uuid fails. */
    suspend fun insertNote(note: NoteEntity): Long {
        val id = dao.insertNote(note)
        record(notes, id, null, note.copy(id = id))
        return id
    }

    /** Writes [note] over the row with its ID; nothing happens when the row is missing or already equal. */
    suspend fun updateNote(note: NoteEntity) {
        val current = dao.getNoteById(note.id) ?: return
        if (current == note) return
        dao.updateNote(note)
        record(notes, note.id, current, note)
    }

    /** Deletes the notes with [ids]. */
    suspend fun deleteNotes(ids: List<Long>) {
        if (ids.isEmpty()) return
        val current = dao.getNotesByIds(ids)
        if (current.isEmpty()) return
        dao.deleteNotesByIds(ids)
        current.forEach { record(notes, it.id, it, null) }
    }

    /** Publishes or clears the note's preview ([NoteDao.publishPreview]), which also bumps its preview revision. */
    suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
        val current = dao.getNoteById(noteId) ?: return
        dao.publishPreview(noteId, result)
        val after = dao.getNoteById(noteId) ?: return
        if (after != current) record(notes, noteId, current, after)
    }

    internal fun changes(): LibraryChanges = LibraryChanges(
        folders = folders.filterValues { it.before != it.after },
        notes = notes.filterValues { it.before != it.after },
    )

    private fun <T : Any> record(rows: MutableMap<Long, RowChange<T>>, id: Long, before: T?, after: T?) {
        rows[id] = rows[id]?.copy(after = after) ?: RowChange(before, after)
    }
}
