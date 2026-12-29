// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "folders", indices = [Index(value = ["uuid"], unique = true)])
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val parentId: Long? = null,
    val iconName: String = "folder",
    val iconColor: String = "#1976D2",
    @ColumnInfo(defaultValue = "NULL") val deletedAt: Long? = null,
    @ColumnInfo(defaultValue = "NULL") val deletionBatchId: String? = null,
    /** Identity that stays the same on every device and across backups, unlike [id]; see [NoteEntity.uuid]. */
    val uuid: String = newLibraryUuid(),
    @ColumnInfo(defaultValue = "0") val syncMark: SyncMark = SyncMark.FOLLOW,
    /** When [syncMark] was last set, kept by [LibraryStore]; null when nobody set it. */
    val syncMarkChangedAt: Long? = null,
    /**
     * When anything but the sync mark last changed, kept by [LibraryStore]. Null when nothing changed since
     * the folder was created, or since the upgrade that added this column.
     */
    val modifiedAt: Long? = null,
)
