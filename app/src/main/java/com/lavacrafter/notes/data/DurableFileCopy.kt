// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Writes [input] to [target], a file that must not exist yet unless [overwrite], and fsyncs it. The directory entry is
 * not durable until [target]'s directory is fsynced: callers copying many files do that once per
 * directory with [syncDirectoriesDeepestFirst].
 */
internal fun writeNewFileDurably(target: File, input: InputStream, overwrite: Boolean = false) {
    if (!overwrite && target.exists()) throw IOException("Refusing to overwrite ${target.absolutePath}")
    target.parentFile?.mkdirs()
    StorageWriteProbe.bracket(StorageWriteKind.COPY, target, fsyncs = 1) {
        FileOutputStream(target).use { output ->
            input.copyTo(output)
            output.fd.sync()
        }
    }
}

/** fsyncs [directories] deepest first, so each entry is durable before the directory naming its parent. */
internal fun syncDirectoriesDeepestFirst(directories: Collection<File>) {
    directories.map(File::getAbsoluteFile).distinct().sortedByDescending { it.path.length }.forEach { directory ->
        StorageWriteProbe.bracket(StorageWriteKind.DIRECTORY_SYNC, directory, fsyncs = 1) { fsyncDirectory(directory) }
    }
}

/**
 * Copies every file below [source] to the same path below [target], each fsynced, except those
 * [skip] names, then fsyncs every directory below [target], [target] itself and its parent. Files
 * are copied byte for byte, whatever they are: snapshots, logs and their recovery files alike.
 */
internal fun copyTreeDurably(source: File, target: File, skip: (File) -> Boolean = { false }) {
    target.mkdirs()
    val directories = mutableListOf(target, requireNotNull(target.absoluteFile.parentFile))
    source.walkTopDown().filter { it != source && !skip(it) }.forEach { file ->
        val copy = File(target, file.relativeTo(source).path)
        if (file.isDirectory) {
            copy.mkdirs()
            directories += copy
        } else {
            file.inputStream().use { input -> writeNewFileDurably(copy, input) }
        }
    }
    syncDirectoriesDeepestFirst(directories)
}
