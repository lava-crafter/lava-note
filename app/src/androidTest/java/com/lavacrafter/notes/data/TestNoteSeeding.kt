// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

/**
 * Writes [noteId] as the library creates a new note: page defaults, page ID counter, branch registry
 * and the default branch's page store, with one page and no content. Returns the page. A copy of the
 * host tests' fixture, which device tests cannot reach.
 */
internal fun initializeTestNote(
    fileStore: NoteContentFileStore,
    noteId: Long,
    defaults: NotePageDefaults = NotePageDefaults(),
): PageContentData = PageMetadataStore(fileStore).initializeNote(noteId, defaults)

/** A branch's page list, read from its page store, as the device tests need it. */
internal class TestPageList(private val fileStore: NoteContentFileStore) {
    fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> =
        BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), kotlinx.serialization.protobuf.ProtoBuf)
            .readManifest(noteId, branchId).pages.map(PageContentData::withLegacyCornellAsBlank)
}
