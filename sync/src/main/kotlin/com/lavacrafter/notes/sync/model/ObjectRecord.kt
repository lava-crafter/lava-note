// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

/**
 * One index entry: the version of [key] that a replica holds.
 *
 * [hash] is null exactly when [deleted] is true (a tombstone, kept so that the deletion spreads).
 * [sequence] is the position of this entry in the index of the replica that sent it; it grows by
 * one with every change of that index. [modifiedAtMillis] and [modifiedBy] (a device ID) say when
 * and where this version was made; merges use them to break ties.
 */
data class ObjectRecord(
    val key: ObjectKey,
    val version: VersionVector,
    val hash: ContentHash?,
    val size: Long,
    val sequence: Long,
    val modifiedAtMillis: Long,
    val modifiedBy: String,
) {
    val deleted: Boolean get() = hash == null

    init {
        require(size >= 0) { "size must not be negative" }
        require(hash != null || size == 0L) { "a deleted object has no size" }
        require(sequence >= 0) { "sequence must not be negative" }
    }

    /** Same object version: equal version vectors and equal content. */
    fun sameVersionAs(other: ObjectRecord): Boolean = version == other.version && hash == other.hash
}
