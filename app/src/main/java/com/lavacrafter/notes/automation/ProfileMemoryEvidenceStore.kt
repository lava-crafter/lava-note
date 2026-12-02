// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.io.File

/** Disk-backed raw evidence; never retains the growing batch in the measured process. */
internal class ProfileMemoryEvidenceStore(private val destination: File) : AutoCloseable {
    private val spool = File(destination.parentFile, destination.name + ".records")
    private val writer = spool.bufferedWriter()
    private var closed = false
    private var recordCount = 0

    @Synchronized fun append(encodedRecord: String) {
        check(!closed) { "memory evidence store closed" }
        check(recordCount < 150_000) { "memory evidence overflow" }
        if (recordCount > 0) writer.write(",")
        writer.write(encodedRecord)
        recordCount++
    }

    @Synchronized fun publish(encodedMetadata: String) {
        check(encodedMetadata.startsWith("{") && encodedMetadata.endsWith("}"))
        if (!closed) writer.flush()
        val temporary = File(destination.parentFile, destination.name + ".tmp")
        temporary.bufferedWriter().use { output ->
            output.write(encodedMetadata.dropLast(1))
            if (encodedMetadata.length > 2) output.write(",")
            output.write("\"records\":[")
            spool.bufferedReader().use { it.copyTo(output, bufferSize = 8192) }
            output.write("]}")
        }
        check(temporary.renameTo(destination)) { "Cannot publish memory evidence" }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        writer.close()
    }
}
