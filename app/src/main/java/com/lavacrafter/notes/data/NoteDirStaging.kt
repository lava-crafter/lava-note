// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Puts a whole note directory in place together with the row of its note, so a crash leaves either
 * no note or a complete one:
 *
 * 1. The files are written to a [StagedNoteDir] beside the notes, each fsynced, then a marker
 *    ([MARKER_NAME]) and every directory of the tree ([StagedNoteDir.seal]).
 * 2. Inside the Room transaction that inserts the row, [NoteDirAdoption.adopt] renames the staged
 *    directory to `notes/<id>` and [NoteDirAdoption.syncNotesRoot] fsyncs the notes root.
 * 3. After the commit, [NoteDirAdoption.finish] deletes the marker.
 *
 * A directory under `notes/` that still has the marker belongs to an operation that did not finish:
 * without a row it is removed, with one only the marker is ([removeLeftovers]). Only this process
 * writes these directories, and it registers each one before it exists, so a directory nobody here
 * owns is a leftover of a process that died.
 */
internal object NoteDirStaging {
    const val MARKER_NAME = "staged.pending"
    private const val TAG = "NoteDirStaging"

    /** Paths of directories operations of this process own, with how many own each (two can name the same `notes/<id>`). */
    private val live = ConcurrentHashMap<String, Int>()

    /** Held while deciding about, or moving, a directory that a leftover sweep could also take. */
    internal val lock = Any()

    /** Counts note directories registered by [registerAdoption], so a sweep sees one that came and went. */
    private val adoptions = AtomicLong()

    /** Roots whose entry in their parent this process has fsynced since they existed ([syncRoot]). */
    private val durableRoots = ConcurrentHashMap.newKeySet<String>()

    fun newDir(fileStore: NoteContentFileStore): StagedNoteDir {
        val dir = File(fileStore.noteStagingRoot(), UUID.randomUUID().toString()).absoluteFile
        register(dir)
        if (!dir.mkdirs()) {
            unregister(dir)
            throw IOException("Unable to create staging directory ${dir.path}")
        }
        return StagedNoteDir(dir)
    }

    internal fun register(dir: File) {
        live.merge(dir.absolutePath, 1, Int::plus)
    }

    internal fun unregister(dir: File) {
        live.computeIfPresent(dir.absolutePath) { _, owners -> if (owners <= 1) null else owners - 1 }
    }

    internal fun isLive(dir: File): Boolean = live.containsKey(dir.absolutePath)

    /** Registers `notes/<id>` for an operation about to put a directory there; see [removeLeftovers]. */
    internal fun registerAdoption(target: File) {
        register(target)
        adoptions.incrementAndGet()
    }

    /**
     * fsyncs [root] and, the first time in this process, its parent: `mkdirs` may just have created
     * [root], and its entry in the parent is not durable before that. Afterwards it exists until the
     * process ends, as nothing removes these roots.
     */
    internal fun syncRoot(root: File) {
        val path = root.absoluteFile
        val parent = path.parentFile?.takeUnless { path.path in durableRoots }
        syncDirectoriesDeepestFirst(listOfNotNull(path, parent))
        if (parent != null) durableRoots += path.path
    }

    /**
     * Removes what operations of dead processes left: staging directories, and note directories
     * with the marker and no row. A note directory with the marker and a row only loses the marker.
     * Returns how many directories were removed. Safe to call while operations run.
     */
    suspend fun removeLeftovers(fileStore: NoteContentFileStore, noteExists: suspend (Long) -> Boolean): Int {
        var removed = 0
        fileStore.noteStagingRoot().listFiles().orEmpty().forEach { dir ->
            synchronized(lock) {
                if (!isLive(dir) && deleteTree(dir)) removed += 1
            }
        }
        fileStore.noteDirectoryIds().forEach { noteId ->
            val dir = fileStore.noteDir(noteId).absoluteFile
            // The row is asked about before taking the lock, so the answer can be stale: a copy that
            // reuses the ID can put its directory in place, commit and let go of it with the marker
            // still there (its removal failed, or the check after a failed commit gave up). Such an
            // operation registers the directory before the rename. Registered before the check below
            // and live during it, it is skipped; gone before it, it ended before the query, which
            // then sees its row; registered after it, it changed [adoptions] since this read.
            val adoptionsBefore = adoptions.get()
            if (!File(dir, MARKER_NAME).exists() || isLive(dir)) return@forEach
            val exists = noteExists(noteId)
            synchronized(lock) {
                val marker = File(dir, MARKER_NAME)
                if (isLive(dir) || !marker.exists()) return@synchronized
                if (exists) {
                    StorageWriteProbe.bracket(StorageWriteKind.MARKER_CLEAR, marker) { marker.delete() }
                } else if (adoptions.get() != adoptionsBefore) {
                    Log.i(TAG, "Leaving note directory $noteId to the next sweep: a note directory was put in place meanwhile")
                } else {
                    Log.w(TAG, "Removing note directory $noteId of an operation that did not finish")
                    if (deleteTree(dir)) removed += 1
                }
            }
        }
        return removed
    }

    private fun deleteTree(dir: File): Boolean =
        StorageWriteProbe.bracket(StorageWriteKind.DELETE_TREE, dir) { dir.deleteRecursively() }
}

/** A note directory being written before its note row exists. [close] deletes it unless it was adopted. */
internal class StagedNoteDir(val dir: File) : Closeable {
    @Volatile
    internal var adopted = false

    private val unsynced = mutableListOf<File>()

    /** Writes [input] to [relativePath] below the directory; [seal] fsyncs it, with the other files. */
    fun writeFile(relativePath: String, input: InputStream, overwrite: Boolean = false) {
        val target = File(dir, relativePath)
        writeNewFile(target, input, overwrite)
        unsynced += target
    }

    /**
     * Call when every file is written: fsyncs the files [writeFile] wrote, writes the marker, then
     * fsyncs every directory of the tree, deepest first. [directoriesSynced] says the files and
     * directories below are already durable (a copy made them so), and only the marker's directory is.
     */
    fun seal(directoriesSynced: Boolean = false) {
        syncFilesConcurrently(unsynced)
        unsynced.clear()
        val marker = File(dir, NoteDirStaging.MARKER_NAME)
        StorageWriteProbe.bracket(StorageWriteKind.MARKER_WRITE, marker, fsyncs = 1) {
            java.io.FileOutputStream(marker).use { it.fd.sync() }
        }
        if (directoriesSynced) syncDirectoriesDeepestFirst(listOf(dir))
        else syncDirectoriesConcurrently(dir.walkTopDown().filter { it.isDirectory }.toList())
    }

    override fun close() {
        if (adopted) return
        try {
            synchronized(NoteDirStaging.lock) {
                StorageWriteProbe.bracket(StorageWriteKind.DELETE_TREE, dir) { dir.deleteRecursively() }
            }
        } finally {
            NoteDirStaging.unregister(dir)
        }
    }
}

/**
 * The note directories one Room transaction puts in place. Call [claim] or [adopt] for every note the
 * transaction inserts and [syncNotesRoot] before it commits; then [finish] after the commit, or
 * [rollback] when it failed.
 */
internal class NoteDirAdoption(
    private val fileStore: NoteContentFileStore,
    /** Throws when the transaction is no longer wanted; asked before each note. */
    private val ensureWanted: () -> Unit = {},
) {
    private val adopted = linkedMapOf<Long, File>()

    /**
     * Makes sure nothing is at `notes/<noteId>`, for a note the transaction inserts. A directory there
     * was left by a crash: row IDs of a rolled-back insert are handed out again. It is moved to
     * [NoteContentFileStore.noteOrphansRoot] rather than becoming part of the new note.
     */
    fun claim(noteId: Long) {
        ensureWanted()
        val target = fileStore.noteDir(noteId).absoluteFile
        synchronized(NoteDirStaging.lock) {
            if (!target.exists()) return
            val orphansRoot = fileStore.noteOrphansRoot().absoluteFile.apply { mkdirs() }
            val stamp = System.currentTimeMillis()
            var moved = File(orphansRoot, "$noteId-$stamp")
            var suffix = 1
            while (moved.exists()) moved = File(orphansRoot, "$noteId-$stamp-${suffix++}")
            if (!target.renameTo(moved)) {
                if (target.exists()) throw IOException("Unable to move aside ${target.path}, which a new note needs")
                return
            }
            Log.w(TAG, "Moved files found at the new note $noteId's directory to ${moved.path}")
            fsyncDirectory(target.parentFile!!)
            NoteDirStaging.syncRoot(orphansRoot)
        }
    }

    /** Claims `notes/<noteId>` and renames [staged] to it. The rename is durable after [syncNotesRoot]. */
    fun adopt(staged: StagedNoteDir, noteId: Long) {
        claim(noteId)
        val target = fileStore.noteDir(noteId).absoluteFile
        NoteDirStaging.registerAdoption(target)
        synchronized(NoteDirStaging.lock) {
            fileStore.notesRootDir().mkdirs()
            var renamed = false
            try {
                StorageWriteProbe.bracket(StorageWriteKind.NOTE_DIR_ADOPT, target) { renamed = staged.dir.renameTo(target) }
            } finally {
                // Recorded however the call ends, so a rollback finds the directory once it moved.
                if (renamed) {
                    staged.adopted = true
                    NoteDirStaging.unregister(staged.dir)
                    adopted[noteId] = target
                } else {
                    NoteDirStaging.unregister(target)
                }
            }
            if (!renamed) throw IOException("Unable to move ${staged.dir.path} to ${target.path}")
        }
    }

    /**
     * fsyncs the notes root, so every [adopt] survives a power cut, and its parent when [adopt] may
     * have created it ([NoteDirStaging.syncRoot]). Call before the transaction commits.
     */
    fun syncNotesRoot() {
        if (adopted.isEmpty()) return
        NoteDirStaging.syncRoot(fileStore.notesRootDir())
    }

    /** After the commit: deletes the markers. A marker that stays is removed by the next leftover sweep. */
    fun finish() {
        adopted.values.forEach { target ->
            val marker = File(target, NoteDirStaging.MARKER_NAME)
            try {
                StorageWriteProbe.bracket(StorageWriteKind.MARKER_CLEAR, marker) {
                    if (!marker.delete() && marker.exists()) Log.w(TAG, "Unable to delete ${marker.path}")
                }
            } finally {
                NoteDirStaging.unregister(target)
            }
        }
        adopted.clear()
    }

    /** The notes [adopt] put in place and [finish], [rollback] or [abandon] has not settled yet. */
    internal val adoptedNoteIds: Set<Long> get() = adopted.keys.toSet()

    /** Gives up the adopted directories without touching them; their markers leave them to the next leftover sweep. */
    internal fun abandon() {
        adopted.values.forEach(NoteDirStaging::unregister)
        adopted.clear()
    }

    /**
     * Deletes the adopted directories. Only inside the failing transaction, before it ends: once it has
     * rolled back, SQLite can hand the same IDs to another note, whose directory this would then delete.
     */
    fun rollback(): Throwable? {
        var failure: Throwable? = null
        adopted.values.forEach { target ->
            try {
                synchronized(NoteDirStaging.lock) {
                    val deleted = StorageWriteProbe.bracket(StorageWriteKind.DELETE_TREE, target) { target.deleteRecursively() }
                    if (!deleted) throw IOException("Unable to remove ${target.path}")
                }
            } catch (error: Exception) {
                failure?.addSuppressed(error) ?: run { failure = error }
            } finally {
                NoteDirStaging.unregister(target)
            }
        }
        adopted.clear()
        return failure
    }

    private companion object {
        const val TAG = "NoteDirAdoption"
    }
}

/**
 * Runs [block] in a library transaction ([LibraryStore.transaction]) that puts note directories in
 * place through the [NoteDirAdoption] it gets, fsyncs the notes root before the commit and finishes the adoption
 * after it. When the transaction fails before its commit ([block] or a change listener threw), the adopted
 * directories are deleted while it still holds the write lock ([LibraryTransaction.onFailureBeforeCommit]),
 * so no other note can have been given their IDs yet. A cancelled caller waits until the transaction has
 * ended: Room would let it go on at once, while the block still puts directories in place. The
 * transaction then fails at the next note, or at the latest before the commit. When the commit itself
 * fails, the adoption finishes if every adopted row is there, and otherwise the
 * directories keep their markers for the leftover sweep: deleting them by ID could hit another note
 * that was given a rolled-back ID.
 */
internal suspend fun <T> AppDatabase.withNoteDirAdoption(
    fileStore: NoteContentFileStore,
    block: suspend (LibraryTransaction, NoteDirAdoption) -> T,
): T {
    val caller = currentCoroutineContext()
    return withContext(NonCancellable) {
        val adoption = NoteDirAdoption(fileStore) { caller.ensureActive() }
        val result = try {
            libraryStore.transaction { library ->
                library.onFailureBeforeCommit { failure -> adoption.rollback()?.let(failure::addSuppressed) }
                block(library, adoption).also {
                    adoption.syncNotesRoot()
                    caller.ensureActive()
                }
            }
        } catch (failure: Throwable) {
            val adopted = adoption.adoptedNoteIds
            if (adopted.isNotEmpty()) {
                val committed = try {
                    adopted.all { noteDao().getNoteById(it) != null }
                } catch (error: Exception) {
                    failure.addSuppressed(error)
                    false
                }
                if (committed) adoption.finish() else adoption.abandon()
            }
            throw failure
        }
        adoption.finish()
        result
    }
}
