// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "workspaces")
data class WorkspaceEntity(
    @PrimaryKey val workspaceId: String,
    val name: String,
    val isPinned: Boolean,
    val createdAtUtcMillis: Long,
    val updatedAtUtcMillis: Long,
    val lastActivatedAtUtcMillis: Long,
    val orderKey: Long,
    val snapshotBlob: ByteArray,
    val foregroundDirty: Boolean = false,
)

@Entity(tableName = "note_last_sessions")
data class NoteLastSessionEntity(
    @PrimaryKey val noteId: Long,
    val updatedAtUtcMillis: Long,
    val stateBlob: ByteArray,
)
