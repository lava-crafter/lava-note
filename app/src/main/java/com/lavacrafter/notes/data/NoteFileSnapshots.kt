package com.lavacrafter.notes.data

import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A note's files as they stood at one moment (#141 PR4, A7).
 *
 * In the app [NoteContentRepository] implements this: it captures the files while it holds the
 * note's lock, so no write of that note is half done in the capture, and does everything slow
 * (packing, copying) after releasing it.
 */
interface NoteFileSnapshots {
    /**
     * Copies [sourceNoteId]'s files into [targetNoteId]'s directory. The copy owns all its files
     * except the immutable PDF and image assets, which may be hard links. `quarantine/` is not
     * copied: it records the source note's damage, not content of the copy.
     */
    suspend fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long)

    /**
     * Captures [noteId]'s files, including `quarantine/`, and runs [read] on the captured
     * directory after the note is free again. Returns null without calling [read] when the note
     * has no directory. The captured directory is deleted when [read] returns.
     */
    suspend fun <T> readFrozenNoteFiles(noteId: Long, read: suspend (File) -> T): T?

    companion object {
        /**
         * Captures without any lock. Only correct when nothing else in the process writes these
         * notes: tests, or a process with no [NoteContentRepository]. The app passes the repository.
         */
        fun unguarded(fileStore: NoteContentFileStore): NoteFileSnapshots = UnguardedNoteFileSnapshots(fileStore)
    }
}

private class UnguardedNoteFileSnapshots(private val fileStore: NoteContentFileStore) : NoteFileSnapshots {
    private val freezer = NoteFileFreezer(fileStore)

    override suspend fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        fileStore.copyNoteFiles(sourceNoteId, targetNoteId)
    }

    override suspend fun <T> readFrozenNoteFiles(noteId: Long, read: suspend (File) -> T): T? {
        val frozen = freezer.newFrozenDir()
        try {
            if (freezer.freeze(noteId, frozen, NoteFileFreezer.Scope.BACKUP) == null) return null
            return read(frozen)
        } finally {
            freezer.discard(frozen)
        }
    }
}

/**
 * Captures a note directory into a scratch directory beside `notes/`. The caller must keep every
 * writer of the note out while [freeze] runs; after that the capture no longer changes, whatever
 * the note's writers do:
 *
 * - Files that are only ever replaced by a rename (every snapshot the stores write through
 *   [RecoverableCompressedSnapshotStore] or `AtomicFile`, the preview) and the immutable PDF and
 *   image assets are hard-linked. A writer replaces such a file with a new inode and leaves the
 *   linked one alone.
 * - Everything else is copied: operation logs (appended and truncated in place), markers,
 *   `.new`/`.bak`/`.tmp` leftovers (AtomicFile truncates a leftover `.new` when it next writes),
 *   quarantine entries and any file this list does not know. Copying is always correct; linking
 *   is only an optimization, so an unknown file is copied.
 *
 * Recovery files are kept on purpose: a capture taken under the lock is the same state a crash
 * at that moment would leave, and the note's own recovery (marker replay, `.new` restore,
 * committed transactions) has to see it the same way after a restore.
 */
internal class NoteFileFreezer(
    private val fileStore: NoteContentFileStore,
    private val linkOrCopy: (File, File) -> AssetCopyMode = ::linkOrCopyImmutableAsset,
) {
    enum class Scope {
        /** Everything, including `quarantine/`: a backup is the only copy left after a restore. */
        BACKUP,

        /** Leaves out `quarantine/`, which belongs to the source note. */
        COPY,
    }

    data class Stats(val linked: Int, val copied: Int, val linkFallbacks: Int)

    /**
     * A new, empty scratch directory. Ones a crashed process left behind are removed once they are
     * a day old; the age keeps this from touching a live capture of another process sharing the
     * root (test JVMs do; the app has one process).
     */
    fun newFrozenDir(): File {
        val root = fileStore.frozenNotesRoot()
        val frozen = synchronized(active) {
            val staleBefore = System.currentTimeMillis() - STALE_AFTER_MILLIS
            root.listFiles().orEmpty()
                .filter { it.absolutePath !in active && it.lastModified() < staleBefore }
                .forEach { it.deleteRecursively() }
            File(root, UUID.randomUUID().toString()).also { active += it.absolutePath }
        }
        if (!frozen.mkdirs()) {
            synchronized(active) { active -= frozen.absolutePath }
            throw IOException("Unable to create ${frozen.path}")
        }
        return frozen
    }

    fun discard(frozen: File) {
        try {
            if (frozen.exists() && !frozen.deleteRecursively()) {
                Log.w(TAG, "Unable to delete frozen note files ${frozen.path}")
            }
        } finally {
            synchronized(active) { active -= frozen.absolutePath }
        }
    }

    /**
     * Captures [noteId]'s directory into [target] (empty). Null when the note has no directory,
     * including when it was deleted while it was captured (permanent deletion does not take the
     * note's lock); the caller discards [target] either way. Throws when a file of a note that
     * still exists cannot be captured: a partial capture must not be used.
     */
    fun freeze(noteId: Long, target: File, scope: Scope): Stats? {
        val source = fileStore.noteDir(noteId)
        if (!source.isDirectory) return null
        return try {
            freezeExisting(noteId, source, target, scope)
        } catch (failure: IOException) {
            if (source.exists()) throw failure
            Log.w(TAG, "Note $noteId was deleted while it was captured; treated as absent", failure)
            null
        }
    }

    /** `listFiles` is null on an I/O error, not only for a non-directory; never read that as empty. */
    private fun File.children(): List<File> =
        (listFiles() ?: throw IOException("Unable to list $path")).sortedBy { it.name }

    private fun freezeExisting(noteId: Long, source: File, target: File, scope: Scope): Stats {
        val startedAt = SystemClock.elapsedRealtime()
        var linked = 0
        var copied = 0
        var fallbacks = 0
        var firstFallback: String? = null

        fun capture(file: File, relative: List<String>) {
            val captured = File(target, relative.joinToString(File.separator))
            if (file.isDirectory) {
                if (!captured.mkdirs() && !captured.isDirectory) throw IOException("Unable to create ${captured.path}")
                file.children().forEach { capture(it, relative + it.name) }
                return
            }
            if (!file.isFile) throw IOException("Note file vanished while it was captured: ${file.path}")
            if (isReplacedOnlyByRename(relative)) {
                when (linkOrCopy(file, captured)) {
                    AssetCopyMode.HARD_LINK -> linked += 1
                    AssetCopyMode.COPY -> {
                        copied += 1
                        fallbacks += 1
                        if (firstFallback == null) firstFallback = relative.joinToString("/")
                    }
                }
            } else {
                file.copyTo(captured, overwrite = false)
                copied += 1
            }
        }

        if (!target.isDirectory && !target.mkdirs()) throw IOException("Unable to create ${target.path}")
        source.children().forEach { child ->
            if (scope == Scope.COPY && child.name == QUARANTINE_DIR) return@forEach
            capture(child, listOf(child.name))
        }
        val stats = Stats(linked = linked, copied = copied, linkFallbacks = fallbacks)
        AssetDiagnostics.linkSummary(
            operation = "noteFreeze",
            noteId = noteId,
            linked = linked,
            copied = copied,
            fallbacks = fallbacks,
            firstFallback = firstFallback,
            millis = SystemClock.elapsedRealtime() - startedAt,
        )
        return stats
    }

    internal companion object {
        private const val TAG = "NoteFileFreezer"
        const val QUARANTINE_DIR = "quarantine"
        private const val STALE_AFTER_MILLIS = 24L * 60 * 60 * 1000

        /** Scratch directories in use by this process; any other one under the root is stale. */
        private val active = mutableSetOf<String>()

        /** Files every writer replaces with a rename, never opens for writing in place. */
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
