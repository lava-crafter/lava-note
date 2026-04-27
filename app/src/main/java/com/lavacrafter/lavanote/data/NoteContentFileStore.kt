package com.lavacrafter.notes.data

import android.content.Context
import java.io.File

class NoteContentFileStore(private val context: Context) {
    private val notesRoot: File
        get() = File(context.filesDir, "notes")

    fun noteDir(noteId: Long): File = File(notesRoot, noteId.toString())

    fun snapshotFile(noteId: Long): File = File(noteDir(noteId), "snapshot.bin")

    fun operationFile(noteId: Long): File = File(noteDir(noteId), "ops.bin")

    fun mathSnapshotFile(noteId: Long): File = File(noteDir(noteId), "math.bin")

    fun pageContentFile(noteId: Long): File = File(noteDir(noteId), "page_content.bin")

    fun previewFile(noteId: Long): File = File(noteDir(noteId), "preview.png")

    fun pdfAssetsDir(noteId: Long): File = File(noteDir(noteId), "pdf")

    fun ensurePdfAssetsDir(noteId: Long): File {
        val directory = pdfAssetsDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun ensureNoteDir(noteId: Long): File {
        val directory = noteDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun deleteNoteFiles(noteId: Long) {
        noteDir(noteId).deleteRecursively()
    }

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        val sourceDir = noteDir(sourceNoteId)
        if (!sourceDir.exists()) {
            return
        }
        val targetDir = ensureNoteDir(targetNoteId)
        sourceDir.listFiles()?.forEach { file ->
            val target = File(targetDir, file.name)
            if (file.isDirectory) {
                file.copyRecursively(target = target, overwrite = true)
            } else if (file.isFile) {
                file.copyTo(target, overwrite = true)
            }
        }
    }
}
