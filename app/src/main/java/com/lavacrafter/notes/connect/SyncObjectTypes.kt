// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import com.lavacrafter.notes.sync.engine.MergeOutcome
import com.lavacrafter.notes.sync.engine.MergeRequest
import com.lavacrafter.notes.sync.engine.ObjectRepository
import com.lavacrafter.notes.sync.engine.WriteResult
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey

/** One kind of object that syncs: the repository for the keys of [type]. Used from the session thread. */
interface SyncObjectType : ObjectRepository {
    val type: String

    /**
     * Every object there is, with the hash and size of its content. It must throw when it cannot read
     * everything: an object missing here is taken as deleted, and is then deleted on the other devices.
     */
    fun inventory(): Map<ObjectKey, Pair<ContentHash, Long>>
}

/** The registered types as one repository. Keys of any other type (from a newer version) are left alone. */
internal class SyncObjectTypes(types: List<SyncObjectType>) : ObjectRepository {
    private val byType = types.associateBy { it.type }

    init {
        require(byType.size == types.size) { "two object types with one name" }
    }

    val isEmpty: Boolean get() = byType.isEmpty()

    override fun supports(key: ObjectKey): Boolean = key.type in byType

    /** Whether [inventory] would list [key] if it existed. */
    fun covers(key: ObjectKey): Boolean = key.type in byType

    fun inventory(): Map<ObjectKey, Pair<ContentHash, Long>> = buildMap {
        for (type in byType.values) {
            val objects = type.inventory()
            objects.keys.firstOrNull { it.type != type.type }?.let { error("${type.type} lists an object of type ${it.type}") }
            putAll(objects)
        }
    }

    override fun read(key: ObjectKey, hash: ContentHash): ByteArray? = byType[key.type]?.read(key, hash)

    override fun write(key: ObjectKey, expected: ContentHash?, content: ByteArray?): WriteResult =
        byType[key.type]?.write(key, expected, content) ?: WriteResult.DEFERRED

    override fun merge(request: MergeRequest): MergeOutcome = byType[request.key.type]?.merge(request) ?: MergeOutcome.Deferred
}
