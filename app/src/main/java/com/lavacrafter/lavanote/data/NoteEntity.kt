package com.lavacrafter.lavanote.data

import androidx.room.Entity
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
    indices = [Index("folderId")]
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val folderId: Long?,
    val createdAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val previewPath: String? = null,
    val canvasWidth: Float? = null,
    val canvasHeight: Float? = null,
    val canvasPageHeight: Float? = null
)
