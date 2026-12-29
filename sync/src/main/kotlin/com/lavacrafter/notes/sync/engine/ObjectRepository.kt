// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey

/**
 * Where synchronized objects live. The app implements it per object type; the engine only moves
 * bytes, and asks it to read, write and merge them. Content is the object's canonical encoding: the
 * same object must always encode to the same bytes, because the engine compares hashes.
 */
interface ObjectRepository {

    /**
     * Whether this app can hold [key] at all. The peer may be a newer version with types this one does
     * not know; their content is not fetched, and they stay out of sync until this app knows them.
     */
    fun supports(key: ObjectKey): Boolean = true

    /** The content of [key] if it currently hashes to [hash], otherwise null. */
    fun read(key: ObjectKey, hash: ContentHash): ByteArray?

    /**
     * Replaces the content of [key] with [content] (null deletes it), but only if its current
     * content hashes to [expected] (null: absent or deleted). This compare-and-set keeps a local
     * change made while the engine worked from being overwritten.
     */
    fun write(key: ObjectKey, expected: ContentHash?, content: ByteArray?): WriteResult

    /** Three-way merge of two concurrent versions of one object. */
    fun merge(request: MergeRequest): MergeOutcome
}

enum class WriteResult {
    WRITTEN,

    /** The content was no longer [ObjectRepository.write]'s `expected`; nothing was written. */
    STALE,

    /** Not now (for example the object is open in an editor); the engine tries in a later session. */
    DEFERRED,
}

/** One side of a merge: its content (null when deleted) and where and when it was made. */
class MergeSide(val content: ByteArray?, val modifiedAtMillis: Long, val deviceId: String)

/**
 * [ancestorKnown] false means the two versions have no recorded common ancestor (first sync, or the
 * peer's data went back in time); [ancestor] is then null. With [ancestorKnown] true, a null
 * [ancestor] means the object was deleted or absent at the ancestor. [ancestorIsLatest] false means the versions
 * share changes that [ancestor] lacks, as they can among three devices: what is on both sides
 * but not in the ancestor can then be one thing, not two additions. [preferLocal] is the
 * "newer wins" decision ([com.lavacrafter.notes.sync.merge.TieBreak.firstWins]) for conflicts the
 * merge cannot settle otherwise.
 */
class MergeRequest(
    val key: ObjectKey,
    val ancestorKnown: Boolean,
    val ancestor: ByteArray?,
    val local: MergeSide,
    val remote: MergeSide,
    val preferLocal: Boolean,
    val ancestorIsLatest: Boolean = true,
)

sealed interface MergeOutcome {
    /** The merged content; null deletes the object. */
    class Merged(val content: ByteArray?) : MergeOutcome

    /** Not now; the engine tries in a later session. */
    data object Deferred : MergeOutcome
}
