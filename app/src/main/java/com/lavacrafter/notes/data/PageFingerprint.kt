// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoType

/**
 * What the stored content of a page depends on, taken without reading the page: while it stays
 * equal, so does what [BranchPageStore.readPageData] returns, except for the page's index and
 * update time. See [PageProbe.settled] for when it can be relied on.
 */
@Serializable
internal data class PageFingerprint(
    val generation: Long,
    val clearEpoch: Long,
    val unwritten: Boolean,
    /**
     * The last commit that wrote to the page. A power cut can take a commit back and leave the page's
     * log as it was, whose last records then no longer count.
     */
    val lastCommit: CommitStamp?,
    /** Empty for an unwritten page: files there are leftovers. */
    val files: List<FileStamp>,
    /** The global shard, when it has strokes: any of them may be on this page. */
    val global: GlobalStamp?,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class CommitStamp(val sequence: Long, @ProtoType(ProtoIntegerType.FIXED) val nonce: Long)

/** Both are 0 for a file that does not exist. */
@Serializable
internal data class FileStamp(val length: Long, val modifiedMillis: Long)

/** [pageIndex]: a global stroke without a page ID belongs to the page at its index. */
@Serializable
internal data class GlobalStamp(val pageIndex: Int, val lastCommit: CommitStamp?, val files: List<FileStamp>)

/**
 * [settled] is false when the files could still change without [fingerprint] changing (they were
 * modified so recently that another write could get the same time), or when reading them first
 * completes an interrupted write. Such a fingerprint must not be kept.
 */
internal class PageProbe(
    val fingerprint: PageFingerprint,
    val settled: Boolean,
    /** Reading the page may install files that [fingerprint] does not have. */
    val interrupted: Boolean,
)

/** The stamps of some files of one directory, taken at one moment. */
internal class ShardStamp(val files: List<FileStamp>, val settled: Boolean, val interrupted: Boolean = false) {
    companion object {
        /** File systems keep times to a second or better; two leave a margin. */
        private const val SETTLING_MILLIS = 2_000L

        fun of(directory: File, names: List<String>, nowMillis: Long): ShardStamp {
            val stamps = names.map { File(directory, it) }.map { FileStamp(it.length(), it.lastModified()) }
            // Left by an interrupted write; the next read installs or deletes them.
            val present = directory.list() ?: if (directory.exists()) return ShardStamp(stamps, settled = false, interrupted = true) else emptyArray()
            val pending = present.any { it.endsWith(".new") || it.endsWith(".bak") || it.endsWith(".tmp") }
            return ShardStamp(stamps, !pending && stamps.all { it.modifiedMillis <= nowMillis - SETTLING_MILLIS }, interrupted = pending)
        }
    }
}
