package com.lavacrafter.notes.data
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.canvasConfigFromNoteStorage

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
    val canvasPageHeight: Float? = null,
    val canvasFormat: String? = null,
    val canvasOrientation: String? = null,
)

fun NoteEntity.resolvedCanvasConfig(): CanvasConfig = canvasConfigFromNoteStorage(
    formatValue = canvasFormat,
    orientationValue = canvasOrientation,
    width = canvasWidth,
    pageHeight = canvasPageHeight,
)
