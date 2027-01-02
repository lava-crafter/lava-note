// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * 1, 2: notes and folders. 3: adds the task library. 4: adds note and folder UUIDs. 5: the same as 4, and every
 * note's files are in the current storage format. Only version 5 is written and restored: older archives can hold
 * storage formats this version no longer reads. An older reader refuses a newer archive.
 */
internal const val NOTE_LIBRARY_BACKUP_VERSION = 5
internal const val NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY = "manifest.pb"
internal const val NOTE_LIBRARY_BACKUP_NOTES_ROOT = "notes"
internal const val NOTE_LIBRARY_BACKUP_PREVIEW_FILE_NAME = "preview.png"

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class NoteLibraryBackupManifest(
    // Numbers and wire types 1..6 are the original v1/v2 protocol; never reuse them.
    // An omitted version in legacy protobuf means v2, not the latest writer version.
    @ProtoNumber(1) val version: Int = 2,
    @ProtoNumber(2) val exportedAt: Long,
    @ProtoNumber(3) val folders: List<ArchivedFolder>,
    @ProtoNumber(4) val notes: List<ArchivedNote>,
    @ProtoNumber(5) val pinnedWorkspaces: List<ArchivedWorkspace> = emptyList(),
    @ProtoNumber(6) val noteLastSessions: List<ArchivedNoteLastSession> = emptyList(),
    @ProtoNumber(7) val taskLibrary: ArchivedTaskLibrary? = null,
    /** Left out while nothing was set, and by writers that did not have it. */
    @ProtoNumber(8) val librarySettings: ArchivedLibrarySettings? = null,
)

/** Marks are [com.lavacrafter.notes.data.SyncMark.stored]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArchivedLibrarySettings(
    @ProtoNumber(1) val rootSyncMark: Int = 0,
    @ProtoNumber(2) val rootSyncMarkChangedAt: Long? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArchivedWorkspace(
    @ProtoNumber(1) val snapshotBlob: ByteArray,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArchivedNoteLastSession(
    @ProtoNumber(1) val noteId: Long,
    @ProtoNumber(2) val stateBlob: ByteArray,
    @ProtoNumber(3) val updatedAtUtcMillis: Long,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArchivedFolder(
    @ProtoNumber(1) val id: Long,
    @ProtoNumber(2) val name: String,
    @ProtoNumber(3) val parentId: Long? = null,
    @ProtoNumber(4) val iconName: String = "folder",
    @ProtoNumber(5) val iconColor: String = "#1976D2",
    @ProtoNumber(6) val deletedAt: Long? = null,
    @ProtoNumber(7) val deletionBatchId: String? = null,
    /** Since version 4. The import keeps it unless this device already has a folder with it. */
    @ProtoNumber(8) val uuid: String? = null,
    @ProtoNumber(9) val syncMark: Int = 0,
    @ProtoNumber(10) val syncMarkChangedAt: Long? = null,
    @ProtoNumber(11) val modifiedAt: Long? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArchivedNote(
    @ProtoNumber(1) val id: Long,
    @ProtoNumber(2) val title: String,
    @ProtoNumber(3) val folderId: Long? = null,
    @ProtoNumber(4) val createdAt: Long,
    @ProtoNumber(5) val deletedAt: Long? = null,
    @ProtoNumber(6) val previewFileName: String? = null,
    @ProtoNumber(7) val canvasWidth: Float? = null,
    @ProtoNumber(8) val canvasHeight: Float? = null,
    @ProtoNumber(9) val canvasPageHeight: Float? = null,
    @ProtoNumber(10) val deletionBatchId: String? = null,
    /** Since version 4. The import keeps it unless this device already has a note with it. */
    @ProtoNumber(11) val uuid: String? = null,
    @ProtoNumber(12) val modifiedAt: Long? = null,
)

data class NoteLibraryBackupExportResult(
    val folderCount: Int,
    val noteCount: Int,
    val taskCount: Int = 0,
    val trashedFolderCount: Int = 0,
    /** Notes with strokes that could not be saved, so the archive does not have them. */
    val incompleteNoteCount: Int = 0,
)

data class NoteLibraryBackupImportResult(
    val folderCount: Int,
    val noteCount: Int,
    val taskCount: Int = 0,
    val trashedFolderCount: Int = 0,
    /** Notes the archive has no files for: their note had no directory when it was exported. Restored empty. */
    val notesWithoutFiles: Int = 0,
)
