// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.sync

import android.util.Log
import com.lavacrafter.notes.data.PageFingerprint
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.SnapshotReadResult
import com.lavacrafter.notes.sync.model.ContentHash
import java.io.File
import java.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf

/**
 * The hashes of a note's pages as last computed, one file per note named by its UUID. It only saves
 * reading unchanged pages again and may be deleted at any time: an entry says what a page with that
 * [PageFingerprint] hashes to, nothing about what sync has recorded.
 */
internal class PageHashCache(private val directory: File) {
    private val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)

    /** Empty when there is none, it is damaged, or it was made by other rules. */
    fun read(noteUuid: String): PageHashes {
        val file = file(noteUuid)
        return when (val result = snapshots.read(file, PageHashes.serializer(), PageHashes::rules, setOf(PageHashes.RULES))) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> PageHashes()
            is SnapshotReadResult.Unreadable, is SnapshotReadResult.UnsupportedVersion -> {
                Log.w(TAG, "page hash cache ${file.name} is not usable: $result")
                PageHashes()
            }
        }
    }

    /** A cache that cannot be written only costs time. */
    fun write(noteUuid: String, hashes: PageHashes) {
        try {
            snapshots.write(file(noteUuid), PageHashes.serializer(), hashes)
        } catch (e: IOException) {
            Log.w(TAG, "page hash cache $noteUuid not written", e)
        }
    }

    /** Deletes the caches of all other notes. */
    fun retainOnly(noteUuids: Set<String>) {
        directory.listFiles().orEmpty().filter { it.name.substringBefore('.') !in noteUuids }.forEach(File::delete)
    }

    private fun file(noteUuid: String): File {
        require(noteUuid.isNotEmpty() && noteUuid.all { it.isLetterOrDigit() || it == '-' }) { "not a note UUID: $noteUuid" }
        return File(directory, "$noteUuid.bin")
    }

    private companion object {
        const val TAG = "NoteObjects"
    }
}

@Serializable
internal data class PageHashes(
    /** No default but 0: a field equal to its default is not written, and would later read as a newer [RULES]. */
    val rules: Int = 0,
    val branches: List<BranchPageHashes> = emptyList(),
    /**
     * Quarantined math workspaces ([com.lavacrafter.notes.data.NoteQuarantine]) after which the note was seen
     * with a new one: when that is gone, the user deleted it. Without this it only stays unknown.
     */
    val replacedMath: Set<String> = emptySet(),
) {
    companion object {
        /** Raise it with any change to how a page is normalized or encoded, or to what a fingerprint covers. */
        const val RULES = 1
    }
}

@Serializable
internal data class BranchPageHashes(val branchId: String, val pages: List<PageHashEntry>)

@Serializable
internal data class PageHashEntry(
    val pageId: Long,
    val fingerprint: PageFingerprint,
    /** SHA-256 in hex of the page's canonical properties, which are in the manifest and not in its files. */
    val meta: String,
    /** SHA-256 in hex of the page's object. */
    val hash: String,
    val size: Long,
) {
    fun contentHash(): ContentHash = ContentHash.fromBytes(ByteArray(hash.length / 2) { hash.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
}
