// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "notes",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("folderId"), Index(value = ["uuid"], unique = true)]
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val folderId: Long?,
    val createdAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val previewPath: String? = null,
    val previewRevision: Long = 0L,
    val canvasWidth: Float? = null,
    val canvasHeight: Float? = null,
    val canvasPageHeight: Float? = null,
    @ColumnInfo(defaultValue = "NULL") val deletionBatchId: String? = null,
    /**
     * Identity that stays the same on every device and across backups, unlike [id]. A copy of a note is a new
     * note and gets a new one; see [newLibraryUuid].
     */
    val uuid: String = newLibraryUuid(),
    /**
     * When this row last changed, kept by [LibraryStore]; the preview and the canvas size, which are derived
     * from the content, do not count. Null when nothing changed since [createdAt], or since the upgrade that
     * added this column.
     */
    val modifiedAt: Long? = null,
)

/** Lower-case, hyphenated random (version 4) UUID, the form every note and folder identity uses. */
fun newLibraryUuid(): String = java.util.UUID.randomUUID().toString()
