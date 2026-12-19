// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import java.io.FileOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

/**
 * Writes [noteId] as versions before the page store left a new note: page defaults, page ID
 * counter, branch registry and the five legacy files of the default branch, with one page and no
 * content. No page store: the first open migrates it. Returns the page.
 */
@OptIn(ExperimentalSerializationApi::class)
internal fun initializeLegacyNote(
    fileStore: NoteContentFileStore,
    noteId: Long,
    defaults: NotePageDefaults = NotePageDefaults(),
): PageContentData {
    val metadata = PageMetadataStore(fileStore, ProtoBuf)
    val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)
    fileStore.ensureNoteDir(noteId)
    metadata.writeDefaults(noteId, defaults)
    val now = System.currentTimeMillis()
    val page = PageContentData(
        pageId = metadata.allocatePageIds(noteId, 1).single(),
        pageIndex = 0,
        pageKind = NotePageKind.STANDARD,
        pageSize = defaults.defaultPageSize.copy(),
        background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
        createdAt = now,
        updatedAt = now,
    )
    val branchId = DEFAULT_NOTE_BRANCH_ID
    fileStore.ensureBranchDir(noteId, branchId)
    snapshots.write(fileStore.branchPageContentFile(noteId, branchId), PageContentSnapshot.serializer(), PageContentSnapshot(entries = listOf(page)))
    snapshots.write(
        fileStore.branchesFile(noteId),
        NoteBranchSnapshot.serializer(),
        NoteBranchSnapshot(activeBranchId = branchId, branches = listOf(defaultNoteBranch(now))),
    )
    snapshots.write(fileStore.branchSnapshotFile(noteId, branchId), NoteSnapshot.serializer(), NoteSnapshot(strokes = emptyList()))
    FileOutputStream(fileStore.branchOperationFile(noteId, branchId), false).use { }
    snapshots.write(fileStore.branchImageObjectFile(noteId, branchId), ImageObjectSnapshot.serializer(), ImageObjectSnapshot())
    snapshots.write(fileStore.branchMathEmbedFile(noteId, branchId), MathSnapshot.serializer(), MathSnapshot())
    return page
}

/**
 * Turns [branchId], which has a page store, into a branch as versions before the page store left
 * it: its page list goes to the legacy page list, with no content, and the page store is deleted.
 * The first open migrates it.
 */
@OptIn(ExperimentalSerializationApi::class)
internal fun makeLegacyOnlyBranch(fileStore: NoteContentFileStore, noteId: Long, branchId: String) {
    val pageStore = BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), ProtoBuf)
    val pages = pageStore.readManifest(noteId, branchId).pages
    pageStore.delete(noteId, branchId)
    java.io.File(fileStore.branchPageManifestFile(noteId, branchId).path + ".prev").delete()
    val snapshots = RecoverableCompressedSnapshotStore(ProtoBuf)
    snapshots.write(fileStore.branchPageContentFile(noteId, branchId), PageContentSnapshot.serializer(), PageContentSnapshot(entries = pages))
    snapshots.write(fileStore.branchSnapshotFile(noteId, branchId), NoteSnapshot.serializer(), NoteSnapshot(strokes = emptyList()))
    FileOutputStream(fileStore.branchOperationFile(noteId, branchId), false).use { }
    snapshots.write(fileStore.branchImageObjectFile(noteId, branchId), ImageObjectSnapshot.serializer(), ImageObjectSnapshot())
    snapshots.write(fileStore.branchMathEmbedFile(noteId, branchId), MathSnapshot.serializer(), MathSnapshot())
}

