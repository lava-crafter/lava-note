// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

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
 * Writes [input] to [target], a file that must not exist yet unless [overwrite], without fsyncing it:
 * for callers that write many files and then fsync them together with [syncFilesConcurrently].
 */
internal fun writeNewFile(target: File, input: InputStream, overwrite: Boolean = false) {
    if (!overwrite && target.exists()) throw IOException("Refusing to overwrite ${target.absolutePath}")
    target.parentFile?.mkdirs()
    FileOutputStream(target).use { output -> input.copyTo(output) }
}

/**
 * fsyncs [files] on several threads; each is reported as a [StorageWriteKind.COPY] with one fsync.
 * One by one, the fsyncs of a restored library dominated it: 3,440 files took 7 to 8 s on a Galaxy
 * Tab S11, against about 1 s for the rest. Concurrent fsyncs let the file system flush them together.
 */
internal fun syncFilesConcurrently(files: Collection<File>) {
    runConcurrently(files.map(File::getAbsoluteFile).distinct()) { file ->
        StorageWriteProbe.bracket(StorageWriteKind.COPY, file, bytes = file.length(), fsyncs = 1) {
            RandomAccessFile(file, "rw").use { it.fd.sync() }
        }
    }
}

/**
 * fsyncs [directories] deepest level first, each level on several threads, so every entry is durable
 * before the directory naming its parent, as with [syncDirectoriesDeepestFirst].
 */
internal fun syncDirectoriesConcurrently(directories: Collection<File>) {
    directories.map(File::getAbsoluteFile).distinct()
        .groupBy { it.path.count { char -> char == File.separatorChar } }
        .toSortedMap(compareByDescending { it })
        .values.forEach { level ->
            runConcurrently(level) { directory ->
                StorageWriteProbe.bracket(StorageWriteKind.DIRECTORY_SYNC, directory, fsyncs = 1) { fsyncDirectory(directory) }
            }
        }
}

private const val SYNC_THREADS = 8

/** Runs [action] for every item on up to [SYNC_THREADS] threads and rethrows the first failure once all ended. */
private fun <T> runConcurrently(items: List<T>, action: (T) -> Unit) {
    if (items.size <= 1) {
        items.forEach(action)
        return
    }
    val pool = Executors.newFixedThreadPool(minOf(SYNC_THREADS, items.size))
    try {
        var failure: Throwable? = null
        items.map { item -> pool.submit { action(item) } }.forEach { future ->
            try {
                future.get()
            } catch (error: ExecutionException) {
                val cause = error.cause ?: error
                failure?.addSuppressed(cause) ?: run { failure = cause }
            }
        }
        failure?.let { throw it }
    } finally {
        pool.shutdown()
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
