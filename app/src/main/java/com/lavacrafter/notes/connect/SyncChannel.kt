// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.lavacrafter.notes.sync.engine.SyncStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A channel from Lava Connect, one end of a socket pair, as the stream of a session. Owns [descriptor]. */
internal class SyncChannel(private val descriptor: ParcelFileDescriptor) : SyncStream {
    private val lock = Any()
    private var closed = false

    // Neither owns the descriptor, and neither is closed: only [close] closes it.
    override val input: InputStream = FileInputStream(descriptor.fileDescriptor)
    override val output: OutputStream = FileOutputStream(descriptor.fileDescriptor)

    override fun finishOutput() = shutdown(OsConstants.SHUT_WR)

    override fun abort() {
        try {
            shutdown(OsConstants.SHUT_RDWR)
        } catch (_: IOException) {
            // The other end is gone already.
        }
    }

    /** Under the lock, so that it never reaches another file that got the number of a closed descriptor. */
    private fun shutdown(how: Int) {
        synchronized(lock) {
            if (closed) return
            try {
                Os.shutdown(descriptor.fileDescriptor, how)
            } catch (e: ErrnoException) {
                throw IOException("shutdown failed", e)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            descriptor.close()
        }
    }
}
