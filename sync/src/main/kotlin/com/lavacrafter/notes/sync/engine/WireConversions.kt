// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import com.lavacrafter.notes.sync.wire.SyncProtocolException
import com.lavacrafter.notes.sync.wire.WireCounter
import com.lavacrafter.notes.sync.wire.WireRecord

internal fun ObjectRecord.toWire(): WireRecord = WireRecord(
    type = key.type,
    id = key.id,
    version = version.entries.map { (instance, value) -> WireCounter(instance, value) },
    hash = hash?.toByteArray() ?: ByteArray(0),
    size = size,
    sequence = sequence,
    modifiedAtMillis = modifiedAtMillis,
    modifiedBy = modifiedBy,
)

internal fun WireRecord.toModel(): ObjectRecord = try {
    val vector = VersionVector.of(version.map { it.instance to it.value })
    if (vector.isEmpty) throw SyncProtocolException("record $type/$id has an empty version")
    ObjectRecord(
        key = ObjectKey(type, id),
        version = vector,
        hash = if (hash.isEmpty()) null else ContentHash.fromBytes(hash),
        size = size,
        sequence = sequence,
        modifiedAtMillis = modifiedAtMillis,
        modifiedBy = modifiedBy,
    )
} catch (e: IllegalArgumentException) {
    throw SyncProtocolException("invalid record $type/$id: ${e.message}", e)
}
