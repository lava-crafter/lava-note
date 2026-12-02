// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.File

/**
 * Seam for measuring and fault-injecting the note storage write path (issue #141, PR1).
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
 * fsyncs are counted the way the plan counts them: explicit `fd.sync()` calls issued by our
 * code, one per snapshot install, log append (from PR2), truncation of a legacy log and marker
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
     * An imported asset written to its staging file outside the note lock and fsynced (#141 PR7).
     * [StorageWriteEvent.file] is the staging file.
     */
    ASSET_STAGE,

    /** A staged asset renamed to its final name under the note lock, then its directory fsynced. */
    ASSET_PUBLISH,
}

/** Kinds that remove data instead of writing it; they put no bytes on disk. */
internal val StorageWriteKind.isDeletion: Boolean
    get() = this == StorageWriteKind.DELETE_TREE || this == StorageWriteKind.DELETE_FILE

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
