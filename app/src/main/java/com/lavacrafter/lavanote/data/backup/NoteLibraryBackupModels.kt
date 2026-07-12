package com.lavacrafter.notes.data.backup

import kotlinx.serialization.Serializable

internal const val NOTE_LIBRARY_BACKUP_VERSION = 1
internal const val NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY = "manifest.pb"
internal const val NOTE_LIBRARY_BACKUP_NOTES_ROOT = "notes"
internal const val NOTE_LIBRARY_BACKUP_PREVIEW_FILE_NAME = "preview.png"

@Serializable
data class NoteLibraryBackupManifest(
    val version: Int = NOTE_LIBRARY_BACKUP_VERSION,
    val exportedAt: Long,
    val folders: List<ArchivedFolder>,
    val notes: List<ArchivedNote>,
)

@Serializable
data class ArchivedFolder(
    val id: Long,
    val name: String,
    val parentId: Long? = null,
    val iconName: String = "folder",
    val iconColor: String = "#1976D2",
)

@Serializable
data class ArchivedNote(
    val id: Long,
    val title: String,
    val folderId: Long? = null,
    val createdAt: Long,
    val deletedAt: Long? = null,
    val previewFileName: String? = null,
    val canvasWidth: Float? = null,
    val canvasHeight: Float? = null,
    val canvasPageHeight: Float? = null,
)

data class NoteLibraryBackupExportResult(
    val folderCount: Int,
    val noteCount: Int,
)

data class NoteLibraryBackupImportResult(
    val folderCount: Int,
    val noteCount: Int,
)
