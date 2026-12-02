// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

/**
 * Times every hold of a note's lock (issue #141 PR8): how long the holder waited for it and how
 * long it held it. Production never installs an observer, so the cost is one volatile read per
 * hold. With an observer installed the holder's name is taken from the stack once per hold.
 */
internal object NoteLockProbe {
    @Volatile
    var observer: NoteLockObserver? = null

    /**
     * The repository method holding the lock: the first repository frame on the stack. A
     * coroutine lambda's frame (`NoteContentRepository$appendMutations$2`) is named after the
     * method it is in.
     */
    fun holder(): String {
        val frame = Throwable().stackTrace.firstOrNull { frame ->
            frame.className.startsWith(REPOSITORY) && "NoteLock" !in frame.className
        } ?: return "unknown"
        val nested = frame.className.removePrefix(REPOSITORY).split('$').firstOrNull { it.isNotEmpty() && !it[0].isDigit() }
        return nested ?: frame.methodName.substringBefore('$')
    }

    private const val REPOSITORY = "com.lavacrafter.notes.data.NoteContentRepository"
}

internal enum class NoteLockMode {
    /** Released by `withLock`, or by `withLockWritingIf` that wrote: moved the write generation. */
    WRITE,

    /** Released without moving the write generation. */
    READ,
}

internal data class NoteLockHold(
    val noteId: Long,
    val holder: String,
    val mode: NoteLockMode,
    /** From asking for the lock to getting it. */
    val waitNanos: Long,
    /** From getting the lock to releasing it. */
    val holdNanos: Long,
    /**
     * A [NoteLockMode.READ] taken with `readLocked` whose whole wait was behind other `readLocked`
     * holders: the wait a read/write lock would have removed (#141 PR8 §20). False otherwise.
     */
    val waitedOnlyBehindReads: Boolean = false,
)

internal fun interface NoteLockObserver {
    fun onReleased(hold: NoteLockHold)
}
