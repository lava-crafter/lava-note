// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.util.Log
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.BranchReferences
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchStore
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteQuarantine
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageStoreAssetSources
import com.lavacrafter.notes.data.PageStoreManifestSnapshot
import com.lavacrafter.notes.data.StagedAsset
import com.lavacrafter.notes.data.isImmutableNoteAssetFile
import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.asset.AssetStore
import com.lavacrafter.notes.sync.model.ContentHash
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking

/** The notes whose files go to and come from one peer. */
internal interface AssetScope {
    suspend fun noteUuids(): List<String>

    /** The local ID of a note; null when it does not exist or the peer does not get it. */
    suspend fun noteId(noteUuid: String): Long?
}

/** The files of the notes in [scope], for the sessions with one peer. */
internal class NoteAssetStore(private val notes: NoteAssetAccess, private val scope: AssetScope) : AssetStore {
    override fun missing(): List<AssetRef> = runBlocking {
        scope.noteUuids().flatMap { uuid ->
            scope.noteId(uuid)?.let { notes.missing(it) }.orEmpty().map { AssetRef(uuid, it) }
        }
    }

    override fun file(ref: AssetRef): File? = runBlocking { scope.noteId(ref.noteUuid)?.let { notes.file(it, ref.path) } }

    override fun add(ref: AssetRef, verified: File, hash: ContentHash): Boolean = runBlocking {
        val noteId = scope.noteId(ref.noteUuid) ?: return@runBlocking false
        notes.add(noteId, ref.noteUuid, ref.path, verified, hash)
    }

    companion object {
        /** Where files wait until they are complete; on the file system of the notes, so that adding one is a rename. */
        fun partialsDirectory(noBackupDirectory: File) = File(noBackupDirectory, "sync/assets")
    }
}

/**
 * The files of notes as sync sees them, by path in the note (`pdf/<name>` or `images/<name>`). They are
 * only ever added whole or deleted, so adding one takes no exclusive lock: it changes nothing an open
 * note has read. That excludes the garbage collection all the same.
 */
internal class NoteAssetAccess(
    private val fileStore: NoteContentFileStore,
    private val branchStore: NoteBranchStore,
    private val pageStore: BranchPageStore,
    private val quarantine: NoteQuarantine,
    private val lock: NoteReadLock,
    /** As for [NoteObjectScanner]. */
    private val isInLibrary: suspend (noteId: Long, noteUuid: String) -> Boolean,
    private val markPreviewStale: (noteId: Long) -> Unit,
    private val markAssetGcPending: (noteId: Long) -> Unit,
) {
    private class References(val generation: Long, val paths: Set<String>)

    /** What each note refers to; holds until the note is written. */
    private val references = ConcurrentHashMap<Long, References>()

    /** The files the branches of the note refer to and that are not there. A branch that cannot be read is left out. */
    suspend fun missing(noteId: Long): List<String> {
        val paths = references[noteId]?.takeIf { it.generation == lock.writeGeneration(noteId) }?.paths
            ?: readReferences(noteId)
        return paths.filter { path -> locate(noteId, path)?.exists() == false }
    }

    private suspend fun readReferences(noteId: Long): Set<String> {
        references.remove(noteId)
        val (generation, registry) = lock.read(noteId) { lock.writeGeneration(noteId) to branchStore.readBranchesWithoutWrite(noteId) }
        val branches = registry ?: return emptySet()
        val found = BranchReferences()
        var complete = true
        for (branch in branches) {
            try {
                val sources = readSources(noteId, branch.branchId)
                // One by one: a path that names no file of the note must not hide the others.
                sources.pages.forEach { found.add(listOf(it), emptyList(), branch.branchId) }
                sources.images.forEach { found.add(emptyList(), listOf(it), branch.branchId) }
            } catch (e: IOException) {
                Log.w(TAG, "cannot read the asset references of noteId=$noteId branchId=${branch.branchId}", e)
                complete = false
            }
        }
        val paths = found.pdf.keys.mapTo(linkedSetOf()) { "pdf/$it" }
        found.images.keys.mapTo(paths) { "images/$it" }
        if (complete && lock.writeGeneration(noteId) == generation) references[noteId] = References(generation, paths)
        return paths
    }

    /**
     * What [BranchPageStore.readAssetSourcesForScan] reads in one go, under the lock for a short time each. When
     * the note is written between two, this goes on with the pages there are now. Pages already read stay as
     * they were; the next call reads them again.
     */
    private suspend fun readSources(noteId: Long, branchId: String): PageStoreAssetSources {
        val images = HashMap<Long, List<ImageObjectData>>()
        var pages: List<PageContentData>
        var manifest: PageStoreManifestSnapshot? = null
        var generation = 0L
        do {
            pages = lock.read(noteId) {
                val now = lock.writeGeneration(noteId)
                val current = manifest?.takeIf { now == generation } ?: pageStore.readManifest(noteId, branchId).also {
                    manifest = it
                    generation = now
                }
                val until = System.nanoTime() + BATCH_NANOS
                for (page in current.pages.filter { it.pageId !in images }.take(NoteObjectScanner.BATCH_PAGES)) {
                    images[page.pageId] = pageStore.readPageImages(noteId, branchId, current, page.pageId)
                    if (System.nanoTime() >= until) break
                }
                current.pages
            }
        } while (pages.any { it.pageId !in images })
        return PageStoreAssetSources(pages, pages.flatMap { images.getValue(it.pageId) })
    }

    /** Null when the note has no such file. Takes no lock: the file is whole for as long as it is there. */
    fun file(noteId: Long, path: String): File? = locate(noteId, path)?.takeIf { it.isFile }

    /**
     * Moves [verified] to [path]. False when the note is gone; its directory is not created again. A
     * file named by its hash replaces one that does not match its name. Any other file that is there stays:
     * nothing says which of the two is right. Throws when the file cannot be moved there.
     */
    suspend fun add(noteId: Long, noteUuid: String, path: String, verified: File, hash: ContentHash): Boolean = lock.read(noteId) {
        val target = locate(noteId, path) ?: return@read false
        val present = fileStore.branchesFile(noteId).exists() || fileStore.existingBranchIds(noteId).isNotEmpty()
        if (!present || !isInLibrary(noteId, noteUuid)) return@read false
        val namedByHash = AssetRef(noteUuid, path).nameHash == hash
        if (!namedByHash && target.exists()) return@read true
        val directory = requireNotNull(target.parentFile)
        // The note may have dropped its reference while the file was on its way, and the collection for that is over.
        val known = references[noteId]
        if (known == null || known.generation != lock.writeGeneration(noteId) || path !in known.paths) markAssetGcPending(noteId)
        // Before the file is there: once it is, it is not missing any more and nothing would mark the preview later.
        markPreviewStale(noteId)
        try {
            if (!directory.isDirectory && !directory.mkdir() && !directory.isDirectory) throw IOException("cannot create $directory")
            StagedAsset(verified, hash.toHex()).publish(target) { damaged -> quarantine.keepReplacedAsset(noteId, damaged) }
        } catch (e: IOException) {
            Log.w(TAG, "cannot add $path to noteId=$noteId", e)
            throw e
        }
        true
    }

    /**
     * The file at [path], which may come from a peer: null unless it names a complete asset directly in one
     * of the note's asset directories, also after following links.
     */
    private fun locate(noteId: Long, path: String): File? {
        val directoryName = path.substringBefore('/')
        val name = path.substringAfter('/', "")
        if (directoryName !in NoteContentFileStore.IMMUTABLE_ASSET_DIRECTORY_NAMES) return null
        if (name.isEmpty() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it == '\u0000' }) return null
        val noteDirectory = fileStore.noteDir(noteId)
        val file = File(File(noteDirectory, directoryName), name)
        if (!file.isImmutableNoteAssetFile()) return null
        return try {
            file.takeIf { it.canonicalFile.parentFile == File(noteDirectory.canonicalFile, directoryName) }
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        const val TAG = "NoteAssets"

        /** How long the lock is held to read pages, after the branch's manifest. */
        const val BATCH_NANOS = 20_000_000L
    }
}
