// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.Context
import java.io.Closeable
import java.io.File

internal class ClipboardOriginal private constructor(val file: File) : Closeable {
    private var references = 1
    private var ownerClosed = false

    @Synchronized
    fun acquire(): Lease? = if (ownerClosed) null else newLease()

    /** A reference that keeps [file] on disk until it is closed; it can hand out more references. */
    inner class Lease internal constructor() : Closeable {
        private var closed = false
        val file: File get() = this@ClipboardOriginal.file

        /** Another reference to the same file, even after the owner retired it (#157). */
        fun acquire(): Lease? = synchronized(this@ClipboardOriginal) { if (closed) null else newLease() }

        override fun close() {
            synchronized(this@ClipboardOriginal) {
                if (!closed) {
                    closed = true
                    release()
                }
            }
        }
    }

    private fun newLease(): Lease {
        references++
        return Lease()
    }

    @Synchronized
    override fun close() {
        if (ownerClosed) return
        ownerClosed = true
        release()
    }

    private fun release() {
        references--
        if (references == 0) file.delete()
    }

    companion object {
        fun copy(context: Context, source: File): ClipboardOriginal {
            val directory = File(context.noBackupFilesDir, "canvas_clipboard").apply { mkdirs() }
            val file = File.createTempFile("original-", ".${source.extension.ifBlank { "webp" }}", directory)
            try {
                source.copyTo(file, overwrite = true)
                return ClipboardOriginal(file)
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        }

        fun deleteOrphansOnApplicationStart(context: Context) {
            for (parent in listOf(context.noBackupFilesDir, context.filesDir)) {
                val directory = File(parent, "canvas_clipboard")
                directory.listFiles()?.filter(File::isFile)?.forEach(File::delete)
                directory.delete()
            }
        }
    }
}
