package com.lavacrafter.notes.data

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class PageMetadataStore(
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf = ProtoBuf,
) {
    @Synchronized
    fun initializeNote(noteId: Long, defaults: NotePageDefaults): PageContentData {
        fileStore.ensureNoteDir(noteId)
        writeDefaults(noteId, defaults)
        val pageId = allocatePageIds(noteId, 1).single()
        val now = System.currentTimeMillis()
        val page = PageContentData(
            pageId = pageId,
            pageIndex = 0,
            pageKind = NotePageKind.STANDARD,
            pageSize = defaults.defaultPageSize.copy(),
            background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
            createdAt = now,
            updatedAt = now,
        )
        writeCompressedAtomically(
            target = fileStore.branchPageContentFile(noteId, DEFAULT_NOTE_BRANCH_ID),
            serializer = PageContentSnapshot.serializer(),
            value = PageContentSnapshot(entries = listOf(page)),
        )
        writeCompressedAtomically(
            target = fileStore.branchesFile(noteId),
            serializer = NoteBranchSnapshot.serializer(),
            value = NoteBranchSnapshot(
                activeBranchId = DEFAULT_NOTE_BRANCH_ID,
                branches = listOf(defaultNoteBranch(now)),
            ),
        )
        writeCompressedAtomically(
            target = fileStore.branchSnapshotFile(noteId, DEFAULT_NOTE_BRANCH_ID),
            serializer = NoteSnapshot.serializer(),
            value = NoteSnapshot(strokes = emptyList()),
        )
        FileOutputStream(fileStore.branchOperationFile(noteId, DEFAULT_NOTE_BRANCH_ID), false).use { }
        writeCompressedAtomically(
            target = fileStore.branchImageObjectFile(noteId, DEFAULT_NOTE_BRANCH_ID),
            serializer = ImageObjectSnapshot.serializer(),
            value = ImageObjectSnapshot(),
        )
        writeCompressedAtomically(
            target = fileStore.branchMathEmbedFile(noteId, DEFAULT_NOTE_BRANCH_ID),
            serializer = MathSnapshot.serializer(),
            value = MathSnapshot(),
        )
        return page
    }

    @Synchronized
    fun readDefaults(noteId: Long): NotePageDefaults {
        return readCompressed(
            fileStore.pageDefaultsFile(noteId),
            NotePageDefaultsSnapshot.serializer(),
        )?.defaults ?: NotePageDefaults()
    }

    @Synchronized
    fun writeDefaults(noteId: Long, defaults: NotePageDefaults) {
        fileStore.ensureNoteDir(noteId)
        writeCompressedAtomically(
            target = fileStore.pageDefaultsFile(noteId),
            serializer = NotePageDefaultsSnapshot.serializer(),
            value = NotePageDefaultsSnapshot(defaults = defaults),
        )
    }

    @Synchronized
    fun allocatePageIds(noteId: Long, count: Int): List<Long> {
        require(count >= 0)
        if (count == 0) return emptyList()
        fileStore.ensureNoteDir(noteId)
        val current = readCompressed(
            fileStore.pageIdAllocatorFile(noteId),
            PageIdAllocatorState.serializer(),
        ) ?: PageIdAllocatorState()
        val first = current.nextPageId.coerceAtLeast(1L)
        val next = Math.addExact(first, count.toLong())
        writeCompressedAtomically(
            target = fileStore.pageIdAllocatorFile(noteId),
            serializer = PageIdAllocatorState.serializer(),
            value = PageIdAllocatorState(nextPageId = next),
        )
        return List(count) { offset -> first + offset }
    }

    @Synchronized
    fun ensureNextPageIdAtLeast(noteId: Long, nextPageId: Long) {
        val targetNext = nextPageId.coerceAtLeast(1L)
        val file = fileStore.pageIdAllocatorFile(noteId)
        val current = readCompressed(file, PageIdAllocatorState.serializer()) ?: PageIdAllocatorState()
        if (current.nextPageId >= targetNext) return
        fileStore.ensureNoteDir(noteId)
        writeCompressedAtomically(
            target = file,
            serializer = PageIdAllocatorState.serializer(),
            value = PageIdAllocatorState(nextPageId = targetNext),
        )
    }

    private fun <T> readCompressed(file: File, serializer: KSerializer<T>): T? {
        if (!file.exists()) return null
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                proto.decodeFromByteArray(serializer, input.readBytes())
            }
        } catch (t: Throwable) {
            android.util.Log.w("PageMetadataStore", "Unable to read ${file.name}", t)
            null
        }
    }

    private fun <T> writeCompressedAtomically(target: File, serializer: KSerializer<T>, value: T) {
        val parent = target.parentFile ?: throw IOException("Page metadata file missing parent")
        parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp")
        val backup = File(parent, "${target.name}.bak")
        backup.delete()
        GZIPOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { output ->
            output.write(proto.encodeToByteArray(serializer, value))
        }
        var installed = false
        try {
            if (target.exists() && !target.renameTo(backup)) {
                throw IOException("Unable to back up ${target.name}")
            }
            if (!temp.renameTo(target)) {
                throw IOException("Unable to install ${target.name}")
            }
            installed = true
        } finally {
            if (!installed && backup.exists()) {
                target.delete()
                backup.renameTo(target)
            }
            temp.delete()
            if (installed) backup.delete()
        }
    }
}
