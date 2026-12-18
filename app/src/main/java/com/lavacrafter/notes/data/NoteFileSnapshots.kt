// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.os.SystemClock
import android.util.Log
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * A note's files as they stood at one moment.
 *
 * In the app [NoteContentRepository] implements this: it captures the files while it holds the
 * note's lock, so no write of that note is half done in the capture, and does everything slow
 * (packing, copying) after releasing it.
 */
interface NoteFileSnapshots {
    /**
     * Copies [sourceNoteId]'s files into [targetDir], each file and directory fsynced. The library
     * passes a [StagedNoteDir], which no note owns yet. `quarantine/` is not copied: it records the
     * source note's damage, not content of the copy. Throws when strokes of the source cannot be
     * saved: the copy would lack them for good. With [asOnDisk] it copies what is on disk without saving
     * them first: before a recovery that has to happen before they can be saved.
     */
    suspend fun copyNoteFilesTo(sourceNoteId: Long, targetDir: File, asOnDisk: Boolean = false)

    /**
     * Captures [noteId]'s files, including `quarantine/`, and runs [read] on the capture after the
     * note is free again. Returns null without calling [read] when the note has no directory. The
     * capture is released when [read] returns.
     */
    suspend fun <T> readFrozenNoteFiles(noteId: Long, read: suspend (FrozenNoteFiles) -> T): T?

    /** Tries to write strokes that are only in memory. False when some still are: a capture would not have them. */
    suspend fun trySaveStrokes(noteId: Long): Boolean = true

    companion object {
        /**
         * Captures without any lock. Only correct when nothing else in the process writes these
         * notes: tests, or a process with no [NoteContentRepository]. The app passes the repository.
         */
        fun unguarded(fileStore: NoteContentFileStore): NoteFileSnapshots = UnguardedNoteFileSnapshots(fileStore)
    }
}

/**
 * A captured note directory. Every entry reads the bytes the file had when it was captured, however
 * the note has been written since. Close it to release the open files and the scratch directory.
 */
class FrozenNoteFiles internal constructor(internal val scratch: File) : Closeable {
    /** [path] is relative to the note directory, with `/` separators. */
    sealed class Entry(val path: String) {
        /** A directory with nothing in it; others are implied by their files. */
        class EmptyDirectory internal constructor(path: String) : Entry(path)

        /** Copied into the scratch directory while the note was locked. */
        class Copied internal constructor(path: String, internal val file: File) : Entry(path)

        /**
         * Held open while the note was locked. Writers only ever replace or delete such a file, so
         * the open descriptor keeps the captured bytes; [original] is where it lived then.
         */
        class Held internal constructor(path: String, val original: File, internal val stream: FileInputStream) : Entry(path)
    }

    private val mutableEntries = mutableListOf<Entry>()

    /**
     * Without the page store's kept previous versions, which are for recovery on this device, except
     * where the current file is missing or damaged. Finding that out reads the file, so it waits
     * for the first use, when the note is no longer locked.
     */
    val entries: List<Entry> by lazy {
        val byPath = mutableEntries.associateBy(Entry::path)
        mutableEntries.filterNot { entry ->
            entry.path.endsWith(PREVIOUS_FILE_SUFFIX) &&
                byPath[entry.path.removeSuffix(PREVIOUS_FILE_SUFFIX)]?.let { current -> isWholeSnapshot { open(current) } } == true
        }
    }

    internal fun add(entry: Entry) {
        mutableEntries += entry
    }

    /** The captured bytes of a file entry. A held file can be read more than once. */
    fun open(entry: Entry): InputStream = when (entry) {
        is Entry.Copied -> FileInputStream(entry.file)
        is Entry.Held -> {
            entry.stream.channel.position(0)
            object : java.io.FilterInputStream(entry.stream) {
                // The descriptor belongs to the capture, which closes it.
                override fun close() = Unit
            }
        }
        is Entry.EmptyDirectory -> throw IllegalArgumentException("${entry.path} is a directory")
    }

    override fun close() {
        var failure: Throwable? = null
        mutableEntries.filterIsInstance<Entry.Held>().forEach { held ->
            try {
                held.stream.close()
            } catch (error: IOException) {
                failure?.addSuppressed(error) ?: run { failure = error }
            }
        }
        NoteFileFreezer.discardScratch(scratch)
        failure?.let { throw it }
    }
}

private class UnguardedNoteFileSnapshots(private val fileStore: NoteContentFileStore) : NoteFileSnapshots {
    private val freezer = NoteFileFreezer(fileStore)

    override suspend fun copyNoteFilesTo(sourceNoteId: Long, targetDir: File, asOnDisk: Boolean) {
        fileStore.copyNoteFilesTo(sourceNoteId, targetDir)
    }

    override suspend fun <T> readFrozenNoteFiles(noteId: Long, read: suspend (FrozenNoteFiles) -> T): T? =
        freezer.freeze(noteId, NoteFileFreezer.Scope.BACKUP)?.use { read(it) }
}

/**
 * Captures a note directory. The caller must keep every writer of the note out while [freeze]
 * runs; after that the capture no longer changes, whatever the note's writers do:
 *
 * - Files that are only ever replaced by a rename or deleted (every snapshot the stores write
 *   through [RecoverableCompressedSnapshotStore] or `AtomicFile`, the preview, the immutable PDF
 *   and image assets) are opened and held. A writer installs a new inode and the held descriptor
 *   keeps the old one; asset garbage collection unlinks a file, which the descriptor also outlives.
 *   This needs no hard links, which Android does not allow apps to create (link() fails with EACCES).
 * - Everything else is copied into a scratch directory: operation logs (appended and truncated in
 *   place), markers, `.new`/`.bak`/`.tmp` leftovers (AtomicFile truncates a leftover `.new` when it
 *   next writes), quarantine entries and any file this list does not know. Copying is always
 *   correct; holding is only an optimization, so an unknown file is copied.
 * - Import staging files (`pdf/import-*.tmp`, `images/import-*.tmp`) are left out: they
 *   change outside the lock and nothing references them.
 *
 * The lock is therefore held for opening files and copying the small logs, not for reading the
 * snapshots and assets, whose size grows with the note.
 *
 * Recovery files are kept on purpose: a capture taken under the lock is the same state a crash
 * at that moment would leave, and the note's own recovery (marker replay, `.new` restore,
 * committed transactions) has to see it the same way after a restore.
 */
internal class NoteFileFreezer(
    private val fileStore: NoteContentFileStore,
    private val maxHeldFiles: Int = MAX_HELD_FILES,
    /** Tests only: runs before each file is captured. */
    private val beforeCapture: (File) -> Unit = {},
) {
    enum class Scope {
        /**
         * Everything but branches' `legacy_retired/`, including `quarantine/`: a backup is the only
         * copy left after a restore.
         */
        BACKUP,

        /** Leaves out `quarantine/`, which belongs to the source note, and branches' `legacy_retired/`. */
        COPY,
    }

    /**
     * Captures [noteId]'s directory. Null when the note has no directory, including when it was
     * deleted while it was captured (permanent deletion does not take the note's lock). Throws
     * when a file of a note that still exists cannot be captured: a partial capture must not be
     * used. The caller closes the result.
     */
    fun freeze(noteId: Long, scope: Scope): FrozenNoteFiles? {
        val source = fileStore.noteDir(noteId)
        if (!source.isDirectory) return null
        val frozen = FrozenNoteFiles(newScratchDir())
        return try {
            freezeExisting(noteId, source, frozen, scope)
            frozen
        } catch (failure: Throwable) {
            runCatching { frozen.close() }.exceptionOrNull()?.let(failure::addSuppressed)
            if (failure !is IOException || source.exists()) throw failure
            Log.w(TAG, "Note $noteId was deleted while it was captured; treated as absent", failure)
            null
        }
    }

    /** `listFiles` is null on an I/O error, not only for a non-directory; never read that as empty. */
    private fun File.children(): List<File> =
        (listFiles() ?: throw IOException("Unable to list $path")).sortedBy { it.name }

    private fun freezeExisting(noteId: Long, source: File, frozen: FrozenNoteFiles, scope: Scope) {
        val startedAt = SystemClock.elapsedRealtime()
        val scratch = frozen.scratch
        var held = 0
        var copied = 0
        var copiedBytes = 0L

        fun capture(file: File, relative: List<String>) {
            val path = relative.joinToString("/")
            if (file.isDirectory) {
                // A branch's retired legacy files are a fallback on this device only (see
                // [NoteContentFileStore.branchLegacyRetiredDir]): neither backups nor copies take them.
                if (relative.size == 3 && relative.first() == "branches" && relative.last() == NoteContentFileStore.LEGACY_RETIRED_DIR) return
                val children = file.children()
                if (children.isEmpty()) frozen.add(FrozenNoteFiles.Entry.EmptyDirectory(path))
                children.forEach { capture(it, relative + it.name) }
                return
            }
            // An import's staging file is written and deleted outside the note lock and
            // nothing references it; capturing it could copy half a file or see it vanish.
            if (relative.size == 2 && relative.first() in NoteContentFileStore.IMMUTABLE_ASSET_DIRECTORY_NAMES &&
                ImportStaging.isStagingFileName(relative.last())
            ) return
            // Exists only until the operation that put the note in place finishes; never content.
            if (relative.size == 1 && relative.single() == NoteDirStaging.MARKER_NAME) return
            beforeCapture(file)
            if (!file.isFile) throw IOException("Note file vanished while it was captured: ${file.path}")
            if (held < maxHeldFiles && isReplacedOnlyByRename(relative)) {
                frozen.add(FrozenNoteFiles.Entry.Held(path, file, FileInputStream(file)))
                held += 1
            } else {
                // Beyond the cap, copying keeps the number of open descriptors bounded.
                val target = File(scratch, relative.joinToString(File.separator))
                target.parentFile?.mkdirs()
                file.copyTo(target, overwrite = false)
                frozen.add(FrozenNoteFiles.Entry.Copied(path, target))
                copied += 1
                copiedBytes += target.length()
            }
        }

        source.children().forEach { child ->
            if (scope == Scope.COPY && child.name == QUARANTINE_DIR) return@forEach
            capture(child, listOf(child.name))
        }
        val millis = SystemClock.elapsedRealtime() - startedAt
        if (held >= maxHeldFiles) {
            Log.w(TAG, "noteFreeze noteId=$noteId held the maximum of $maxHeldFiles files; copied=$copied bytes=$copiedBytes millis=$millis")
        } else if (com.lavacrafter.notes.BuildConfig.DEBUG) {
            Log.d(TAG, "noteFreeze noteId=$noteId held=$held copied=$copied bytes=$copiedBytes millis=$millis")
        }
    }

    /**
     * A new, empty scratch directory. Ones a crashed process left behind are removed once they are
     * a day old; the age keeps this from touching a live capture of another process sharing the
     * root (test JVMs do; the app has one process).
     */
    private fun newScratchDir(): File {
        val root = fileStore.frozenNotesRoot()
        val scratch = synchronized(active) {
            val staleBefore = System.currentTimeMillis() - STALE_AFTER_MILLIS
            root.listFiles().orEmpty()
                .filter { it.absolutePath !in active && it.lastModified() < staleBefore }
                .forEach { it.deleteRecursively() }
            File(root, UUID.randomUUID().toString()).also { active += it.absolutePath }
        }
        if (!scratch.mkdirs()) {
            synchronized(active) { active -= scratch.absolutePath }
            throw IOException("Unable to create ${scratch.path}")
        }
        return scratch
    }

    internal companion object {
        private const val TAG = "NoteFileFreezer"
        const val QUARANTINE_DIR = "quarantine"
        private const val STALE_AFTER_MILLIS = 24L * 60 * 60 * 1000

        /** Open descriptors one capture may hold; Android allows an app tens of thousands. */
        const val MAX_HELD_FILES = 2_000

        /** Scratch directories in use by this process; any other one under the root is stale. */
        private val active = mutableSetOf<String>()

        internal fun discardScratch(scratch: File) {
            try {
                if (scratch.exists() && !scratch.deleteRecursively()) {
                    Log.w(TAG, "Unable to delete frozen note files ${scratch.path}")
                }
            } finally {
                synchronized(active) { active -= scratch.absolutePath }
            }
        }

        /** Files every writer replaces with a rename or deletes, never opens for writing in place. */
        private val SNAPSHOT_NAMES = setOf(
            "branches.bin",
            "page_id_allocator.bin",
            "page_defaults.bin",
            "preview.png",
            "math_snapshot.bin",
            "snapshot.bin",
            "page_content.bin",
            "image_objects.bin",
            "note_math_embeds.bin",
            "manifest.bin",
            "strokes.snapshot",
            "objects.bin",
            "math.bin",
            // Kept by a rename. manifest.bin.prev is written in place.
            "strokes.snapshot.prev",
            "objects.bin.prev",
            "math.bin.prev",
        )

        /** [relative] is the path below the note directory, one element per segment. */
        fun isReplacedOnlyByRename(relative: List<String>): Boolean {
            val top = relative.first()
            val name = relative.last()
            return when {
                top == QUARANTINE_DIR -> false
                top in NoteContentFileStore.IMMUTABLE_ASSET_DIRECTORY_NAMES -> File(name).isImmutableNoteAssetFile()
                name in SNAPSHOT_NAMES -> true
                // page_transactions/<sequence>.bin, written through the snapshot store.
                relative.size >= 2 && relative[relative.size - 2] == "page_transactions" &&
                    name.removeSuffix(".bin").toLongOrNull() != null -> true
                else -> false
            }
        }
    }
}
