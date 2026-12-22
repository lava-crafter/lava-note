// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * The byte stream of one session, whose two directions end separately (a socket). One thread may
 * read while another writes. [StreamSyncRunner] owns the stream it is given and closes it.
 */
interface SyncStream : Closeable {
    val input: InputStream

    val output: OutputStream

    /** Ends the output after what was written, so that the peer reads it all and then the end; [input] stays open. */
    fun finishOutput()

    /**
     * Ends both directions at once and wakes a thread blocked reading or writing, which closing
     * alone need not do. Safe from any thread, more than once, and after [close].
     */
    fun abort()

    /** Releases the stream. Nothing may be reading or writing any more. Closing again does nothing. */
    override fun close()
}
