// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.File

/**
 * Seam for measuring and fault-injecting the note storage write path.
 *
 * Every durable write the storage layer performs — snapshot installs, log appends, log
 * truncations, marker files, file and tree deletions, and read-time snapshot recovery —
 * reports a BEFORE and an AFTER event here. Snapshot installs also report STAGED, the instant
 * the new bytes are complete and fsynced but not yet renamed over the target; a recovery
 * reports STAGED after the unreadable target is removed and before the recovered file is
 * renamed into place. Each event is a place where a process could die.
 *
 * Production never installs an observer, so the cost is one volatile read per write. The
 * probe changes no behavior: it neither retries nor swallows anything, and an exception
 * thrown by an observer propagates like any other I/O failure. Tests use it to
 *  - count files, bytes and fsyncs per operation, and
 *  - capture the disk image at an event and abort, to emulate a crash at that exact point.
 *
 * fsyncs counted: explicit `fd.sync()` calls issued by our
 * code, one per snapshot install, log append, truncation of a legacy log and marker
 * write. The framework's own `AtomicFile.finishWrite` sync is not included. Removing a marker or
 * a tree that does not exist reports nothing.
 */
internal enum class StorageWriteKind {
    /** Atomic gzip/protobuf snapshot install (manifest, transactions, shards, legacy files). */
    SNAPSHOT,

    /** Records appended to an operation log. */
    APPEND,

    /** An operation log replaced by an empty file. */
    TRUNCATE,

    /** Durable marker file created. */
    MARKER_WRITE,

    /** Durable marker file removed. */
    MARKER_CLEAR,

    /** A directory tree deleted (transaction pruning, superseded generations, branch delete). */
    DELETE_TREE,

    /** A single file deleted (page-store manifest on branch delete, leftover .bak/.tmp/.new files). */
    DELETE_FILE,

    /** Read-time recovery: a .new/.bak/.tmp snapshot renamed over its missing or unreadable target. */
    RESTORE,

    /**
     * An imported asset written to its staging file outside the note lock and fsynced.
     * [StorageWriteEvent.file] is the staging file.
     */
    ASSET_STAGE,

    /** A staged asset renamed to its final name under the note lock, then its directory fsynced. */
    ASSET_PUBLISH,

    /** A file copied whole into a new note or branch, then fsynced; its directory is fsynced after. */
    COPY,

    /**
     * A directory fsynced so that the snapshots renamed into it survive a power cut.
     * [StorageWriteEvent.file] is the directory. A directory fsync that is part of another write
     * (an append to a new log, an asset's publication) is counted there instead.
     */
    DIRECTORY_SYNC,

    /**
     * A staged note directory renamed to `notes/<id>` inside the transaction that inserts the note
     * ([NoteDirAdoption]). [StorageWriteEvent.file] is the note directory; the notes root is fsynced after.
     */
    NOTE_DIR_ADOPT,

    /**
     * An existing file fsynced before something is built on it: a commit log that an earlier process
     * may have appended to without its fsync.
     */
    FILE_SYNC,

    /**
     * A file kept as `<file>.prev` before it is replaced: renamed (shard snapshots and objects) or
     * copied (the page manifest). Never fsynced on its own; it is a recovery aid, not a commit. Not
     * counted as a written file ([writesFile]): it keeps bytes already on disk; a copy's are in
     * [StorageWriteEvent.bytes].
     */
    KEEP_PREVIOUS,

    /**
     * A legacy file renamed into `legacy_retired/` once its branch's page store stands alone
     * ([NoteContentFileStore.branchLegacyRetiredDir]). [StorageWriteEvent.file] is the new name. Not
     * counted as a written file: it keeps bytes already on disk.
     */
    RETIRE,
}

/** Kinds that remove data instead of writing it; they put no bytes on disk. */
internal val StorageWriteKind.isDeletion: Boolean
    get() = this == StorageWriteKind.DELETE_TREE || this == StorageWriteKind.DELETE_FILE

/** Kinds that put a file's contents on disk. */
internal val StorageWriteKind.writesFile: Boolean
    get() = !isDeletion && this != StorageWriteKind.DIRECTORY_SYNC && this != StorageWriteKind.NOTE_DIR_ADOPT &&
        this != StorageWriteKind.FILE_SYNC && this != StorageWriteKind.KEEP_PREVIOUS && this != StorageWriteKind.RETIRE

internal enum class StorageWritePhase { BEFORE, STAGED, AFTER }

internal data class StorageWriteEvent(
    val kind: StorageWriteKind,
    val phase: StorageWritePhase,
    /** The file the write targets (for [StorageWriteKind.DELETE_TREE], the directory). */
    val file: File,
    /** Bytes this write puts on disk. Zero for deletions. */
    val bytes: Long = 0L,
    /** Explicit fsyncs issued by this write; reported on the AFTER event only. */
    val fsyncs: Int = 0,
    /** For [StorageWritePhase.STAGED], the file holding the complete, not yet installed bytes. */
    val staging: File? = null,
)

internal fun interface StorageWriteObserver {
    fun onEvent(event: StorageWriteEvent)
}

internal object StorageWriteProbe {
    @Volatile
    var observer: StorageWriteObserver? = null

    inline fun emit(event: () -> StorageWriteEvent) {
        val current = observer ?: return
        current.onEvent(event())
    }

    /** Runs [block] bracketed by BEFORE and AFTER events; used where the write has no inner phases. */
    inline fun <T> bracket(
        kind: StorageWriteKind,
        file: File,
        bytes: Long = 0L,
        fsyncs: Int = 0,
        block: () -> T,
    ): T {
        emit { StorageWriteEvent(kind, StorageWritePhase.BEFORE, file, bytes) }
        val result = block()
        emit { StorageWriteEvent(kind, StorageWritePhase.AFTER, file, bytes, fsyncs) }
        return result
    }
}
