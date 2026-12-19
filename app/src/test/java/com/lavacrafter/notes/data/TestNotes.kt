// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

/**
 * Writes [noteId] as the library creates a new note: page defaults, page ID counter, branch registry
 * and the default branch's page store, with one page and no content. Returns the page.
 */
internal fun initializeTestNote(
    fileStore: NoteContentFileStore,
    noteId: Long,
    defaults: NotePageDefaults = NotePageDefaults(),
): PageContentData = PageMetadataStore(fileStore).initializeNote(noteId, defaults)

/** A branch's page list, read from and written to its page store, as the import services' tests need it. */
internal class TestPageList(private val fileStore: NoteContentFileStore) {
    private val metadata = PageMetadataStore(fileStore)
    private fun store() = BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), kotlinx.serialization.protobuf.ProtoBuf)

    fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> =
        store().readManifest(noteId, branchId).pages.map(PageContentData::withLegacyCornellAsBlank)

    fun writeCanonicalPageContents(noteId: Long, branchId: String, pages: List<PageContentData>) =
        store().applyPageList(noteId, branchId, pages)

    fun savePageContents(noteId: Long, branchId: String, pages: List<PageContentData>): List<PageContentData> =
        metadata.canonicalPageContents(noteId, pages).also { writeCanonicalPageContents(noteId, branchId, it) }

    fun readPageContentsForAssetScan(noteId: Long, branchId: String): List<PageContentData>? =
        runCatching { store().readManifest(noteId, branchId).pages }.getOrNull()
}

/** Every image of [branchId]'s pages, read from its page store. */
internal fun testImageObjects(fileStore: NoteContentFileStore, noteId: Long, branchId: String): List<ImageObjectData> {
    val store = BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), kotlinx.serialization.protobuf.ProtoBuf)
    val manifest = store.readManifest(noteId, branchId)
    return manifest.pages.flatMap { store.readPageImages(noteId, branchId, manifest, it.pageId) }
}

/** Replaces the images of every page of [branchId] with [images], in its page store. */
internal fun testWriteImages(fileStore: NoteContentFileStore, noteId: Long, branchId: String, images: List<ImageObjectData>) {
    val store = BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), kotlinx.serialization.protobuf.ProtoBuf)
    store.replaceImagePages(noteId, branchId, store.readManifest(noteId, branchId).pages.mapTo(linkedSetOf(), PageContentData::pageId), images)
}

/** Starts [branchId] as a new empty branch is started: a page store with one page with the note's defaults. */
internal fun testEmptyBranch(fileStore: NoteContentFileStore, noteId: Long, branchId: String): List<PageContentData> {
    fileStore.ensureNoteDir(noteId)
    val store = BranchPageStore(fileStore, com.lavacrafter.notes.manager.StrokeManager(), kotlinx.serialization.protobuf.ProtoBuf)
    return store.initializeEmpty(noteId, branchId, PageMetadataStore(fileStore).emptyBranchPages(noteId)).pages
}
