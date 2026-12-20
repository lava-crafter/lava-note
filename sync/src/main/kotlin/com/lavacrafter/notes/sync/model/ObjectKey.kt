// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

/**
 * Names one synchronized object: its [type] (for example a task library or a page) and its [id]
 * within that type. Both are opaque to the engine. Keys sort by type, then by ID.
 */
data class ObjectKey(val type: String, val id: String) : Comparable<ObjectKey> {
    init {
        require(type.isNotEmpty()) { "object type must not be empty" }
    }

    override fun compareTo(other: ObjectKey): Int =
        compareValuesBy(this, other, ObjectKey::type, ObjectKey::id)

    override fun toString(): String = "$type/$id"
}
